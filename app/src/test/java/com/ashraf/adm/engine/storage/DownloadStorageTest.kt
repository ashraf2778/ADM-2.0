package com.ashraf.adm.engine.storage

import com.ashraf.adm.data.entity.DownloadEntity
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class DownloadStorageTest {

    private lateinit var root: File
    private lateinit var storage: DownloadStorage

    @Before
    fun setUp() {
        root = Files.createTempDirectory("adm-storage-test").toFile()

        val downloads = File(root, "Downloads")
        val staging = File(root, "staging")

        assertTrue(downloads.mkdirs())
        assertTrue(staging.mkdirs())

        storage = DownloadStorage(
            StorageResolver(
                StorageDirectories(downloads, staging)
            )
        )
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun createDownload(
        fileName: String = "file.zip"
    ) = DownloadEntity(
        url = "https://example.com/file.zip",
        fileName = fileName
    )

    @Test
    fun publishCopiesContentAndRemovesStagingFile() {
        val content = "ADM download test content"
        val staging = storage.createStagingFile("part-1.tmp")
        staging.writeText(content)

        val result = storage.publish(
            createDownload(),
            "part-1.tmp"
        )

        assertTrue(result.isFile)
        assertEquals(content, result.readText())
        assertFalse(staging.exists())
    }

    @Test
    fun publishUsesUniqueNameWhenDestinationAlreadyExists() {
        val downloads = File(root, "Downloads")
        val existing = File(downloads, "file.zip")
        existing.writeText("existing content")

        val staging = storage.createStagingFile("part-2.tmp")
        staging.writeText("new content")

        val result = storage.publish(
            createDownload(),
            "part-2.tmp"
        )

        assertEquals("file (1).zip", result.name)
        assertEquals("existing content", existing.readText())
        assertEquals("new content", result.readText())
    }

    @Test
    fun failedPublishKeepsStagingFile() {
        val staging = storage.createStagingFile("part-3.tmp")
        staging.writeText("keep this content")

        val invalidDownload = createDownload().copy(
            destinationType = "UNSUPPORTED"
        )

        try {
            storage.publish(invalidDownload, "part-3.tmp")
            fail("Expected publish to fail")
        } catch (_: java.io.IOException) {
            // Expected
        }

        assertTrue(staging.exists())
        assertEquals("keep this content", staging.readText())
    }

    @Test
    fun appendOutputPreservesExistingPartialData() {
        storage.openStagingOutput("resume.tmp").use {
            it.write("first-".toByteArray())
        }

        storage.openStagingOutput("resume.tmp", append = true).use {
            it.write("second".toByteArray())
        }

        assertEquals(
            "first-second",
            storage.getStagingFile("resume.tmp").readText()
        )
    }

    @Test
    fun cancelledDownloadCleanupRemovesOnlyItsStagingFiles() {
        val part = storage.createStagingFile("adm_42_part_0.tmp")
        part.writeText("partial")
        val merged = storage.createStagingFile("adm_42_merged.tmp")
        merged.writeText("merged")
        val otherDownload = storage.createStagingFile("adm_43_part_0.tmp")
        otherDownload.writeText("keep")
        val published = storage.publish(
            createDownload("published.zip"),
            run {
                val source = storage.createStagingFile("published-source.tmp")
                source.writeText("published")
                source.name
            }
        )

        storage.deleteDownloadStagingFiles(42L)

        assertFalse(part.exists())
        assertFalse(merged.exists())
        assertTrue(otherDownload.exists())
        assertTrue(published.exists())
        assertEquals("published", published.readText())
    }

    @Test
    fun stagingFileNameCannotEscapeStagingDirectory() {
        val staging = storage.createStagingFile("../safe.tmp")

        assertEquals(
            File(root, "staging").canonicalPath,
            staging.parentFile?.canonicalPath
        )
        assertEquals("safe.tmp", staging.name)
    }
}
