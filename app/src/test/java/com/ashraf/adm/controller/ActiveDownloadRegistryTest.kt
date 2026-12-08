package com.ashraf.adm.controller

import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test

class ActiveDownloadRegistryTest {

    @Test
    fun requestStopReturnsActiveJobAndStoresRequestedStatus() {
        val id = 91001L
        val job = Job()
        try {
            ActiveDownloadRegistry.register(id, job)

            assertSame(job, ActiveDownloadRegistry.requestStop(id, "PAUSED"))
            assertEquals("PAUSED", ActiveDownloadRegistry.consumeStopStatus(id))
            assertNull(ActiveDownloadRegistry.consumeStopStatus(id))
        } finally {
            ActiveDownloadRegistry.unregister(id, job)
            job.cancel()
        }
    }

    @Test
    fun requestStopDoesNotStoreReasonWhenNoActiveJobExists() {
        val id = 91002L
        assertNull(ActiveDownloadRegistry.requestStop(id, "CANCELLED"))
        assertNull(ActiveDownloadRegistry.consumeStopStatus(id))
    }

    @Test
    fun unregisteringOldJobDoesNotRemoveReplacementJob() {
        val id = 91003L
        val oldJob = Job()
        val newJob = Job()
        try {
            ActiveDownloadRegistry.register(id, oldJob)
            ActiveDownloadRegistry.register(id, newJob)

            ActiveDownloadRegistry.unregister(id, oldJob)

            assertSame(newJob, ActiveDownloadRegistry.requestStop(id, "CANCELLED"))
            assertEquals("CANCELLED", ActiveDownloadRegistry.consumeStopStatus(id))
        } finally {
            ActiveDownloadRegistry.unregister(id, oldJob)
            ActiveDownloadRegistry.unregister(id, newJob)
            oldJob.cancel()
            newJob.cancel()
        }
    }

    @Test
    fun unregisterClearsPendingStopReasonForThatJob() {
        val id = 91004L
        val job = Job()
        try {
            ActiveDownloadRegistry.register(id, job)
            assertSame(job, ActiveDownloadRegistry.requestStop(id, "CANCELLED"))

            ActiveDownloadRegistry.unregister(id, job)

            assertNull(ActiveDownloadRegistry.consumeStopStatus(id))
            assertNull(ActiveDownloadRegistry.requestStop(id, "PAUSED"))
        } finally {
            ActiveDownloadRegistry.unregister(id, job)
            job.cancel()
        }
    }

    @Test
    fun registerIfActiveIgnoresAlreadyCompletedJob() {
        val id = 91005L
        val job = Job()
        job.complete()

        ActiveDownloadRegistry.registerIfActive(id, job)

        assertNull(ActiveDownloadRegistry.requestStop(id, "PAUSED"))
        assertNull(ActiveDownloadRegistry.consumeStopStatus(id))
    }
}
