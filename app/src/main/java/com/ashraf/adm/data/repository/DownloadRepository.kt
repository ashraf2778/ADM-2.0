package com.ashraf.adm.data.repository

import com.ashraf.adm.data.entity.DownloadPartEntity
import com.ashraf.adm.data.entity.DownloadEntity
import com.ashraf.adm.data.dao.DownloadDao

import kotlinx.coroutines.flow.Flow

class DownloadRepository(
    private val dao: DownloadDao
) {

    fun observeAllDownloads(): Flow<List<DownloadEntity>> {
        return dao.observeAllDownloads()
    }

    fun observeDownloadsByStatus(
        status: String
    ): Flow<List<DownloadEntity>> {
        return dao.observeDownloadsByStatus(status)
    }

    suspend fun addDownload(
        download: DownloadEntity
    ): Long {
        return dao.insertDownload(download)
    }

    suspend fun getDownload(
        id: Long
    ): DownloadEntity? {
        return dao.getDownload(id)
    }

    suspend fun getDownloadsByStatuses(
        statuses: List<String>
    ): List<DownloadEntity> {
        return dao.getDownloadsByStatuses(statuses)
    }

    suspend fun updateDownload(
        download: DownloadEntity
    ) {
        dao.updateDownload(download)
    }

    suspend fun updateStatus(
        id: Long,
        status: String
    ) {
        dao.updateStatus(id, status)
    }

    suspend fun claimQueuedDownload(id: Long): Boolean {
        return dao.claimQueuedDownload(id) == 1
    }

    suspend fun updateStatusAndClearError(id: Long, status: String) {
        dao.updateStatusAndClearError(id, status)
    }

    suspend fun updateProgress(
        id: Long,
        downloadedBytes: Long,
        totalBytes: Long
    ) {
        dao.updateProgress(
            id,
            downloadedBytes,
            totalBytes
        )
    }

    suspend fun deleteDownload(id: Long) {
        dao.deleteDownload(id)
    }

    suspend fun getParts(
        downloadId: Long
    ): List<DownloadPartEntity> {
        return dao.getParts(downloadId)
    }

    suspend fun saveParts(
        parts: List<DownloadPartEntity>
    ) {
        dao.insertParts(parts)
    }

    suspend fun updatePart(
        part: DownloadPartEntity
    ) {
        dao.updatePart(part)
    }

    suspend fun deleteParts(downloadId: Long) {
        dao.deleteParts(downloadId)
    }

    suspend fun resetDownloadParts(
        downloadId: Long,
        parts: List<DownloadPartEntity>
    ) {
        dao.resetDownloadParts(downloadId, parts)
    }
}
