package com.ashraf.adm.engine.network

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HttpResourceInspectorTest {
    private lateinit var server: MockWebServer
    private lateinit var inspector: HttpResourceInspector

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        inspector = HttpResourceInspector(
            OkHttpClient.Builder()
                .callTimeout(10, TimeUnit.SECONDS)
                .build()
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun partialContentReadsLengthAndValidator() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-0/1234")
                .setHeader("ETag", "\"v1\"")
                .setBody("x")
        )

        val result = inspector.inspect(server.url("/file").toString())

        assertEquals(1234L, result.totalBytes)
        assertTrue(result.supportsRange)
        assertEquals("\"v1\"", result.etag)
        val request = server.takeRequest()
        assertEquals("bytes=0-0", request.getHeader("Range"))
        assertEquals("identity", request.getHeader("Accept-Encoding"))
    }

    @Test
    fun sendsBrowserCookieAndRefererDuringInspection() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-0/1")
                .setBody("x")
        )

        inspector.inspect(
            server.url("/protected").toString(),
            cookie = "session=abc123",
            referer = server.url("/page").toString()
        )

        val request = server.takeRequest()
        assertEquals("session=abc123", request.getHeader("Cookie"))
        assertEquals(server.url("/page").toString(), request.getHeader("Referer"))
    }

    @Test
    fun ignoredRangeReturnsSingleConnectionMetadata() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Length", "9")
                .setBody("123456789")
        )

        val result = inspector.inspect(server.url("/file").toString())

        assertEquals(9L, result.totalBytes)
        assertFalse(result.supportsRange)
    }

    @Test
    fun unsatisfiedRangeReturnsKnownLengthWithoutRangeSupport() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(416)
                .setHeader("Content-Range", "bytes */0")
        )

        val result = inspector.inspect(server.url("/empty").toString())

        assertEquals(0L, result.totalBytes)
        assertFalse(result.supportsRange)
    }

    @Test
    fun redirectReportsFinalUrl() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/actual"))
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-0/5")
                .setBody("x")
        )

        val result = inspector.inspect(server.url("/redirect").toString())

        assertTrue(result.finalUrl.endsWith("/actual"))
        assertEquals(5L, result.totalBytes)
    }

    @Test
    fun serverErrorThrowsIOException() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))

        val error = runCatching {
            inspector.inspect(server.url("/file").toString())
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is java.io.IOException)
    }

    @Test
    fun cancellingInspectionCancelsInFlightRequest() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-0/10")
                .setHeadersDelay(5, TimeUnit.SECONDS)
                .setBody("x")
        )

        val job = async {
            inspector.inspect(server.url("/slow").toString())
        }
        assertNotNull(withContext(Dispatchers.IO) {
            server.takeRequest(10, TimeUnit.SECONDS)
        })
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }
}
