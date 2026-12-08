package com.ashraf.adm.data.settings

data class DownloadSettings(
    val maxConcurrentDownloads: Int = 3,
    val connectionsPerFile: Int = 4
) {
    init {
        require(maxConcurrentDownloads in 1..10) {
            "Concurrent downloads must be between 1 and 10"
        }

        require(connectionsPerFile in 1..16) {
            "Connections per file must be between 1 and 16"
        }
    }
}
