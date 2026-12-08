package com.ashraf.adm.scheduler

import com.ashraf.adm.data.settings.DownloadSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DownloadSchedulerTest {

    @Test
    fun defaultLimitAllowsOnlyThreeActiveDownloads() = runBlocking {
        val scheduler = DownloadScheduler()

        scheduler.enqueue(1)
        scheduler.enqueue(2)
        scheduler.enqueue(3)
        scheduler.enqueue(4)

        assertEquals(1L, scheduler.acquireNext())
        assertEquals(2L, scheduler.acquireNext())
        assertEquals(3L, scheduler.acquireNext())
        assertNull(scheduler.acquireNext())

        scheduler.complete(2)

        assertEquals(4L, scheduler.acquireNext())
        assertEquals(3, scheduler.getActiveCount())
    }

    @Test
    fun downloadsAreAcquiredInFifoOrder() = runBlocking {
        val scheduler = DownloadScheduler()

        scheduler.enqueue(10)
        scheduler.enqueue(20)
        scheduler.enqueue(30)

        assertEquals(10L, scheduler.acquireNext())
        assertEquals(20L, scheduler.acquireNext())
        assertEquals(30L, scheduler.acquireNext())
    }

    @Test
    fun duplicateDownloadsAreRejected() = runBlocking {
        val scheduler = DownloadScheduler()

        assertTrue(scheduler.enqueue(100))
        assertFalse(scheduler.enqueue(100))

        assertEquals(100L, scheduler.acquireNext())
        assertFalse(scheduler.enqueue(100))
    }

    @Test
    fun updatedSettingsChangeConcurrentLimit() = runBlocking {
        val scheduler = DownloadScheduler(
            DownloadSettings(maxConcurrentDownloads = 1)
        )

        scheduler.enqueue(1)
        scheduler.enqueue(2)

        assertEquals(1L, scheduler.acquireNext())
        assertNull(scheduler.acquireNext())

        scheduler.complete(1)

        scheduler.updateSettings(
            DownloadSettings(maxConcurrentDownloads = 2)
        )

        assertEquals(2L, scheduler.acquireNext())
    }
}
