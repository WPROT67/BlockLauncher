package com.blocklauncher.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class MinecraftLaunchReadiness(
    val versionId: String,
    val javaMajor: Int,
    val mainClass: String,
    val clientJarPresent: Boolean,
    val existingLibraries: Int,
    val expectedLibraries: Int,
    val missingLibraries: List<String>,
    val assetIndexPresent: Boolean,
    val missingAssets: Int?,
    val runtimeInstalled: Boolean,
    val gameArgumentCount: Int,
    val graphicsBackendPresent: Boolean,
    val blockers: List<String>
) {
    fun summary(): String = buildString {
        appendLine("Проверка Minecraft " + versionId)
        appendLine("Главный класс: " + mainClass)
        appendLine("Java: " + javaMajor + " • Runtime: " + if (runtimeInstalled) "OK" else "НЕТ")
        appendLine("Клиентский JAR: " + if (clientJarPresent) "OK" else "НЕТ")
        appendLine("Библиотеки: " + existingLibraries + "/" + expectedLibraries)
        appendLine("Игровые аргументы: " + gameArgumentCount)
        appendLine("Индекс ресурсов: " + if (assetIndexPresent) "OK" else "НЕТ")
        if (missingAssets != null) appendLine("Отсутствует файлов assets: " + missingAssets)
        appendLine("Android graphics backend: " + if (graphicsBackendPresent) "OK" else "НЕ ПОДКЛЮЧЁН")
        if (blockers.isEmpty()) {
            appendLine("Все проверки пройдены.")
        } else {
            appendLine("Что мешает запуску:")
            blockers.forEach { appendLine("• " + it) }
        }
        if (missingLibraries.isNotEmpty()) {
            appendLine("Первые отсутствующие библиотеки:")
            missingLibraries.forEach { appendLine("• " + it) }
        }
    }
}

object MinecraftLaunchPlanner {
    private const val VERSION_USER_AGENT = "BlockLauncher/0.15.0"

    suspend fun inspect(
        context: Context,
        version: MinecraftVersion,
        ramGb: Int
    ): MinecraftLaunchReadiness = withContext(Dispatchers.IO) {
        require(ramGb in 1..8) { "Оперативная память должна быть в диапазоне 1–8 ГБ." }
        val metadataText = readHttps(version.metadataUrl)
        if (version.metadataSha1.isNotBlank()) {
            val actual = sha1(metadataText.toByteArray(Charsets.UTF_8))
            require(actual.equals(version.metadataSha1, ignoreCase = true)) {
                "SHA-1 метаданных выбранной версии Minecraft не совпал."
            }
        }
        val metadata = JSONObject(metadataText)
        val root = File(context.filesDir, "minecraft").canonicalFile
        val versionRoot = File(root, "versions/" + version.id).canonicalFile
        require(versionRoot.toPath().startsWith(root.toPath())) {
            "Недопустимый каталог версии Minecraft."
        }

        val javaMajor = metadata.optJSONObject("javaVersion")?.optInt("majorVersion", 8) ?: 8
        val runtime = AndroidRuntimeManager.inspect(context, javaMajor)
        val clientJar = File(versionRoot, version.id + ".jar")
        val mainClass = metadata.optString("mainClass", "net.minecraft.client.main.Main")

        val librariesRoot = File(root, "libraries").canonicalFile
        val expected = mutableListOf<File>()
        val libraries = metadata.optJSONArray("libraries") ?: JSONArray()
        for (index in 0 until libraries.length()) {
            val library = libraries.optJSONObject(index) ?: continue
            if (!allowedOnAndroidLinux(library)) continue
            val artifact = library.optJSONObject("downloads")?.optJSONObject("artifact") ?: continue
            val relativePath = artifact.optString("path")
            if (relativePath.isBlank()) continue
            val candidate = File(librariesRoot, relativePath).canonicalFile
            require(candidate.toPath().startsWith(librariesRoot.toPath())) {
                "Метаданные содержат путь библиотеки за пределами каталога libraries."
            }
            expected += candidate
        }

        val missingLibraries = expected.filterNot { it.isFile }
        val assetIndex = metadata.optJSONObject("assetIndex")
        val assetIndexId = assetIndex?.optString("id").orEmpty()
        val assetIndexFile = File(root, "assets/indexes/" + assetIndexId + ".json")
        val assetIndexPresent = assetIndexId.isNotBlank() && assetIndexFile.isFile
        val missingAssets = if (assetIndexPresent) {
            runCatching {
                val objects = JSONObject(assetIndexFile.readText(Charsets.UTF_8)).getJSONObject("objects")
                val assetsRoot = File(root, "assets").canonicalFile
                var missing = 0
                val keys = objects.keys()
                while (keys.hasNext()) {
                    val entry = objects.getJSONObject(keys.next())
                    val hash = entry.getString("hash")
                    if (!hash.matches(Regex("[a-fA-F0-9]{40}"))) {
                        missing++
                    } else {
                        val asset = File(assetsRoot, "objects/" + hash.substring(0, 2) + "/" + hash).canonicalFile
                        if (!asset.toPath().startsWith(assetsRoot.toPath()) || !asset.isFile) missing++
                    }
                }
                missing
            }.getOrNull()
        } else null

        val gameArguments = buildGameArguments(metadata, version, root, clientJar, assetIndexId)
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val graphicsBackend = listOf(
            "libpojavexec.so",
            "libgl4es_114.so",
            "libOSMesa_8.so"
        ).all { name -> File(nativeDir, name).isFile }

        val blockers = buildList {
            if (!runtime.installed) add("Не установлена совместимая Android Java " + javaMajor + ".")
            if (!clientJar.isFile) add("Не скачан клиентский JAR " + version.id + ".")
            if (missingLibraries.isNotEmpty()) {
                add("Не скачаны библиотеки Minecraft: " + missingLibraries.size + " файлов.")
            }
            if (!assetIndexPresent) add("Не скачан индекс игровых ресурсов.")
            if (missingAssets != null && missingAssets > 0) {
                add("Не хватает игровых ресурсов: " + missingAssets + " файлов.")
            }
            if (gameArguments.isEmpty()) add("Не удалось построить игровые аргументы из метаданных.")
            if (!graphicsBackend) {
                add("Не подключён Android-графический backend (LWJGL/OpenGL); запуск игры пока заблокирован.")
            }
        }

        MinecraftLaunchReadiness(
            versionId = version.id,
            javaMajor = javaMajor,
            mainClass = mainClass,
            clientJarPresent = clientJar.isFile,
            existingLibraries = expected.size - missingLibraries.size,
            expectedLibraries = expected.size,
            missingLibraries = missingLibraries.take(12).map { it.relativeTo(root).path },
            assetIndexPresent = assetIndexPresent,
            missingAssets = missingAssets,
            runtimeInstalled = runtime.installed,
            gameArgumentCount = gameArguments.size,
            graphicsBackendPresent = graphicsBackend,
            blockers = blockers
        )
    }

    private fun buildGameArguments(
        metadata: JSONObject,
        version: MinecraftVersion,
        gameRoot: File,
        clientJar: File,
        assetIndexId: String
    ): List<String> {
        val playerName = "Player"
        val offlineUuid = UUID.nameUUIDFromBytes(
            ("OfflinePlayer:" + playerName).toByteArray(Charsets.UTF_8)
        ).toString().replace("-", "")
        val assetsRoot = File(gameRoot, "assets").absolutePath
        val nativeDir = File(gameRoot, "natives/" + version.id).absolutePath
        val dollar = "$"
        val replacements = mapOf(
            dollar + "{auth_player_name}" to playerName,
            dollar + "{version_name}" to version.id,
            dollar + "{game_directory}" to gameRoot.absolutePath,
            dollar + "{assets_root}" to assetsRoot,
            dollar + "{assets_index_name}" to assetIndexId,
            dollar + "{auth_uuid}" to offlineUuid,
            dollar + "{auth_access_token}" to "",
            dollar + "{clientid}" to "00000000-0000-0000-0000-000000000000",
            dollar + "{auth_xuid}" to "",
            dollar + "{user_type}" to "legacy",
            dollar + "{version_type}" to version.type,
            dollar + "{resolution_width}" to "1280",
            dollar + "{resolution_height}" to "720",
            dollar + "{natives_directory}" to nativeDir,
            dollar + "{launcher_name}" to "BlockLauncher",
            dollar + "{launcher_version}" to "0.15.0",
            dollar + "{classpath}" to clientJar.absolutePath,
            dollar + "{classpath_separator}" to File.pathSeparator,
            dollar + "{library_directory}" to File(gameRoot, "libraries").absolutePath
        )

        val result = mutableListOf<String>()
        val modern = metadata.optJSONObject("arguments")?.optJSONArray("game")
        if (modern != null) {
            for (index in 0 until modern.length()) {
                when (val item = modern.opt(index)) {
                    is String -> result += substitute(item, replacements)
                    is JSONObject -> {
                        if (!argumentRulesAllow(item.optJSONArray("rules"))) continue
                        when (val value = item.opt("value")) {
                            is String -> result += substitute(value, replacements)
                            is JSONArray -> {
                                for (i in 0 until value.length()) {
                                    val arg = value.optString(i)
                                    if (arg.isNotBlank()) result += substitute(arg, replacements)
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val legacy = metadata.optString("minecraftArguments")
            if (legacy.isNotBlank()) {
                val tokens = Regex("\"([^\"]*)\"|'([^']*)'|(\\S+)")
                for (match in tokens.findAll(legacy)) {
                    val token = match.groups[1]?.value ?: match.groups[2]?.value ?: match.groups[3]?.value.orEmpty()
                    if (token.isNotBlank()) result += substitute(token, replacements)
                }
            }
        }
        return result
    }

    private fun substitute(value: String, replacements: Map<String, String>): String {
        var result = value
        replacements.forEach { (key, replacement) -> result = result.replace(key, replacement) }
        return result
    }

    private fun argumentRulesAllow(rules: JSONArray?): Boolean {
        if (rules == null) return true
        var allowed = false
        for (index in 0 until rules.length()) {
            val rule = rules.optJSONObject(index) ?: continue
            val os = rule.optJSONObject("os")
            var matches = true
            if (os != null) {
                if (os.has("name") && os.optString("name") != "linux") matches = false
                val archPattern = os.optString("arch")
                if (archPattern.isNotBlank() && !runCatching {
                    Regex(archPattern).containsMatchIn(System.getProperty("os.arch") ?: "aarch64")
                }.getOrDefault(false)) matches = false
            }
            if (rule.has("features")) {
                val features = rule.optJSONObject("features") ?: JSONObject()
                val keys = features.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    val expected = features.optBoolean(name, false)
                    if (expected) matches = false
                }
            }
            if (matches) allowed = rule.optString("action") == "allow"
        }
        return allowed
    }

    private fun allowedOnAndroidLinux(library: JSONObject): Boolean {
        val rules = library.optJSONArray("rules") ?: return true
        var allowed = false
        for (index in 0 until rules.length()) {
            val rule = rules.optJSONObject(index) ?: continue
            val os = rule.optJSONObject("os")
            var matches = true
            if (os != null) {
                if (os.has("name") && os.optString("name") != "linux") matches = false
                val archPattern = os.optString("arch")
                if (archPattern.isNotBlank() && !runCatching {
                    Regex(archPattern).containsMatchIn(System.getProperty("os.arch") ?: "aarch64")
                }.getOrDefault(false)) matches = false
            }
            if (rule.has("features")) matches = false
            if (matches) allowed = rule.optString("action") == "allow"
        }
        return allowed
    }

    private fun readHttps(address: String): String {
        val url = URL(address)
        require(url.protocol == "https") { "Разрешены только HTTPS-ссылки." }
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", VERSION_USER_AGENT)
        }
        try {
            check(connection.responseCode in 200..299) {
                "Не удалось прочитать метаданные Minecraft (HTTP " + connection.responseCode + ")."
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
