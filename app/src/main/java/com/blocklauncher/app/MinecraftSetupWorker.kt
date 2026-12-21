package com.blocklauncher.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf

class MinecraftSetupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo =
        foregroundInfo("Подготовка Minecraft", "Подключаемся к каталогу Mojang…", 0)

    override suspend fun doWork(): Result {
        val versionId = inputData.getString(KEY_VERSION) ?: return Result.failure()
        return try {
            setForeground(foregroundInfo("Загрузка Minecraft $versionId", "Подготовка файлов…", 0))
            val version = MinecraftRepository.fetchVersions().firstOrNull { it.id == versionId }
                ?: error("Версия $versionId не найдена в каталоге Mojang.")
            val client = MinecraftRepository.fetchClientDownload(version)
            MinecraftRepository.downloadClient(applicationContext, version, client) { received, total ->
                val percent = if (total > 0L) (received * 25L / total).toInt() else 0
                setProgressAsync(workDataOf(KEY_PROGRESS to percent, KEY_STAGE to "Клиент Minecraft"))
            }
            setProgress(workDataOf(KEY_PROGRESS to 25, KEY_STAGE to "Библиотеки и игровые ресурсы"))
            MinecraftContentRepository.downloadLibrariesAndAssets(applicationContext, version) { received, total ->
                val percent = 25 + if (total > 0L) (received * 75L / total).toInt() else 0
                setProgressAsync(workDataOf(KEY_PROGRESS to percent, KEY_STAGE to "Библиотеки и игровые ресурсы"))
            }
            setProgress(workDataOf(KEY_PROGRESS to 100, KEY_STAGE to "Готово"))
            notificationManager().notify(NOTIFICATION_ID, buildNotification(
                "Загрузка завершена", "Minecraft $versionId готов к проверке.", 100, false
            ))
            Result.success(workDataOf(KEY_VERSION to versionId))
        } catch (error: Exception) {
            notificationManager().notify(NOTIFICATION_ID, buildNotification(
                "Ошибка загрузки Minecraft", error.message ?: "Неизвестная ошибка", 0, false
            ))
            Result.failure(workDataOf(KEY_ERROR to (error.message ?: error.javaClass.simpleName)))
        }
    }

    private fun foregroundInfo(title: String, message: String, progress: Int): ForegroundInfo {
        val notification = buildNotification(title, message, progress, true)
        return if (Build.VERSION.SDK_INT >=  Q_FOREGROUND_SERVICE_TYPE) {
            ForegroundInfo(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(title: String, message: String, progress: Int, ongoing: Boolean): Notification {
        ensureChannel()
        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(message)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setProgress(100, progress.coerceIn(0, 100), progress <= 0)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Загрузка Minecraft", NotificationManager.IMPORTANCE_LOW)
            notificationManager().createNotificationChannel(channel)
        }
    }

    private fun notificationManager() =
        applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    companion object {
        const val KEY_VERSION = "version_id"
        const val KEY_PROGRESS = "progress"
        const val KEY_STAGE = "stage"
        const val KEY_ERROR = "error"
        const val UNIQUE_WORK = "minecraft_setup_download"
        private const val CHANNEL_ID = "minecraft_downloads"
        private const val NOTIFICATION_ID = 4217
        private const val Q_FOREGROUND_SERVICE_TYPE = 29
    }
}
