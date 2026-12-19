package com.blocklauncher.app

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File

data class AndroidRuntimeInfo(
    val abi: String,
    val javaMajor: Int,
    val runtimeDirectory: File,
    val installed: Boolean,
    val details: String
)

object AndroidRuntimeManager {
    fun supportedAbi(): String? {
        val supported = Build.SUPPORTED_ABIS.toSet()
        return listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
            .firstOrNull { it in supported }
    }

    fun inspect(context: Context, javaMajor: Int): AndroidRuntimeInfo {
        val abi = supportedAbi() ?: return AndroidRuntimeInfo(
            abi = "unknown",
            javaMajor = javaMajor,
            runtimeDirectory = File(context.filesDir, "java-runtimes"),
            installed = false,
            details = "Архитектура устройства не поддерживается BlockLauncher."
        )
        val directory = File(context.filesDir, "java-runtimes/$javaMajor/$abi")
        val marker = File(directory, "blocklauncher-runtime.json")
        if (!directory.isDirectory || !marker.isFile) {
            return AndroidRuntimeInfo(
                abi = abi,
                javaMajor = javaMajor,
                runtimeDirectory = directory,
                installed = false,
                details = "Совместимая Android JVM Java $javaMajor для $abi ещё не установлена."
            )
        }

        return runCatching {
            val metadata = JSONObject(marker.readText(Charsets.UTF_8))
            val markerAbi = metadata.getString("abi")
            val markerMajor = metadata.getInt("javaMajor")
            val platform = metadata.getString("platform")
            val jvmLibrary = listOf(
                File(directory, "lib/server/libjvm.so"),
                File(directory, "lib/aarch64/server/libjvm.so"),
                File(directory, "lib/amd64/server/libjvm.so")
            ).any { it.isFile }

            val valid = platform == "android" && markerAbi == abi &&
                markerMajor == javaMajor && jvmLibrary
            AndroidRuntimeInfo(
                abi = abi,
                javaMajor = javaMajor,
                runtimeDirectory = directory,
                installed = valid,
                details = if (valid) {
                    "Найдена Android JVM Java $javaMajor ($abi). Нативный запуск ещё требует bootstrap и графического backend."
                } else {
                    "Пакет найден, но его платформа, архитектура, версия Java или libjvm.so не прошли проверку."
                }
            )
        }.getOrElse {
            AndroidRuntimeInfo(
                abi = abi,
                javaMajor = javaMajor,
                runtimeDirectory = directory,
                installed = false,
                details = "Не удалось проверить пакет Runtime: ${it.message ?: "ошибка метаданных"}"
            )
        }
    }

    fun runtimeMarkerTemplate(abi: String, javaMajor: Int): String =
        JSONObject()
            .put("platform", "android")
            .put("abi", abi)
            .put("javaMajor", javaMajor)
            .put("provider", "BlockLauncher-compatible runtime")
            .toString(2)
}
