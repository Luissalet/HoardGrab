package com.luissalet.hoardgrab

import java.io.File
import java.io.RandomAccessFile

/**
 * X writes its GIF clips with a non-zero flags field in the `ctts` box. Android's MP4 reader
 * rejects such a file outright (no duration, no picture), so the gallery shows a broken
 * 0-second video. Clearing those three bytes makes it a normal clip.
 */
object Mp4Fix {
    private val PATH = listOf("moov", "trak", "mdia", "minf", "stbl")

    /** True when the file needed the repair and got it. */
    fun clearCttsFlags(file: File): Boolean = runCatching {
        RandomAccessFile(file, "rw").use { walk(it, 0, it.length(), 0) }
    }.getOrDefault(false)

    private fun walk(raf: RandomAccessFile, start: Long, end: Long, depth: Int): Boolean {
        var pos = start
        var fixed = false
        val name = ByteArray(4)
        while (pos + 8 <= end) {
            raf.seek(pos)
            val size32 = raf.readInt().toLong() and 0xFFFFFFFFL
            raf.readFully(name)
            val type = String(name, Charsets.US_ASCII)
            var header = 8L
            var size = size32
            if (size32 == 1L) {
                size = raf.readLong()
                header = 16L
            } else if (size32 == 0L) {
                size = end - pos
            }
            if (size < header || pos + size > end) break
            if (depth == PATH.size && type == "ctts" && size >= header + 4) {
                raf.seek(pos + header)
                val versionAndFlags = raf.readInt()
                if (versionAndFlags and 0x00FFFFFF != 0) {
                    raf.seek(pos + header)
                    raf.writeInt(versionAndFlags and 0x00FFFFFF.inv())
                    fixed = true
                }
            } else if (depth < PATH.size && type == PATH[depth]) {
                if (walk(raf, pos + header, pos + size, depth + 1)) fixed = true
            }
            pos += size
        }
        return fixed
    }
}
