package com.blocklauncher.app

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ContentDownloadResult(
    val librariesDownloaded: Int,
    val assetsDownloaded: Int,
    val totalBytes: Long
)

private data class RemoteFile(
    val url: String,
    val path: String,
    val sha1: String,
    val size: Long
)

object MinecraftContentRepository {
    private const val ASSET_BASE = "https://resources.download.minecraft.net/"

    suspend fun downloadLibrariesAndAssets(
        context: Context,
        version: MinecraftVersion,
        onProgress: (Long, Long) -> Unit
    ): ContentDownloadResult = withContext(Dispatchers.IO) {
        val metadataText = readUrl(version.metadataUrl)
        if (version.metadataSha1.isNotBlank()) {
            require(sha1(metadataText.toByteArray(Charsets.UTF_8)).equals(version.metadataSha1, true)) {
                "Контрольная сумма метаданных версии не совпала"
            }
        }
        val metadata = JSONObject(metadataText)
        val root = File(context.filesDir, "minecraft").canonicalFile
        val librariesRoot = File(root, "libraries")
        val assetsRoot = File(root, "assets")
        val downloads = mutableListOf<RemoteFile>()

        val libraries = metadata.optJSONArray("libraries")
        if (libraries != null) {
            for (i in 0 until libraries.length()) {
                val library = libraries.optJSONObject(i) ?: continue
                if (!isAllowed(library)) continue
                // Android ARM devices must not receive desktop native classifiers.
                val artifact = library.optJSONObject("downloads")?.optJSONObject("artifact") ?: continue
                val relativePath = artifact.optString("path")
                val url = artifact.optString("url")
                val hash = artifact.optString("sha1")
                if (relativePath.isBlank() || url.isBlank() || hash.isBlank()) continue
                downloads += RemoteFile(url, relativePath, hash, artifact.optLong("size", -1L))
            }
        }

        val assetIndex = metadata.optJSONObject("assetIndex")
            ?: error("В метаданных версии отсутствует assetIndex")
        val indexId = assetIndex.getString("id")
        val indexUrl = assetIndex.getString("url")
        val indexSha1 = assetIndex.getString("sha1")
        val indexFile = safeFile(assetsRoot, "indexes/$indexId.json")
        downloadVerified(indexUrl, indexFile, indexSha1, assetIndex.optLong("size", -1L))
        val indexJson = JSONObject(indexFile.readText(Charsets.UTF_8))
        val objects = indexJson.getJSONObject("objects")
        val assets = mutableListOf<RemoteFile>()
        val keys = objects.keys()
        while (keys.hasNext()) {
            val item = objects.getJSONObject(keys.next())
            val hash = item.getString("hash")
            require(hash.matches(Regex("[a-fA-F0-9]{40}"))) { "Некорректный hash игрового ресурса" }
            assets += RemoteFile(
                url = "$ASSET_BASE${hash.substring(0, 2)}/$hash",
                path = "objects/${hash.substring(0, 2)}/$hash",
                sha1 = hash,
                size = item.optLong("size", -1L)
            )
        }

        val all = downloads.map { it to librariesRoot } + assets.map { it to assetsRoot }
        val total = all.sumOf { it.first.size.coerceAtLeast(0L) }.coerceAtLeast(1L)
        var completed = 0L
        var librariesDone = 0
        var assetsDone = 0
        withContext(Dispatchers.Main) { onProgress(0L, total) }
        for ((file, base) in all) {
            val destination = safeFile(base, file.path)
            val existed = destination.isFile && sha1(destination).equals(file.sha1, true) &&
                (file.size <= 0L || destination.length() == file.size)
            if (!existed) {
                downloadVerified(file.url, destination, file.sha1, file.size) { received ->
                    withContext(Dispatchers.Main) {
                        onProgress((completed + received).coerceAtMost(total), total)
                    }
                }
                if (base == librariesRoot) librariesDone++ else assetsDone++
            }
            completed += file.size.coerceAtLeast(if (destination.exists()) destination.length() else 0L)
            withContext(Dispatchers.Main) { onProgress(completed.coerceAtMost(total), total) }
        }
        ContentDownloadResult(librariesDone, assetsDone, total)
    }

    private fun isAllowed(library: JSONObject): Boolean {
        val rules = library.optJSONArray("rules") ?: return true
        var allowed = false
        for (i in 0 until rules.length()) {
            val rule = rules.optJSONObject(i) ?: continue
            val os = rule.optJSONObject("os")
            var matches = true
            if (os != null) {
                if (os.has("name") && os.optString("name") != "linux") matches = false
                if (os.has("arch")) {
                    val pattern = os.optString("arch")
                    if (pattern.isNotBlank() && !runCatching {
                        Regex(pattern).containsMatchIn(System.getProperty("os.arch") ?: "aarch64")
                    }.getOrDefault(false)) matches = false
                }
            }
            // Feature-gated libraries are not required for the standard Android client.
            if (rule.has("features")) matches = false
            if (matches) allowed = rule.optString("action") == "allow"
        }
        return allowed
    }

    private fun safeFile(base: File, relative: String): File {
        val canonicalBase = base.canonicalFile
        val result = File(canonicalBase, relative).canonicalFile
        require(result.toPath().startsWith(canonicalBase.toPath())) { "Недопустимый путь файла из метаданных" }
        return result
    }

    private suspend fun downloadVerified(
        address: String,
        destination: File,
        expectedSha1: String,
        expectedSize: Long,
        onBytes: suspend (Long) -> Unit = {}
    ) {
        if (destination.isFile && sha1(destination).equals(expectedSha1, true) &&
            (expectedSize <= 0L || destination.length() == expectedSize)) return
        val url = URL(address)
        require(url.protocol == "https") { "Разрешены только HTTPS-загрузки" }
        destination.parentFile?.let { check(it.mkdirs() || it.isDirectory) }
        val temporary = File(destination.parentFile, destination.name + ".part")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "BlockLauncher/0.4.0")
        }
        try {
            check(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}: $address" }
            val digest = MessageDigest.getInstance("SHA-1")
            var bytes = 0L
            connection.inputStream.use { input ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        bytes += count
                        onBytes(bytes)
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(actual.equals(expectedSha1, true)) { "SHA-1 не совпал: ${destination.name}" }
            check(expectedSize <= 0L || bytes == expectedSize) { "Размер файла не совпал: ${destination.name}" }
            if (destination.exists()) destination.delete()
            check(temporary.renameTo(destination)) { "Не удалось сохранить ${destination.name}" }
        } catch (error: Exception) {
            temporary.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun readUrl(address: String): String {
        val url = URL(address)
        require(url.protocol == "https") { "Разрешены только HTTPS-ссылки" }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "BlockLauncher/0.4.0")
        }
        try {
            check(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun sha1(file: File): String {
        val digest = MessageDigest.getInstance("SHA-1")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha1(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
}
