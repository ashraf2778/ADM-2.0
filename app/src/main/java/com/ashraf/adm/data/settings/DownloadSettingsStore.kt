package com.ashraf.adm.data.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.downloadSettingsDataStore by preferencesDataStore(
    name = "download_settings"
)

class DownloadSettingsStore(context: Context) {

    private val appContext = context.applicationContext

    private object Keys {
        val MAX_CONCURRENT_DOWNLOADS =
            intPreferencesKey("max_concurrent_downloads")

        val CONNECTIONS_PER_FILE =
            intPreferencesKey("connections_per_file")
    }

    val settings: Flow<DownloadSettings> =
        appContext.downloadSettingsDataStore.data.map { preferences ->
            DownloadSettings(
                maxConcurrentDownloads = (
                    preferences[Keys.MAX_CONCURRENT_DOWNLOADS] ?: 3
                ).coerceIn(1, 10),
                connectionsPerFile = (
                    preferences[Keys.CONNECTIONS_PER_FILE] ?: 8
                ).coerceIn(1, 16)
            )
        }

    suspend fun saveSettings(settings: DownloadSettings) {
        appContext.downloadSettingsDataStore.edit { preferences ->
            preferences[Keys.MAX_CONCURRENT_DOWNLOADS] =
                settings.maxConcurrentDownloads

            preferences[Keys.CONNECTIONS_PER_FILE] =
                settings.connectionsPerFile
        }
    }
}
