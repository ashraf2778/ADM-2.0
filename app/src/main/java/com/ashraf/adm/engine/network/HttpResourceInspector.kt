package com.ashraf.adm.engine.network

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private data class OriginalHostTag(val host: String)

/**
 * Inspects a remote resource without blocking a coroutine thread.
 * Cancelling [inspect] cancels the underlying OkHttp call as well.
 */
class HttpResourceInspector(
    private val client: OkHttpClient = defaultClient()
) {
    suspend fun inspect(
        url: String,
        cookie: String? = null,
        referer: String? = null
    ): HttpResourceInfo {
        val parsedUrl = url.toHttpUrlOrNull()
            ?: throw IOException("Invalid download URL")

        val request = Request.Builder()
            .url(parsedUrl)
            .tag(OriginalHostTag::class.java, OriginalHostTag(parsedUrl.host))
            .header("Range", "bytes=0-0")
            .header("Accept-Encoding", "identity")
            .apply {
                cookie?.takeIf { it.isNotBlank() }?.let { header("Cookie", it) }
                referer?.takeIf { it.isNotBlank() }?.let { header("Referer", it) }
            }
            .get()
            .build()

        val safeClient = client.newBuilder()
            .addNetworkInterceptor { chain ->
                val originalHost = chain.request().tag(OriginalHostTag::class.java)?.host
                val outgoing = if (originalHost != null &&
                    !chain.request().url.host.equals(originalHost, ignoreCase = true)
                ) {
                    chain.request().newBuilder().removeHeader("Cookie").build()
                } else {
                    chain.request()
                }
                chain.proceed(outgoing)
            }
            .build()

        return safeClient.newCall(request).awaitResponse().use { response ->
            val code = response.code
            if (code != 206 && code != 200 && code != 416) {
                throw HttpStatusException(code)
            }

            val contentRange = response.header("Content-Range")
            val rangeMatch = contentRange
                ?.let { CONTENT_RANGE_REGEX.matchEntire(it) }
            val unsatisfiedRangeMatch = contentRange
                ?.let { UNSATISFIED_RANGE_REGEX.matchEntire(it) }

            val totalBytes = when {
                code == 206 && rangeMatch != null ->
                    rangeMatch.groupValues[1].toLongOrNull() ?: -1L

                code == 416 && unsatisfiedRangeMatch != null ->
                    unsatisfiedRangeMatch.groupValues[1].toLongOrNull() ?: -1L

                code == 200 ->
                    response.header("Content-Length")?.toLongOrNull() ?: -1L

                else -> -1L
            }

            HttpResourceInfo(
                originalUrl = parsedUrl.toString(),
                finalUrl = response.request.url.toString(),
                totalBytes = totalBytes,
                supportsRange = code == 206 && rangeMatch != null,
                etag = response.header("ETag"),
                lastModified = response.header("Last-Modified"),
                contentEncoding = response.header("Content-Encoding"),
                mimeType = response.header("Content-Type")
            )
        }
    }

    private companion object {
        val CONTENT_RANGE_REGEX =
            Regex("""bytes 0-0/(\d+)""", RegexOption.IGNORE_CASE)
        val UNSATISFIED_RANGE_REGEX =
            Regex("""bytes \*/(\d+)""", RegexOption.IGNORE_CASE)

        fun defaultClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
    }
}

@OptIn(InternalCoroutinesApi::class)
private suspend fun Call.awaitResponse(): Response =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }

        enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                val token = continuation.tryResumeWithException(error)
                if (token != null) {
                    continuation.completeResume(token)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                val token = continuation.tryResume(response)
                if (token != null) {
                    continuation.completeResume(token)
                } else {
                    // Cancellation may win the race after OkHttp has delivered
                    // the response. Close it to avoid leaking the socket/body.
                    response.close()
                }
            }
        })
    }
