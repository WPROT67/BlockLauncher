#include <jni.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <mutex>
#include <cstdio>
#include <string>

namespace {
std::mutex gMutex;
ANativeWindow* gWindow = nullptr;
EGLDisplay gDisplay = EGL_NO_DISPLAY;
EGLSurface gSurface = EGL_NO_SURFACE;
EGLContext gContext = EGL_NO_CONTEXT;

std::string eglError(const char* operation) {
    const EGLint error = eglGetError();
    char buffer[128];
    snprintf(buffer, sizeof(buffer), "%s: EGL error 0x%04x", operation, error);
    return buffer;
}

void releaseLocked() {
    if (gDisplay != EGL_NO_DISPLAY) {
        eglMakeCurrent(gDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (gSurface != EGL_NO_SURFACE) eglDestroySurface(gDisplay, gSurface);
        if (gContext != EGL_NO_CONTEXT) eglDestroyContext(gDisplay, gContext);
        eglTerminate(gDisplay);
    }
    gDisplay = EGL_NO_DISPLAY;
    gSurface = EGL_NO_SURFACE;
    gContext = EGL_NO_CONTEXT;
    if (gWindow != nullptr) ANativeWindow_release(gWindow);
    gWindow = nullptr;
}
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_blocklauncher_app_NativeEglBridge_nativeCreate(
        JNIEnv* env, jobject, jobject javaSurface) {
    std::lock_guard<std::mutex> guard(gMutex);
    releaseLocked();
    if (javaSurface == nullptr) return env->NewStringUTF("Android Surface не передан.");

    gWindow = ANativeWindow_fromSurface(env, javaSurface);
    if (gWindow == nullptr) return env->NewStringUTF("Не удалось получить ANativeWindow.");

    gDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (gDisplay == EGL_NO_DISPLAY) {
        const auto message = eglError("eglGetDisplay");
        releaseLocked();
        return env->NewStringUTF(message.c_str());
    }

    EGLint major = 0, minor = 0;
    if (eglInitialize(gDisplay, &major, &minor) != EGL_TRUE) {
        const auto message = eglError("eglInitialize");
        releaseLocked();
        return env->NewStringUTF(message.c_str());
    }

    const EGLint attributes[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_NONE
    };
    EGLConfig config = nullptr;
    EGLint count = 0;
    if (eglChooseConfig(gDisplay, attributes, &config, 1, &count) != EGL_TRUE || count < 1) {
        const auto message = eglError("eglChooseConfig ES3");
        releaseLocked();
        return env->NewStringUTF(message.c_str());
    }

    EGLint visual = 0;
    eglGetConfigAttrib(gDisplay, config, EGL_NATIVE_VISUAL_ID, &visual);
    ANativeWindow_setBuffersGeometry(gWindow, 0, 0, visual);

    gSurface = eglCreateWindowSurface(gDisplay, config, gWindow, nullptr);
    if (gSurface == EGL_NO_SURFACE) {
        const auto message = eglError("eglCreateWindowSurface");
        releaseLocked();
        return env->NewStringUTF(message.c_str());
    }

    const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    gContext = eglCreateContext(gDisplay, config, EGL_NO_CONTEXT, contextAttributes);
    if (gContext == EGL_NO_CONTEXT) {
        const auto message = eglError("eglCreateContext ES3");
        releaseLocked();
        return env->NewStringUTF(message.c_str());
    }

    if (eglMakeCurrent(gDisplay, gSurface, gSurface, gContext) != EGL_TRUE) {
        const auto message = eglError("eglMakeCurrent");
        releaseLocked();
        return env->NewStringUTF(message.c_str());
    }

    const char* version = reinterpret_cast<const char*>(glGetString(GL_VERSION));
    const char* renderer = reinterpret_cast<const char*>(glGetString(GL_RENDERER));
    std::string result = "Native EGL window ready • EGL " + std::to_string(major) + "." +
        std::to_string(minor) + " • " + (version ? version : "OpenGL ES unknown") +
        " • " + (renderer ? renderer : "renderer unknown");
    return env->NewStringUTF(result.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_blocklauncher_app_NativeEglBridge_nativeClearAndSwap(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> guard(gMutex);
    if (gDisplay == EGL_NO_DISPLAY || gSurface == EGL_NO_SURFACE || gContext == EGL_NO_CONTEXT)
        return env->NewStringUTF("Native EGL window is not initialized.");
    if (eglMakeCurrent(gDisplay, gSurface, gSurface, gContext) != EGL_TRUE) {
        const auto message = eglError("eglMakeCurrent");
        return env->NewStringUTF(message.c_str());
    }
    glViewport(0, 0, ANativeWindow_getWidth(gWindow), ANativeWindow_getHeight(gWindow));
    glClearColor(0.035f, 0.11f, 0.07f, 1.0f);
    glClear(GL_COLOR_BUFFER_BIT);
    if (eglSwapBuffers(gDisplay, gSurface) != EGL_TRUE) {
        const auto message = eglError("eglSwapBuffers");
        return env->NewStringUTF(message.c_str());
    }
    return env->NewStringUTF("Native EGL frame presented.");
}

extern "C" JNIEXPORT void JNICALL
Java_com_blocklauncher_app_NativeEglBridge_nativeDestroy(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> guard(gMutex);
    releaseLocked();
}
