package com.ashraf.adm.controller

import com.ashraf.adm.data.entity.DownloadEntity
import com.ashraf.adm.data.repository.DownloadRepository
import com.ashraf.adm.data.settings.DownloadSettingsStore
import com.ashraf.adm.scheduler.DownloadScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DownloadController(
    private val repository: DownloadRepository,
    private val scheduler: DownloadScheduler,
    private val settingsStore: DownloadSettingsStore,
    private val scope: CoroutineScope,
    private val storage: com.ashraf.adm.engine.storage.DownloadStorage? = null
) {

    private val initializationMutex = Mutex()

    private var settingsJob: Job? = null
    private var initialized = false

    suspend fun initialize() {
        initializationMutex.withLock {
            if (initialized) return

            scheduler.updateSettings(
                settingsStore.settings.first()
            )

            // A newly-started worker owns recovery of rows left DOWNLOADING
            // by a previous process/worker. The conditional SQL update avoids
            // overwriting later user actions.
            repository.recoverInterruptedDownloads()

            val pendingDownloads = repository.getDownloadsByStatuses(
                listOf(DownloadEntity.STATUS_QUEUED)
            )
            pendingDownloads.forEach { scheduler.enqueue(it.id) }

            settingsJob = scope.launch {
                settingsStore.settings.collect { settings ->
                    scheduler.updateSettings(settings)
                }
            }

            initialized = true
        }
    }

    suspend fun addToQueue(download: DownloadEntity): Long {
        check(initialized) {
            "DownloadController must be initialized first"
        }

        val queuedDownload = download.copy(
            id = 0,
            status = DownloadEntity.STATUS_QUEUED,
            downloadedBytes = 0L,
            errorMessage = null
        )

        val downloadId = repository.addDownload(queuedDownload)

        scheduler.enqueue(downloadId)

        return downloadId
    }

    suspend fun isDownloadRunning(downloadId: Long): Boolean {
        return repository.getDownload(downloadId)?.status ==
            DownloadEntity.STATUS_DOWNLOADING
    }

    suspend fun acquireNextDownload(): DownloadEntity? {
        check(initialized) {
            "DownloadController must be initialized first"
        }

        while (true) {
            val downloadId = scheduler.acquireNext() ?: return null
            val download = repository.getDownload(downloadId)

            if (download == null ||
                download.status != DownloadEntity.STATUS_QUEUED
            ) {
                scheduler.complete(downloadId)
                continue
            }

            if (!repository.claimQueuedDownload(downloadId)) {
                scheduler.complete(downloadId)
                continue
            }

            return download.copy(
                status = DownloadEntity.STATUS_DOWNLOADING
            )
        }
    }

    suspend fun releaseDownloadSlot(downloadId: Long) {
        scheduler.complete(downloadId)
    }

    suspend fun finishDownload(
        downloadId: Long,
        finalStatus: String,
        errorMessage: String? = null
    ) {
        require(
            finalStatus == DownloadEntity.STATUS_COMPLETED ||
            finalStatus == DownloadEntity.STATUS_FAILED ||
            finalStatus == DownloadEntity.STATUS_PAUSED ||
            finalStatus == DownloadEntity.STATUS_CANCELLED ||
            finalStatus == DownloadEntity.STATUS_QUEUED
        ) {
            "Invalid final download status"
        }

        scheduler.complete(downloadId)
        // Only the worker that still owns a DOWNLOADING row may finalize it.
        // A concurrent pause/cancel/retry must never be overwritten.
        repository.finishIfDownloading(
            downloadId,
            finalStatus,
            errorMessage
        )
    }

    suspend fun resumeDownload(downloadId: Long): Boolean {
        return requeueDownload(
            downloadId,
            DownloadEntity.STATUS_PAUSED
        )
    }

    suspend fun retryDownload(downloadId: Long): Boolean {
        return requeueDownload(
            downloadId,
            DownloadEntity.STATUS_FAILED
        )
    }

    private suspend fun requeueDownload(
        downloadId: Long,
        expectedStatus: String
    ): Boolean {
        check(initialized) {
            "DownloadController must be initialized first"
        }

        val changed = repository.requeueDownload(downloadId, expectedStatus)
        if (!changed) return false

        scheduler.enqueue(downloadId)
        return true
    }

    suspend fun pauseDownload(downloadId: Long) {
        val job = ActiveDownloadRegistry.requestStop(
            downloadId,
            DownloadEntity.STATUS_PAUSED
        )

        if (job != null) {
            job.cancel(
                kotlinx.coroutines.CancellationException("Download paused by user")
            )
            return
        }

        scheduler.remove(downloadId)
        repository.pauseIfPending(downloadId)
    }

    suspend fun cancelDownload(downloadId: Long) {
        val job = ActiveDownloadRegistry.requestStop(
            downloadId,
            DownloadEntity.STATUS_CANCELLED
        )

        if (job != null) {
            job.cancel(
                kotlinx.coroutines.CancellationException("Download cancelled by user")
            )
            return
        }

        scheduler.remove(downloadId)
        repository.cancelIfPending(downloadId)
    }

    suspend fun deleteDownload(downloadId: Long) {
        scheduler.remove(downloadId)

        // Do not remove the durable row while its worker can still be writing
        // checkpoints or publishing the final file.
        val job = ActiveDownloadRegistry.requestStop(
            downloadId,
            DownloadEntity.STATUS_CANCELLED
        )
        if (job != null) {
            job.cancel(
                kotlinx.coroutines.CancellationException("Download deleted by user")
            )
            job.join()
        } else {
            repository.cancelIfPending(downloadId)
        }

        repository.deleteDownload(downloadId)
        // Also clear stale partial files when deleting a paused/queued/failed
        // row that has no currently registered worker to perform cleanup.
        storage?.deleteDownloadStagingFiles(downloadId)
    }

    suspend fun getActiveCount(): Int {
        return scheduler.getActiveCount()
    }

    suspend fun getQueuedCount(): Int {
        return scheduler.getQueuedCount()
    }

    fun observeAllDownloads() =
        repository.observeAllDownloads()

    fun close() {
        settingsJob?.cancel()
        settingsJob = null
    }
}
