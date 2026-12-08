package com.ashraf.adm.data.dao

import com.ashraf.adm.data.entity.DownloadPartEntity
import com.ashraf.adm.data.entity.DownloadEntity

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {

    @Insert
    suspend fun insertDownload(download: DownloadEntity): Long

    @Update
    suspend fun updateDownload(download: DownloadEntity)

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun getDownload(id: Long): DownloadEntity?

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAllDownloads(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE status = :status ORDER BY createdAt ASC")
    fun observeDownloadsByStatus(status: String): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE status IN (:statuses) ORDER BY createdAt ASC")
    suspend fun getDownloadsByStatuses(statuses: List<String>): List<DownloadEntity>

    @Query("""
        UPDATE downloads
        SET status = :status, updatedAt = :updatedAt
        WHERE id = :id
    """)
    suspend fun updateStatus(
        id: Long,
        status: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("""
        UPDATE downloads
        SET status = 'DOWNLOADING', updatedAt = :updatedAt
        WHERE id = :id AND status = 'QUEUED'
    """)
    suspend fun claimQueuedDownload(
        id: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query("""
        UPDATE downloads
        SET status = 'QUEUED', updatedAt = :updatedAt
        WHERE status = 'DOWNLOADING'
    """)
    suspend fun recoverInterruptedDownloads(
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query("""
        UPDATE downloads
        SET status = :finalStatus,
            errorMessage = :errorMessage,
            updatedAt = :updatedAt
        WHERE id = :id AND status = 'DOWNLOADING'
    """)
    suspend fun finishIfDownloading(
        id: Long,
        finalStatus: String,
        errorMessage: String?,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query("""
        UPDATE downloads
        SET status = 'QUEUED',
            errorMessage = NULL,
            updatedAt = :updatedAt
        WHERE id = :id AND status = :expectedStatus
    """)
    suspend fun requeueIfStatus(
        id: Long,
        expectedStatus: String,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query("""
        UPDATE downloads
        SET status = 'PAUSED', updatedAt = :updatedAt
        WHERE id = :id AND status IN ('QUEUED', 'DOWNLOADING')
    """)
    suspend fun pauseIfPending(
        id: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query("""
        UPDATE downloads
        SET status = 'CANCELLED',
            errorMessage = 'Download cancelled',
            updatedAt = :updatedAt
        WHERE id = :id
          AND status IN ('QUEUED', 'DOWNLOADING', 'PAUSED', 'FAILED')
    """)
    suspend fun cancelIfPending(
        id: Long,
        updatedAt: Long = System.currentTimeMillis()
    ): Int

    @Query("""
        UPDATE downloads
        SET totalBytes = :totalBytes,
            supportsRange = :supportsRange,
            etag = :etag,
            lastModified = :lastModified,
            contentEncoding = :contentEncoding,
            mimeType = :mimeType,
            connectionCount = :connectionCount,
            errorMessage = NULL,
            updatedAt = :updatedAt
        WHERE id = :id AND status = 'DOWNLOADING'
    """)
    suspend fun updateDownloadMetadata(
        id: Long,
        totalBytes: Long,
        supportsRange: Boolean,
        etag: String?,
        lastModified: String?,
        contentEncoding: String?,
        mimeType: String?,
        connectionCount: Int,
        updatedAt: Long
    ): Int

    @Query("""
        UPDATE downloads
        SET status = :status, errorMessage = NULL, updatedAt = :updatedAt
        WHERE id = :id
    """)
    suspend fun updateStatusAndClearError(
        id: Long,
        status: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("""
        UPDATE downloads
        SET downloadedBytes = :downloadedBytes,
            totalBytes = :totalBytes,
            updatedAt = :updatedAt
        WHERE id = :id AND status = 'DOWNLOADING'
    """)
    suspend fun updateProgress(
        id: Long,
        downloadedBytes: Long,
        totalBytes: Long,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteDownload(id: Long)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertParts(parts: List<DownloadPartEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPart(part: DownloadPartEntity)

    @Update
    suspend fun updatePart(part: DownloadPartEntity)

    @Query("SELECT * FROM download_parts WHERE downloadId = :downloadId ORDER BY partIndex ASC")
    suspend fun getParts(downloadId: Long): List<DownloadPartEntity>

    @Query("SELECT * FROM download_parts WHERE downloadId = :downloadId ORDER BY partIndex ASC")
    fun observeParts(downloadId: Long): Flow<List<DownloadPartEntity>>

    @Query("""
        UPDATE download_parts
        SET downloadedBytes = :downloadedBytes,
            isCompleted = :isCompleted,
            updatedAt = :updatedAt
        WHERE id = :partId
    """)
    suspend fun updatePartProgress(
        partId: Long,
        downloadedBytes: Long,
        isCompleted: Boolean,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM download_parts WHERE downloadId = :downloadId")
    suspend fun deleteParts(downloadId: Long)

    @Transaction
    suspend fun resetDownloadParts(
        downloadId: Long,
        parts: List<DownloadPartEntity>
    ) {
        deleteParts(downloadId)
        insertParts(parts)
    }
}
