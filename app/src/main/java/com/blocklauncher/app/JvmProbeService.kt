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
import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * Runs Java runtime diagnostics away from the UI process.
 * It may invoke JLI with -version in this dedicated process; it does not launch Minecraft.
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
            val javaVersion = if (runtimeRoot != null) {
                runJavaVersion(runtimeRoot)
            } else {
                "Проверка Java пропущена: каталог Runtime не передан."
            }
            val response = Message.obtain(null, MSG_RESULT).apply {
                data = Bundle().apply {
                    putString(
                        KEY_RESULT,
                        "$processInfo\nОтдельный процесс • PID ${Process.myPid()}\n$diagnostic\n\nПодготовка Java bootstrap:\n$bootstrap\n\nСтатус запуска Java:\n$javaVersion"
                    )
                }
            }
            runCatching { request.replyTo?.send(response) }
            true
        })
    }

    /**
     * Tries the Android OpenJDK launcher as a child OS process first.
     * If Android denies execve, report the platform restriction without calling JLI
     * inside an ART-hosted process. This avoids destabilizing the diagnostic service.
     */
    private fun runJavaVersion(root: File): String {
        val launcher = File(root, "bin/java")
        if (!launcher.isFile || !launcher.canExecute()) {
            return "ОШИБКА • bin/java отсутствует или не разрешён для исполнения."
        }

        val outputFile = File(cacheDir, "java-version-output.txt")
        val lib = File(root, "lib")
        val libraryDirs = listOf(File(lib, "jli"), File(lib, "server"), lib)
            .filter { it.isDirectory }
            .joinToString(":") { it.absolutePath }
        val previousLibraryPath = System.getenv("LD_LIBRARY_PATH").orEmpty()
        val processBuilder = ProcessBuilder(launcher.absolutePath, "-version")
            .directory(root)
            .redirectErrorStream(true)
            .redirectOutput(outputFile)

        processBuilder.environment().apply {
            put("JAVA_HOME", root.absolutePath)
            if (libraryDirs.isNotEmpty()) {
                put("LD_LIBRARY_PATH", listOf(libraryDirs, previousLibraryPath)
                    .filter { it.isNotBlank() }.joinToString(":"))
            }
        }

        return try {
            outputFile.delete()
            val process = processBuilder.start()
            val finished = process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
                "ОШИБКА • Java -version не завершилась за 20 секунд; дочерний процесс остановлен."
            } else {
                val output = if (outputFile.isFile) {
                    outputFile.inputStream().bufferedReader(Charsets.UTF_8).use { it.readText() }
                        .take(16 * 1024).trim()
                } else ""
                val exitCode = process.exitValue()
                if (exitCode == 0) {
                    "УСПЕХ • отдельный native-процесс выполнил bin/java -version (код 0)." +
                        if (output.isNotBlank()) "\n$output" else ""
                } else {
                    "ОШИБКА • дочерний Java-процесс завершился с кодом $exitCode." +
                        if (output.isNotBlank()) "\n$output" else ""
                }
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            "ОШИБКА • проверка Java была прервана."
        } catch (error: java.io.IOException) {
            val detail = error.message.orEmpty()
            if (detail.contains("error=13") || detail.contains("Permission denied", ignoreCase = true)) {
                // This service runs in :jvm_probe_safe, a dedicated app process rather than UI.
                // The native launcher uses libjli directly and has a hard process watchdog.
                runNativeJliVersion(root)
            } else {
                "ОШИБКА • Android не смог запустить bin/java отдельным процессом: " +
                    "${error.javaClass.simpleName}: ${detail.ifBlank { "без подробностей" }}"
            }
        } catch (error: Throwable) {
            "ОШИБКА • Android не смог запустить bin/java отдельным процессом: " +
                "${error.javaClass.simpleName}: ${error.message ?: "без подробностей"}"
        } finally {
            outputFile.delete()
        }
    }

    /**
     * Runs JLI -version in the dedicated :jvm_probe_safe process.
     * A watchdog kills only this disposable service process if native bootstrap hangs.
     */
    private fun runNativeJliVersion(root: File): String {
        val release = runCatching { File(root, "release").readText(Charsets.UTF_8) }
            .getOrElse { return "ОГРАНИЧЕНИЕ • execve запрещён Android; не удалось прочитать release metadata: ${it.message}" }
        val version = Regex("""JAVA_VERSION="([^"]+)"""").find(release)?.groupValues?.get(1)
            ?: return "ОГРАНИЧЕНИЕ • execve запрещён Android; в release metadata нет JAVA_VERSION."
        val outputFile = File(cacheDir, "java-jli-version-output.txt")
        val completed = java.util.concurrent.atomic.AtomicBoolean(false)
        val watchdog = Thread({
            try {
                Thread.sleep(45_000)
                if (!completed.get()) Process.killProcess(Process.myPid())
            } catch (_: InterruptedException) {
                // JLI completed before the watchdog deadline.
            }
        }, "BlockLauncher-JLI-Watchdog").apply {
            isDaemon = true
            start()
        }
        return try {
            val result = NativeRuntimeBridge.launchJavaVersion(
                root.absolutePath,
                version,
                outputFile.absolutePath
            )
            if (result.startsWith("УСПЕХ")) {
                result
            } else {
                "ОШИБКА • execve запрещён Android; резервный JLI bootstrap не прошёл. JVM не подтверждена.\n$result"
            }
        } catch (error: Throwable) {
            "ОШИБКА • execve запрещён Android; JLI bootstrap завершился исключением: ${error.javaClass.simpleName}: ${error.message ?: "без подробностей"}"
        } finally {
            completed.set(true)
            watchdog.interrupt()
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
        val launcher = File(root, "bin/java")
        lines.addAll(inspectJavaLauncher(launcher))
        lines.addAll(inspectExecutionPolicy(launcher))
        return lines.joinToString("\n")
    }

    private fun inspectExecutionPolicy(launcher: File): List<String> {
        if (!launcher.isFile) return listOf("ОГРАНИЧЕНИЕ • Нельзя проверить запуск: bin/java отсутствует.")

        val executableAccess = runCatching {
            Os.access(launcher.absolutePath, OsConstants.X_OK)
        }.getOrNull()
        val mountFlags = runCatching {
            Os.statvfs(launcher.absolutePath).f_flag
        }.getOrNull()
        val noExec = mountFlags?.let {
            (it and OsConstants.ST_NOEXEC.toLong()) != 0L
        }

        return when {
            noExec == true -> listOf(
                "ОГРАНИЧЕНИЕ • Файловая система Runtime смонтирована с noexec; " +
                    "Android не разрешит запуск bin/java как отдельного процесса."
            )
            executableAccess == false -> listOf(
                "ОГРАНИЧЕНИЕ • Android Os.access(X_OK) запрещает запуск bin/java, " +
                    "хотя ELF-файл может быть корректным."
            )
            noExec == false && executableAccess == true -> listOf(
                "ИНФО • Проверка X_OK пройдена и флаг noexec не установлен. " +
                    "Это не гарантирует разрешение execve: ограничения SELinux/Android ещё возможны."
            )
            else -> listOf(
                "ИНФО • Не удалось достоверно определить политику исполнения bin/java; " +
                    "JVM не запускалась."
            )
        }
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
