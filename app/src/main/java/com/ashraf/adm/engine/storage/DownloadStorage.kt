package com.ashraf.adm.engine.storage

import com.ashraf.adm.data.entity.DownloadEntity
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class DownloadStorage(
    private val resolver: StorageResolver
) {
    companion object {
        private const val MAX_SEGMENTS = 16
    }
    fun createStagingFile(fileName: String): File {
        val file = resolver.resolveStagingFile(fileName)
        if (file.exists()) {
            throw IOException("Staging file already exists: ${file.name}")
        }
        if (!file.createNewFile()) {
            throw IOException("Unable to create staging file: ${file.name}")
        }
        return file
    }

    fun getStagingFile(fileName: String): File =
        resolver.resolveStagingFile(fileName)

    /**
     * Removes only this download's private staging files. Published files and
     * publication receipts are deliberately outside this cleanup scope.
     */
    fun deleteDownloadStagingFiles(downloadId: Long) {
        require(downloadId > 0L) { "Download ID must be positive" }
        for (partIndex in 0 until MAX_SEGMENTS) {
            getStagingFile("adm_${downloadId}_part_${partIndex}.tmp").delete()
        }
        getStagingFile("adm_${downloadId}_merged.tmp").delete()
    }

    fun openStagingOutput(
        fileName: String,
        append: Boolean = false
    ): FileOutputStream {
        val file = getStagingFile(fileName)
        if (!file.exists() && !file.createNewFile()) {
            throw IOException("Unable to create staging file: ${file.name}")
        }
        return FileOutputStream(file, append)
    }

    fun publish(download: DownloadEntity, stagingFileName: String): File =
        publishInternal(download, stagingFileName, publicationId = null)

    /**
     * Returns a previously published file for this download ID when its receipt
     * and SHA-256 match. A missing target invalidates the stale receipt so a
     * deliberate retry can publish a fresh result.
     */
    fun findPublished(download: DownloadEntity, publicationId: Long): File? {
        require(publicationId > 0L) { "Publication ID must be positive" }
        val requested = resolver.resolveDestination(download)
        val parent = requested.parentFile
            ?: throw IOException("Invalid destination directory")
        val receipt = File(parent, ".adm-publish-$publicationId.receipt")
        if (!receipt.isFile) return null

        val record = readReceipt(receipt)
        validateReceiptFileName(record.fileName)
        val published = File(parent, record.fileName)
        if (!published.exists()) {
            receipt.delete()
            return null
        }
        if (!published.isFile || published.length() != record.length ||
            sha256(published) != record.sha256
        ) {
            throw IOException("Previously published file no longer matches its receipt")
        }
        return published
    }

    /**
     * Crash-safe, repeatable publication for a single download ID. A durable receipt
     * is written before the final rename. If the process dies after the rename but
     * before Room is updated, the next attempt returns the already-published file.
     */
    fun publishIdempotently(
        download: DownloadEntity,
        stagingFileName: String,
        publicationId: Long
    ): File {
        require(publicationId > 0L) { "Publication ID must be positive" }
        return publishInternal(download, stagingFileName, publicationId)
    }

    private fun publishInternal(
        download: DownloadEntity,
        stagingFileName: String,
        publicationId: Long?
    ): File {
        val source = getStagingFile(stagingFileName)
        val requested = resolver.resolveDestination(download)
        val parent = requested.parentFile
            ?: throw IOException("Invalid destination directory")
        if (!parent.isDirectory || !parent.canWrite()) {
            throw IOException("Destination directory is not writable")
        }

        val receipt = publicationId?.let {
            File(parent, ".adm-publish-$it.receipt")
        }
        val existingReceipt = receipt?.takeIf { it.isFile }
        if (existingReceipt != null) {
            val record = readReceipt(existingReceipt)
            validateReceiptFileName(record.fileName)
            val published = File(parent, record.fileName)
            if (published.isFile &&
                published.length() == record.length &&
                sha256(published) == record.sha256
            ) {
                // Do not silently discard a different new staging payload for
                // the same download ID; that would hide a stale receipt conflict.
                if (source.isFile &&
                    (source.length() != record.length || sha256(source) != record.sha256)
                ) {
                    throw IOException("Publication receipt conflicts with staged content")
                }
                source.delete()
                return published
            }
            if (!source.isFile || source.length() != record.length || sha256(source) != record.sha256) {
                throw IOException("Cannot recover interrupted publication: staging file changed")
            }
            // The reserved name may have been occupied by another process after
            // the receipt was written. Preserve that file and reserve a new name.
            val replacement = if (published.exists()) {
                chooseAvailableDestination(requested)
            } else {
                published
            }
            val replacementRecord = PublishReceipt(
                replacement.name,
                record.length,
                record.sha256
            )
            writeReceiptAtomically(existingReceipt, replacementRecord)
            return copyAndMove(source, replacement, replacementRecord)
        }

        if (!source.isFile || !source.canRead()) {
            throw IOException("Staging file is missing or unreadable")
        }

        val length = source.length()
        val digest = sha256(source)
        val target = chooseAvailableDestination(requested)
        val record = PublishReceipt(target.name, length, digest)

        if (receipt != null) {
            writeReceiptAtomically(receipt, record)
        }

        return copyAndMove(source, target, record)
    }

    private fun copyAndMove(
        source: File,
        destination: File,
        record: PublishReceipt
    ): File {
        val parent = destination.parentFile
            ?: throw IOException("Invalid destination directory")
        val publishingFile = File.createTempFile(".adm-publish-", ".tmp", parent)
        try {
            FileInputStream(source).use { input ->
                FileOutputStream(publishingFile).use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }

            if (publishingFile.length() != record.length || sha256(publishingFile) != record.sha256) {
                throw IOException("Staged file changed while being published")
            }

            try {
                Files.move(publishingFile.toPath(), destination.toPath())
            } catch (exists: java.nio.file.FileAlreadyExistsException) {
                // A concurrent external writer occupied the reserved name. Do not
                // overwrite it; fail safely so the next explicit attempt can retry.
                throw IOException("Destination appeared during publication", exists)
            }
            source.delete()
            return destination
        } finally {
            if (publishingFile.exists()) publishingFile.delete()
        }
    }

    private fun chooseAvailableDestination(requested: File): File {
        val parent = requested.parentFile
            ?: throw IOException("Invalid destination directory")
        val name = requested.nameWithoutExtension
        val extension = requested.extension.takeIf { it.isNotEmpty() }
            ?.let { ".$it" }.orEmpty()
        var index = 0
        while (index <= 10000) {
            val candidate = if (index == 0) requested else {
                File(parent, "$name ($index)$extension")
            }
            if (!candidate.exists()) return candidate
            index++
        }
        throw IOException("Unable to create a unique destination filename")
    }

    private fun writeReceiptAtomically(file: File, record: PublishReceipt) {
        val parent = file.parentFile ?: throw IOException("Invalid receipt directory")
        val temporary = File.createTempFile(".adm-receipt-", ".tmp", parent)
        try {
            FileOutputStream(temporary).use { output ->
                output.write(
                    "${record.fileName}\n${record.length}\n${record.sha256}\n"
                        .toByteArray(Charsets.UTF_8)
                )
                output.fd.sync()
            }
            try {
                Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun validateReceiptFileName(fileName: String) {
        if (fileName.isBlank() || File(fileName).name != fileName ||
            fileName == "." || fileName == ".." || fileName.contains('\\')
        ) {
            throw IOException("Invalid publication receipt filename")
        }
    }

    private fun readReceipt(file: File): PublishReceipt {
        val lines = file.readLines(Charsets.UTF_8)
        if (lines.size < 3) throw IOException("Invalid publication receipt")
        val length = lines[1].toLongOrNull()
            ?: throw IOException("Invalid publication receipt length")
        if (length < 0L || lines[0].isBlank() || !lines[2].matches(Regex("[a-fA-F0-9]{64}"))) {
            throw IOException("Invalid publication receipt data")
        }
        return PublishReceipt(lines[0], length, lines[2])
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private data class PublishReceipt(
        val fileName: String,
        val length: Long,
        val sha256: String
    )
}
