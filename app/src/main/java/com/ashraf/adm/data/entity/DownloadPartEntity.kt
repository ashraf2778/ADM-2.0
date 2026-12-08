package com.ashraf.adm.data.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "download_parts",
    foreignKeys = [
        ForeignKey(
            entity = DownloadEntity::class,
            parentColumns = ["id"],
            childColumns = ["downloadId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["downloadId"]),
        Index(
            value = ["downloadId", "partIndex"],
            unique = true
        )
    ]
)
data class DownloadPartEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    val downloadId: Long,
    val partIndex: Int,

    val startByte: Long,
    val endByte: Long,

    val downloadedBytes: Long = 0L,

    val tempFileName: String,

    val isCompleted: Boolean = false,

    val updatedAt: Long = System.currentTimeMillis()
)
