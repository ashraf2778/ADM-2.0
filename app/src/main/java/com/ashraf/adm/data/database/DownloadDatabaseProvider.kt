package com.ashraf.adm.data.database

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object DownloadDatabaseProvider {
    private val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(database: SupportSQLiteDatabase) {
            database.execSQL("ALTER TABLE downloads ADD COLUMN requestCookie TEXT")
            database.execSQL("ALTER TABLE downloads ADD COLUMN requestReferer TEXT")
        }
    }

    @Volatile
    private var INSTANCE: DownloadDatabase? = null

    fun getDatabase(context: Context): DownloadDatabase {
        return INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                DownloadDatabase::class.java,
                "adm_downloads.db"
            ).addMigrations(MIGRATION_1_2).build().also {
                INSTANCE = it
            }
        }
    }
}
