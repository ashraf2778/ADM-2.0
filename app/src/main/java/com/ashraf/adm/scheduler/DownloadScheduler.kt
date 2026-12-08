package com.ashraf.adm.scheduler

import com.ashraf.adm.data.settings.DownloadSettings
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DownloadScheduler(
    initialSettings: DownloadSettings = DownloadSettings()
) {

    private val mutex = Mutex()

    private var maxConcurrentDownloads =
        initialSettings.maxConcurrentDownloads

    private val activeDownloads = mutableSetOf<Long>()

    private val queuedDownloads = ArrayDeque<Long>()

    suspend fun updateSettings(settings: DownloadSettings) {
        mutex.withLock {
            maxConcurrentDownloads =
                settings.maxConcurrentDownloads
        }
    }

    suspend fun enqueue(downloadId: Long): Boolean {
        return mutex.withLock {
            if (downloadId in activeDownloads ||
                queuedDownloads.contains(downloadId)
            ) {
                return@withLock false
            }

            queuedDownloads.addLast(downloadId)
            true
        }
    }

    suspend fun acquireNext(): Long? {
        return mutex.withLock {
            if (activeDownloads.size >= maxConcurrentDownloads) {
                return@withLock null
            }

            if (queuedDownloads.isEmpty()) {
                return@withLock null
            }

            val downloadId = queuedDownloads.removeFirst()
            activeDownloads.add(downloadId)

            downloadId
        }
    }

    suspend fun complete(downloadId: Long) {
        mutex.withLock {
            activeDownloads.remove(downloadId)
        }
    }

    suspend fun remove(downloadId: Long) {
        mutex.withLock {
            activeDownloads.remove(downloadId)
            queuedDownloads.remove(downloadId)
        }
    }

    suspend fun getActiveCount(): Int {
        return mutex.withLock {
            activeDownloads.size
        }
    }

    suspend fun getQueuedCount(): Int {
        return mutex.withLock {
            queuedDownloads.size
        }
    }
}
