package com.blocklauncher.app

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20

/**
 * Reads the device's actual EGL/OpenGL ES capabilities using a tiny off-screen surface.
 * This is a diagnostic only; it does not install or provide a Minecraft graphics backend.
 */
object AndroidGraphicsDiagnostics {
    suspend fun inspect(): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var initialized = false
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY) {
                "eglGetDisplay не вернул Android EGL display (0x${EGL14.eglGetError().toString(16)})."
            }
            val eglVersion = IntArray(2)
            check(EGL14.eglInitialize(display, eglVersion, 0, eglVersion, 1)) {
                "eglInitialize завершился ошибкой 0x${EGL14.eglGetError().toString(16)}."
            }
            initialized = true

            val es3Bit = 0x0040 // EGL_OPENGL_ES3_BIT_KHR
            val config = chooseConfig(display, es3Bit) ?: chooseConfig(display, EGL14.EGL_OPENGL_ES2_BIT)
                ?: error("Не найден EGL PBUFFER config для OpenGL ES 2/3 (0x${EGL14.eglGetError().toString(16)}).")

            val surfaceAttributes = intArrayOf(
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE
            )
            surface = EGL14.eglCreatePbufferSurface(display, config, surfaceAttributes, 0)
            check(surface != EGL14.EGL_NO_SURFACE) {
                "Не удалось создать EGL PBUFFER surface (0x${EGL14.eglGetError().toString(16)})."
            }

            var clientVersion = 3
            context = createContext(display, config, clientVersion)
            if (context == EGL14.EGL_NO_CONTEXT) {
                clientVersion = 2
                context = createContext(display, config, clientVersion)
            }
            check(context != EGL14.EGL_NO_CONTEXT) {
                "Не удалось создать OpenGL ES 2/3 context (0x${EGL14.eglGetError().toString(16)})."
            }
            check(EGL14.eglMakeCurrent(display, surface, surface, context)) {
                "eglMakeCurrent завершился ошибкой 0x${EGL14.eglGetError().toString(16)}."
            }

            val vendor = GLES20.glGetString(GLES20.GL_VENDOR) ?: "неизвестен"
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER) ?: "неизвестен"
            val version = GLES20.glGetString(GLES20.GL_VERSION) ?: "неизвестна"
            val extensions = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
            val maxTexture = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTexture, 0)
            val eglVendor = EGL14.eglQueryString(display, EGL14.EGL_VENDOR) ?: "неизвестен"
            val eglExtensions = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty()
            buildString {
                appendLine("Проверка Android EGL / OpenGL ES")
                appendLine("EGL: ${eglVersion[0]}.${eglVersion[1]} • vendor: $eglVendor")
                appendLine("OpenGL ES context: $clientVersion")
                appendLine("GL_VERSION: $version")
                appendLine("GL_VENDOR: $vendor")
                appendLine("GL_RENDERER: $renderer")
                appendLine("Максимальный размер текстуры: ${maxTexture[0]}")
                appendLine("EGL extensions: ${eglExtensions.split(' ').filter { it.isNotBlank() }.size}")
                appendLine("GL extensions: ${extensions.split(' ').filter { it.isNotBlank() }.size}")
                appendLine()
                append("Это проверка возможностей GPU, не сам LWJGL/GLFW backend. Minecraft пока не запускается.")
            }
        } catch (error: Exception) {
            "Проверка EGL/OpenGL ES не прошла: ${error.message ?: error.javaClass.simpleName}"
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) {
                if (context != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    EGL14.eglDestroyContext(display, context)
                }
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (initialized) EGL14.eglTerminate(display)
            }
        }
    }

    private fun chooseConfig(display: EGLDisplay, renderableType: Int): EGLConfig? {
        val attributes = intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RENDERABLE_TYPE, renderableType,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val found = EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0)
        return if (found && count[0] > 0) configs[0] else null
    }

    private fun createContext(display: EGLDisplay, config: EGLConfig, version: Int): EGLContext =
        EGL14.eglCreateContext(
            display,
            config,
            EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, version, EGL14.EGL_NONE),
            0
        )
}
