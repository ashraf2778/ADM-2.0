package com.ashraf.adm.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        DownloadEntity::class,
        DownloadPartEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class DownloadDatabase : RoomDatabase() {

    abstract fun downloadDao(): DownloadDao
}
