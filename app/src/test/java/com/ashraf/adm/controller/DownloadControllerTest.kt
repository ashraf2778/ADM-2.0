package com.ashraf.adm.controller

import com.ashraf.adm.data.entity.DownloadEntity
import com.ashraf.adm.data.repository.DownloadRepository
import com.ashraf.adm.data.settings.DownloadSettings
import com.ashraf.adm.data.settings.DownloadSettingsStore
import com.ashraf.adm.scheduler.DownloadScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import com.ashraf.adm.engine.storage.DownloadStorage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class DownloadControllerTest {

    private fun createSettingsStore(): DownloadSettingsStore {
        val store = mockk<DownloadSettingsStore>()
        every { store.settings } returns flowOf(DownloadSettings())
        return store
    }

    private fun createDownload(
        id: Long,
        status: String
    ) = DownloadEntity(
        id = id,
        url = "https://example.com/file.zip",
        fileName = "file.zip",
        destinationType = DownloadEntity.DESTINATION_APP_DOWNLOADS,
        status = status
    )

    @Test
    fun initializeRecoversQueuedAndDownloadingRecords() = runTest {
        val repository = mockk<DownloadRepository>()
        val scheduler = DownloadScheduler()
        val settingsStore = createSettingsStore()

        val queued = createDownload(
            1,
            DownloadEntity.STATUS_QUEUED
        )
        val downloading = createDownload(
            2,
            DownloadEntity.STATUS_DOWNLOADING
        )

        coEvery {
            repository.getDownloadsByStatuses(any())
        } returns listOf(queued, downloading.copy(status = DownloadEntity.STATUS_QUEUED))

        coEvery {
            repository.recoverInterruptedDownloads()
        } returns 1

        coEvery { repository.getDownload(1) } returns queued
        coEvery {
            repository.getDownload(2)
        } returns downloading.copy(status = DownloadEntity.STATUS_QUEUED)

        coEvery {
            repository.claimQueuedDownload(any())
        } returns true

        val controller = DownloadController(
            repository,
            scheduler,
            settingsStore,
            backgroundScope
        )

        controller.initialize()

        assertEquals(2, scheduler.getQueuedCount())
        assertEquals(queued.id, controller.acquireNextDownload()?.id)
        assertEquals(
            DownloadEntity.STATUS_DOWNLOADING,
            controller.acquireNextDownload()?.status
        )

        coVerify(exactly = 1) {
            repository.recoverInterruptedDownloads()
        }

        controller.close()
    }

    @Test
    fun addToQueueStoresNewQueuedRecord() = runTest {
        val repository = mockk<DownloadRepository>()
        val scheduler = DownloadScheduler()
        val settingsStore = createSettingsStore()
        val savedDownload = slot<DownloadEntity>()

        coEvery {
            repository.getDownloadsByStatuses(any())
        } returns emptyList()
        coEvery {
            repository.recoverInterruptedDownloads()
        } returns 0

        coEvery {
            repository.addDownload(capture(savedDownload))
        } returns 42L

        val controller = DownloadController(
            repository,
            scheduler,
            settingsStore,
            backgroundScope
        )

        controller.initialize()

        val input = createDownload(
            99,
            DownloadEntity.STATUS_FAILED
        ).copy(
            downloadedBytes = 500,
            errorMessage = "Old error"
        )

        val id = controller.addToQueue(input)

        assertEquals(42L, id)
        assertEquals(0L, savedDownload.captured.id)
        assertEquals(
            DownloadEntity.STATUS_QUEUED,
            savedDownload.captured.status
        )
        assertEquals(0L, savedDownload.captured.downloadedBytes)
        assertNull(savedDownload.captured.errorMessage)
        assertEquals(1, scheduler.getQueuedCount())

        controller.close()
    }

    @Test
    fun resumeDownloadRequeuesPausedRecord() = runTest {
        val repository = mockk<DownloadRepository>()
        val scheduler = DownloadScheduler()
        val settingsStore = createSettingsStore()
        val paused = createDownload(
            7,
            DownloadEntity.STATUS_PAUSED
        )

        coEvery {
            repository.getDownloadsByStatuses(any())
        } returns emptyList()
        coEvery {
            repository.recoverInterruptedDownloads()
        } returns 0
        coEvery {
            repository.requeueDownload(7, DownloadEntity.STATUS_PAUSED)
        } returns true

        val controller = DownloadController(
            repository,
            scheduler,
            settingsStore,
            backgroundScope
        )

        controller.initialize()

        assertTrue(controller.resumeDownload(7))
        assertEquals(7L, scheduler.acquireNext())

        coVerify {
            repository.requeueDownload(7, DownloadEntity.STATUS_PAUSED)
        }

        controller.close()
    }

    @Test
    fun retryDownloadRequeuesFailedRecord() = runTest {
        val repository = mockk<DownloadRepository>()
        val scheduler = DownloadScheduler()
        val settingsStore = createSettingsStore()
        val failed = createDownload(
            8,
            DownloadEntity.STATUS_FAILED
        ).copy(errorMessage = "Network error")

        coEvery {
            repository.getDownloadsByStatuses(any())
        } returns emptyList()
        coEvery {
            repository.recoverInterruptedDownloads()
        } returns 0
        coEvery {
            repository.requeueDownload(8, DownloadEntity.STATUS_FAILED)
        } returns true

        val controller = DownloadController(
            repository,
            scheduler,
            settingsStore,
            backgroundScope
        )

        controller.initialize()

        assertTrue(controller.retryDownload(8))
        assertEquals(8L, scheduler.acquireNext())

        coVerify {
            repository.requeueDownload(8, DownloadEntity.STATUS_FAILED)
        }

        controller.close()
    }

    @Test
    fun pauseCancelAndDeleteRemoveInactiveDownloadsFromQueue() = runTest {
        val repository = mockk<DownloadRepository>()
        val scheduler = DownloadScheduler()
        val settingsStore = createSettingsStore()

        coEvery {
            repository.getDownloadsByStatuses(any())
        } returns emptyList()
        coEvery {
            repository.recoverInterruptedDownloads()
        } returns 0
        coEvery { repository.pauseIfPending(11) } returns true
        coEvery { repository.cancelIfPending(12) } returns true
        coEvery { repository.cancelIfPending(13) } returns true
        coEvery { repository.deleteDownload(13) } returns Unit

        val controller = DownloadController(
            repository,
            scheduler,
            settingsStore,
            backgroundScope
        )
        controller.initialize()

        scheduler.enqueue(11)
        scheduler.enqueue(12)
        scheduler.enqueue(13)

        controller.pauseDownload(11)
        controller.cancelDownload(12)
        controller.deleteDownload(13)

        assertEquals(0, scheduler.getQueuedCount())
        coVerify(exactly = 1) { repository.pauseIfPending(11) }
        coVerify(exactly = 1) { repository.cancelIfPending(12) }
        coVerify(exactly = 1) { repository.cancelIfPending(13) }
        coVerify(exactly = 1) { repository.deleteDownload(13) }

        controller.close()
    }

    @Test
    fun pauseAndCancelActiveDownloadsRequestCancellationWithoutEarlyDatabaseTransition() = runTest {
        val repository = mockk<DownloadRepository>()
        val scheduler = DownloadScheduler()
        val settingsStore = createSettingsStore()

        coEvery {
            repository.getDownloadsByStatuses(any())
        } returns emptyList()
        coEvery {
            repository.recoverInterruptedDownloads()
        } returns 0

        val controller = DownloadController(
            repository,
            scheduler,
            settingsStore,
            backgroundScope
        )
        controller.initialize()

        val pauseJob = kotlinx.coroutines.Job()
        val cancelJob = kotlinx.coroutines.Job()
        ActiveDownloadRegistry.register(21, pauseJob)
        ActiveDownloadRegistry.register(22, cancelJob)

        try {
            controller.pauseDownload(21)
            controller.cancelDownload(22)

            assertTrue(pauseJob.isCancelled)
            assertTrue(cancelJob.isCancelled)
            assertEquals(
                DownloadEntity.STATUS_PAUSED,
                ActiveDownloadRegistry.consumeStopStatus(21)
            )
            assertEquals(
                DownloadEntity.STATUS_CANCELLED,
                ActiveDownloadRegistry.consumeStopStatus(22)
            )
            coVerify(exactly = 0) { repository.pauseIfPending(21) }
            coVerify(exactly = 0) { repository.cancelIfPending(22) }
        } finally {
            ActiveDownloadRegistry.unregister(21, pauseJob)
            ActiveDownloadRegistry.unregister(22, cancelJob)
            controller.close()
        }
    }


    @Test
    fun deleteActiveDownloadWaitsForWorkerCleanupBeforeRemovingRecord() = runTest {
        val repository = mockk<DownloadRepository>()
        val scheduler = DownloadScheduler()
        val settingsStore = createSettingsStore()
        val storage = mockk<DownloadStorage>(relaxed = true)

        coEvery {
            repository.getDownloadsByStatuses(any())
        } returns emptyList()
        coEvery {
            repository.recoverInterruptedDownloads()
        } returns 0
        coEvery { repository.deleteDownload(31) } returns Unit

        val controller = DownloadController(
            repository = repository,
            scheduler = scheduler,
            settingsStore = settingsStore,
            scope = backgroundScope,
            storage = storage
        )
        controller.initialize()

        val cleanupStarted = CompletableDeferred<Unit>()
        val allowWorkerToFinish = CompletableDeferred<Unit>()
        val workerJob = launch {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    cleanupStarted.complete(Unit)
                    allowWorkerToFinish.await()
                }
            }
        }
        ActiveDownloadRegistry.register(31, workerJob)

        try {
            val deleteJob = async { controller.deleteDownload(31) }

            cleanupStarted.await()
            coVerify(exactly = 0) { repository.deleteDownload(31) }

            allowWorkerToFinish.complete(Unit)
            deleteJob.await()

            coVerify(exactly = 1) { repository.deleteDownload(31) }
            io.mockk.verify(exactly = 1) {
                storage.deleteDownloadStagingFiles(31)
            }
        } finally {
            allowWorkerToFinish.complete(Unit)
            workerJob.cancel()
            workerJob.join()
            ActiveDownloadRegistry.unregister(31, workerJob)
            controller.close()
        }
    }


}
