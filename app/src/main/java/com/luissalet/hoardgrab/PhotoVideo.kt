package com.luissalet.hoardgrab

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.min

/** Photos shown one after another over the post's song, as a video any gallery plays. */
object PhotoVideo {
    private const val FPS = 5
    private const val MAX_WIDTH = 1080

    private class Sample(val data: ByteArray, val flags: Int)

    fun make(images: List<File>, audio: File, startMs: Long, durationMs: Long, out: File): Boolean = try {
        build(images, audio, startMs, durationMs, out)
    } catch (e: Exception) {
        out.delete()
        false
    }

    private fun load(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_WIDTH) sample *= 2
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun build(images: List<File>, audio: File, startMs: Long, durationMs: Long, out: File): Boolean {
        val bitmaps = images.mapNotNull { load(it) }
        if (bitmaps.isEmpty()) return false

        val extractor = MediaExtractor()
        extractor.setDataSource(audio.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
        } ?: run {
            extractor.release()
            return false
        }
        val audioFormat = extractor.getTrackFormat(track)
        val audioUs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) audioFormat.getLong(MediaFormat.KEY_DURATION) else 0L
        var startUs = startMs.coerceAtLeast(0) * 1000
        if (audioUs > 0 && startUs > audioUs - 1_000_000) startUs = 0
        val availableUs = if (audioUs > 0) audioUs - startUs else 0L
        var totalUs = if (durationMs > 0) durationMs * 1000 else if (availableUs > 0) availableUs else 30_000_000L
        if (availableUs > 0) totalUs = min(totalUs, availableUs)
        totalUs = totalUs.coerceIn(3_000_000L, 90_000_000L)

        var w = bitmaps.first().width
        var h = bitmaps.first().height
        if (w > MAX_WIDTH) {
            h = h * MAX_WIDTH / w
            w = MAX_WIDTH
        }
        w -= w % 2
        h -= h % 2

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 2_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = encoder.createInputSurface()
        encoder.start()

        val frames = ceil(totalUs / 1_000_000.0 * FPS).toInt().coerceAtLeast(FPS)
        val perImage = ceil(frames.toDouble() / bitmaps.size).toInt().coerceAtLeast(1)
        val samples = ArrayList<Sample>()
        var videoFormat: MediaFormat? = null
        val info = MediaCodec.BufferInfo()
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

        fun drain(end: Boolean) {
            var idle = 0
            while (true) {
                val i = encoder.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                when {
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> videoFormat = encoder.outputFormat
                    i == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end || ++idle > 1000) return
                    i >= 0 -> {
                        val buf = encoder.getOutputBuffer(i)
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buf != null && info.size > 0 && !config) {
                            val bytes = ByteArray(info.size)
                            buf.position(info.offset)
                            buf.get(bytes)
                            samples += Sample(bytes, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                        }
                        encoder.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        try {
            for (f in 0 until frames) {
                val bmp = bitmaps[min(bitmaps.size - 1, f / perImage)]
                val canvas = surface.lockHardwareCanvas()
                try {
                    canvas.drawColor(Color.BLACK)
                    val scale = min(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
                    val dw = bmp.width * scale
                    val dh = bmp.height * scale
                    canvas.drawBitmap(bmp, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), paint)
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                drain(false)
            }
            encoder.signalEndOfInputStream()
            drain(true)
        } finally {
            runCatching { encoder.stop() }
            encoder.release()
            surface.release()
            bitmaps.forEach { it.recycle() }
        }
        val vFormat = videoFormat
        if (samples.isEmpty() || vFormat == null) {
            extractor.release()
            return false
        }

        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val vTrack = muxer.addTrack(vFormat)
            val aTrack = muxer.addTrack(audioFormat)
            muxer.start()

            // The encoder stamps frames with the clock; spread them evenly over the song instead.
            val stepUs = totalUs / samples.size
            samples.forEachIndexed { n, s ->
                info.set(0, s.data.size, n * stepUs, s.flags)
                muxer.writeSampleData(vTrack, ByteBuffer.wrap(s.data), info)
            }

            extractor.selectTrack(track)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val buffer = ByteBuffer.allocate(1 shl 20)
            var firstUs = -1L
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                if (firstUs < 0) firstUs = extractor.sampleTime
                val pts = extractor.sampleTime - firstUs
                if (pts > totalUs) break
                val key = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, size, pts.coerceAtLeast(0), key)
                muxer.writeSampleData(aTrack, buffer, info)
                extractor.advance()
            }
            muxer.stop()
        } finally {
            runCatching { muxer.release() }
            extractor.release()
        }
        return out.length() > 0
    }
}
