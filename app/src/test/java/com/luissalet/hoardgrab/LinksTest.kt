package com.luissalet.hoardgrab

import org.junit.Assert.assertEquals
import org.junit.Test

class LinksTest {
    @Test fun batchKeepsFirstOccurrenceAndDropsTracking() {
        val text = "Mira (https://fxtwitter.com/u/status/12?s=1), https://ddinstagram.com/p/ABC/?igsh=x\n" +
            "https://mobile.twitter.com/u/status/12! https://www.instagram.com/p/ABC/… https://t.co/x"
        assertEquals(
            listOf("https://x.com/u/status/12", "https://www.instagram.com/p/ABC/", "https://t.co/x"),
            Links.extractAll(text),
        )
    }

    @Test fun preservesOtherSitesAndEncodedPaths() {
        assertEquals(
            listOf("https://example.org/a?b=c&d=e", "https://x.com/u/status/%32"),
            Links.extractAll("https://example.org/a?b=c&d=e <HTTP://WWW.X.COM/u/status/%32?a=b>"),
        )
    }

    @Test fun ignoresMissingOrMalformedUrls() {
        assertEquals(emptyList<String>(), Links.extractAll(null))
        assertEquals(emptyList<String>(), Links.extractAll("texto https:///oops ftp://example.com"))
    }
}
