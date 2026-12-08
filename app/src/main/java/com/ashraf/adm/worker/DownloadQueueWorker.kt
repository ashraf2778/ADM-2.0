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
import com.ashraf.adm.controller.ActiveDownloadRegistry
import com.ashraf.adm.data.database.DownloadDatabaseProvider
import com.ashraf.adm.data.entity.DownloadEntity
import com.ashraf.adm.data.repository.DownloadRepository
import com.ashraf.adm.data.settings.DownloadSettingsStore
import com.ashraf.adm.engine.network.HttpResourceInspector
import com.ashraf.adm.engine.segment.SegmentTransferEngine
import com.ashraf.adm.engine.storage.DownloadStorage
import com.ashraf.adm.engine.storage.StorageDirectories
import com.ashraf.adm.engine.storage.StorageResolver
import com.ashraf.adm.scheduler.DownloadScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

            val directories = StorageDirectories.create(applicationContext)
            val storage = DownloadStorage(StorageResolver(directories))
            val engine = SegmentTransferEngine(
                dao = dao,
                inspector = HttpResourceInspector(),
                storage = storage
            )

            activeController.initialize()
            runQueue(activeController, engine, settingsStore)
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

    private suspend fun runQueue(
        controller: DownloadController,
        engine: SegmentTransferEngine,
        settingsStore: DownloadSettingsStore
    ) = coroutineScope {
        val queueJob = currentCoroutineContext()[Job]
        val completed = Channel<Unit>(Channel.UNLIMITED)
        var running = 0

        while (true) {
            while (true) {
                val download = controller.acquireNextDownload() ?: break
                running++

                val startGate = CompletableDeferred<Unit>()

                val task = launch(
                    context = Dispatchers.IO,
                    start = CoroutineStart.UNDISPATCHED
                ) {
                    try {
                        startGate.await()

                        if (!controller.isDownloadRunning(download.id)) {
                            return@launch
                        }

                        val settings = settingsStore.settings.first()

                        engine.download(
                            download = download,
                            requestedConnections = settings.connectionsPerFile
                        )

                        controller.finishDownload(
                            downloadId = download.id,
                            finalStatus = DownloadEntity.STATUS_COMPLETED
                        )
                    } catch (cancelled: CancellationException) {
                        // A cancellation without a user stop reason is a
                        // WorkManager/process interruption: put the row back in
                        // the durable queue so a later worker can recover it.
                        val stopStatus =
                            ActiveDownloadRegistry.consumeStopStatus(download.id)
                                ?: DownloadEntity.STATUS_QUEUED

                        withContext(NonCancellable) {
                            controller.finishDownload(
                                downloadId = download.id,
                                finalStatus = stopStatus,
                                errorMessage = when (stopStatus) {
                                    DownloadEntity.STATUS_CANCELLED -> "Download cancelled"
                                    DownloadEntity.STATUS_PAUSED -> "Download paused"
                                    else -> null
                                }
                            )
                            if (stopStatus == DownloadEntity.STATUS_CANCELLED) {
                                engine.cleanupCancelledDownload(download.id)
                            }
                        }

                        if (queueJob?.isActive != true) {
                            throw cancelled
                        }
                    } catch (error: Exception) {
                        controller.finishDownload(
                            downloadId = download.id,
                            finalStatus = DownloadEntity.STATUS_FAILED,
                            errorMessage = error.message ?: "Download failed"
                        )
                    } finally {
                        withContext(NonCancellable) {
                            controller.releaseDownloadSlot(download.id)
                        }
                    }
                }

                task.invokeOnCompletion {
                    ActiveDownloadRegistry.unregister(download.id, task)
                    completed.trySend(Unit)
                }

                ActiveDownloadRegistry.registerIfActive(download.id, task)
                startGate.complete(Unit)
            }

            if (running == 0) break

            completed.receive()
            running--
        }

        completed.close()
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
