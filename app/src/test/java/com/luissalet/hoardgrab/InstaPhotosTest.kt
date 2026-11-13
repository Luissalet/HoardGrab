package com.luissalet.hoardgrab

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstaPhotosTest {
    private fun photo(url: String) = """{"media_type":1,"image_versions2":{"candidates":[{"url":"${url}_small.jpg","width":100,"height":100},{"url":"$url.jpg","width":1080,"height":1080}]}}"""
    private fun clip(url: String) = """{"media_type":2,"video_versions":[{"url":"$url.mp4","width":720,"height":1280}],"image_versions2":{"candidates":[{"url":"${url}_cover.jpg","width":720,"height":1280}]}}"""

    @Test
    fun mixedCarouselKeepsOrderAndKind() {
        val item = JSONObject("""{"carousel_media":[${clip("v1")},${photo("p2")},${photo("p3")},${clip("v4")}]}""")
        val slots = InstaPhotos.slots(item)
        assertEquals(listOf(true, false, false, true), slots.map { it.video })
        assertEquals(listOf("_1", "_2", "_3", "_4"), slots.map { it.suffix })
        assertEquals("p2.jpg", slots[1].url)
        assertEquals("v1.mp4", slots[0].url)
    }

    @Test
    fun photosOnlyViewDropsTheClips() {
        val item = JSONObject("""{"carousel_media":[${clip("v1")},${photo("p2")}]}""")
        val photos = InstaPhotos.slots(item).filter { !it.video }
        assertEquals(1, photos.size)
        assertEquals("_2", photos.single().suffix)
    }

    @Test
    fun singlePhotoHasNoSuffix() {
        val slots = InstaPhotos.slots(JSONObject(photo("solo")))
        assertEquals(1, slots.size)
        assertEquals("", slots.single().suffix)
        assertFalse(slots.single().video)
    }

    @Test
    fun itemsWithoutMediaAreSkipped() {
        val item = JSONObject("""{"carousel_media":[{"media_type":1},${photo("p2")}]}""")
        assertEquals(1, InstaPhotos.slots(item).size)
    }

    @Test
    fun onlyPostLinksCanBeMixedCarousels() {
        assertTrue(InstaPhotos.isCarouselLink("https://www.instagram.com/p/AbC123/"))
        assertFalse(InstaPhotos.isCarouselLink("https://www.instagram.com/reel/AbC123/"))
    }

    @Test
    fun shortCodeBecomesMediaId() {
        assertEquals("AbC123", InstaPhotos.shortcode("https://www.instagram.com/p/AbC123/?igsh=x"))
        assertEquals("3", InstaPhotos.mediaId("D"))
    }
}