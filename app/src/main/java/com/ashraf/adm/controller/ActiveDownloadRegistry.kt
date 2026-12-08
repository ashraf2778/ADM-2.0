package com.ashraf.adm.controller

import kotlinx.coroutines.Job

/**
 * Process-wide registry shared by the queue worker and download controls.
 * The Room database remains the durable source of truth; this registry only
 * coordinates cancellation with tasks running in the current process.
 */
object ActiveDownloadRegistry {
    private val lock = Any()
    private val jobs = mutableMapOf<Long, Job>()
    private val stopReasons = mutableMapOf<Long, String>()

    fun register(downloadId: Long, job: Job) {
        synchronized(lock) {
            jobs[downloadId] = job
        }
    }

    fun registerIfActive(downloadId: Long, job: Job) {
        synchronized(lock) {
            if (job.isActive) {
                jobs[downloadId] = job
            }
        }
    }

    fun requestStop(downloadId: Long, status: String): Job? =
        synchronized(lock) {
            val job = jobs[downloadId]
            if (job != null && job.isActive) {
                stopReasons[downloadId] = status
                job
            } else {
                null
            }
        }

    fun consumeStopStatus(downloadId: Long): String? =
        synchronized(lock) {
            stopReasons.remove(downloadId)
        }

    fun unregister(downloadId: Long, job: Job) {
        synchronized(lock) {
            if (jobs[downloadId] === job) {
                jobs.remove(downloadId)
                // A successful completion may race with a late stop request.
                // Never leave that request attached to a future download.
                stopReasons.remove(downloadId)
            }
        }
    }
}
