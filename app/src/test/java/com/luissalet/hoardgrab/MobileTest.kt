package com.luissalet.hoardgrab

import org.junit.Assert.*
import org.junit.Test

class MobileTest {
    @Test fun keepsOnlyTheVideoFromSharedYouTubeLinks() {
        val batch = Links.extractAll(
            "https://youtu.be/abcdefGHI12?si=x https://youtube.com/shorts/abcdefGHI12 " +
                "https://m.youtube.com/watch?list=zz&v=abcdefGHI12&t=30",
        )
        assertEquals(listOf("https://www.youtube.com/watch?v=abcdefGHI12"), batch)
        assertEquals("Web", Links.platform("https://notyoutube.com/watch"))
        assertEquals("Web", Links.platform("https://youtube.com.invalid/path"))
    }

    @Test fun platformLabelsAndShortLinks() {
        val expected = mapOf(
            "vm.tiktok.com" to "TikTok", "v.redd.it" to "Reddit", "fb.watch" to "Facebook",
            "pin.it" to "Pinterest", "bsky.app" to "Bluesky", "vimeo.com" to "Vimeo",
            "clips.twitch.tv" to "Twitch", "m.soundcloud.com" to "SoundCloud",
        )
        expected.forEach { (host, label) ->
            val url = "https://$host/video?key=a&b=c"
            assertEquals(label, Links.platform(url))
            assertEquals(url, Links.normalize(url))
            assertFalse(Errors.classify("login required", label).message.contains("sesión de X"))
        }
    }

    @Test fun queueRestoresOptionsOrderFailuresAndPause() {
        val a = Transfer("https://vimeo.com/1", Format.HD, selection = "1,3")
        val b = Transfer("https://vimeo.com/2", Format.AUDIO)
        val state = QueueState(hold = "pause").add(listOf(a, b, a))
        assertEquals(listOf(a, b), state.ready)
        val failed = state.finish(a, "offline")
        assertEquals(failed, QueueState.decode(failed.encode()))
        assertEquals(listOf(b), failed.ready)
        assertEquals(listOf(b, a), failed.add(listOf(a)).ready)
        assertEquals(listOf(a), failed.add(listOf(a)).finish(b, null).ready)
    }

    @Test fun libraryCombinesFiltersAndSeparatesGifs() {
        val item = History.Item("file", "clip", "image/gif", "Viaje", "Author", "X", "site", 20, true, "Mar")
        val filter = LibraryFilter("AUTHOR", "gif", "X", true, "Mar", 10)
        assertTrue(filter.matches(item))
        assertFalse(filter.copy(since = 21).matches(item))
        assertFalse(filter.copy(kind = "image").matches(item))
        assertFalse(filter.matches(item.copy(favorite = false)))
        assertFalse(filter.copy(platform = "Instagram").matches(item))
        assertTrue(filter.copy(query = "viaje").matches(item))
    }
}
