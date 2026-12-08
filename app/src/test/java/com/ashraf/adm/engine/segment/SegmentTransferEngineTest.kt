package com.ashraf.adm.engine.segment

import com.ashraf.adm.controller.DownloadController
import com.ashraf.adm.data.dao.DownloadDao
import com.ashraf.adm.data.settings.DownloadSettings
import com.ashraf.adm.data.settings.DownloadSettingsStore
import com.ashraf.adm.worker.DownloadQueueRunner
import com.ashraf.adm.data.entity.DownloadEntity
import com.ashraf.adm.data.entity.DownloadPartEntity
import com.ashraf.adm.engine.network.HttpResourceInspector
import com.ashraf.adm.engine.storage.DownloadStorage
import com.ashraf.adm.engine.storage.StorageDirectories
import com.ashraf.adm.engine.storage.StorageResolver
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.Runs
import io.mockk.mockk
import io.mockk.coVerify
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SegmentTransferEngineTest {
    private lateinit var server: MockWebServer
    private lateinit var root: File
    private lateinit var storage: DownloadStorage
    private lateinit var dao: DownloadDao
    private lateinit var engine: SegmentTransferEngine
    private val rows = mutableListOf<DownloadPartEntity>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        root = java.nio.file.Files.createTempDirectory("adm-engine-test").toFile()
        val downloads = File(root, "Downloads").apply { mkdirs() }
        val staging = File(root, "staging").apply { mkdirs() }
        storage = DownloadStorage(
            StorageResolver(StorageDirectories(downloads, staging))
        )
        dao = mockk()
        rows.clear()

        coEvery { dao.getParts(DOWNLOAD_ID) } answers {
            synchronized(rows) { rows.sortedBy { it.partIndex }.toList() }
        }
        coEvery { dao.resetDownloadParts(DOWNLOAD_ID, any()) } coAnswers {
            val supplied = secondArg<List<DownloadPartEntity>>()
            synchronized(rows) {
                rows.clear()
                rows.addAll(supplied.mapIndexed { index, part -> part.copy(id = index + 1L) })
            }
            Unit
        }
        coEvery {
            dao.updatePartProgress(any(), any(), any(), any())
        } coAnswers {
            val id = firstArg<Long>()
            val bytes = secondArg<Long>()
            val completed = thirdArg<Boolean>()
            synchronized(rows) {
                val index = rows.indexOfFirst { it.id == id }
                if (index >= 0) {
                    rows[index] = rows[index].copy(
                        downloadedBytes = bytes,
                        isCompleted = completed
                    )
                }
            }
        }
        coEvery { dao.getDownload(DOWNLOAD_ID) } returns DownloadEntity(
            id = DOWNLOAD_ID,
            url = server.url("/file").toString(),
            fileName = "engine-result.bin"
        )
        coEvery { dao.updateDownload(any()) } returns Unit
        coEvery {
            dao.updateDownloadMetadata(
                any(), any(), any(), any(), any(),
                any(), any(), any(), any()
            )
        } returns 1
        coEvery { dao.updateProgress(any(), any(), any(), any()) } returns Unit
        coEvery { dao.updateStatus(any(), any(), any()) } returns Unit

        val client = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        engine = SegmentTransferEngine(
            dao = dao,
            inspector = HttpResourceInspector(client),
            storage = storage,
            client = client
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
        root.deleteRecursively()
    }

    @Test
    fun parallelRangesAreMergedInByteOrderAndPublished() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.getHeader("Range")) {
                    "bytes=0-0" -> partial("bytes 0-0/10", "a")
                    "bytes=0-4" -> partial("bytes 0-4/10", "abcde")
                    "bytes=5-9" -> partial("bytes 5-9/10", "fghij")
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }

        val result = engine.download(download(), requestedConnections = 2)

        assertArrayEquals("abcdefghij".toByteArray(), result.readBytes())
        assertEquals(3, server.requestCount)
        coVerify(atLeast = 1) {
            dao.updateDownloadMetadata(
                DOWNLOAD_ID, 10L, true, "\"v1\"", null, null,
                any(), 2, any()
            )
        }
    }

    @Test
    fun sendsSavedBrowserHeadersForProbeAndFileTransfer() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.getHeader("Range")) {
                    "bytes=0-0" -> partial("bytes 0-0/10", "a")
                    "bytes=0-9" -> partial("bytes 0-9/10", "abcdefghij")
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }

        val protectedDownload = download().copy(
            requestCookie = "session=browser-session",
            requestReferer = server.url("/account/page").toString()
        )
        val result = engine.download(protectedDownload, requestedConnections = 1)

        assertArrayEquals("abcdefghij".toByteArray(), result.readBytes())
        val requests = listOf(server.takeRequest(), server.takeRequest())
        assertTrue(requests.all { it.getHeader("Cookie") == "session=browser-session" })
        assertTrue(requests.all { it.getHeader("Referer") == server.url("/account/page").toString() })
    }

    @Test
    fun ignoredRangeFallsBackToOneFullResponse() = runBlocking {
        val probeCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                return when {
                    range == "bytes=0-0" -> {
                        probeCount.incrementAndGet()
                        partial("bytes 0-0/10", "a")
                    }
                    range != null -> full("abcdefghij")
                    else -> full("abcdefghij")
                }
            }
        }

        val result = engine.download(download(), requestedConnections = 2)

        assertArrayEquals("abcdefghij".toByteArray(), result.readBytes())
        assertEquals(2, probeCount.get())
        assertTrue(server.takeRequest().getHeader("Range") == "bytes=0-0")
        val remaining = (1 until server.requestCount).map { server.takeRequest() }
        assertTrue(remaining.any { it.getHeader("Range") == null })
        assertEquals(1, rows.size)
        assertTrue(rows.single().isCompleted)
    }

    @Test
    fun resumesFromDurableCheckpointUsingIfRange() = runBlocking {
        val partFileName = "adm_${DOWNLOAD_ID}_part_0.tmp"
        storage.openStagingOutput(partFileName).use { it.write("abc".toByteArray()) }
        rows += DownloadPartEntity(
            id = 99L,
            downloadId = DOWNLOAD_ID,
            partIndex = 0,
            startByte = 0L,
            endByte = 9L,
            downloadedBytes = 3L,
            tempFileName = partFileName,
            isCompleted = false
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.getHeader("Range")) {
                    "bytes=0-0" -> partial("bytes 0-0/10", "a")
                    "bytes=3-9" -> partial("bytes 3-9/10", "defghij")
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }

        val result = engine.download(download(), requestedConnections = 1)

        assertArrayEquals("abcdefghij".toByteArray(), result.readBytes())
        val requests = listOf(server.takeRequest(), server.takeRequest())
        val resumed = requests.first { it.getHeader("Range") == "bytes=3-9" }
        assertEquals("\"v1\"", resumed.getHeader("If-Range"))
    }

    @Test
    fun resumeRestartsCleanlyWhenServerIgnoresRangeWithFullResponse() = runBlocking {
        val partFileName = "adm_${DOWNLOAD_ID}_part_0.tmp"
        storage.openStagingOutput(partFileName).use { it.write("abc".toByteArray()) }
        rows += DownloadPartEntity(
            id = 95L, downloadId = DOWNLOAD_ID, partIndex = 0,
            startByte = 0L, endByte = 9L, downloadedBytes = 3L,
            tempFileName = partFileName, isCompleted = false
        )

        val probeCount = AtomicInteger(0)
        val resumedRangeCount = AtomicInteger(0)
        val fullRestartCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.getHeader("Range")) {
                    "bytes=0-0" -> {
                        probeCount.incrementAndGet()
                        partial("bytes 0-0/10", "a")
                    }
                    "bytes=3-9" -> {
                        resumedRangeCount.incrementAndGet()
                        full("abcdefghij")
                    }
                    null -> {
                        fullRestartCount.incrementAndGet()
                        full("abcdefghij")
                    }
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }

        val result = engine.download(download(), requestedConnections = 1)

        assertArrayEquals("abcdefghij".toByteArray(), result.readBytes())
        assertEquals(2, probeCount.get())
        assertEquals(1, resumedRangeCount.get())
        assertEquals(1, fullRestartCount.get())
        assertEquals(1, rows.size)
        assertEquals(10L, rows.single().downloadedBytes)
        assertTrue(rows.single().isCompleted)
        coVerify(atLeast = 1) { dao.resetDownloadParts(DOWNLOAD_ID, any()) }
    }

    @Test
    fun resumeTruncatesUncheckpointedTailBeforeAppending() = runBlocking {
        val partFileName = "adm_${DOWNLOAD_ID}_part_0.tmp"

        // Simulate process death after bytes reached disk but before Room's
        // last durable checkpoint was advanced.
        storage.openStagingOutput(partFileName).use {
            it.write("abcdefg".toByteArray())
        }
        rows += DownloadPartEntity(
            id = 98L,
            downloadId = DOWNLOAD_ID,
            partIndex = 0,
            startByte = 0L,
            endByte = 9L,
            downloadedBytes = 3L,
            tempFileName = partFileName,
            isCompleted = false
        )

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.getHeader("Range")) {
                    "bytes=0-0" -> partial("bytes 0-0/10", "a")
                    "bytes=3-9" -> partial("bytes 3-9/10", "defghij")
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }

        val result = engine.download(download(), requestedConnections = 1)

        assertArrayEquals("abcdefghij".toByteArray(), result.readBytes())
        val requests = listOf(server.takeRequest(), server.takeRequest())
        assertTrue(requests.any { it.getHeader("Range") == "bytes=3-9" })
    }

    @Test
    fun changedEtagBetweenProbeAndResumeResponsePreservesCheckpoint() = runBlocking {
        val partFileName = "adm_${DOWNLOAD_ID}_part_0.tmp"
        storage.openStagingOutput(partFileName).use { it.write("abc".toByteArray()) }
        rows += DownloadPartEntity(
            id = 94L, downloadId = DOWNLOAD_ID, partIndex = 0,
            startByte = 0L, endByte = 9L, downloadedBytes = 3L,
            tempFileName = partFileName, isCompleted = false
        )

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.getHeader("Range")) {
                    "bytes=0-0" -> partial("bytes 0-0/10", "a")
                    "bytes=3-9" -> MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes 3-9/10")
                        .setHeader("ETag", "\"v2\"")
                        .setBody("defghij")
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }

        try {
            engine.download(download(), requestedConnections = 1)
            throw AssertionError("Changed ETag on the resumed response must reject append")
        } catch (error: java.io.IOException) {
            assertTrue(error.message.orEmpty().contains("ETag changed"))
        }

        assertEquals("abc", storage.getStagingFile(partFileName).readText())
        assertEquals(3L, rows.single().downloadedBytes)
        assertFalse(rows.single().isCompleted)
        assertEquals(2, server.requestCount)
        coVerify(exactly = 0) { dao.resetDownloadParts(DOWNLOAD_ID, any()) }
    }

    @Test
    fun changedLastModifiedBetweenProbeAndResumeResponsePreservesCheckpoint() = runBlocking {
        val partFileName = "adm_${DOWNLOAD_ID}_part_0.tmp"
        storage.openStagingOutput(partFileName).use { it.write("abc".toByteArray()) }
        rows += DownloadPartEntity(
            id = 93L, downloadId = DOWNLOAD_ID, partIndex = 0,
            startByte = 0L, endByte = 9L, downloadedBytes = 3L,
            tempFileName = partFileName, isCompleted = false
        )

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.getHeader("Range")) {
                    "bytes=0-0" -> MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-0/10")
                        .setHeader("Last-Modified", "Tue, 01 Dec 2026 10:00:00 GMT")
                        .setBody("a")
                    "bytes=3-9" -> MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 3-9/10")
                        .setHeader("Last-Modified", "Wed, 02 Dec 2026 10:00:00 GMT")
                        .setBody("defghij")
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }

        try {
            engine.download(
                download().copy(lastModified = "Tue, 01 Dec 2026 10:00:00 GMT", totalBytes = 10L),
                requestedConnections = 1
            )
            throw AssertionError("Changed Last-Modified on resumed response must reject append")
        } catch (error: java.io.IOException) {
            assertTrue(error.message.orEmpty().contains("Last-Modified changed"))
        }

        assertEquals("abc", storage.getStagingFile(partFileName).readText())
        assertEquals(3L, rows.single().downloadedBytes)
        assertFalse(rows.single().isCompleted)
        assertEquals(2, server.requestCount)
        coVerify(exactly = 0) { dao.resetDownloadParts(DOWNLOAD_ID, any()) }
    }

    @Test
    fun changedEtagRejectsResumeAndPreservesOldCheckpoint() = runBlocking {
        val partFileName = "adm_${DOWNLOAD_ID}_part_0.tmp"
        storage.openStagingOutput(partFileName).use { it.write("abc".toByteArray()) }
        rows += DownloadPartEntity(
            id = 97L, downloadId = DOWNLOAD_ID, partIndex = 0,
            startByte = 0L, endByte = 9L, downloadedBytes = 3L,
            tempFileName = partFileName, isCompleted = false
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-0/10")
                    .setHeader("ETag", "\"v2\"")
                    .setBody("a")
        }

        try {
            engine.download(download().copy(etag = "\"v1\"", totalBytes = 10L), 1)
            throw AssertionError("Changed ETag must reject resume")
        } catch (error: java.io.IOException) {
            assertTrue(error.message.orEmpty().contains("ETag has changed"))
        }
        assertEquals("abc", storage.getStagingFile(partFileName).readText())
        assertEquals(3L, rows.single().downloadedBytes)
        coVerify(exactly = 0) { dao.resetDownloadParts(DOWNLOAD_ID, any()) }
    }

    @Test
    fun changedLastModifiedRejectsResumeAndPreservesOldCheckpoint() = runBlocking {
        val partFileName = "adm_${DOWNLOAD_ID}_part_0.tmp"
        storage.openStagingOutput(partFileName).use { it.write("abc".toByteArray()) }
        rows += DownloadPartEntity(
            id = 96L, downloadId = DOWNLOAD_ID, partIndex = 0,
            startByte = 0L, endByte = 9L, downloadedBytes = 3L,
            tempFileName = partFileName, isCompleted = false
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-0/10")
                    .setHeader("Last-Modified", "Wed, 02 Dec 2026 10:00:00 GMT")
                    .setBody("a")
        }

        try {
            engine.download(
                download().copy(lastModified = "Tue, 01 Dec 2026 10:00:00 GMT", totalBytes = 10L),
                1
            )
            throw AssertionError("Changed Last-Modified must reject resume")
        } catch (error: java.io.IOException) {
            assertTrue(error.message.orEmpty().contains("Last-Modified has changed"))
        }
        assertEquals("abc", storage.getStagingFile(partFileName).readText())
        assertEquals(3L, rows.single().downloadedBytes)
        coVerify(exactly = 0) { dao.resetDownloadParts(DOWNLOAD_ID, any()) }
    }

    @Test
    fun missingValidatorDisablesParallelRangeRequests() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.getHeader("Range") == "bytes=0-0") {
                    MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-0/4")
                        .setBody("a")
                } else {
                    full("data")
                }
            }
        }

        val result = engine.download(download(), requestedConnections = 8)

        assertArrayEquals("data".toByteArray(), result.readBytes())
        val requests = (0 until server.requestCount).map { server.takeRequest() }
        assertEquals(2, requests.size)
        assertTrue(requests.any { it.getHeader("Range") == null })
        assertFalse(requests.any { it.getHeader("Range")?.startsWith("bytes=0-") == true && it.getHeader("Range") != "bytes=0-0" })
    }

    @Test
    fun interruptedResponseKeepsDurableCheckpointAndResumesAfterEngineRecreation() = runBlocking {
        val payload = "abcdefghij".repeat(60_000)
        val checkpointBytes = 256 * 1024
        val segmentRequestCount = AtomicInteger(0)
        var resumedRangeStart = -1L

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (val range = request.getHeader("Range")) {
                    "bytes=0-0" -> partial("bytes 0-0/600000", "a")
                    "bytes=0-599999" -> {
                        if (segmentRequestCount.incrementAndGet() == 1) {
                            MockResponse()
                                .setResponseCode(206)
                                .setHeader("Content-Range", "bytes 0-599999/600000")
                                .setHeader("ETag", "\"v1\"")
                                .setBody(payload.substring(0, 300_000))
                                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
                        } else {
                            MockResponse().setResponseCode(500)
                        }
                    }
                    else -> {
                        val match = Regex("bytes=(\\d+)-599999").matchEntire(
                            request.getHeader("Range").orEmpty()
                        )
                        if (match != null && segmentRequestCount.get() == 1) {
                            resumedRangeStart = match.groupValues[1].toLong()
                            partial(
                                "bytes ${resumedRangeStart}-599999/600000",
                                payload.substring(resumedRangeStart.toInt())
                            )
                        } else {
                            MockResponse().setResponseCode(400)
                        }
                    }
                }
            }
        }

        try {
            engine.download(download(), requestedConnections = 1)
            throw AssertionError("The deliberately interrupted response should fail")
        } catch (error: java.io.IOException) {
            assertTrue(error.message.orEmpty().contains("Incomplete download response"))
        }

        val savedPart = rows.single()
        assertTrue(savedPart.downloadedBytes >= checkpointBytes.toLong())
        assertTrue(savedPart.downloadedBytes < 300_000L)
        assertFalse(savedPart.isCompleted)
        assertTrue(
            storage.getStagingFile(savedPart.tempFileName).length() >=
                savedPart.downloadedBytes
        )

        // A fresh engine instance simulates process recreation while Room and
        // the app's staging directory retain the last durable checkpoint.
        val restartedClient = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        val restartedEngine = SegmentTransferEngine(
            dao = dao,
            inspector = HttpResourceInspector(restartedClient),
            storage = storage,
            client = restartedClient
        )

        val result = restartedEngine.download(download(), requestedConnections = 1)

        assertArrayEquals(payload.toByteArray(), result.readBytes())
        assertEquals(4, server.requestCount)
        assertEquals(savedPart.downloadedBytes, resumedRangeStart)
        val requests = (0 until server.requestCount).map { server.takeRequest() }
        assertTrue(
            requests.any {
                it.getHeader("Range") == "bytes=${savedPart.downloadedBytes}-599999" &&
                    it.getHeader("If-Range") == "\"v1\"" 
            }
        )
    }

    @Test
    fun queueRetryResumesInterruptedTransferFromDurableCheckpoint() = runBlocking {
        val payload = "abcdefghij".repeat(60_000)
        val firstSegmentRequest = AtomicInteger(0)
        var resumedRangeStart = -1L

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range == "bytes=0-0") return partial("bytes 0-0/600000", "a")
                if (range == "bytes=0-599999" && firstSegmentRequest.incrementAndGet() == 1) {
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-599999/600000")
                        .setHeader("ETag", "\"v1\"")
                        .setBody(payload.substring(0, 300_000))
                        .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
                }
                val match = Regex("bytes=(\\d+)-599999").matchEntire(range.orEmpty())
                if (match != null && firstSegmentRequest.get() == 1) {
                    resumedRangeStart = match.groupValues[1].toLong()
                    return partial(
                        "bytes ${resumedRangeStart}-599999/600000",
                        payload.substring(resumedRangeStart.toInt())
                    )
                }
                return MockResponse().setResponseCode(500)
            }
        }

        val controller = mockk<DownloadController>()
        coEvery { controller.acquireNextDownload() } returnsMany listOf(download(), null)
        coEvery { controller.isDownloadRunning(DOWNLOAD_ID) } returns true
        coEvery { controller.finishDownload(any(), any(), any()) } just Runs
        coEvery { controller.releaseDownloadSlot(DOWNLOAD_ID) } just Runs
        val settingsStore = mockk<DownloadSettingsStore>()
        every { settingsStore.settings } returns flowOf(DownloadSettings(connectionsPerFile = 1))

        DownloadQueueRunner(controller, engine, settingsStore).run()

        val published = storage.findPublished(download(), DOWNLOAD_ID)
        assertNotNull(published)
        assertArrayEquals(payload.toByteArray(), published!!.readBytes())
        assertTrue("Retry should continue from a saved checkpoint", resumedRangeStart > 0L)
        assertTrue("Resume must not skip bytes beyond the failed response", resumedRangeStart < 300_000L)
        assertEquals(4, server.requestCount)
        assertEquals(600_000L, rows.single().downloadedBytes)
        assertTrue(rows.single().isCompleted)
        coVerify(exactly = 1) {
            controller.finishDownload(DOWNLOAD_ID, DownloadEntity.STATUS_COMPLETED, null)
        }
        coVerify(exactly = 1) { controller.releaseDownloadSlot(DOWNLOAD_ID) }
    }

    @Test
    fun truncatedParallelSegmentFallsBackToSequentialAndKeepsCheckpoints() = runBlocking {
        val firstPart = "A".repeat(300_000)
        val secondPart = "B".repeat(300_000)
        val payload = firstPart + secondPart
        val firstPartAttempts = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range == "bytes=0-0") {
                    return partial("bytes 0-0/600000", "A")
                }

                val match = Regex("bytes=(\\d+)-(\\d+)").matchEntire(range.orEmpty())
                    ?: return MockResponse().setResponseCode(400)
                val start = match.groupValues[1].toInt()
                val end = match.groupValues[2].toInt()

                if (start == 0 && firstPartAttempts.getAndIncrement() == 0) {
                    // Deliberately end the first range early after enough bytes
                    // for at least one durable checkpoint.
                    return MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-299999/600000")
                        .setHeader("ETag", "\"v1\"")
                        .setBody(firstPart.substring(0, 270_000))
                }

                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-$end/600000")
                    .setHeader("ETag", "\"v1\"")
                    .setBody(payload.substring(start, end + 1))
            }
        }

        val result = engine.download(download(), requestedConnections = 2)

        assertArrayEquals(payload.toByteArray(), result.readBytes())
        assertEquals(600_000L, rows.sumOf { it.downloadedBytes })
        assertTrue(rows.all { it.isCompleted })
        val requestedRanges = (0 until server.requestCount)
            .map { server.takeRequest().getHeader("Range") }
        assertTrue(
            "Sequential fallback should resume the first segment from a durable " +
                "checkpoint below the 270000-byte truncated response; ranges=$requestedRanges",
            requestedRanges.any { range ->
                val match = Regex("bytes=(\\d+)-299999").matchEntire(range.orEmpty())
                val resumedOffset = match?.groupValues?.get(1)?.toLongOrNull()
                resumedOffset != null && resumedOffset in 1L until 270_000L
            }
        )
        coVerify(atLeast = 1) {
            dao.updateDownloadMetadata(
                DOWNLOAD_ID, 600_000L, true, "\"v1\"", null,
                any(), any(), 1, any()
            )
        }
    }

    @Test
    fun cancellationStopsAnInFlightSegmentRequest() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.getHeader("Range")) {
                    "bytes=0-0" -> partial("bytes 0-0/10", "a")
                    else -> MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-9/10")
                        .setHeader("ETag", "\"v1\"")
                        .setBody("abcdefghij")
                        .setBodyDelay(5, TimeUnit.SECONDS)
                }
            }
        }

        val job = async { engine.download(download(), requestedConnections = 1) }
        assertNotNull(withContext(Dispatchers.IO) {
            server.takeRequest(10, TimeUnit.SECONDS)
        })
        assertNotNull(withContext(Dispatchers.IO) {
            server.takeRequest(10, TimeUnit.SECONDS)
        })
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    private fun download() = DownloadEntity(
        id = DOWNLOAD_ID,
        url = server.url("/file").toString(),
        fileName = "engine-result.bin"
    )

    private fun partial(contentRange: String, body: String) = MockResponse()
        .setResponseCode(206)
        .setHeader("Content-Range", contentRange)
        .setHeader("ETag", "\"v1\"")
        .setBody(body)

    private fun full(body: String) = MockResponse()
        .setResponseCode(200)
        .setHeader("ETag", "\"v1\"")
        .setBody(body)

    companion object {
        private const val DOWNLOAD_ID = 42L
    }
}
