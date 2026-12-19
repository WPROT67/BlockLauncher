package com.blocklauncher.app

import android.content.Context
import android.os.Build
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Paths
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AndroidRuntimeInfo(
    val abi: String,
    val javaMajor: Int,
    val runtimeDirectory: File,
    val installed: Boolean,
    val details: String
)

data class RuntimeDownloadProgress(val received: Long, val total: Long, val extracting: Boolean = false)

object AndroidRuntimeManager {
    private data class ElfSpec(val machine: Int, val elfClass: Int)
    private data class RuntimeAsset(val url: String, val sha256: String, val size: Long, val fileName: String)

    private const val RELEASES_API = "https://api.github.com/repos/AngelAuraMC/angelauramc-openjdk-build/releases/tags/"
    private const val MAX_ARCHIVE_BYTES = 100L * 1024L * 1024L
    private const val MAX_EXTRACTED_BYTES = 1536L * 1024L * 1024L
    private const val MAX_ARCHIVE_ENTRIES = 100_000

    private val elfSpecs = mapOf(
        "arm64-v8a" to ElfSpec(183, 2),
        "armeabi-v7a" to ElfSpec(40, 1),
        "x86_64" to ElfSpec(62, 2),
        "x86" to ElfSpec(3, 1)
    )

    fun supportedAbi(): String? {
        val supported = Build.SUPPORTED_ABIS.toSet()
        return listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86").firstOrNull { it in supported }
    }

    fun inspect(context: Context, javaMajor: Int): AndroidRuntimeInfo {
        val abi = supportedAbi() ?: return AndroidRuntimeInfo(
            "unknown", javaMajor, File(context.filesDir, "java-runtimes"), false,
            "Архитектура устройства не поддерживается BlockLauncher."
        )
        val directory = runtimeDirectory(context, javaMajor, abi)
        val marker = File(directory, "blocklauncher-runtime.json")
        if (!directory.isDirectory || !marker.isFile) {
            return AndroidRuntimeInfo(abi, javaMajor, directory, false,
                "Совместимая Android JVM Java $javaMajor для $abi ещё не установлена.")
        }
        return runCatching {
            val metadata = JSONObject(marker.readText(Charsets.UTF_8))
            val release = readRelease(directory)
            val actualMajor = parseJavaMajor(release)
            val jvm = findJvm(directory)?.takeIf { isCompatibleElf(it, elfSpecs.getValue(abi)) }
            val valid = metadata.optString("platform") == "android" &&
                metadata.optString("abi") == abi &&
                metadata.optInt("javaMajor") == javaMajor &&
                actualMajor == javaMajor && jvm != null
            AndroidRuntimeInfo(
                abi, javaMajor, directory, valid,
                if (valid) "Android JVM Java $javaMajor ($abi) установлена. libjvm.so и ELF-архитектура проверены; нативный bootstrap и графический backend ещё нужно подключить."
                else "Runtime найден, но проверка версии Java, ABI или ELF-заголовка libjvm.so не пройдена."
            )
        }.getOrElse {
            AndroidRuntimeInfo(abi, javaMajor, directory, false,
                "Не удалось проверить Runtime: ${it.message ?: "ошибка метаданных"}")
        }
    }

    suspend fun install(
        context: Context,
        javaMajor: Int,
        onProgress: suspend (RuntimeDownloadProgress) -> Unit
    ): AndroidRuntimeInfo = withContext(Dispatchers.IO) {
        require(javaMajor in listOf(8, 17, 21, 25)) { "Поддерживаются Java 8, 17, 21 и 25." }
        val abi = supportedAbi() ?: error("Архитектура устройства не поддерживается.")
        val arch = when (abi) {
            "arm64-v8a" -> "arm64"
            "armeabi-v7a" -> "arm"
            "x86_64" -> "x86_64"
            "x86" -> "x86"
            else -> error("Неподдерживаемая архитектура: $abi")
        }
        if (javaMajor == 25 && arch == "x86") error("Android x86 не поддерживается для Java 25.")

        val asset = fetchAsset(javaMajor, arch)
        val cacheDir = File(context.cacheDir, "runtime-downloads").apply { mkdirs() }
        val archive = File(cacheDir, asset.fileName)
        val partial = File(cacheDir, asset.fileName + ".part")
        downloadAndVerify(asset, partial) { received, total ->
            onProgress(RuntimeDownloadProgress(received, total))
        }
        archive.delete()
        check(partial.renameTo(archive)) { "Не удалось подготовить архив Runtime." }

        val parent = File(context.filesDir, "java-runtimes/$javaMajor").apply { mkdirs() }
        val staging = File(parent, ".$abi.installing")
        val target = File(parent, abi)
        val backup = File(parent, ".$abi.previous")
        staging.deleteRecursively()
        staging.mkdirs()
        try {
            extractSecurely(archive, staging)
            onProgress(RuntimeDownloadProgress(asset.size, asset.size, extracting = true))
            val release = readRelease(staging)
            check(parseJavaMajor(release) == javaMajor) { "Архив содержит другую версию Java." }
            val expectedArch = when (arch) {
                "arm64" -> listOf("aarch64", "arm64")
                "arm" -> listOf("arm", "arm32")
                "x86_64" -> listOf("amd64", "x86_64")
                else -> listOf("i386", "x86")
            }
            val osArch = Regex("""OS_ARCH="([^"]+)"""").find(release)?.groupValues?.get(1)
            check(osArch != null && expectedArch.any { osArch.contains(it, ignoreCase = true) }) {
                "Архитектура Runtime ($osArch) не совпадает с устройством ($abi)."
            }
            val jvm = findJvm(staging) ?: error("В архиве не найдена libjvm.so.")
            check(isCompatibleElf(jvm, elfSpecs.getValue(abi))) {
                "ELF-архитектура libjvm.so не совпадает с устройством."
            }
            File(staging, "blocklauncher-runtime.json").writeText(
                JSONObject().put("platform", "android").put("abi", abi)
                    .put("javaMajor", javaMajor)
                    .put("provider", "AngelAuraMC Android OpenJDK builds")
                    .put("archiveSha256", asset.sha256).put("archiveUrl", asset.url).toString(2),
                Charsets.UTF_8
            )
            backup.deleteRecursively()
            if (target.exists()) check(target.renameTo(backup)) { "Не удалось сохранить предыдущий Runtime." }
            if (!staging.renameTo(target)) {
                if (backup.exists()) backup.renameTo(target)
                error("Не удалось активировать новый Runtime.")
            }
            backup.deleteRecursively()
            archive.delete()
            inspect(context, javaMajor).also { result -> check(result.installed) { result.details } }
        } catch (error: Throwable) {
            staging.deleteRecursively()
            if (!target.exists() && backup.exists()) backup.renameTo(target)
            throw error
        } finally {
            partial.delete()
        }
    }

    private fun runtimeDirectory(context: Context, javaMajor: Int, abi: String) =
        File(context.filesDir, "java-runtimes/$javaMajor/$abi")

    private fun fetchAsset(javaMajor: Int, arch: String): RuntimeAsset {
        val tag = if (javaMajor == 17) "download" else "download_jre$javaMajor"
        val fileName = "jre$javaMajor-android-$arch.tar.xz"
        val connection = (URL(RELEASES_API + tag).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "BlockLauncher-Android")
        }
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "GitHub не вернул каталог Java Runtime (HTTP ${connection.responseCode})."
            }
            val release = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val assets = release.getJSONArray("assets")
            for (index in 0 until assets.length()) {
                val item = assets.getJSONObject(index)
                if (item.optString("name") != fileName) continue
                val digest = item.optString("digest")
                val url = item.optString("browser_download_url")
                val size = item.optLong("size", -1L)
                check(digest.matches(Regex("sha256:[a-fA-F0-9]{64}"))) {
                    "У опубликованного Runtime нет SHA-256."
                }
                val parsedUrl = URL(url)
                check(parsedUrl.protocol == "https" && parsedUrl.host == "github.com") {
                    "Недоверенный адрес Runtime."
                }
                check(size in 1..MAX_ARCHIVE_BYTES) { "Размер архива Runtime не прошёл проверку." }
                return RuntimeAsset(url, digest.substringAfter(":").lowercase(), size, fileName)
            }
            error("Для Java $javaMajor и архитектуры $arch нет опубликованного пакета.")
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun downloadAndVerify(
        asset: RuntimeAsset,
        destination: File,
        onProgress: suspend (Long, Long) -> Unit
    ) {
        destination.parentFile?.mkdirs()
        val connection = (URL(asset.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "BlockLauncher-Android")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "Не удалось скачать Java Runtime (HTTP ${connection.responseCode})."
            }
            var received = 0L
            var lastReported = 0L
            connection.inputStream.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        received += count
                        check(received <= asset.size && received <= MAX_ARCHIVE_BYTES) {
                            "Архив Runtime больше ожидаемого."
                        }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        if (received - lastReported >= 256 * 1024 || received == asset.size) {
                            onProgress(received, asset.size)
                            lastReported = received
                        }
                    }
                    output.fd.sync()
                }
            }
            check(received == asset.size) { "Размер архива Runtime не совпадает с GitHub release." }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            check(actualHash == asset.sha256) {
                "SHA-256 архива Runtime не совпадает с опубликованным GitHub digest."
            }
        } catch (error: Throwable) {
            destination.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun extractSecurely(archive: File, destination: File) {
        val root = destination.canonicalFile.toPath()
        var entries = 0
        var extractedBytes = 0L
        TarArchiveInputStream(XZCompressorInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
            while (true) {
                val entry = tar.nextTarEntry ?: break
                entries++
                check(entries <= MAX_ARCHIVE_ENTRIES) { "В архиве слишком много файлов." }
                val entryPath = root.resolve(entry.name).normalize()
                check(entryPath == root || entryPath.startsWith(root)) {
                    "Обнаружен небезопасный путь в архиве: ${entry.name}"
                }
                val output = entryPath.toFile()
                when {
                    entry.isDirectory -> check(output.mkdirs() || output.isDirectory) {
                        "Не удалось создать каталог Runtime."
                    }
                    entry.isSymbolicLink -> {
                        val linkName = entry.linkName
                        val linkPath = Paths.get(linkName)
                        check(!linkPath.isAbsolute) { "Абсолютная символическая ссылка запрещена: ${entry.name}" }
                        val linkParent = entryPath.parent ?: root
                        val target = linkParent.resolve(linkPath).normalize()
                        check(target.startsWith(root)) {
                            "Символическая ссылка '${entry.name}' -> '${entry.linkName}' выходит за каталог Runtime (цель: ${root.relativize(target)})."
                        }
                        output.parentFile?.mkdirs()
                        if (Files.exists(output.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) output.delete()
                        Files.createSymbolicLink(output.toPath(), linkPath)
                    }
                    else -> {
                        check(!entry.isLink && entry.isFile) { "Неподдерживаемая запись в архиве Runtime." }
                        check(entry.size >= 0L && extractedBytes + entry.size <= MAX_EXTRACTED_BYTES) {
                            "Распакованный Runtime превышает допустимый размер."
                        }
                        output.parentFile?.mkdirs()
                        FileOutputStream(output).use { tar.copyTo(it, 64 * 1024) }
                        extractedBytes += entry.size
                        output.setReadable(true, true)
                        output.setWritable(true, true)
                        if ((entry.mode and 0x49) != 0) output.setExecutable(true, true)
                    }
                }
            }
        }
    }

    private fun readRelease(directory: File): String {
        val release = File(directory, "release")
        check(release.isFile) { "В Android Runtime отсутствует release metadata." }
        return release.readText(Charsets.UTF_8)
    }

    private fun parseJavaMajor(release: String): Int {
        val value = Regex("""JAVA_VERSION="([^"]+)"""").find(release)?.groupValues?.get(1)
            ?: error("В release metadata отсутствует JAVA_VERSION.")
        return if (value.startsWith("1.")) value.split('.').getOrNull(1)?.toIntOrNull()
            ?: error("Не удалось определить Java major.")
        else value.substringBefore('.').toIntOrNull() ?: error("Не удалось определить Java major.")
    }

    private fun findJvm(directory: File): File? {
        val paths = listOf(
            "lib/server/libjvm.so", "lib/aarch64/server/libjvm.so",
            "lib/arm/server/libjvm.so", "lib/amd64/server/libjvm.so", "lib/i386/server/libjvm.so"
        )
        return paths.asSequence().map { File(directory, it) }.firstOrNull { it.isFile }
            ?: directory.walkTopDown().firstOrNull { it.isFile && it.name == "libjvm.so" }
    }

    private fun isCompatibleElf(file: File, expected: ElfSpec): Boolean = runCatching {
        RandomAccessFile(file, "r").use { input ->
            if (input.length() < 20L) return@use false
            val header = ByteArray(20)
            input.readFully(header)
            val magic = header[0] == 0x7f.toByte() && header[1] == 'E'.code.toByte() &&
                header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte()
            val elfClass = header[4].toInt() and 0xff
            val little = (header[5].toInt() and 0xff) == 1
            val machine = if (little) (header[18].toInt() and 0xff) or
                ((header[19].toInt() and 0xff) shl 8) else
                ((header[18].toInt() and 0xff) shl 8) or (header[19].toInt() and 0xff)
            magic && elfClass == expected.elfClass && machine == expected.machine
        }
    }.getOrDefault(false)
}
