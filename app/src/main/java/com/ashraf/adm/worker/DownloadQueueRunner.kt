package com.ashraf.adm.worker

import com.ashraf.adm.controller.ActiveDownloadRegistry
import com.ashraf.adm.controller.DownloadController
import com.ashraf.adm.data.entity.DownloadEntity
import com.ashraf.adm.data.settings.DownloadSettingsStore
import com.ashraf.adm.engine.segment.SegmentTransferEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job

/**
 * Runs the durable queue independently from Android's Worker lifecycle so
 * queue completion, failure isolation, and cancellation can be unit tested.
 */
internal class DownloadQueueRunner(
    private val controller: DownloadController,
    private val engine: SegmentTransferEngine,
    private val settingsStore: DownloadSettingsStore
) {
    suspend fun run() = coroutineScope {
        val queueJob = currentCoroutineContext()[Job]
        val completed = Channel<Unit>(Channel.UNLIMITED)
        var running = 0

        try {
            while (true) {
                while (true) {
                    val download = controller.acquireNextDownload() ?: break
                    running++

                    val startGate = CompletableDeferred<Unit>()
                    val task = launch(
                        context = kotlinx.coroutines.Dispatchers.IO,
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

                            if (queueJob?.isActive != true) throw cancelled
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
        } finally {
            completed.close()
        }
    }
}
