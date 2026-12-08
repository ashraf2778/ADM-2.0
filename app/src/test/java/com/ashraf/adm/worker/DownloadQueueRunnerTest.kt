package com.ashraf.adm.worker

import com.ashraf.adm.controller.ActiveDownloadRegistry
import com.ashraf.adm.controller.DownloadController
import com.ashraf.adm.data.entity.DownloadEntity
import com.ashraf.adm.data.settings.DownloadSettings
import com.ashraf.adm.data.settings.DownloadSettingsStore
import com.ashraf.adm.engine.segment.SegmentTransferEngine
import com.ashraf.adm.engine.network.HttpStatusException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.io.IOException

class DownloadQueueRunnerTest {

    private fun download(id: Long) = DownloadEntity(
        id = id,
        url = "https://example.com/file$id.bin",
        fileName = "file$id.bin",
        status = DownloadEntity.STATUS_DOWNLOADING
    )

    private fun settingsStore(): DownloadSettingsStore {
        val store = mockk<DownloadSettingsStore>()
        every { store.settings } returns flowOf(DownloadSettings())
        return store
    }

    @Test
    fun failedDownloadDoesNotStopNextQueuedDownload() = runTest {
        val controller = mockk<DownloadController>()
        val engine = mockk<SegmentTransferEngine>()
        val first = download(101)
        val second = download(102)

        coEvery { controller.acquireNextDownload() } returnsMany
            listOf(first, second, null)
        coEvery { controller.isDownloadRunning(any()) } returns true
        coEvery { controller.finishDownload(any(), any(), any()) } just Runs
        coEvery { controller.releaseDownloadSlot(any()) } just Runs

        coEvery {
            engine.download(match { it.id == 101L }, any())
        } throws IOException("simulated network failure")
        coEvery {
            engine.download(match { it.id == 102L }, any())
        } returns File("second-download.bin")

        DownloadQueueRunner(controller, engine, settingsStore()).run()

        coVerify(exactly = 3) { engine.download(match { it.id == 101L }, any()) }
        coVerify(exactly = 1) { engine.download(match { it.id == 102L }, any()) }
        coVerify(exactly = 1) {
            controller.finishDownload(
                101L,
                DownloadEntity.STATUS_FAILED,
                "simulated network failure"
            )
        }
        coVerify(exactly = 1) {
            controller.finishDownload(
                102L,
                DownloadEntity.STATUS_COMPLETED,
                null
            )
        }
        coVerify(exactly = 1) { controller.releaseDownloadSlot(101L) }
        coVerify(exactly = 1) { controller.releaseDownloadSlot(102L) }
    }

    @Test
    fun transientNetworkFailureRetriesSameDownloadBeforeMarkingCompleted() = runTest {
        val controller = mockk<DownloadController>()
        val engine = mockk<SegmentTransferEngine>()
        val item = download(104)
        var attempts = 0

        coEvery { controller.acquireNextDownload() } returnsMany listOf(item, null)
        coEvery { controller.isDownloadRunning(104L) } returns true
        coEvery { controller.finishDownload(any(), any(), any()) } just Runs
        coEvery { controller.releaseDownloadSlot(any()) } just Runs
        coEvery { engine.download(item, any()) } coAnswers {
            attempts++
            if (attempts < 3) throw IOException("simulated connection drop")
            File("retried-download.bin")
        }

        DownloadQueueRunner(controller, engine, settingsStore()).run()

        assertEquals(3, attempts)
        coVerify(exactly = 3) { engine.download(item, any()) }
        coVerify(exactly = 1) {
            controller.finishDownload(104L, DownloadEntity.STATUS_COMPLETED, null)
        }
        coVerify(exactly = 0) {
            controller.finishDownload(104L, DownloadEntity.STATUS_FAILED, any())
        }
        coVerify(exactly = 1) { controller.releaseDownloadSlot(104L) }
    }

    @Test
    fun permanentHttp404FailsImmediatelyWithoutRetry() = runTest {
        val controller = mockk<DownloadController>()
        val engine = mockk<SegmentTransferEngine>()
        val item = download(105)

        coEvery { controller.acquireNextDownload() } returnsMany listOf(item, null)
        coEvery { controller.isDownloadRunning(105L) } returns true
        coEvery { controller.finishDownload(any(), any(), any()) } just Runs
        coEvery { controller.releaseDownloadSlot(any()) } just Runs
        coEvery { engine.download(item, any()) } throws HttpStatusException(404)

        DownloadQueueRunner(controller, engine, settingsStore()).run()

        coVerify(exactly = 1) { engine.download(item, any()) }
        coVerify(exactly = 1) {
            controller.finishDownload(
                105L,
                DownloadEntity.STATUS_FAILED,
                "Server returned HTTP 404"
            )
        }
        coVerify(exactly = 1) { controller.releaseDownloadSlot(105L) }
    }

    @Test
    fun retryableHttp503RetriesAndCanComplete() = runTest {
        val controller = mockk<DownloadController>()
        val engine = mockk<SegmentTransferEngine>()
        val item = download(106)
        var attempts = 0

        coEvery { controller.acquireNextDownload() } returnsMany listOf(item, null)
        coEvery { controller.isDownloadRunning(106L) } returns true
        coEvery { controller.finishDownload(any(), any(), any()) } just Runs
        coEvery { controller.releaseDownloadSlot(any()) } just Runs
        coEvery { engine.download(item, any()) } coAnswers {
            attempts++
            if (attempts < 3) throw HttpStatusException(503)
            File("http-retried-download.bin")
        }

        DownloadQueueRunner(controller, engine, settingsStore()).run()

        assertEquals(3, attempts)
        coVerify(exactly = 3) { engine.download(item, any()) }
        coVerify(exactly = 1) {
            controller.finishDownload(106L, DownloadEntity.STATUS_COMPLETED, null)
        }
        coVerify(exactly = 0) {
            controller.finishDownload(106L, DownloadEntity.STATUS_FAILED, any())
        }
        coVerify(exactly = 1) { controller.releaseDownloadSlot(106L) }
    }

    @Test
    fun workerInterruptionRequeuesActiveDownloadAndReleasesSlot() = runTest {
        val controller = mockk<DownloadController>()
        val engine = mockk<SegmentTransferEngine>()
        val active = download(103)
        val engineStarted = CompletableDeferred<Unit>()

        coEvery { controller.acquireNextDownload() } returnsMany listOf(active, null)
        coEvery { controller.isDownloadRunning(103L) } returns true
        coEvery { controller.finishDownload(any(), any(), any()) } just Runs
        coEvery { controller.releaseDownloadSlot(any()) } just Runs
        coEvery {
            engine.download(active, any())
        } coAnswers {
            engineStarted.complete(Unit)
            awaitCancellation()
        }

        val runner = DownloadQueueRunner(controller, engine, settingsStore())
        val workerJob = launch { runner.run() }

        try {
            engineStarted.await()
            workerJob.cancelAndJoin()

            coVerify(exactly = 1) {
                controller.finishDownload(
                    103L,
                    DownloadEntity.STATUS_QUEUED,
                    null
                )
            }
            coVerify(exactly = 1) { controller.releaseDownloadSlot(103L) }
        } finally {
            workerJob.cancel()
            ActiveDownloadRegistry.consumeStopStatus(103L)
        }
    }
}
