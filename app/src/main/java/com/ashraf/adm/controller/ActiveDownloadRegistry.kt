package com.ashraf.adm.controller

import com.ashraf.adm.data.entity.DownloadEntity
import kotlinx.coroutines.Job

/**
 * Process-wide registry shared by the queue worker and download controls.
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
}
