package com.ashraf.adm.data.database

import com.ashraf.adm.data.entity.DownloadPartEntity
import com.ashraf.adm.data.entity.DownloadEntity
import com.ashraf.adm.data.dao.DownloadDao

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
