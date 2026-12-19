package com.blocklauncher.app

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.io.File

/**
 * Runs native runtime diagnostics away from the UI process.
 * This is a preparation step only: it does not create a JavaVM or launch Minecraft.
 */
class JvmProbeService : Service() {
    private lateinit var worker: HandlerThread
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        worker = HandlerThread("BlockLauncher-JVM-Probe").apply { start() }
        messenger = Messenger(Handler(worker.looper) { request ->
            if (request.what != MSG_PROBE) return@Handler false
            val callerPid = request.data.getInt(KEY_CALLER_PID, -1)
            val servicePid = Process.myPid()
            val processInfo = when {
                callerPid <= 0 -> "PID вызывающего процесса не передан."
                callerPid == servicePid -> "ВНИМАНИЕ: запрос обработан в том же процессе, что и интерфейс."
                else -> "Подтвержден отдельный процесс приложения (UI PID $callerPid → probe PID $servicePid)."
            }
            val runtimePath = request.data.getString(KEY_RUNTIME_PATH)
            val diagnostic = if (runtimePath.isNullOrBlank()) {
                "Каталог Runtime не передан отдельному процессу."
            } else {
                NativeRuntimeBridge.probeJvm(runtimePath)
            }
            val runtimeRoot = runtimePath?.takeIf { it.isNotBlank() }?.let(::File)
            val bootstrap = runtimeRoot?.let(::inspectBootstrapFiles).orEmpty()
            val javaVersion = runtimeRoot?.let(::probeJavaVersionChildProcess)
                ?: "Запуск bin/java пропущен: каталог Runtime не передан."
            val response = Message.obtain(null, MSG_RESULT).apply {
                data = Bundle().apply {
                    putString(
                        KEY_RESULT,
                        "$processInfo\nОтдельный процесс • PID ${Process.myPid()}\n$diagnostic\n\nПодготовка Java bootstrap:\n$bootstrap\n\nИзолированный запуск Java через bin/java:\n$javaVersion"
                    )
                }
            }
            runCatching { request.replyTo?.send(response) }
            true
        })
    }

    /**
     * Calls the OpenJDK JLI entry point from native code. This runs only
     * `java -version` in the dedicated :jvm_probe app process; it does not
     * launch Minecraft or create a child executable with ProcessBuilder.
     */
    private fun probeNativeJavaVersion(root: File): String {
        val launcher = File(root, "bin/java")
        if (!launcher.isFile) return "ОШИБКА • bin/java отсутствует."
        val release = File(root, "release")
        if (!release.isFile) return "ОШИБКА • отсутствует release metadata."
        val version = Regex("""JAVA_VERSION="([^"]+)"""")
            .find(runCatching { release.readText(Charsets.UTF_8) }.getOrDefault(""))
            ?.groupValues?.get(1)
            ?: return "ОШИБКА • JAVA_VERSION не найдена в release metadata."
        val outputFile = File(cacheDir, "java-version-output.txt")
        return NativeRuntimeBridge.launchJavaVersion(
            root.absolutePath,
            version,
            outputFile.absolutePath
        )
    }

    /**
     * Executes the runtime's own java launcher as a child process.
     * A native crash in the launcher is therefore contained to that child,
     * rather than taking down this diagnostic service or the UI process.
     */
    private fun probeJavaVersionChildProcess(root: File): String {
        val launcher = File(root, "bin/java")
        if (!launcher.isFile || !launcher.canExecute()) {
            return "ОШИБКА • bin/java отсутствует или не имеет права на исполнение."
        }

        val outputFile = File(cacheDir, "java-version-${System.nanoTime()}.txt")
        val libraryPath = listOf(
            File(root, "lib/jli"),
            File(root, "lib"),
            File(root, "lib/server")
        ).joinToString(":") { it.absolutePath }

        return try {
            val process = ProcessBuilder(launcher.absolutePath, "-version")
                .directory(root)
                .redirectErrorStream(true)
                .redirectOutput(outputFile)
                .apply {
                    environment()["JAVA_HOME"] = root.absolutePath
                    environment()["LD_LIBRARY_PATH"] = libraryPath
                }
                .start()

            val finished = process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) {
                process.destroy()
                if (!process.waitFor(1, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(1, java.util.concurrent.TimeUnit.SECONDS)
                }
                "TIMEOUT • bin/java -version не завершилась за 15 секунд."
            } else {
                val output = runCatching { outputFile.readText(Charsets.UTF_8).trim() }
                    .getOrDefault("")
                val result = "Код завершения: ${process.exitValue()}."
                when {
                    process.exitValue() == 0 ->
                        "УСПЕХ • Дочерний процесс bin/java -version завершился.
$output
$result"
                    output.isNotBlank() ->
                        "ОШИБКА • bin/java завершилась с ненулевым кодом.
$output
$result"
                    else ->
                        "ОШИБКА • bin/java завершилась с кодом ${process.exitValue()} без вывода."
                }
            }
        } catch (error: Exception) {
            "ОШИБКА • Не удалось запустить дочерний процесс bin/java: ${error.javaClass.simpleName}: ${error.message ?: "без подробностей"}"
        } finally {
            outputFile.delete()
        }
    }

    private fun inspectBootstrapFiles(root: File): String {
        val checks = listOf(
            "bin/java" to "Исполняемый файл Java",
            "lib/libjli.so" to "JLI launcher",
            "lib/server/libjvm.so" to "JVM (стандартный путь)",
            "lib/modules" to "Модули Java",
            "lib/jvm.cfg" to "Конфигурация JVM",
            "conf/security/java.security" to "Политика безопасности",
            "lib/security/cacerts" to "Хранилище сертификатов",
            "release" to "Метаданные Runtime"
        )
        val lines = checks.map { (relative, label) ->
            val file = File(root, relative)
            val state = when {
                !file.exists() -> "НЕТ"
                file.isDirectory -> "КАТАЛОГ"
                relative == "bin/java" && !file.canExecute() -> "ЕСТЬ, НО НЕ ИСПОЛНЯЕМЫЙ"
                else -> "OK"
            }
            "$state • $label (${file.relativeTo(root).path})"
        }.toMutableList()
        val nestedJvm = root.walkTopDown().maxDepth(6)
            .firstOrNull { it.isFile && it.name == "libjvm.so" }
        if (nestedJvm != null && !File(root, "lib/server/libjvm.so").exists()) {
            lines.add("OK • Найдена JVM в нестандартном месте (${nestedJvm.relativeTo(root).path})")
        }
        lines.addAll(inspectJavaLauncher(File(root, "bin/java")))
        return lines.joinToString("\n")
    }

    private fun inspectJavaLauncher(launcher: File): List<String> {
        if (!launcher.isFile) return listOf("ОШИБКА • bin/java отсутствует или не является файлом.")
        if (!launcher.canExecute()) return listOf("ОШИБКА • bin/java не имеет права на исполнение.")

        val header = ByteArray(20)
        val count = runCatching { launcher.inputStream().use { it.read(header) } }.getOrDefault(-1)
        if (count >= 2 && header[0] == '#'.code.toByte() && header[1] == '!'.code.toByte()) {
            return listOf("ИНФО • bin/java является скриптом, а не ELF-файлом.")
        }
        if (count < header.size || header[0] != 0x7f.toByte() ||
            header[1] != 'E'.code.toByte() || header[2] != 'L'.code.toByte() ||
            header[3] != 'F'.code.toByte()
        ) return listOf("ОШИБКА • bin/java не распознан как ELF executable.")

        val elfClass = header[4].toInt() and 0xff
        val littleEndian = (header[5].toInt() and 0xff) == 1
        val machine = if (littleEndian) {
            (header[18].toInt() and 0xff) or ((header[19].toInt() and 0xff) shl 8)
        } else {
            ((header[18].toInt() and 0xff) shl 8) or (header[19].toInt() and 0xff)
        }
        val expected = when (android.os.Build.SUPPORTED_ABIS.firstOrNull()) {
            "arm64-v8a" -> 2 to 183
            "armeabi-v7a" -> 1 to 40
            "x86_64" -> 2 to 62
            "x86" -> 1 to 3
            else -> null
        }
        val architecture = when (machine) {
            183 -> "AArch64"
            40 -> "ARM"
            62 -> "x86_64"
            3 -> "x86"
            else -> "machine=$machine"
        }
        return listOf(
            if (littleEndian && expected == (elfClass to machine))
                "OK • bin/java — ELF $architecture, ABI совпадает."
            else "ОШИБКА • bin/java — ELF $architecture (class=$elfClass, littleEndian=$littleEndian), ABI устройства не совпадает."
        )
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        worker.quitSafely()
        super.onDestroy()
    }

    companion object {
        const val MSG_PROBE = 1
        const val MSG_RESULT = 2
        const val KEY_RUNTIME_PATH = "runtime_path"
        const val KEY_CALLER_PID = "caller_pid"
        const val KEY_RESULT = "result"
    }
}
