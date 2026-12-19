package com.blocklauncher.app

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class MinecraftVersion(
    val id: String,
    val type: String,
    val metadataUrl: String,
    val metadataSha1: String
)

data class ClientDownload(
    val url: String,
    val sha1: String,
    val size: Long,
    val javaMajorVersion: Int
)

object MinecraftRepository {
    private const val VERSION_MANIFEST =
        "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"

    suspend fun fetchVersions(): List<MinecraftVersion> = withContext(Dispatchers.IO) {
        val root = JSONObject(readUrl(VERSION_MANIFEST))
        val entries = root.getJSONArray("versions")
        buildList {
            for (index in 0 until entries.length()) {
                val item = entries.getJSONObject(index)
                val type = item.optString("type")
                if (type == "release" || type == "snapshot") {
                    add(
                        MinecraftVersion(
                            id = item.getString("id"),
                            type = type,
                            metadataUrl = item.getString("url"),
                            metadataSha1 = item.optString("sha1")
                        )
                    )
                }
            }
        }
    }

    suspend fun fetchClientDownload(version: MinecraftVersion): ClientDownload =
        withContext(Dispatchers.IO) {
            val jsonText = readUrl(version.metadataUrl)
            if (version.metadataSha1.isNotBlank()) {
                val actual = sha1(jsonText.toByteArray(Charsets.UTF_8))
                require(actual.equals(version.metadataSha1, ignoreCase = true)) {
                    "Контрольная сумма метаданных не совпала"
                }
            }
            val root = JSONObject(jsonText)
            val client = root.getJSONObject("downloads").getJSONObject("client")
            ClientDownload(
                url = client.getString("url"),
                sha1 = client.getString("sha1"),
                size = client.getLong("size"),
                javaMajorVersion = root.optJSONObject("javaVersion")
                    ?.optInt("majorVersion", 8) ?: 8
            )
        }

    suspend fun downloadClient(
        context: Context,
        version: MinecraftVersion,
        download: ClientDownload,
        onProgress: (Long, Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val folder = File(context.filesDir, "minecraft/versions/${version.id}")
        check(folder.mkdirs() || folder.isDirectory) { "Не удалось создать папку версии" }
        val destination = File(folder, "${version.id}.jar")
        val temporary = File(folder, "${version.id}.jar.part")
        val connection = (URL(download.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            requestMethod = "GET"
        }
        try {
            connection.connect()
            check(connection.responseCode in 200..299) {
                "Сервер вернул HTTP ${connection.responseCode}"
            }
            val digest = MessageDigest.getInstance("SHA-1")
            var received = 0L
            connection.inputStream.use { input ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        received += count
                        withContext(Dispatchers.Main) { onProgress(received, download.size) }
                    }
                }
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            check(actualHash.equals(download.sha1, ignoreCase = true)) {
                "SHA-1 загруженного файла не совпал; файл отклонён"
            }
            check(download.size <= 0L || received == download.size) {
                "Размер загруженного файла не совпал с метаданными"
            }
            if (destination.exists()) destination.delete()
            check(temporary.renameTo(destination)) { "Не удалось сохранить JAR-файл" }
            destination
        } catch (error: Exception) {
            temporary.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun readUrl(address: String): String {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "BlockLauncher/0.3.0")
        }
        try {
            check(connection.responseCode in 200..299) {
                "Сервер вернул HTTP ${connection.responseCode}"
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun sha1(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
