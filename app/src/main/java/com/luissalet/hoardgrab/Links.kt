package com.luissalet.hoardgrab

import java.net.URI

/** Finding and cleaning the link inside shared text ("Mira esto https://x.com/... vía @app"). */
object Links {
    private val URL_RE = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    private val X_HOSTS = setOf(
        "x.com", "twitter.com", "mobile.twitter.com", "mobile.x.com", "fxtwitter.com", "vxtwitter.com",
        "fixupx.com", "fixvx.com", "twittpr.com", "nitter.net",
    )
    private val IG_HOSTS = setOf("instagram.com", "instagr.am", "ddinstagram.com", "m.instagram.com")

    /** Preserve order and collapse mirrors before offering a batch. */
    fun extractAll(text: CharSequence?): List<String> = URL_RE.findAll(text ?: "")
        .map { it.value.trimEnd('.', ',', ')', ']', '!', ';', '»', '"', '…', '}', '›') }
        .filter { host(parse(it)).isNotEmpty() }
        .map(::normalize)
        .distinct()
        .toList()

    private fun parse(url: String) = runCatching { URI(url) }.getOrNull()

    private fun host(uri: URI?): String = uri?.host.orEmpty().lowercase().removePrefix("www.")

    private val sites = mapOf(
        "youtube.com" to "YouTube", "youtu.be" to "YouTube", "youtube-nocookie.com" to "YouTube",
        "tiktok.com" to "TikTok", "reddit.com" to "Reddit", "redd.it" to "Reddit",
        "facebook.com" to "Facebook", "fb.watch" to "Facebook", "fb.com" to "Facebook",
        "pinterest.com" to "Pinterest", "pinterest.es" to "Pinterest", "pin.it" to "Pinterest",
        "bsky.app" to "Bluesky", "vimeo.com" to "Vimeo", "twitch.tv" to "Twitch",
        "soundcloud.com" to "SoundCloud",
    )
    val platforms = listOf("X", "Instagram") + sites.values.distinct() + "Web"

    fun platform(url: String): String = when (val host = host(parse(url))) {
        in X_HOSTS, "t.co" -> "X"
        in IG_HOSTS -> "Instagram"
        else -> sites.entries.firstOrNull { host == it.key || host.endsWith("." + it.key) }?.value ?: "Web"
    }

    /** Mirror domains back to the real site and drop tracking query strings. */
    fun normalize(url: String): String {
        val uri = parse(url) ?: return url
        val path = uri.rawPath.orEmpty()
        if (platform(url) == "YouTube") {
            val id = when {
                host(uri) == "youtu.be" -> path.removePrefix("/").substringBefore('/')
                path == "/watch" -> uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("v=") }?.drop(2)
                path.startsWith("/shorts/") || path.startsWith("/embed/") -> path.split('/')[2]
                else -> null
            }
            if (id != null && id.matches(Regex("[a-zA-Z0-9_-]{11}"))) return "https://www.youtube.com/watch?v=$id"
        }
        return when (host(uri)) {
            in X_HOSTS -> "https://x.com$path"
            in IG_HOSTS -> "https://www.instagram.com$path"
            else -> url
        }
    }

    fun isSupported(url: String) = platform(url) != "Web"
}
