package com.ashraf.adm.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    val url: String,
    val fileName: String,
    val destinationType: String = DESTINATION_APP_DOWNLOADS,
    val destinationUri: String? = null,

    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,

    val status: String = STATUS_QUEUED,

    val supportsRange: Boolean = false,
    val etag: String? = null,
    val lastModified: String? = null,
    val contentEncoding: String? = null,

    val mimeType: String? = null,

    val connectionCount: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),

    val errorMessage: String? = null,

    // Session headers captured from ADM Browser for authenticated file downloads.
    val requestCookie: String? = null,
    val requestReferer: String? = null
) {
    companion object {
        const val DESTINATION_APP_DOWNLOADS = "APP_DOWNLOADS"

        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_DOWNLOADING = "DOWNLOADING"
        const val STATUS_PAUSED = "PAUSED"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_CANCELLED = "CANCELLED"
    }
}
