package com.blocklauncher.app

/**
 * Minimal JNI smoke-test bridge.
 *
 * This deliberately does not start a JVM yet. It verifies that the app's own
 * Android NDK library can be loaded and called from Kotlin.
 */
object NativeRuntimeBridge {
    fun diagnostics(): String = runCatching {
        System.loadLibrary("blocklauncher")
        nativeBridgeInfo()
    }.getOrElse { error ->
        "Нативный JNI-модуль недоступен: ${error.message ?: error.javaClass.simpleName}"
    }

    private external fun nativeBridgeInfo(): String
}
