package com.ashraf.adm.engine.storage

import com.ashraf.adm.data.entity.DownloadEntity
import java.io.File
import java.io.IOException

class StorageResolver(
    private val directories: StorageDirectories
) {
    fun resolveDestination(download: DownloadEntity): File {
        return when (download.destinationType) {
            DownloadEntity.DESTINATION_APP_DOWNLOADS -> {
                File(
                    directories.downloads,
                    sanitizeFileName(download.fileName)
                )
            }

            else -> throw IOException(
                "Unsupported destination type: ${download.destinationType}"
            )
        }
    }

    fun resolveStagingFile(fileName: String): File {
        return File(
            directories.staging,
            sanitizeFileName(fileName)
        )
    }

    private fun sanitizeFileName(fileName: String): String {
        val sanitized = fileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
            .trim()
            .trim('.')

        if (sanitized.isBlank() || sanitized == "." || sanitized == "..") {
            throw IOException("Invalid file name")
        }

        return sanitized
    }
}
