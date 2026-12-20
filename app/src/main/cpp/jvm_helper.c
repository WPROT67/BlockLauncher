#include <jni.h>
#include <dlfcn.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <errno.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

typedef jint (*JliLaunchFn)(
    int argc, char **argv,
    int jargc, const char **jargv,
    int appclassc, const char **appclassv,
    const char *fullversion, const char *dotversion,
    const char *pname, const char *lname,
    jboolean javaargs, jboolean cpwildcard, jboolean javaw,
    jint ergo
);

static int make_path(char *out, size_t capacity, const char *root, const char *relative) {
    int count = snprintf(out, capacity, "%s/%s", root, relative);
    return count > 0 && (size_t) count < capacity;
}

static int load_runtime_library(
    const char *root,
    const char *relative,
    void **handle_out
) {
    char path[PATH_MAX];
    if (!make_path(path, sizeof(path), root, relative)) {
        fprintf(stderr, "HELPER_ERROR path too long: %s\n", relative);
        return 0;
    }
    dlerror();
    void *handle = dlopen(path, RTLD_NOW | RTLD_GLOBAL);
    if (handle == NULL) {
        const char *error = dlerror();
        fprintf(stderr, "HELPER_ERROR dlopen(%s): %s\n",
                relative, error != NULL ? error : "unknown linker error");
        return 0;
    }
    *handle_out = handle;
    return 1;
}

static void build_dot_version(const char *full, char *out, size_t capacity) {
    const char *first_dot = strchr(full, '.');
    const char *end = first_dot != NULL
        ? strchr(first_dot + 1, '.')
        : strpbrk(full, "-+");
    if (end == NULL) end = strpbrk(full, "-+");
    size_t length = end != NULL ? (size_t)(end - full) : strlen(full);
    if (length >= capacity) length = capacity - 1;
    memcpy(out, full, length);
    out[length] = '\0';
}

static void run_egl_preflight(void) {
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY) {
        fprintf(stderr, "BLOCKLAUNCHER_EGL_PREFLIGHT=WARNING eglGetDisplay error=0x%x\n", eglGetError());
        return;
    }

    EGLint major = 0;
    EGLint minor = 0;
    if (eglInitialize(display, &major, &minor) != EGL_TRUE) {
        fprintf(stderr, "BLOCKLAUNCHER_EGL_PREFLIGHT=WARNING eglInitialize error=0x%x\n", eglGetError());
        return;
    }

    const EGLint config_attributes[] = {
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RENDERABLE_TYPE, 0x0040, /* EGL_OPENGL_ES3_BIT_KHR */
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_NONE
    };
    EGLConfig config = NULL;
    EGLint config_count = 0;
    if (eglChooseConfig(display, config_attributes, &config, 1, &config_count) != EGL_TRUE ||
        config_count < 1) {
        fprintf(stderr, "BLOCKLAUNCHER_EGL_PREFLIGHT=WARNING no ES3 pbuffer config error=0x%x\n", eglGetError());
        eglTerminate(display);
        return;
    }

    const EGLint surface_attributes[] = { EGL_WIDTH, 16, EGL_HEIGHT, 16, EGL_NONE };
    EGLSurface surface = eglCreatePbufferSurface(display, config, surface_attributes);
    if (surface == EGL_NO_SURFACE) {
        fprintf(stderr, "BLOCKLAUNCHER_EGL_PREFLIGHT=WARNING pbuffer error=0x%x\n", eglGetError());
        eglTerminate(display);
        return;
    }

    const EGLint context_attributes[] = {
        EGL_CONTEXT_CLIENT_VERSION, 3,
        EGL_NONE
    };
    EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT, context_attributes);
    if (context == EGL_NO_CONTEXT) {
        fprintf(stderr, "BLOCKLAUNCHER_EGL_PREFLIGHT=WARNING ES3 context error=0x%x\n", eglGetError());
        eglDestroySurface(display, surface);
        eglTerminate(display);
        return;
    }

    if (eglMakeCurrent(display, surface, surface, context) != EGL_TRUE) {
        fprintf(stderr, "BLOCKLAUNCHER_EGL_PREFLIGHT=WARNING eglMakeCurrent error=0x%x\n", eglGetError());
        eglDestroyContext(display, context);
        eglDestroySurface(display, surface);
        eglTerminate(display);
        return;
    }

    const char *version = (const char *) glGetString(GL_VERSION);
    const char *renderer = (const char *) glGetString(GL_RENDERER);
    const char *shading = (const char *) glGetString(GL_SHADING_LANGUAGE_VERSION);
    if (version != NULL && strstr(version, "OpenGL ES 3") != NULL) {
        printf("BLOCKLAUNCHER_EGL_PREFLIGHT=OK EGL=%d.%d GL_VERSION=%s GL_RENDERER=%s GLSL=%s\n",
               major, minor, version,
               renderer != NULL ? renderer : "unknown",
               shading != NULL ? shading : "unknown");
    } else {
        fprintf(stderr, "BLOCKLAUNCHER_EGL_PREFLIGHT=WARNING unexpected GL_VERSION=%s\n",
                version != NULL ? version : "null");
    }
    fflush(stdout);
    fflush(stderr);

    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroyContext(display, context);
    eglDestroySurface(display, surface);
    eglTerminate(display);
}

int main(int argc, char **argv) {
    if (argc < 3 || argv[1] == NULL || argv[2] == NULL) {
        fprintf(stderr, "HELPER_ERROR usage: libblocklauncher_jvm_helper.so <runtime-root> <java-version>\n");
        return 64;
    }

    const char *root = argv[1];
    const char *full_version = argv[2];
    char lib_dir[PATH_MAX];
    char server_dir[PATH_MAX];
    char jli_dir[PATH_MAX];
    char bin_dir[PATH_MAX];
    char library_path[PATH_MAX * 4];
    char path_environment[PATH_MAX * 2];

    if (!make_path(lib_dir, sizeof(lib_dir), root, "lib") ||
        !make_path(server_dir, sizeof(server_dir), root, "lib/server") ||
        !make_path(jli_dir, sizeof(jli_dir), root, "lib/jli") ||
        !make_path(bin_dir, sizeof(bin_dir), root, "bin")) {
        fprintf(stderr, "HELPER_ERROR runtime path is too long\n");
        return 65;
    }

    const char *previous = getenv("LD_LIBRARY_PATH");
    int count = snprintf(
        library_path, sizeof(library_path), "%s:%s:%s%s%s",
        jli_dir, server_dir, lib_dir,
        previous != NULL && previous[0] != '\0' ? ":" : "",
        previous != NULL ? previous : ""
    );
    if (count < 0 || (size_t)count >= sizeof(library_path)) {
        fprintf(stderr, "HELPER_ERROR LD_LIBRARY_PATH is too long\n");
        return 66;
    }

    const char *old_path = getenv("PATH");
    count = snprintf(path_environment, sizeof(path_environment), "%s%s%s",
                     bin_dir,
                     old_path != NULL && old_path[0] != '\0' ? ":" : "",
                     old_path != NULL ? old_path : "");
    if (count < 0 || (size_t)count >= sizeof(path_environment)) {
        fprintf(stderr, "HELPER_ERROR PATH is too long\n");
        return 66;
    }

    if (setenv("JAVA_HOME", root, 1) != 0 ||
        setenv("JDK_HOME", root, 1) != 0 ||
        setenv("PATH", path_environment, 1) != 0 ||
        setenv("LD_LIBRARY_PATH", library_path, 1) != 0) {
        fprintf(stderr, "HELPER_ERROR setenv: %s\n", strerror(errno));
        return 67;
    }

    printf("BLOCKLAUNCHER_NATIVE_HELPER_START pid=%ld\n", (long)getpid());
    printf("BLOCKLAUNCHER_RUNTIME_ROOT=%s\n", root);
    printf("BLOCKLAUNCHER_JAVA_VERSION=%s\n", full_version);
    fflush(stdout);

    /* Verify that EGL/OpenGL ES 3 is available in this native helper process. */
    run_egl_preflight();
    fflush(stderr);

    // Keep these libraries loaded while JLI resolves and starts HotSpot.
    void *handles[6] = {0};
    const char *libraries[] = {
        "lib/libjli.so",
        "lib/server/libjvm.so",
        "lib/libverify.so",
        "lib/libjava.so",
        "lib/libnet.so",
        "lib/libnio.so"
    };

    for (size_t index = 0; index < 6; ++index) {
        if (!load_runtime_library(root, libraries[index], &handles[index])) {
            return 68 + (int)index;
        }
    }

    dlerror();
    JliLaunchFn launch = (JliLaunchFn)dlsym(handles[0], "JLI_Launch");
    const char *symbol_error = dlerror();
    if (launch == NULL || symbol_error != NULL) {
        fprintf(stderr, "HELPER_ERROR JLI_Launch: %s\n",
                symbol_error != NULL ? symbol_error : "symbol not found");
        return 75;
    }

    /*
     * JLI_Launch's Unix launcher checks LD_LIBRARY_PATH and re-execs
     * $JAVA_HOME/bin/java when it finds lib/server/libjvm.so in that variable.
     * Android denies execve from the app-private Runtime directory.
     *
     * The dynamic linker already consumed LD_LIBRARY_PATH when this helper
     * process started, and the required Runtime libraries are explicitly
     * loaded above with absolute paths. Clear the variable before JLI_Launch
     * so OpenJDK initializes the VM in this process instead of re-execing bin/java.
     */
    if (unsetenv("LD_LIBRARY_PATH") != 0) {
        fprintf(stderr, "HELPER_ERROR unable to clear LD_LIBRARY_PATH: %s\n", strerror(errno));
        return 76;
    }
    printf("BLOCKLAUNCHER_LD_LIBRARY_PATH_CLEARED_BEFORE_JLI\n");
    fflush(stdout);

    char dot_version[128];
    build_dot_version(full_version, dot_version, sizeof(dot_version));
    char java_name[] = "java";
    char version_argument[] = "-version";
    char *java_argv[] = { java_name, version_argument, NULL };

    printf("BLOCKLAUNCHER_JLI_CALL_BEGIN\n");
    fflush(stdout);
    jint result = launch(
        2, java_argv,
        0, NULL,
        0, NULL,
        full_version,
        dot_version,
        "java",
        "openjdk",
        JNI_FALSE,
        JNI_TRUE,
        JNI_FALSE,
        0
    );
    fflush(stdout);
    fflush(stderr);
    printf("BLOCKLAUNCHER_JLI_CALL_END code=%d\n", (int)result);
    fflush(stdout);

    return result == 0 ? 0 : (result & 0xff);
}
