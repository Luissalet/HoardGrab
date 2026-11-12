package com.luissalet.hoardgrab

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MediaTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun workDir(name: String) = File(inst.targetContext.cacheDir, name).apply {
        deleteRecursively()
        mkdirs()
    }

    private fun asset(name: String, to: File): File {
        inst.context.assets.open(name).use { input -> to.outputStream().use { input.copyTo(it) } }
        return to
    }

    @Test
    fun silentClipBecomesALoopingGif() {
        val dir = workDir("giftest")
        val clip = asset("clip.mp4", File(dir, "clip.mp4"))
        val gif = GifMaker.fromVideo(clip)
        assertNotNull(gif)
        assertEquals("GIF89a", gif!!.readBytes().copyOfRange(0, 6).toString(Charsets.US_ASCII))
        val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(gif))
        assertTrue("decodes as an animation", drawable is AnimatedImageDrawable)
        assertEquals(320, drawable.intrinsicWidth)
        assertEquals(240, drawable.intrinsicHeight)
    }

    /** The defect X's GIF clips carry: flags set in the ctts box, which the phone's reader rejects. */
    @Test
    fun clipWithBadCttsFlagsIsRepaired() {
        val dir = workDir("fixtest")
        val clip = asset("clip.mp4", File(dir, "clip.mp4"))
        val bytes = clip.readBytes()
        val at = String(bytes, Charsets.ISO_8859_1).indexOf("ctts")
        assertTrue("the sample clip has a ctts box", at > 0)
        bytes[at + 7] = 1
        clip.writeBytes(bytes)
        assertEquals("unreadable before the repair", null, GifMaker.fromVideo(clip))
        assertTrue(Mp4Fix.clearCttsFlags(clip))
        assertTrue("nothing left to repair", !Mp4Fix.clearCttsFlags(clip))
        assertNotNull(GifMaker.fromVideo(clip))
    }

    @Test
    fun clipWithSoundStaysAVideo() {
        val dir = workDir("giftest2")
        val made = workDir("giftest2src")
        val audio = asset("tone.m4a", File(made, "tone.tmp"))
        val photo = File(made, "p.jpg").also { f ->
            Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
                .let { b -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        }
        val video = File(dir, "withsound.mp4")
        assertTrue(PhotoVideo.make(listOf(photo), audio, 0, 3000, video))
        assertEquals(null, GifMaker.fromVideo(video))
    }

    @Test
    fun photosOverTheSong() {
        val dir = workDir("pvtest")
        val audio = asset("tone.m4a", File(dir, "tone.tmp"))
        val photos = listOf(Color.RED, Color.BLUE).mapIndexed { n, colour ->
            File(dir, "p$n.jpg").also { f ->
                Bitmap.createBitmap(1440, 1800, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
                    .let { b -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
            }
        }
        val out = File(dir, "out.mp4")
        assertTrue(PhotoVideo.make(photos, audio, 1000, 4000, out))

        val ex = MediaExtractor().apply { setDataSource(out.absolutePath) }
        val formats = (0 until ex.trackCount).map { ex.getTrackFormat(it) }
        val video = formats.first { it.getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
        val sound = formats.first { it.getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        assertEquals(1080, video.getInteger(MediaFormat.KEY_WIDTH))
        assertEquals(1350, video.getInteger(MediaFormat.KEY_HEIGHT))
        val videoSeconds = video.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
        val soundSeconds = sound.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
        assertTrue("video lasts $videoSeconds s", videoSeconds in 3.5..4.5)
        assertTrue("sound lasts $soundSeconds s", soundSeconds in 3.5..4.5)
        ex.release()
    }

    @Test
    fun shortCodesMapToMediaIds() {
        assertEquals("3218486826296471379", InstaPhotos.mediaId("CyqXLdbrO9T"))
        assertEquals("CyqXLdbrO9T", InstaPhotos.shortcode("https://www.instagram.com/p/CyqXLdbrO9T/?img_index=1"))
        assertEquals("CyqXLdbrO9T", InstaPhotos.shortcode("https://www.instagram.com/someone/reel/CyqXLdbrO9T/"))
    }
}
