package com.ashraf.adm.engine.storage

import com.ashraf.adm.data.entity.DownloadEntity
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DownloadStoragePublicationTest {
    private lateinit var root: File
    private lateinit var downloads: File
    private lateinit var staging: File
    private lateinit var storage: DownloadStorage

    @Before
    fun setUp() {
        root = Files.createTempDirectory("adm-publish-test").toFile()
        downloads = File(root, "Downloads").apply { mkdirs() }
        staging = File(root, "staging").apply { mkdirs() }
        storage = DownloadStorage(
            StorageResolver(StorageDirectories(downloads, staging))
        )
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun publicationReceiptRecoversAfterFinalRename() {
        val payload = "complete-payload".toByteArray()
        storage.createStagingFile("merged.tmp").writeBytes(payload)

        val published = storage.publishIdempotently(
            download(),
            "merged.tmp",
            PUBLICATION_ID
        )

        assertArrayEquals(payload, published.readBytes())
        assertFalse(storage.getStagingFile("merged.tmp").exists())
        assertEquals(published, storage.findPublished(download(), PUBLICATION_ID))

        // Simulates retry after the final file was moved but Room was not updated.
        val retried = storage.publishIdempotently(
            download(),
            "merged.tmp",
            PUBLICATION_ID
        )
        assertEquals(published.canonicalPath, retried.canonicalPath)
        assertEquals(1, visibleDownloadFiles().size)
    }

    @Test
    fun publicationReceiptCanFinishAnInterruptedMove() {
        val payload = "staged-before-rename".toByteArray()
        storage.createStagingFile("merged.tmp").writeBytes(payload)
        val receipt = File(downloads, ".adm-publish-$PUBLICATION_ID.receipt")
        receipt.writeText("result.bin\n${payload.size}\n${sha256(payload)}\n")

        val published = storage.publishIdempotently(
            download(),
            "merged.tmp",
            PUBLICATION_ID
        )

        assertEquals("result.bin", published.name)
        assertArrayEquals(payload, published.readBytes())
        assertTrue(receipt.isFile)
    }

    @Test
    fun staleReceiptCannotHideDifferentStagedContent() {
        val firstPayload = "first-version".toByteArray()
        storage.createStagingFile("first.tmp").writeBytes(firstPayload)
        val published = storage.publishIdempotently(
            download(),
            "first.tmp",
            PUBLICATION_ID
        )

        storage.createStagingFile("retry.tmp").writeBytes("different-version".toByteArray())
        assertThrows(IOException::class.java) {
            storage.publishIdempotently(download(), "retry.tmp", PUBLICATION_ID)
        }
        assertArrayEquals(firstPayload, published.readBytes())
        assertEquals(1, visibleDownloadFiles().size)
    }

    @Test
    fun missingPublishedFileInvalidatesReceiptForFreshRetry() {
        val oldPayload = "old".toByteArray()
        storage.createStagingFile("first.tmp").writeBytes(oldPayload)
        val oldFile = storage.publishIdempotently(
            download(),
            "first.tmp",
            PUBLICATION_ID
        )
        assertTrue(oldFile.delete())

        assertNull(storage.findPublished(download(), PUBLICATION_ID))
        val newPayload = "new-content".toByteArray()
        storage.createStagingFile("retry.tmp").writeBytes(newPayload)
        val newFile = storage.publishIdempotently(
            download(),
            "retry.tmp",
            PUBLICATION_ID
        )

        assertArrayEquals(newPayload, newFile.readBytes())
        assertNotNull(storage.findPublished(download(), PUBLICATION_ID))
    }

    private fun download() = DownloadEntity(
        id = PUBLICATION_ID,
        url = "https://example.test/file.bin",
        fileName = "result.bin"
    )

    private fun visibleDownloadFiles(): List<File> =
        downloads.listFiles().orEmpty().filter {
            it.isFile && !it.name.startsWith(".adm-")
        }

    private fun sha256(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val PUBLICATION_ID = 73L
    }
}
