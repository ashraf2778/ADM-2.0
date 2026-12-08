package com.ashraf.adm.engine.segment

import java.io.IOException

data class ByteRange(
    val partIndex: Int,
    val startByte: Long,
    val endByte: Long
) {
    val length: Long
        get() = endByte - startByte + 1
}

object SegmentPlanner {

    fun create(
        totalBytes: Long,
        supportsRange: Boolean,
        requestedConnections: Int
    ): List<ByteRange> {
        require(requestedConnections in 1..16) {
            "Connections must be between 1 and 16"
        }

        if (totalBytes < 0L) {
            if (totalBytes != -1L) {
                throw IOException("Invalid resource size")
            }

            return listOf(
                ByteRange(
                    partIndex = 0,
                    startByte = 0L,
                    endByte = -1L
                )
            )
        }

        if (totalBytes == 0L) {
            return emptyList()
        }

        val count = if (supportsRange) {
            minOf(requestedConnections.toLong(), totalBytes).toInt()
        } else {
            1
        }

        val baseSize = totalBytes / count
        val remainder = totalBytes % count

        val ranges = ArrayList<ByteRange>(count)
        var start = 0L

        repeat(count) { index ->
            val length = baseSize +
                if (index.toLong() < remainder) 1L else 0L

            val end = start + length - 1L

            ranges.add(
                ByteRange(
                    partIndex = index,
                    startByte = start,
                    endByte = end
                )
            )

            start = end + 1L
        }

        return ranges
    }
}
