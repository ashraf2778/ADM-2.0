package com.ashraf.adm.engine.segment

import com.ashraf.adm.data.dao.DownloadDao
import com.ashraf.adm.data.entity.DownloadEntity
import com.ashraf.adm.data.entity.DownloadPartEntity
import com.ashraf.adm.engine.network.HttpResourceInfo
import com.ashraf.adm.engine.network.HttpResourceInspector
import com.ashraf.adm.engine.network.HttpStatusException
import com.ashraf.adm.engine.storage.DownloadStorage
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

class SegmentTransferEngine(
    private val dao: DownloadDao,
    private val inspector: HttpResourceInspector,
    private val storage: DownloadStorage,
    private val client: OkHttpClient = defaultClient()
) {
    private val progressMutex = Mutex()

    suspend fun download(
        download: DownloadEntity,
        requestedConnections: Int
    ): File = withContext(Dispatchers.IO) {
        require(download.id > 0L) { "Download must be saved first" }
        require(requestedConnections in 1..16) {
            "Connections must be between 1 and 16"
        }

        try {
            // Recover a completed publication before touching the network. This
            // covers process death after the final rename but before Room status
            // was committed, even if the segment staging files were already cleaned.
            val alreadyPublished = storage.findPublished(download, download.id)
            if (alreadyPublished != null) {
                val publishedBytes = alreadyPublished.length()
                dao.updateProgress(download.id, publishedBytes, publishedBytes)
                return@withContext alreadyPublished
            }

            val inspected = inspector.inspect(download.url, download.requestCookie, download.requestReferer)
            validateResource(download, inspected)

            // Parallel ranges are safe only when the server supplies a validator
            // that can be sent back with If-Range on every segment request.
            val hasReliableValidator = reliableValidator(inspected) != null
            var info = inspected.copy(
                supportsRange = inspected.supportsRange && hasReliableValidator
            )
            // Once a multi-range transfer has suffered a truncated response,
            // persist a one-at-a-time policy for this download. Keep the original
            // byte-range plan so every durable segment checkpoint remains reusable.
            val existingPartCount = dao.getParts(download.id).size
            val previouslyDowngraded = existingPartCount > 1 &&
                dao.getDownload(download.id)?.connectionCount == 1
            val transferParallelism = if (previouslyDowngraded) 1 else requestedConnections

            var ranges = SegmentPlanner.create(
                totalBytes = info.totalBytes,
                supportsRange = info.supportsRange,
                requestedConnections = requestedConnections
            )
            var activeDownload = download.copy(
                totalBytes = info.totalBytes,
                supportsRange = info.supportsRange,
                etag = info.etag,
                lastModified = info.lastModified,
                contentEncoding = info.contentEncoding,
                mimeType = info.mimeType,
                connectionCount = if (previouslyDowngraded) 1 else ranges.size.coerceAtLeast(1),
                updatedAt = System.currentTimeMillis(),
                errorMessage = null
            )
            if (dao.updateDownloadMetadata(
                    id = activeDownload.id,
                    totalBytes = activeDownload.totalBytes,
                    supportsRange = activeDownload.supportsRange,
                    etag = activeDownload.etag,
                    lastModified = activeDownload.lastModified,
                    contentEncoding = activeDownload.contentEncoding,
                    mimeType = activeDownload.mimeType,
                    connectionCount = activeDownload.connectionCount,
                    updatedAt = activeDownload.updatedAt
                ) != 1
            ) {
                throw CancellationException("Download is no longer active")
            }
            var parts = prepareParts(
                downloadId = download.id,
                ranges = ranges,
                allowResume = hasReliableValidator
            )

            if (parts.isEmpty()) {
                val emptyName = mergedFileName(download.id)
                storage.openStagingOutput(emptyName, append = false).use {
                    it.fd.sync()
                }
                val result = storage.publishIdempotently(
                    activeDownload,
                    emptyName,
                    download.id
                )
                dao.updateProgress(download.id, 0L, 0L)
                return@withContext result
            }

            try {
                transferParts(activeDownload, info, parts, transferParallelism)
            } catch (_: RangeNotHonoredException) {
                // A server can change behavior after the probe. Re-inspect before
                // restarting as one full response, so a changed resource is rejected.
                val refreshed = inspector.inspect(download.url, download.requestCookie, download.requestReferer)
                validateSameSnapshot(info, refreshed)
                info = refreshed.copy(supportsRange = false)
                activeDownload = activeDownload.copy(
                    totalBytes = info.totalBytes,
                    supportsRange = false,
                    etag = info.etag,
                    lastModified = info.lastModified,
                    contentEncoding = info.contentEncoding,
                    mimeType = info.mimeType,
                    connectionCount = 1,
                    updatedAt = System.currentTimeMillis()
                )
                if (dao.updateDownloadMetadata(
                    id = activeDownload.id,
                    totalBytes = activeDownload.totalBytes,
                    supportsRange = activeDownload.supportsRange,
                    etag = activeDownload.etag,
                    lastModified = activeDownload.lastModified,
                    contentEncoding = activeDownload.contentEncoding,
                    mimeType = activeDownload.mimeType,
                    connectionCount = activeDownload.connectionCount,
                    updatedAt = activeDownload.updatedAt
                ) != 1
            ) {
                throw CancellationException("Download is no longer active")
            }

                ranges = SegmentPlanner.create(
                    totalBytes = info.totalBytes,
                    supportsRange = false,
                    requestedConnections = 1
                )
                parts = prepareParts(
                    downloadId = download.id,
                    ranges = ranges,
                    allowResume = false
                )
                transferParts(activeDownload, info, parts, 1)
            } catch (error: IOException) {
                // A premature EOF on one parallel segment should not cause all
                // retries to repeat the same high-concurrency failure pattern.
                // Reconcile each file to its last durable Room checkpoint, then
                // finish the SAME ranges sequentially so no completed bytes are lost.
                if (!info.supportsRange ||
                    transferParallelism <= 1 ||
                    !isTruncatedResponse(error)
                ) {
                    throw error
                }

                val refreshed = inspector.inspect(download.url, download.requestCookie, download.requestReferer)
                validateSameSnapshot(info, refreshed)

                activeDownload = activeDownload.copy(
                    connectionCount = 1,
                    updatedAt = System.currentTimeMillis()
                )
                if (dao.updateDownloadMetadata(
                    id = activeDownload.id,
                    totalBytes = activeDownload.totalBytes,
                    supportsRange = activeDownload.supportsRange,
                    etag = activeDownload.etag,
                    lastModified = activeDownload.lastModified,
                    contentEncoding = activeDownload.contentEncoding,
                    mimeType = activeDownload.mimeType,
                    connectionCount = 1,
                    updatedAt = activeDownload.updatedAt
                ) != 1
                ) {
                    throw CancellationException("Download is no longer active")
                }

                parts = prepareParts(
                    downloadId = download.id,
                    ranges = ranges,
                    allowResume = hasReliableValidator
                )
                transferParts(activeDownload, info, parts, 1)
            }

            currentCoroutineContext().ensureActive()

            // transferParts updates Room rows, not the immutable entities in
            // the caller's `parts` snapshot. Reload the authoritative rows
            // before merge so newly completed segments are not mistaken for
            // incomplete ones.
            parts = dao.getParts(download.id).sortedBy { it.partIndex }
            validateCompletedParts(parts, ranges)

            val mergedName = mergedFileName(download.id)
            mergeParts(parts, mergedName)

            val mergedFile = storage.getStagingFile(mergedName)
            val expectedBytes = if (info.totalBytes >= 0L) {
                info.totalBytes
            } else {
                mergedFile.length()
            }
            if (!mergedFile.isFile || mergedFile.length() != expectedBytes) {
                throw IOException("Merged file size does not match resource size")
            }

            val result = storage.publishIdempotently(
                activeDownload,
                mergedName,
                download.id
            )

            // The receipt written by publishIdempotently makes this safe to retry
            // if the process dies before the Room status update below.
            parts.forEach { part ->
                storage.getStagingFile(part.tempFileName).delete()
            }
            dao.updateProgress(download.id, expectedBytes, expectedBytes)
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // OkHttp cancellation can surface as IOException while a body read
            // is being interrupted. Preserve coroutine cancellation semantics.
            currentCoroutineContext().ensureActive()
            throw error
        }
    }

    /**
     * Called only after an explicit user cancellation/deletion. Pauses keep
     * checkpoints intact so Resume can continue from the last durable offset.
     */
    fun cleanupCancelledDownload(downloadId: Long) {
        storage.deleteDownloadStagingFiles(downloadId)
    }

    private suspend fun transferParts(
        download: DownloadEntity,
        info: HttpResourceInfo,
        parts: List<DownloadPartEntity>,
        requestedConnections: Int
    ) {
        val parallelism = if (info.supportsRange) {
            minOf(requestedConnections, parts.size).coerceAtLeast(1)
        } else {
            1
        }
        val semaphore = Semaphore(parallelism)

        coroutineScope {
            parts.map { part ->
                async {
                    semaphore.withPermit {
                        transferPart(download, info, part)
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun prepareParts(
        downloadId: Long,
        ranges: List<ByteRange>,
        allowResume: Boolean
    ): List<DownloadPartEntity> {
        val existing = dao.getParts(downloadId).sortedBy { it.partIndex }
        val matches = existing.size == ranges.size &&
            existing.zip(ranges).all { (part, range) ->
                part.partIndex == range.partIndex &&
                    part.startByte == range.startByte &&
                    part.endByte == range.endByte &&
                    part.tempFileName == partFileName(downloadId, range.partIndex)
            }

        if (!matches || !allowResume) {
            existing.forEach { storage.getStagingFile(it.tempFileName).delete() }
            val freshParts = ranges.map { range ->
                DownloadPartEntity(
                    downloadId = downloadId,
                    partIndex = range.partIndex,
                    startByte = range.startByte,
                    endByte = range.endByte,
                    downloadedBytes = 0L,
                    tempFileName = partFileName(downloadId, range.partIndex),
                    isCompleted = false
                )
            }
            dao.resetDownloadParts(downloadId, freshParts)
            // resetDownloadParts inserts new Room rows and assigns generated IDs.
            // Never pass the pre-insert entities (id = 0) to updatePartProgress.
            return dao.getParts(downloadId).sortedBy { it.partIndex }
        }

        return existing.map { part ->
            val file = storage.getStagingFile(part.tempFileName)
            val expectedLength = partLength(part)

            if (part.downloadedBytes < 0L ||
                !file.isFile ||
                file.length() < part.downloadedBytes
            ) {
                file.delete()
                dao.updatePartProgress(part.id, 0L, false)
                return@map part.copy(downloadedBytes = 0L, isCompleted = false)
            }

            if (file.length() > part.downloadedBytes) {
                java.io.RandomAccessFile(file, "rw").use {
                    it.setLength(part.downloadedBytes)
                    it.fd.sync()
                }
            }

            if (expectedLength >= 0L && part.downloadedBytes > expectedLength) {
                file.delete()
                dao.updatePartProgress(part.id, 0L, false)
                return@map part.copy(downloadedBytes = 0L, isCompleted = false)
            }

            val bytesAreComplete = expectedLength >= 0L &&
                part.downloadedBytes == expectedLength
            // For fixed ranges, the byte count is authoritative. A stale
            // isCompleted flag must never hide a short/corrupt segment.
            // Unknown-length single-stream parts have no expected length, so
            // retain their completed flag only when the checkpointed file exists.
            val completed = if (expectedLength >= 0L) {
                bytesAreComplete
            } else {
                part.isCompleted
            }

            if (completed != part.isCompleted) {
                dao.updatePartProgress(part.id, part.downloadedBytes, completed)
            }

            part.copy(isCompleted = completed)
        }
    }

    private suspend fun transferPart(
        download: DownloadEntity,
        info: HttpResourceInfo,
        originalPart: DownloadPartEntity
    ) {
        currentCoroutineContext().ensureActive()

        val file = storage.getStagingFile(originalPart.tempFileName)
        val expectedPartLength = partLength(originalPart)
        var offset = originalPart.downloadedBytes

        if (originalPart.isCompleted &&
            file.isFile &&
            file.length() == originalPart.downloadedBytes &&
            (expectedPartLength < 0L || offset == expectedPartLength)
        ) {
            return
        }

        if (info.supportsRange && expectedPartLength >= 0L &&
            offset == expectedPartLength
        ) {
            dao.updatePartProgress(originalPart.id, offset, true)
            return
        }

        if (!info.supportsRange && offset > 0L) {
            file.delete()
            offset = 0L
            dao.updatePartProgress(originalPart.id, 0L, false)
        }

        val rangeEnabled = info.supportsRange && expectedPartLength >= 0L
        val requestBuilder = Request.Builder()
            .url(info.finalUrl)
            .header("Accept-Encoding", "identity")
            .apply {
                val originalHost = download.url.toHttpUrlOrNull()?.host
                val transferHost = info.finalUrl.toHttpUrlOrNull()?.host
                if (originalHost != null && originalHost.equals(transferHost, ignoreCase = true)) {
                    download.requestCookie?.takeIf { it.isNotBlank() }?.let { header("Cookie", it) }
                }
                download.requestReferer?.takeIf { it.isNotBlank() }?.let { header("Referer", it) }
            }
            .get()

        if (rangeEnabled) {
            val start = originalPart.startByte + offset
            if (start > originalPart.endByte) {
                throw IOException("Invalid resume offset for segment")
            }
            requestBuilder.header(
                "Range",
                "bytes=$start-${originalPart.endByte}"
            )
            requestBuilder.header(
                "If-Range",
                reliableValidator(info)
                    ?: throw IOException("A reliable validator is required for Range")
            )
        }

        val request = requestBuilder.build()
        withResponse(request) { response ->
            if (rangeEnabled && response.code == 200) {
                throw RangeNotHonoredException()
            }

            if (rangeEnabled) {
                if (response.code != 206) {
                    throw HttpStatusException(response.code)
                }
                validateContentRange(
                    response.header("Content-Range"),
                    originalPart.startByte + offset,
                    originalPart.endByte,
                    info.totalBytes
                )
            } else if (response.code != 200) {
                throw HttpStatusException(response.code)
            }

            validateResponseIdentity(response, info)
            val body = response.body
                ?: throw IOException("Server returned an empty response")
            val output = storage.openStagingOutput(
                originalPart.tempFileName,
                append = offset > 0L
            )

            output.use { stream ->
                val input = body.byteStream()
                val buffer = ByteArray(64 * 1024)
                var downloaded = offset
                var pendingCheckpoint = 0L
                var lastCheckpointAtNanos = System.nanoTime()

                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count == -1) break

                    stream.write(buffer, 0, count)
                    downloaded += count
                    pendingCheckpoint += count

                    if (rangeEnabled && downloaded > expectedPartLength) {
                        throw IOException("Segment received too many bytes")
                    }

                    val checkpointDueByTime =
                        pendingCheckpoint > 0L &&
                            System.nanoTime() - lastCheckpointAtNanos >= CHECKPOINT_INTERVAL_NANOS
                    if (pendingCheckpoint >= CHECKPOINT_BYTES || checkpointDueByTime) {
                        stream.flush()
                        stream.fd.sync()
                        dao.updatePartProgress(originalPart.id, downloaded, false)
                        updateOverallProgress(download.id, info.totalBytes)
                        pendingCheckpoint = 0L
                        lastCheckpointAtNanos = System.nanoTime()
                    }
                }

                stream.flush()
                stream.fd.sync()

                val receivedThisResponse = downloaded - offset
                val expectedThisResponse = when {
                    rangeEnabled -> expectedPartLength - offset
                    info.totalBytes >= 0L -> info.totalBytes
                    body.contentLength() >= 0L -> body.contentLength()
                    else -> -1L
                }
                if (expectedThisResponse >= 0L &&
                    receivedThisResponse != expectedThisResponse
                ) {
                    throw IOException("Incomplete download response")
                }
                if (rangeEnabled && downloaded != expectedPartLength) {
                    throw IOException("Segment length is incomplete")
                }

                dao.updatePartProgress(originalPart.id, downloaded, true)
                updateOverallProgress(download.id, info.totalBytes)
            }
        }
    }

    private fun isTruncatedResponse(error: IOException): Boolean {
        var current: Throwable? = error
        while (current != null) {
            val message = current.message.orEmpty().lowercase()
            if (
                "unexpected end of stream" in message ||
                "incomplete download response" in message ||
                "segment length is incomplete" in message
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private suspend fun updateOverallProgress(downloadId: Long, totalBytes: Long) {
        progressMutex.withLock {
            val current = dao.getParts(downloadId)
            val downloaded = current.sumOf { it.downloadedBytes }
            dao.updateProgress(downloadId, downloaded, totalBytes)
        }
    }

    private fun validateCompletedParts(
        parts: List<DownloadPartEntity>,
        expectedRanges: List<ByteRange>
    ) {
        if (parts.size != expectedRanges.size) {
            throw IOException("Download segment count does not match the plan")
        }

        val ordered = parts.sortedBy { it.partIndex }
        ordered.forEachIndexed { index, part ->
            val expectedRange = expectedRanges[index]
            val expectedLength = partLength(part)
            val file = storage.getStagingFile(part.tempFileName)
            if (part.partIndex != expectedRange.partIndex ||
                part.startByte != expectedRange.startByte ||
                part.endByte != expectedRange.endByte ||
                !part.isCompleted ||
                !file.isFile ||
                file.length() != part.downloadedBytes ||
                (expectedLength >= 0L && part.downloadedBytes != expectedLength)
            ) {
                throw IOException("A download segment is not safely checkpointed")
            }
        }
    }

    private suspend fun mergeParts(
        parts: List<DownloadPartEntity>,
        mergedName: String
    ) {
        storage.openStagingOutput(mergedName, append = false).use { output ->
            parts.sortedBy { it.partIndex }.forEach { part ->
                val source = storage.getStagingFile(part.tempFileName)
                if (!source.isFile || !part.isCompleted) {
                    throw IOException("A download segment is incomplete")
                }
                val expectedLength = partLength(part)
                if (expectedLength >= 0L && source.length() != expectedLength) {
                    throw IOException("A segment file has an invalid length")
                }
                FileInputStream(source).use { it.copyTo(output) }
            }
            output.flush()
            output.fd.sync()
        }
    }

    private fun validateResource(
        previous: DownloadEntity,
        current: HttpResourceInfo
    ) {
        if (!previous.etag.isNullOrBlank() && previous.etag != current.etag) {
            throw IOException("Remote resource ETag has changed")
        }
        if (!previous.lastModified.isNullOrBlank() &&
            previous.lastModified != current.lastModified
        ) {
            throw IOException("Remote resource Last-Modified has changed")
        }
        if (previous.totalBytes >= 0L && current.totalBytes >= 0L &&
            previous.totalBytes != current.totalBytes
        ) {
            throw IOException("Remote resource size has changed")
        }
        if (current.contentEncoding != null &&
            !current.contentEncoding.equals("identity", ignoreCase = true)
        ) {
            throw IOException("Server ignored identity encoding")
        }
    }

    private fun validateSameSnapshot(
        expected: HttpResourceInfo,
        actual: HttpResourceInfo
    ) {
        if (expected.finalUrl != actual.finalUrl ||
            (expected.totalBytes >= 0L && actual.totalBytes >= 0L &&
                expected.totalBytes != actual.totalBytes) ||
            (!expected.etag.isNullOrBlank() && expected.etag != actual.etag) ||
            (!expected.lastModified.isNullOrBlank() &&
                expected.lastModified != actual.lastModified) ||
            (actual.contentEncoding != null &&
                !actual.contentEncoding.equals("identity", ignoreCase = true))
        ) {
            throw IOException("Remote resource changed during Range fallback")
        }
    }

    private fun validateResponseIdentity(
        response: Response,
        info: HttpResourceInfo
    ) {
        if (!info.etag.isNullOrBlank() && response.header("ETag") != info.etag) {
            throw IOException("Remote resource ETag changed or disappeared")
        }
        if (!info.lastModified.isNullOrBlank() &&
            response.header("Last-Modified") != info.lastModified
        ) {
            throw IOException("Remote resource Last-Modified changed or disappeared")
        }
        if (response.request.url.toString() != info.finalUrl) {
            throw IOException("Download response URL changed unexpectedly")
        }
        val encoding = response.header("Content-Encoding")
        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) {
            throw IOException("Server returned encoded content")
        }
    }

    private fun validateContentRange(
        value: String?,
        expectedStart: Long,
        expectedEnd: Long,
        expectedTotal: Long
    ) {
        val match = value?.let { CONTENT_RANGE_REGEX.matchEntire(it) }
            ?: throw IOException("Invalid Content-Range response")
        val start = match.groupValues[1].toLongOrNull()
            ?: throw IOException("Invalid Content-Range start")
        val end = match.groupValues[2].toLongOrNull()
            ?: throw IOException("Invalid Content-Range end")
        val total = match.groupValues[3].toLongOrNull()
            ?: throw IOException("Invalid Content-Range total")
        if (start != expectedStart || end != expectedEnd ||
            (expectedTotal >= 0L && total != expectedTotal)
        ) {
            throw IOException("Server returned an unexpected byte range")
        }
    }

    private fun reliableValidator(info: HttpResourceInfo): String? {
        val etag = info.etag?.takeUnless { it.startsWith("W/", ignoreCase = true) }
        return etag ?: info.lastModified?.takeIf { it.isNotBlank() }
    }

    private fun partLength(part: DownloadPartEntity): Long =
        if (part.endByte >= part.startByte) {
            part.endByte - part.startByte + 1L
        } else {
            -1L
        }

    private fun partFileName(downloadId: Long, index: Int) =
        "adm_${downloadId}_part_${index}.tmp"

    private fun mergedFileName(downloadId: Long) =
        "adm_${downloadId}_merged.tmp"

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun <T> withResponse(
        request: Request,
        block: suspend (Response) -> T
    ): T {
        val call = client.newCall(request)
        val job = currentCoroutineContext()[Job]
        val cancellationHandle = job?.invokeOnCompletion(
            onCancelling = true,
            invokeImmediately = true
        ) { cause ->
            if (cause is CancellationException) call.cancel()
        }
        try {
            val response = call.awaitResponse()
            return response.use { block(it) }
        } finally {
            cancellationHandle?.dispose()
            call.cancel()
        }
    }

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun Call.awaitResponse(): Response =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(error)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val token = continuation.tryResume(response)
                    if (token != null) {
                        continuation.completeResume(token)
                    } else {
                        response.close()
                    }
                }
            })
        }

    private class RangeNotHonoredException : IOException(
        "Server ignored a Range request; retrying with one connection"
    )

    companion object {
        private const val CHECKPOINT_BYTES = 256L * 1024L
        private const val CHECKPOINT_INTERVAL_NANOS = 500_000_000L
        private val CONTENT_RANGE_REGEX =
            Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

        private fun defaultClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
    }
}
