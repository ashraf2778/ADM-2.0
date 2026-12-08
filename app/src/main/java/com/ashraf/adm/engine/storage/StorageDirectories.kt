package com.ashraf.adm.engine.storage

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.IOException

data class StorageDirectories(
    val downloads: File,
    val staging: File
) {
    companion object {
        fun create(context: Context): StorageDirectories {
            val appContext = context.applicationContext

            val externalDownloads = appContext.getExternalFilesDir(
                Environment.DIRECTORY_DOWNLOADS
            )

            val downloads = externalDownloads
                ?: File(appContext.filesDir, "Downloads")

            val staging = File(appContext.filesDir, "download_staging")

            ensureDirectory(downloads)
            ensureDirectory(staging)

            return StorageDirectories(
                downloads = downloads,
                staging = staging
            )
        }

        private fun ensureDirectory(directory: File) {
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException(
                    "Unable to create directory: ${directory.absolutePath}"
                )
            }

            if (!directory.isDirectory || !directory.canWrite()) {
                throw IOException(
                    "Directory is not writable: ${directory.absolutePath}"
                )
            }
        }
    }
}
