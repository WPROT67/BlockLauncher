package com.blocklauncher.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Background = Color(0xFF111A16)
private val Panel = Color(0xFF233D2B)
private val Accent = Color(0xFF438C4C)
private const val PREFS = "block_launcher_settings"

private fun collectJvmProbeFailureDetails(context: Context): String {
    val sections = mutableListOf<String>()
    val journal = java.io.File(context.filesDir, "jvm_probe_diagnostics.log")
    if (journal.isFile) {
        val recent = runCatching {
            journal.readLines(Charsets.UTF_8).takeLast(40).joinToString("\n").take(8000)
        }.getOrDefault("")
        if (recent.isNotBlank()) sections += "Журнал JVM-процесса (последние события):\n$recent"
    } else {
        sections += "Журнал JVM-процесса пока не создан: процесс мог завершиться до запуска кода сервиса."
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val exits = runCatching {
            (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
                .getHistoricalProcessExitReasons(context.packageName, 0, 12)
                .filter { it.processName.contains("jvm_probe", ignoreCase = true) }
                .take(4)
        }.getOrDefault(emptyList())
        if (exits.isEmpty()) {
            sections += "История Android: система не вернула записи для процесса JVM-сервиса."
        } else {
            val descriptions = exits.map { info ->
                val reason = when (info.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "CRASH"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
                    ApplicationExitInfo.REASON_ANR -> "ANR"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
                    ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
                    ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
                    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
                    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
                    else -> "OTHER(${info.reason})"
                }
                "process=${info.processName}; reason=$reason; status=${info.status}; " +
                    "importance=${info.importance}; timestamp=${info.timestamp}; pss=${info.pss}KB; rss=${info.rss}KB; " +
                    "description=${info.description ?: "нет"}"
            }
            sections += "История завершения Android:\n" + descriptions.joinToString("\n")
        }
    } else {
        sections += "История завершения процесса недоступна на Android ниже 11."
    }
    return sections.joinToString("\n\n").take(12000)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                BlockLauncherScreen()
            }
        }
    }
}

@Composable
private fun BlockLauncherScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    val defaultVersions = listOf("1.21.4", "1.21.1", "1.20.1", "1.19.4", "1.16.5")
    val versions = remember {
        mutableStateListOf<String>().apply {
            val saved = prefs.getString("versions", null)
            addAll(if (saved.isNullOrBlank()) defaultVersions else saved.split("|").filter { it.isNotBlank() })
            if (isEmpty()) addAll(defaultVersions)
        }
    }
    var selectedVersion by remember {
        mutableStateOf(prefs.getString("selected_version", "1.20.1") ?: "1.20.1")
    }
    var ramGb by remember { mutableStateOf(prefs.getInt("ram_gb", 3).toFloat()) }
    var currentPage by remember { mutableStateOf("home") }
    var showAddVersion by remember { mutableStateOf(false) }
    var newVersion by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf("Готов к настройке") }
    val remoteVersions = remember { mutableStateListOf<MinecraftVersion>() }
    var catalogLoading by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var contentDownloading by remember { mutableStateOf(false) }
    var fullSetupRunning by remember { mutableStateOf(false) }
    var fullSetupProgress by remember { mutableStateOf(0f) }
    var contentProgress by remember { mutableStateOf(0f) }
    var downloadProgress by remember { mutableStateOf(0f) }
    var catalogError by remember { mutableStateOf<String?>(null) }
    var runtimeChecking by remember { mutableStateOf(false) }
    var runtimeDownloading by remember { mutableStateOf(false) }
    var runtimeDownloadProgress by remember { mutableStateOf(0f) }
    var runtimeDiagnostic by remember { mutableStateOf<AndroidRuntimeInfo?>(null) }
    var jliProbeRunning by remember { mutableStateOf(false) }
    var jliProbeResult by remember { mutableStateOf<String?>(null) }
    var jvmProbeRunning by remember { mutableStateOf(false) }
    var jvmProbeResult by remember { mutableStateOf<String?>(null) }
    var isolatedProbeRunning by remember { mutableStateOf(false) }
    var isolatedProbeResult by remember { mutableStateOf<String?>(null) }
    var launchCheckRunning by remember { mutableStateOf(false) }
    var launchReadinessText by remember { mutableStateOf<String?>(null) }
    var graphicsProbeRunning by remember { mutableStateOf(false) }
    var graphicsProbeResult by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun saveVersions() {
        prefs.edit()
            .putString("versions", versions.joinToString("|"))
            .putString("selected_version", selectedVersion)
            .apply()
    }

    if (showAddVersion) {
        AlertDialog(
            onDismissRequest = { showAddVersion = false },
            title = { Text("Добавить версию") },
            text = {
                OutlinedTextField(
                    value = newVersion,
                    onValueChange = { newVersion = it },
                    label = { Text("Версия Minecraft") },
                    placeholder = { Text("Например, 1.21.5") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val value = newVersion.trim()
                    if (value.matches(Regex("\\d+\\.\\d+(\\.\\d+)?")) && value !in versions) {
                        versions.add(0, value)
                        selectedVersion = value
                        saveVersions()
                        statusMessage = "Версия $value добавлена в список"
                    } else {
                        statusMessage = "Проверь номер версии или выбери уже добавленную"
                    }
                    newVersion = ""
                    showAddVersion = false
                }) { Text("Добавить") }
            },
            dismissButton = {
                TextButton(onClick = { showAddVersion = false }) { Text("Отмена") }
            }
        )
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Background) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🟩", fontSize = 30.sp)
                Column(modifier = Modifier.padding(start = 10.dp)) {
                    Text("BlockLauncher", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    Text("MINECRAFT JAVA LAUNCHER", color = Color(0xFFB7C9BA), fontSize = 10.sp)
                }
            }

            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 18.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (currentPage) {
                    "versions" -> {
                        Text("Версии игры", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                        Text("Управляй списком версий и выбери профиль для будущего запуска.", color = Color(0xFFB7C9BA))
                        Button(
                            onClick = {
                                scope.launch {
                                    catalogLoading = true
                                    catalogError = null
                                    try {
                                        val result = withContext(Dispatchers.IO) {
                                            MinecraftRepository.fetchVersions()
                                        }
                                        remoteVersions.clear()
                                        remoteVersions.addAll(result)
                                        statusMessage = "Получено ${result.size} официальных версий"
                                    } catch (error: Exception) {
                                        catalogError = error.message ?: "Не удалось получить каталог Mojang"
                                    } finally {
                                        catalogLoading = false
                                    }
                                }
                            },
                            enabled = !catalogLoading,
                            colors = ButtonDefaults.buttonColors(containerColor = Accent)
                        ) {
                            Text(if (catalogLoading) "Загрузка каталога..." else "Обновить каталог Mojang")
                        }
                        catalogError?.let {
                            Text("Ошибка: $it", color = Color(0xFFFF9A8B), fontSize = 12.sp)
                        }
                        if (remoteVersions.isNotEmpty()) {
                            Text("Официальные версии Minecraft", color = Color.White, fontWeight = FontWeight.Bold)
                            remoteVersions.take(40).forEach { remote ->
                                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(remote.id, color = Color.White, fontWeight = FontWeight.SemiBold)
                                            Text(if (remote.type == "release") "Release" else "Snapshot", color = Color(0xFFB7C9BA), fontSize = 11.sp)
                                        }
                                        TextButton(onClick = {
                                            selectedVersion = remote.id
                                            if (remote.id !in versions) versions.add(0, remote.id)
                                            saveVersions()
                                        }) { Text("Выбрать", color = Color.White) }
                                    }
                                }
                            }
                            Button(
                                onClick = {
                                    val selected = remoteVersions.firstOrNull { it.id == selectedVersion }
                                    if (selected == null) {
                                        catalogError = "Сначала выбери версию из официального каталога"
                                    } else {
                                        scope.launch {
                                            downloading = true
                                            downloadProgress = 0f
                                            catalogError = null
                                            try {
                                                val client = withContext(Dispatchers.IO) {
                                                    MinecraftRepository.fetchClientDownload(selected)
                                                }
                                                val file = MinecraftRepository.downloadClient(context, selected, client) { received, total ->
                                                    downloadProgress = if (total > 0) received.toFloat() / total else 0f
                                                }
                                                statusMessage = "Клиент ${selected.id} скачан и проверен: ${file.name}. Java ${client.javaMajorVersion}."
                                            } catch (error: Exception) {
                                                catalogError = error.message ?: "Ошибка загрузки клиента"
                                            } finally {
                                                downloading = false
                                            }
                                        }
                                    }
                                },
                                enabled = !downloading,
                                colors = ButtonDefaults.buttonColors(containerColor = Accent)
                            ) {
                                Text(if (downloading) "Загружаю клиент..." else "Скачать клиент выбранной версии")
                            }
                            if (downloading) {
                                androidx.compose.material3.LinearProgressIndicator(
                                    progress = { downloadProgress },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Accent
                                )
                                Text("${(downloadProgress * 100).toInt()}%", color = Color(0xFFB7C9BA))
                            }
                            Button(
                                onClick = {
                                    val selected = remoteVersions.firstOrNull { it.id == selectedVersion }
                                    if (selected == null) {
                                        catalogError = "Сначала выбери версию из официального каталога"
                                    } else {
                                        scope.launch {
                                            contentDownloading = true
                                            contentProgress = 0f
                                            catalogError = null
                                            try {
                                                val result = MinecraftContentRepository.downloadLibrariesAndAssets(context, selected) { received, total ->
                                                    contentProgress = if (total > 0L) received.toFloat() / total else 0f
                                                }
                                                statusMessage = "Зависимости готовы: библиотек ${result.librariesDownloaded}, ресурсов ${result.assetsDownloaded}."
                                            } catch (error: Exception) {
                                                catalogError = error.message ?: "Ошибка загрузки библиотек и ресурсов"
                                            } finally {
                                                contentDownloading = false
                                            }
                                        }
                                    }
                                },
                                enabled = !contentDownloading && !downloading,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34463A))
                            ) {
                                Text(if (contentDownloading) "Загружаю библиотеки и assets..." else "Скачать библиотеки и ресурсы")
                            }
                            if (contentDownloading) {
                                androidx.compose.material3.LinearProgressIndicator(
                                    progress = { contentProgress },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Accent
                                )
                                Text("${(contentProgress * 100).toInt()}%", color = Color(0xFFB7C9BA))
                            }
                            Text(
                                "Клиентский JAR загружается отдельно. Нативные desktop-библиотеки не устанавливаются на Android; Java Runtime и графический backend — отдельные этапы.",
                                color = Color(0xFFB7C9BA), fontSize = 12.sp
                            )
                        }
                        Button(
                            onClick = { showAddVersion = true },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34463A))
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Добавить вручную")
                        }
                        versions.toList().forEach { version ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = Panel),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Minecraft $version", color = Color.White, fontWeight = FontWeight.SemiBold)
                                        Text(if (selectedVersion == version) "Выбрана" else "Доступна в списке", color = Color(0xFFB7C9BA), fontSize = 12.sp)
                                    }
                                    TextButton(onClick = {
                                        selectedVersion = version
                                        saveVersions()
                                    }) { Text("Выбрать", color = Color.White) }
                                    IconButton(onClick = {
                                        if (versions.size > 1) {
                                            versions.remove(version)
                                            if (selectedVersion == version) selectedVersion = versions.first()
                                            saveVersions()
                                        } else {
                                            statusMessage = "Нельзя удалить последнюю версию из списка"
                                        }
                                    }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Удалить версию", tint = Color(0xFFFF9A8B))
                                    }
                                }
                            }
                        }
                    }
                    "settings" -> {
                        Text("Настройки", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.fillMaxWidth().padding(18.dp)) {
                                Text("Память Java (RAM)", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                Text("Выделено: ${ramGb.toInt()} ГБ", color = Color(0xFFB7C9BA))
                                Slider(
                                    value = ramGb,
                                    onValueChange = { ramGb = it },
                                    onValueChangeFinished = { prefs.edit().putInt("ram_gb", ramGb.toInt()).apply() },
                                    valueRange = 1f..8f,
                                    steps = 6
                                )
                                Text("Рекомендация: не выделяй всю оперативную память Android — системе тоже нужен запас.", color = Color(0xFFB7C9BA), fontSize = 12.sp)
                            }
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.fillMaxWidth().padding(18.dp)) {
                                Text("Текущая конфигурация", color = Color.White, fontWeight = FontWeight.SemiBold)
                                Text("Версия: $selectedVersion", color = Color(0xFFB7C9BA))
                                Text("Память: ${ramGb.toInt()} ГБ", color = Color(0xFFB7C9BA))
                            }
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Графика Android • EGL / OpenGL ES", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                Text("Сначала проверим реальный GPU-драйвер и доступную версию OpenGL ES. Это диагностика перед подключением игрового графического backend.", color = Color(0xFFB7C9BA), fontSize = 12.sp)
                                Button(
                                    onClick = {
                                        scope.launch {
                                            graphicsProbeRunning = true
                                            graphicsProbeResult = null
                                            graphicsProbeResult = AndroidGraphicsDiagnostics.inspect()
                                            graphicsProbeRunning = false
                                        }
                                    },
                                    enabled = !graphicsProbeRunning,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34463A))
                                ) {
                                    Text(if (graphicsProbeRunning) "Проверяю GPU..." else "Проверить графику Android")
                                }
                                graphicsProbeResult?.let {
                                    Text(it, color = if (it.startsWith("Проверка Android")) Color(0xFF9FE0A5) else Color(0xFFFFC078), fontSize = 11.sp)
                                }
                                Button(
                                    onClick = {
                                        context.startActivity(Intent(context, AndroidGraphicsTestActivity::class.java))
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34463A))
                                ) {
                                    Text("Открыть тестовое окно OpenGL ES")
                                }
                                Button(
                                    onClick = {
                                        context.startActivity(Intent(context, NativeEglTestActivity::class.java))
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34463A))
                                ) {
                                    Text("Проверить нативный EGL-мост")
                                }
                            }
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Нативный слой Android (JNI)", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                Text(NativeRuntimeBridge.diagnostics(), color = Color(0xFF9FE0A5), fontSize = 12.sp)
                                Text("Это проверка JNI-модуля самого лаунчера. Она ещё не запускает libjvm.so и не означает, что Minecraft уже может стартовать.", color = Color(0xFFB7C9BA), fontSize = 11.sp)
                                if (runtimeDiagnostic?.installed == true) {
                                    Text(
                                        NativeRuntimeBridge.runtimeFilesDiagnostics(runtimeDiagnostic!!.runtimeDirectory.canonicalPath),
                                        color = Color(0xFFB7C9BA), fontSize = 11.sp
                                    )
                                }
                                if (runtimeDiagnostic?.installed == true) {
                                    Button(
                                        onClick = {
                                            val runtimePath = runtimeDiagnostic!!.runtimeDirectory.canonicalPath
                                            scope.launch {
                                                jliProbeRunning = true
                                                jliProbeResult = null
                                                try {
                                                    jliProbeResult = withContext(Dispatchers.IO) {
                                                        NativeRuntimeBridge.probeJli(runtimePath)
                                                    }
                                                } finally {
                                                    jliProbeRunning = false
                                                }
                                            }
                                        },
                                        enabled = !jliProbeRunning,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34463A))
                                    ) {
                                        Text(if (jliProbeRunning) "Проверяю Android linker..." else "Проверить загрузку libjli.so")
                                    }
                                    jliProbeResult?.let {
                                        Text(it, color = if (it.startsWith("УСПЕХ")) Color(0xFF9FE0A5) else Color(0xFFFFC078), fontSize = 11.sp)
                                    }
                                    Button(
                                        onClick = {
                                            val runtimePath = runtimeDiagnostic!!.runtimeDirectory.canonicalPath
                                            scope.launch {
                                                jvmProbeRunning = true
                                                jvmProbeResult = null
                                                try {
                                                    jvmProbeResult = withContext(Dispatchers.IO) {
                                                        NativeRuntimeBridge.probeJvm(runtimePath)
                                                    }
                                                } finally {
                                                    jvmProbeRunning = false
                                                }
                                            }
                                        },
                                        enabled = !jvmProbeRunning,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34463A))
                                    ) {
                                        Text(if (jvmProbeRunning) "Проверяю libjvm.so..." else "Проверить загрузку libjvm.so")
                                    }
                                    jvmProbeResult?.let {
                                        Text(it, color = if (it.startsWith("УСПЕХ")) Color(0xFF9FE0A5) else Color(0xFFFFC078), fontSize = 11.sp)
                                    }
                                    Button(
                                        onClick = {
                                            val runtimePath = runtimeDiagnostic!!.runtimeDirectory.canonicalPath
                                            isolatedProbeRunning = true
                                            isolatedProbeResult = null
                                            val serviceComponent = ComponentName(
                                                context.packageName,
                                                "com.blocklauncher.app.JvmProbeService"
                                            )
                                            val serviceIntent = Intent().setComponent(serviceComponent)
                                            val appContext = context.applicationContext
                                            lateinit var connection: ServiceConnection
                                            val reply = Messenger(Handler(Looper.getMainLooper()) { response ->
                                                isolatedProbeResult = response.data.getString(JvmProbeService.KEY_RESULT)
                                                    ?: "Отдельный процесс не вернул результат."
                                                isolatedProbeRunning = false
                                                runCatching { appContext.unbindService(connection) }
                                                true
                                            })
                                            connection = object : ServiceConnection {
                                                override fun onServiceConnected(name: ComponentName?, binder: android.os.IBinder?) {
                                                    runCatching {
                                                        val request = Message.obtain(null, JvmProbeService.MSG_PROBE).apply {
                                                            data = Bundle().apply {
                                                                putString(JvmProbeService.KEY_RUNTIME_PATH, runtimePath)
                                                                putInt(JvmProbeService.KEY_CALLER_PID, android.os.Process.myPid())
                                                            }
                                                            replyTo = reply
                                                        }
                                                        Messenger(requireNotNull(binder) { "Android не передал Binder отдельного процесса." }).send(request)
                                                    }.onFailure { error ->
                                                        isolatedProbeResult = "Не удалось отправить запрос JVM-процессу: ${error.message}"
                                                        isolatedProbeRunning = false
                                                        runCatching { appContext.unbindService(this) }
                                                    }
                                                }

                                                override fun onServiceDisconnected(name: ComponentName?) {
                                                    runCatching {
                                                        java.io.File(appContext.filesDir, "jvm_probe_diagnostics.log")
                                                            .appendText("${System.currentTimeMillis()} pid=${android.os.Process.myPid()} thread=main stage=ui_service_disconnected component=${name?.flattenToShortString()}\\n", Charsets.UTF_8)
                                                    }
                                                    isolatedProbeResult = "Отдельный процесс диагностики отключился."
                                                    isolatedProbeRunning = false
                                                }

                                                override fun onBindingDied(name: ComponentName?) {
                                                    runCatching {
                                                        java.io.File(appContext.filesDir, "jvm_probe_diagnostics.log")
                                                            .appendText("${System.currentTimeMillis()} pid=${android.os.Process.myPid()} thread=main stage=ui_binding_died component=${name?.flattenToShortString()}\\n", Charsets.UTF_8)
                                                    }
                                                    isolatedProbeResult = "Android сообщил о смерти подключения к JVM-сервису."
                                                    isolatedProbeRunning = false
                                                    runCatching { appContext.unbindService(this) }
                                                }

                                                override fun onNullBinding(name: ComponentName?) {
                                                    runCatching {
                                                        java.io.File(appContext.filesDir, "jvm_probe_diagnostics.log")
                                                            .appendText("${System.currentTimeMillis()} pid=${android.os.Process.myPid()} thread=main stage=ui_null_binding component=${name?.flattenToShortString()}\\n", Charsets.UTF_8)
                                                    }
                                                    isolatedProbeResult = "JVM-сервис вернул пустой Binder (onNullBinding)."
                                                    isolatedProbeRunning = false
                                                    runCatching { appContext.unbindService(this) }
                                                }
                                            }
                                            val resolution = runCatching {
                                                appContext.packageManager.resolveService(serviceIntent, 0)
                                            }.getOrNull()
                                            val serviceState = runCatching {
                                                appContext.packageManager.getServiceInfo(serviceComponent, 0)
                                            }.fold(
                                                onSuccess = { info ->
                                                    "сервис найден в манифесте; enabled=${info.enabled}, exported=${info.exported}, process=${info.processName}, uid=${info.applicationInfo.uid}, permission=${info.permission ?: "нет"}"
                                                },
                                                onFailure = { error ->
                                                    "сервис не найден PackageManager: ${error.javaClass.simpleName}: ${error.message}"
                                                }
                                            )
                                            // BIND_AUTO_CREATE creates the secondary-process service on demand.
                                            // Do not call startService first: Android may reject that start even
                                            // while a direct bind from the foreground activity is permitted.
                                            val boundResult = runCatching {
                                                appContext.bindService(
                                                    serviceIntent,
                                                    connection,
                                                    Context.BIND_AUTO_CREATE
                                                )
                                            }
                                            val bound = boundResult.getOrDefault(false)
                                            runCatching {
                                                java.io.File(appContext.filesDir, "jvm_probe_diagnostics.log")
                                                    .appendText("${System.currentTimeMillis()} pid=${android.os.Process.myPid()} thread=main stage=ui_bind_result bound=${bound} exception=${boundResult.exceptionOrNull()?.javaClass?.simpleName}\\n", Charsets.UTF_8)
                                            }
                                            if (!bound) {
                                                isolatedProbeRunning = false
                                                val resolveState = if (resolution == null) {
                                                    "resolveService=null"
                                                } else {
                                                    "resolveService=${resolution.serviceInfo?.name ?: "без имени"}"
                                                }
                                                val bindError = boundResult.exceptionOrNull()?.let {
                                                    " Ошибка bindService: ${it.javaClass.simpleName}: ${it.message}"
                                                }.orEmpty()
                                                val failureDetails = collectJvmProbeFailureDetails(appContext)
                                                isolatedProbeResult = "Не удалось подключить JVM-сервис: $serviceState; $resolveState; bindService=${boundResult.getOrNull()}.$bindError\n\n$failureDetails"
                                            }
                                        },
                                        enabled = !isolatedProbeRunning && runtimeDiagnostic?.installed == true,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34463A))
                                    ) {
                                        Text(if (isolatedProbeRunning) "Проверка в отдельном процессе..." else "Проверить в отдельном процессе приложения")
                                    }
                                    isolatedProbeResult?.let {
                                        Text(it, color = if (it.contains("УСПЕХ")) Color(0xFF9FE0A5) else Color(0xFFFFC078), fontSize = 11.sp)
                                    }
                                    Text(
                                        "Нативный helper загружает библиотеки Runtime и очищает LD_LIBRARY_PATH перед JLI, чтобы OpenJDK не пытался повторно запустить bin/java из app-private каталога. JVM стартует в отдельном процессе.",
                                        color = Color(0xFFB7C9BA), fontSize = 11.sp
                                    )
                                }
                                Text("Java Runtime для Android", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Архитектура устройства: ${AndroidRuntimeManager.supportedAbi() ?: "неизвестна"}",
                                    color = Color(0xFFB7C9BA)
                                )
                                runtimeDiagnostic?.let { diagnostic ->
                                    Text(
                                        "Требуется Java ${diagnostic.javaMajor} • ${diagnostic.abi}",
                                        color = Color.White,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(diagnostic.details, color = if (diagnostic.installed) Color(0xFF9FE0A5) else Color(0xFFFFC078), fontSize = 12.sp)
                                } ?: Text(
                                    "Проверь, какая версия Java нужна выбранной версии Minecraft и есть ли подходящая Android JVM.",
                                    color = Color(0xFFB7C9BA),
                                    fontSize = 12.sp
                                )
                                catalogError?.let { errorText ->
                                    Text(
                                        "Ошибка Runtime: $errorText",
                                        color = Color(0xFFFF9A8B),
                                        fontSize = 12.sp
                                    )
                                }
                                if (statusMessage != "Готов к настройке") {
                                    Text(statusMessage, color = Color(0xFFB7C9BA), fontSize = 12.sp)
                                }
                                Button(
                                    onClick = {
                                        scope.launch {
                                            runtimeChecking = true
                                            try {
                                                val versionsFromCatalog = MinecraftRepository.fetchVersions()
                                                val selected = versionsFromCatalog.firstOrNull { it.id == selectedVersion }
                                                    ?: error("Версия $selectedVersion не найдена в официальном каталоге")
                                                val client = MinecraftRepository.fetchClientDownload(selected)
                                                runtimeDiagnostic = AndroidRuntimeManager.inspect(context, client.javaMajorVersion)
                                                statusMessage = runtimeDiagnostic?.details ?: "Проверка завершена"
                                            } catch (error: Exception) {
                                                catalogError = error.message ?: "Не удалось проверить Java Runtime"
                                            } finally {
                                                runtimeChecking = false
                                            }
                                        }
                                    },
                                    enabled = !runtimeChecking,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34463A))
                                ) {
                                    Text(if (runtimeChecking) "Проверяю..." else "Проверить Java Runtime")
                                }
                                Button(
                                    onClick = {
                                        val requiredJava = runtimeDiagnostic?.javaMajor
                                        if (requiredJava == null) {
                                            statusMessage = "Сначала проверь Java для выбранной версии Minecraft."
                                        } else {
                                            scope.launch {
                                                runtimeDownloading = true
                                                runtimeDownloadProgress = 0f
                                                catalogError = null
                                                try {
                                                    val installed = AndroidRuntimeManager.install(context, requiredJava) { progress ->
                                                        withContext(Dispatchers.Main) {
                                                            runtimeDownloadProgress = if (progress.total > 0L) progress.received.toFloat() / progress.total else 0f
                                                            if (progress.extracting) statusMessage = "Распаковываю Java Runtime..."
                                                        }
                                                    }
                                                    runtimeDiagnostic = installed
                                                    catalogError = null
                                                    statusMessage = installed.details
                                                } catch (error: Exception) {
                                                    statusMessage = error.message ?: "Не удалось установить Java Runtime"
                                                    catalogError = statusMessage
                                                } finally {
                                                    runtimeDownloading = false
                                                }
                                            }
                                        }
                                    },
                                    enabled = runtimeDiagnostic != null && !runtimeDownloading && !runtimeChecking,
                                    colors = ButtonDefaults.buttonColors(containerColor = Accent)
                                ) {
                                    Text(if (runtimeDownloading) "Устанавливаю Java..." else "Скачать и установить требуемую Java")
                                }
                                if (runtimeDownloading) {
                                    androidx.compose.material3.LinearProgressIndicator(
                                        progress = { runtimeDownloadProgress },
                                        modifier = Modifier.fillMaxWidth(),
                                        color = Accent
                                    )
                                    Text("${(runtimeDownloadProgress * 100).toInt()}%", color = Color(0xFFB7C9BA))
                                }
                                Text(
                                    "Пакеты загружаются из GitHub Releases AngelAuraMC. Перед распаковкой проверяется SHA-256, версия Java и ABI; установка выполняется через временный каталог.",
                                    color = Color(0xFFB7C9BA), fontSize = 11.sp
                                )
                            }
                        }
                    }
                    else -> {
                        Text("Привет, игрок!", color = Color.White, fontSize = 29.sp, fontWeight = FontWeight.Bold)
                        Text("Твоя игра начинается здесь.", color = Color(0xFFB7C9BA), fontSize = 15.sp)
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = Panel)
                        ) {
                            Column(Modifier.padding(18.dp)) {
                                Text("ВЫБРАННАЯ ВЕРСИЯ", color = Color(0xFFB7C9BA), fontSize = 12.sp)
                                Spacer(Modifier.height(8.dp))
                                Text("Minecraft $selectedVersion", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(8.dp))
                                Text("Память Java: ${ramGb.toInt()} ГБ", color = Color(0xFFB7C9BA), fontSize = 13.sp)
                                Button(
                                    onClick = { currentPage = "versions" },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34463A))
                                ) { Text("Управление версиями") }
                            }
                        }
                        Button(
                            onClick = {
                                scope.launch {
                                    fullSetupRunning = true
                                    fullSetupProgress = 0f
                                    catalogError = null
                                    launchReadinessText = null
                                    try {
                                        val catalog = withContext(Dispatchers.IO) { MinecraftRepository.fetchVersions() }
                                        val selected = catalog.firstOrNull { it.id == selectedVersion }
                                            ?: error("Версия $selectedVersion не найдена в официальном каталоге Mojang.")
                                        val client = withContext(Dispatchers.IO) {
                                            MinecraftRepository.fetchClientDownload(selected)
                                        }
                                        val clientFile = MinecraftRepository.downloadClient(context, selected, client) { received, total ->
                                            fullSetupProgress = if (total > 0L) 0.25f * received.toFloat() / total else 0.25f
                                        }
                                        statusMessage = "Клиент ${clientFile.name} загружен. Теперь загружаю библиотеки и ресурсы..."
                                        val content = MinecraftContentRepository.downloadLibrariesAndAssets(context, selected) { received, total ->
                                            fullSetupProgress = 0.25f + if (total > 0L) 0.75f * received.toFloat() / total else 0.75f
                                        }
                                        val readiness = withContext(Dispatchers.IO) {
                                            MinecraftLaunchPlanner.inspect(context, selected, ramGb.toInt())
                                        }
                                        launchReadinessText = readiness.summary()
                                        fullSetupProgress = 1f
                                        statusMessage = "Загрузка завершена: ${clientFile.name}; библиотек добавлено ${content.librariesDownloaded}, ресурсов ${content.assetsDownloaded}. Графический backend всё ещё отдельный этап."
                                    } catch (error: Exception) {
                                        catalogError = error.message ?: error.javaClass.simpleName
                                        statusMessage = "Не удалось завершить подготовку Minecraft."
                                    } finally {
                                        fullSetupRunning = false
                                    }
                                }
                            },
                            enabled = !fullSetupRunning && !downloading && !contentDownloading,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Accent)
                        ) {
                            Text(if (fullSetupRunning) "СКАЧИВАЮ ФАЙЛЫ ИГРЫ..." else "СКАЧАТЬ ВСЁ ДЛЯ MINECRAFT")
                        }
                        if (fullSetupRunning) {
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { fullSetupProgress },
                                modifier = Modifier.fillMaxWidth(),
                                color = Accent
                            )
                            Text("${(fullSetupProgress * 100).toInt()}%", color = Color(0xFFB7C9BA))
                        }
                        catalogError?.let { errorText ->
                            Text("Ошибка загрузки: $errorText", color = Color(0xFFFF9A8B), fontSize = 12.sp)
                        }
                        Button(
                            onClick = {
                                scope.launch {
                                    launchCheckRunning = true
                                    launchReadinessText = null
                                    try {
                                        val catalog = MinecraftRepository.fetchVersions()
                                        val selected = catalog.firstOrNull { it.id == selectedVersion }
                                            ?: error("Версия " + selectedVersion + " не найдена в каталоге Mojang.")
                                        val result = MinecraftLaunchPlanner.inspect(context, selected, ramGb.toInt())
                                        launchReadinessText = result.summary()
                                        statusMessage = if (result.blockers.isEmpty()) {
                                            "Подготовка версии " + selected.id + " прошла все проверки."
                                        } else {
                                            "Найдены препятствия для запуска Minecraft: " + result.blockers.size + "."
                                        }
                                    } catch (error: Exception) {
                                        launchReadinessText = "Проверка не завершена: " +
                                            (error.message ?: error.javaClass.simpleName)
                                    } finally {
                                        launchCheckRunning = false
                                    }
                                }
                            },
                            enabled = !launchCheckRunning,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF34463A))
                        ) {
                            Text(if (launchCheckRunning) "Проверяю файлы Minecraft..." else "ПРОВЕРИТЬ ГОТОВНОСТЬ MINECRAFT")
                        }
                        launchReadinessText?.let { result ->
                            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                                Text(result, modifier = Modifier.padding(14.dp), color = Color(0xFFD4E4D6), fontSize = 12.sp)
                            }
                        }
                        Button(
                            onClick = {
                                statusMessage = "Java 17 уже запускается. Для запуска Minecraft ещё нужен Android-графический backend LWJGL/OpenGL и подготовленный игровой сеанс."
                            },
                            modifier = Modifier.fillMaxWidth().height(58.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Accent)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("ИГРАТЬ", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                        }
                        Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF26332B))) {
                            Text(statusMessage, modifier = Modifier.padding(14.dp), color = Color(0xFFD4E4D6), fontSize = 13.sp)
                        }
                        Text("Что уже работает", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text("• Каталог официальных версий Mojang\n• Загрузка и проверка клиентского JAR\n• Загрузка библиотек и игровых ресурсов\n• Android Java 17 запускается в отдельном native-процессе", color = Color(0xFFB7C9BA), lineHeight = 22.sp)
                        Text("Что ещё предстоит подключить", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text("Android-графический backend LWJGL/OpenGL, Microsoft-авторизацию и полный игровой сеанс.", color = Color(0xFFB7C9BA))
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { currentPage = "home" }) {
                    Icon(Icons.Default.Home, contentDescription = null, tint = if (currentPage == "home") Color.White else Color(0xFF8DA494))
                    Text("Главная", color = if (currentPage == "home") Color.White else Color(0xFF8DA494))
                }
                TextButton(onClick = { currentPage = "versions" }) {
                    Text("Версии", color = if (currentPage == "versions") Color.White else Color(0xFF8DA494))
                }
                TextButton(onClick = { currentPage = "settings" }) {
                    Icon(Icons.Default.Settings, contentDescription = null, tint = if (currentPage == "settings") Color.White else Color(0xFF8DA494))
                    Text("Настройки", color = if (currentPage == "settings") Color.White else Color(0xFF8DA494))
                }
            }
            Text("BlockLauncher 0.14.24 • Android", modifier = Modifier.align(Alignment.CenterHorizontally), color = Color(0xFF718477), fontSize = 10.sp)
        }
    }
}
