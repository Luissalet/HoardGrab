package com.luissalet.hoardgrab

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Log
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * X serves GIFs as silent clips. This turns one back into a real GIF that loops, with the
 * phone's own decoder and a palette built from the clip.
 */
object GifMaker {
    private const val MAX_WIDTH = 480
    private const val MAX_FRAMES = 240
    private const val MAX_FPS = 20.0
    private const val TRANSPARENT = 255
    private const val RUN = 8

    /** Null when the file is not a silent clip the phone can read; the clip is then kept as it is. */
    fun fromVideo(video: File): File? {
        val out = File(video.parentFile, video.nameWithoutExtension + ".gif")
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(video.absolutePath)
            if (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes") return null
            val count = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
            val durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (count < 1 || durationMs <= 0) {
                Log.w("HoardGrab", "gif: unreadable clip (frames=$count, ms=$durationMs)")
                return null
            }
            val fps = count * 1000.0 / durationMs
            val step = max(1, max(ceil(fps / MAX_FPS).toInt(), ceil(count.toDouble() / MAX_FRAMES).toInt()))
            val delay = max(2, (100.0 * step / fps).roundToInt())

            val first = frame(r, 0) ?: return null
            var w = first.width
            var h = first.height
            if (w > MAX_WIDTH) {
                h = max(1, h * MAX_WIDTH / w)
                w = MAX_WIDTH
            }
            first.recycle()

            // First pass: which colours the whole clip uses.
            val histogram = IntArray(32768)
            val pixels = IntArray(w * h)
            each(r, count, step, w, h, pixels) { for (p in pixels) histogram[rgb15(p)]++ }
            val palette = medianCut(histogram, TRANSPARENT)
            val nearest = IntArray(32768) { -1 }

            // Second pass: write each frame, leaving untouched pixels transparent.
            BufferedOutputStream(out.outputStream()).use { os ->
                header(os, w, h, palette)
                val previous = IntArray(w * h) { -1 }
                val indexed = ByteArray(w * h)
                var written = 0
                each(r, count, step, w, h, pixels) {
                    for (k in pixels.indices) {
                        val c = rgb15(pixels[k])
                        if (c == previous[k]) {
                            indexed[k] = TRANSPARENT.toByte()
                        } else {
                            var idx = nearest[c]
                            if (idx < 0) {
                                idx = closest(palette, c)
                                nearest[c] = idx
                            }
                            indexed[k] = idx.toByte()
                            previous[k] = c
                        }
                    }
                    frame(os, w, h, delay, indexed)
                    written++
                }
                os.write(0x3B)
                if (written == 0) error("no frames")
            }
            out.takeIf { it.length() > 0 }
        } catch (e: Exception) {
            Log.w("HoardGrab", "gif: ${e.javaClass.simpleName}: ${e.message}")
            out.delete()
            null
        } finally {
            runCatching { r.release() }
        }
    }

    private fun frame(r: MediaMetadataRetriever, index: Int): Bitmap? = runCatching {
        r.getFrameAtIndex(index, MediaMetadataRetriever.BitmapParams().apply { preferredConfig = Bitmap.Config.ARGB_8888 })
    }.getOrNull()

    /** Walks the clip in runs of consecutive frames (one seek per run) and hands over every [step]th. */
    private fun each(r: MediaMetadataRetriever, count: Int, step: Int, w: Int, h: Int, into: IntArray, use: () -> Unit) {
        val params = MediaMetadataRetriever.BitmapParams().apply { preferredConfig = Bitmap.Config.ARGB_8888 }
        var start = 0
        while (start < count) {
            val n = minOf(RUN, count - start)
            val run = runCatching { r.getFramesAtIndex(start, n, params) }.getOrNull().orEmpty()
            run.forEachIndexed { j, raw ->
                if ((start + j) % step == 0) {
                    copy(raw, w, h, into)
                    use()
                }
                raw.recycle()
            }
            start += n
        }
    }

    private fun copy(raw: Bitmap, w: Int, h: Int, into: IntArray) {
        val scaled = if (raw.width != w || raw.height != h) Bitmap.createScaledBitmap(raw, w, h, true) else raw
        val soft = if (scaled.config != Bitmap.Config.ARGB_8888) scaled.copy(Bitmap.Config.ARGB_8888, false) else scaled
        soft.getPixels(into, 0, w, 0, 0, w, h)
        if (soft !== scaled) soft.recycle()
        if (scaled !== raw) scaled.recycle()
    }

    private fun rgb15(argb: Int): Int =
        ((argb shr 19) and 0x1F shl 10) or ((argb shr 11) and 0x1F shl 5) or ((argb shr 3) and 0x1F)

    private fun r5(c: Int) = (c shr 10) and 0x1F
    private fun g5(c: Int) = (c shr 5) and 0x1F
    private fun b5(c: Int) = c and 0x1F

    private fun closest(palette: IntArray, c: Int): Int {
        val r = r5(c)
        val g = g5(c)
        val b = b5(c)
        var best = 0
        var bestD = Int.MAX_VALUE
        for (i in palette.indices) {
            val p = palette[i]
            val dr = r - r5(p)
            val dg = g - g5(p)
            val db = b - b5(p)
            val d = dr * dr * 2 + dg * dg * 4 + db * db
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        return best
    }

    /** Median cut over the 15-bit colours in use; returns up to [size] colours, still in 15 bits. */
    private fun medianCut(histogram: IntArray, size: Int): IntArray {
        val colours = (0 until 32768).filter { histogram[it] > 0 }.toIntArray()
        if (colours.isEmpty()) return intArrayOf(0)

        class Box(val from: Int, val to: Int) {
            var axis = 0
            var range = 0
            var weight = 0L

            init {
                var rMin = 31; var rMax = 0; var gMin = 31; var gMax = 0; var bMin = 31; var bMax = 0
                for (i in from until to) {
                    val c = colours[i]
                    weight += histogram[c]
                    rMin = minOf(rMin, r5(c)); rMax = maxOf(rMax, r5(c))
                    gMin = minOf(gMin, g5(c)); gMax = maxOf(gMax, g5(c))
                    bMin = minOf(bMin, b5(c)); bMax = maxOf(bMax, b5(c))
                }
                val rr = rMax - rMin
                val gr = gMax - gMin
                val br = bMax - bMin
                range = maxOf(rr, gr, br)
                axis = if (range == gr) 1 else if (range == rr) 0 else 2
            }
        }

        fun channel(c: Int, axis: Int) = if (axis == 0) r5(c) else if (axis == 1) g5(c) else b5(c)

        val boxes = mutableListOf(Box(0, colours.size))
        while (boxes.size < size) {
            val box = boxes.filter { it.to - it.from > 1 }.maxByOrNull { it.range.toLong() * 1_000_000_000L + it.weight } ?: break
            val axis = box.axis
            val part = colours.copyOfRange(box.from, box.to).sortedBy { channel(it, axis) }
            for (i in part.indices) colours[box.from + i] = part[i]
            var acc = 0L
            var cut = box.from + 1
            for (i in box.from until box.to - 1) {
                acc += histogram[colours[i]]
                cut = i + 1
                if (acc * 2 >= box.weight) break
            }
            boxes.remove(box)
            boxes += Box(box.from, cut)
            boxes += Box(cut, box.to)
        }
        return IntArray(boxes.size) { n ->
            val box = boxes[n]
            var r = 0L; var g = 0L; var b = 0L; var total = 0L
            for (i in box.from until box.to) {
                val c = colours[i]
                val weight = histogram[c].toLong()
                r += r5(c) * weight; g += g5(c) * weight; b += b5(c) * weight; total += weight
            }
            if (total == 0L) 0 else (((r / total).toInt() shl 10) or ((g / total).toInt() shl 5) or (b / total).toInt())
        }
    }

    private fun short(os: OutputStream, v: Int) {
        os.write(v and 0xFF)
        os.write((v shr 8) and 0xFF)
    }

    private fun header(os: OutputStream, w: Int, h: Int, palette: IntArray) {
        os.write("GIF89a".toByteArray(Charsets.US_ASCII))
        short(os, w)
        short(os, h)
        os.write(0xF7) // global colour table, 256 entries
        os.write(0)
        os.write(0)
        for (i in 0 until 256) {
            val c = if (i < palette.size) palette[i] else 0
            os.write((r5(c) * 255 + 15) / 31)
            os.write((g5(c) * 255 + 15) / 31)
            os.write((b5(c) * 255 + 15) / 31)
        }
        os.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
        os.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        os.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00)) // loop forever
    }

    private fun frame(os: OutputStream, w: Int, h: Int, delay: Int, indexed: ByteArray) {
        os.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x05)) // keep the previous frame, transparency on
        short(os, delay)
        os.write(TRANSPARENT)
        os.write(0)
        os.write(0x2C)
        short(os, 0)
        short(os, 0)
        short(os, w)
        short(os, h)
        os.write(0)
        os.write(8)
        Lzw(os).encode(indexed)
        os.write(0)
    }

    /** The GIF flavour of LZW, 8-bit symbols, variable code width up to 12 bits. */
    private class Lzw(private val os: OutputStream) {
        private val block = ByteArray(255)
        private var blockLen = 0
        private var bits = 0
        private var bitCount = 0
        private var nBits = 9
        private var maxCode = 511
        private var free = 258
        private var clearFlag = false
        private val keys = IntArray(HASH) { -1 }
        private val codes = IntArray(HASH)

        fun encode(data: ByteArray) {
            emit(256)
            if (data.isEmpty()) {
                emit(257)
                flush()
                return
            }
            var prefix = data[0].toInt() and 0xFF
            for (i in 1 until data.size) {
                val c = data[i].toInt() and 0xFF
                val key = (prefix shl 8) or c
                var slot = ((c shl 4) xor prefix) % HASH
                var found = -1
                while (keys[slot] != -1) {
                    if (keys[slot] == key) {
                        found = codes[slot]
                        break
                    }
                    slot++
                    if (slot == HASH) slot = 0
                }
                if (found >= 0) {
                    prefix = found
                    continue
                }
                emit(prefix)
                prefix = c
                if (free < 4096) {
                    keys[slot] = key
                    codes[slot] = free++
                } else {
                    keys.fill(-1)
                    free = 258
                    clearFlag = true
                    emit(256)
                }
            }
            emit(prefix)
            emit(257)
            flush()
        }

        private fun emit(code: Int) {
            bits = bits or (code shl bitCount)
            bitCount += nBits
            while (bitCount >= 8) {
                put(bits and 0xFF)
                bits = bits ushr 8
                bitCount -= 8
            }
            if (free > maxCode || clearFlag) {
                if (clearFlag) {
                    nBits = 9
                    maxCode = 511
                    clearFlag = false
                } else {
                    nBits++
                    maxCode = if (nBits == 12) 4096 else (1 shl nBits) - 1
                }
            }
        }

        private fun put(b: Int) {
            block[blockLen++] = b.toByte()
            if (blockLen == 255) writeBlock()
        }

        private fun writeBlock() {
            if (blockLen == 0) return
            os.write(blockLen)
            os.write(block, 0, blockLen)
            blockLen = 0
        }

        private fun flush() {
            if (bitCount > 0) put(bits and 0xFF)
            bits = 0
            bitCount = 0
            writeBlock()
        }

        private companion object {
            const val HASH = 9973
        }
    }
}
