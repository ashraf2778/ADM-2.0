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
    private val scope: CoroutineScope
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

            val pendingDownloads = repository.getDownloadsByStatuses(
                listOf(
                    DownloadEntity.STATUS_QUEUED,
                    DownloadEntity.STATUS_DOWNLOADING
                )
            )

            for (download in pendingDownloads) {
                if (download.status == DownloadEntity.STATUS_DOWNLOADING) {
                    repository.updateStatus(
                        download.id,
                        DownloadEntity.STATUS_QUEUED
                    )
                }

                scheduler.enqueue(download.id)
            }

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

    suspend fun acquireNextDownload(): DownloadEntity? {
        check(initialized) {
            "DownloadController must be initialized first"
        }

        val downloadId = scheduler.acquireNext() ?: return null

        val download = repository.getDownload(downloadId)

        if (download == null) {
            scheduler.complete(downloadId)
            return null
        }

        repository.updateStatus(
            downloadId,
            DownloadEntity.STATUS_DOWNLOADING
        )

        return download.copy(
            status = DownloadEntity.STATUS_DOWNLOADING
        )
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
            finalStatus == DownloadEntity.STATUS_CANCELLED
        ) {
            "Invalid final download status"
        }

        scheduler.complete(downloadId)

        val download = repository.getDownload(downloadId) ?: return

        repository.updateDownload(
            download.copy(
                status = finalStatus,
                errorMessage = errorMessage,
                updatedAt = System.currentTimeMillis()
            )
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

        val download = repository.getDownload(downloadId) ?: return false

        if (download.status != expectedStatus) {
            return false
        }

        repository.updateDownload(
            download.copy(
                status = DownloadEntity.STATUS_QUEUED,
                errorMessage = null,
                updatedAt = System.currentTimeMillis()
            )
        )

        scheduler.enqueue(downloadId)
        return true
    }

    suspend fun cancelDownload(downloadId: Long) {
        scheduler.remove(downloadId)

        val download = repository.getDownload(downloadId) ?: return

        repository.updateDownload(
            download.copy(
                status = DownloadEntity.STATUS_CANCELLED,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteDownload(downloadId: Long) {
        scheduler.remove(downloadId)
        repository.deleteDownload(downloadId)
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
