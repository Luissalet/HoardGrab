package com.luissalet.hoardgrab

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TweetPhotosTest {
    @Test
    fun statusIdComesFromTheLink() {
        assertEquals("2115754546018566471", TweetPhotos.statusId("https://x.com/someone/status/2115754546018566471"))
        assertEquals("2115754546018566471", TweetPhotos.statusId("https://x.com/someone/status/2115754546018566471/photo/2"))
        assertNull(TweetPhotos.statusId("https://x.com/someone"))
    }

    @Test
    fun tokenMatchesTheEmbedFormula() {
        assertEquals("54mu79inamz836u", TweetPhotos.token("2115754546018566471"))
        assertEquals("54msdhofc3hila7", TweetPhotos.token("2115738391467946090"))
    }

    @Test
    fun originalSizeKeepsTheFormat() {
        assertEquals("https://pbs.twimg.com/media/AbC?format=jpg&name=orig", TweetPhotos.original("https://pbs.twimg.com/media/AbC.jpg"))
        assertEquals("https://pbs.twimg.com/media/AbC?format=png&name=orig", TweetPhotos.original("https://pbs.twimg.com/media/AbC.png?name=small"))
        assertEquals("png", TweetPhotos.extension("https://pbs.twimg.com/media/AbC.png"))
        assertEquals("png", TweetPhotos.extension("https://pbs.twimg.com/media/AbC?format=png&name=orig"))
        assertEquals("jpg", TweetPhotos.extension("https://pbs.twimg.com/media/AbC?name=orig"))
    }

    @Test
    fun photosAreReadInOrderWithAuthorAndFirstLine() {
        val tweet = TweetPhotos.parse(
            JSONObject(
                """{"text":"Hello\nsecond line","user":{"screen_name":"someone"},
                    "photos":[{"url":"https://pbs.twimg.com/media/A.jpg"},{"url":"https://pbs.twimg.com/media/B.png"}]}""",
            ),
        )!!
        assertEquals(listOf("https://pbs.twimg.com/media/A?format=jpg&name=orig", "https://pbs.twimg.com/media/B?format=png&name=orig"), tweet.photos)
        assertEquals("someone", tweet.author)
        assertEquals("Hello", tweet.title)
    }

    @Test
    fun tweetsWithoutPhotosGiveNothing() {
        assertNull(TweetPhotos.parse(JSONObject("""{"text":"only words","mediaDetails":[{"type":"video"}]}""")))
        assertNull(TweetPhotos.parse(JSONObject("""{"photos":[]}""")))
    }
}