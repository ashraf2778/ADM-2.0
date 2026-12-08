package com.ashraf.adm.data.database

import android.content.Context
import androidx.room.Room

object DownloadDatabaseProvider {

    @Volatile
    private var INSTANCE: DownloadDatabase? = null

    fun getDatabase(context: Context): DownloadDatabase {
        return INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                DownloadDatabase::class.java,
                "adm_downloads.db"
            ).build().also {
                INSTANCE = it
            }
        }
    }
}
