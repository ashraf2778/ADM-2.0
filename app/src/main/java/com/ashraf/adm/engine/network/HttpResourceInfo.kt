package com.ashraf.adm.engine.network

data class HttpResourceInfo(
    val originalUrl: String,
    val finalUrl: String,
    val totalBytes: Long,
    val supportsRange: Boolean,
    val etag: String?,
    val lastModified: String?,
    val contentEncoding: String?,
    val mimeType: String?
)
