package com.blocklauncher.app

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

data class AndroidRuntimeInfo(
    val abi: String,
    val javaMajor: Int,
    val runtimeDirectory: File,
    val installed: Boolean,
    val details: String
)

object AndroidRuntimeManager {
    private data class ElfSpec(val machine: Int, val elfClass: Int)

    private val elfSpecs = mapOf(
        "arm64-v8a" to ElfSpec(machine = 183, elfClass = 2),
        "armeabi-v7a" to ElfSpec(machine = 40, elfClass = 1),
        "x86_64" to ElfSpec(machine = 62, elfClass = 2),
        "x86" to ElfSpec(machine = 3, elfClass = 1)
    )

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
            val elfSpec = elfSpecs.getValue(abi)
            val candidates = listOf(
                File(directory, "lib/server/libjvm.so"),
                File(directory, "lib/aarch64/server/libjvm.so"),
                File(directory, "lib/arm/server/libjvm.so"),
                File(directory, "lib/amd64/server/libjvm.so"),
                File(directory, "lib/i386/server/libjvm.so")
            )
            val compatibleJvm = candidates.firstOrNull {
                it.isFile && isCompatibleElf(it, elfSpec)
            }

            val valid = platform == "android" && markerAbi == abi &&
                markerMajor == javaMajor && compatibleJvm != null
            AndroidRuntimeInfo(
                abi = abi,
                javaMajor = javaMajor,
                runtimeDirectory = directory,
                installed = valid,
                details = if (valid) {
                    "Найдена Android JVM Java $javaMajor ($abi); ELF-архитектура libjvm.so совпадает. Нативный bootstrap и графический backend ещё не подключены."
                } else {
                    "Пакет найден, но платформа, ABI, версия Java или ELF-заголовок libjvm.so не прошли проверку."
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

    private fun isCompatibleElf(file: File, expected: ElfSpec): Boolean = runCatching {
        RandomAccessFile(file, "r").use { input ->
            if (input.length() < 20L) return@use false
            val header = ByteArray(20)
            input.readFully(header)
            val magicValid = header[0] == 0x7f.toByte() &&
                header[1] == 'E'.code.toByte() &&
                header[2] == 'L'.code.toByte() &&
                header[3] == 'F'.code.toByte()
            val elfClass = header[4].toInt() and 0xff
            val littleEndian = (header[5].toInt() and 0xff) == 1
            val machine = if (littleEndian) {
                (header[18].toInt() and 0xff) or
                    ((header[19].toInt() and 0xff) shl 8)
            } else {
                ((header[18].toInt() and 0xff) shl 8) or
                    (header[19].toInt() and 0xff)
            }
            magicValid && elfClass == expected.elfClass && machine == expected.machine
        }
    }.getOrDefault(false)

    fun runtimeMarkerTemplate(abi: String, javaMajor: Int): String =
        JSONObject()
            .put("platform", "android")
            .put("abi", abi)
            .put("javaMajor", javaMajor)
            .put("provider", "BlockLauncher-compatible runtime")
            .toString(2)
}
