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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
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
        } returns listOf(queued, downloading)

        coEvery {
            repository.updateStatus(any(), any())
        } returns Unit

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
            repository.updateStatus(
                2,
                DownloadEntity.STATUS_QUEUED
            )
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
        coEvery { repository.getDownload(7) } returns paused
        coEvery {
            repository.updateDownload(any())
        } returns Unit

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
            repository.updateDownload(
                match {
                    it.id == 7L &&
                    it.status == DownloadEntity.STATUS_QUEUED &&
                    it.errorMessage == null
                }
            )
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
        coEvery { repository.getDownload(8) } returns failed
        coEvery {
            repository.updateDownload(any())
        } returns Unit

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
            repository.updateDownload(
                match {
                    it.id == 8L &&
                    it.status == DownloadEntity.STATUS_QUEUED &&
                    it.errorMessage == null
                }
            )
        }

        controller.close()
    }
}
