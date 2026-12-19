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

    fun runtimeFilesDiagnostics(runtimeDirectory: String): String = runCatching {
        System.loadLibrary("blocklauncher")
        nativeRuntimeFiles(runtimeDirectory)
    }.getOrElse { error ->
        "Проверка файлов Runtime через JNI недоступна: ${error.message ?: error.javaClass.simpleName}"
    }

    fun probeJli(runtimeDirectory: String): String = runCatching {
        System.loadLibrary("blocklauncher")
        nativeProbeJli(runtimeDirectory)
    }.getOrElse { error ->
        "Проверка загрузки libjli.so завершилась ошибкой: ${error.message ?: error.javaClass.simpleName}"
    }

    fun probeJvm(runtimeDirectory: String): String = runCatching {
        System.loadLibrary("blocklauncher")
        nativeProbeJvm(runtimeDirectory)
    }.getOrElse { error ->
        "Проверка загрузки libjvm.so завершилась ошибкой: ${error.message ?: error.javaClass.simpleName}"
    }

    fun launchJavaVersion(runtimeDirectory: String, javaVersion: String, outputFilePath: String): String = runCatching {
        System.loadLibrary("blocklauncher")
        nativeLaunchJavaVersion(runtimeDirectory, javaVersion, outputFilePath)
    }.getOrElse { error ->
        "Нативный запуск JLI завершился ошибкой: ${error.message ?: error.javaClass.simpleName}"
    }

    private external fun nativeProbeJvm(runtimeDirectory: String): String
    private external fun nativeLaunchJavaVersion(runtimeDirectory: String, javaVersion: String, outputFilePath: String): String
    private external fun nativeProbeJli(runtimeDirectory: String): String
    private external fun nativeBridgeInfo(): String
    private external fun nativeRuntimeFiles(runtimeDirectory: String): String
}
