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
            val bootstrap = if (runtimePath.isNullOrBlank()) "" else inspectBootstrapFiles(File(runtimePath))
            val response = Message.obtain(null, MSG_RESULT).apply {
                data = Bundle().apply {
                    putString(
                        KEY_RESULT,
                        "$processInfo\nОтдельный процесс • PID ${Process.myPid()}\n$diagnostic\n\nПодготовка Java bootstrap:\n$bootstrap"
                    )
                }
            }
            runCatching { request.replyTo?.send(response) }
            true
        })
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
        return lines.joinToString("\n")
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
