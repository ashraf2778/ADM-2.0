package com.ashraf.adm.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.ashraf.adm.R
import com.ashraf.adm.controller.DownloadController
import com.ashraf.adm.data.database.DownloadDatabaseProvider
import com.ashraf.adm.data.repository.DownloadRepository
import com.ashraf.adm.data.settings.DownloadSettingsStore
import com.ashraf.adm.engine.network.HttpResourceInspector
import com.ashraf.adm.engine.segment.SegmentTransferEngine
import com.ashraf.adm.engine.storage.DownloadStorage
import com.ashraf.adm.engine.storage.StorageDirectories
import com.ashraf.adm.engine.storage.StorageResolver
import com.ashraf.adm.scheduler.DownloadScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

class DownloadQueueWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        var controller: DownloadController? = null
        var controllerScope: CoroutineScope? = null

        return try {
            createNotificationChannel()
            setForeground(createForegroundInfo())

            val database =
                DownloadDatabaseProvider.getDatabase(applicationContext)
            val dao = database.downloadDao()
            val repository = DownloadRepository(dao)
            val settingsStore = DownloadSettingsStore(applicationContext)
            val scheduler = DownloadScheduler()
            val directories = StorageDirectories.create(applicationContext)
            val storage = DownloadStorage(StorageResolver(directories))

            val workerScope =
                CoroutineScope(SupervisorJob() + Dispatchers.IO)
            controllerScope = workerScope

            val activeController = DownloadController(
                repository = repository,
                scheduler = scheduler,
                settingsStore = settingsStore,
                scope = workerScope,
                storage = storage
            )
            controller = activeController

            val engine = SegmentTransferEngine(
                dao = dao,
                inspector = HttpResourceInspector(),
                storage = storage
            )

            activeController.initialize()
            DownloadQueueRunner(activeController, engine, settingsStore).run()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.retry()
        } finally {
            controller?.close()
            controllerScope?.cancel()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(
                NotificationManager::class.java
            )

            val channel = NotificationChannel(
                CHANNEL_ID,
                "ADM Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background download progress"
            }

            manager.createNotificationChannel(channel)
        }
    }

    private fun createForegroundInfo(): ForegroundInfo {
        val notification = NotificationCompat.Builder(
            applicationContext,
            CHANNEL_ID
        )
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("ADM 2.0")
            .setContentText("Download queue is running")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val CHANNEL_ID = "adm_downloads"
        const val NOTIFICATION_ID = 2101
        const val UNIQUE_WORK_NAME = "adm_download_queue"
    }
}
