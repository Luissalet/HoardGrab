package com.luissalet.hoardgrab

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Instagram posts that are photos (with or without music): yt-dlp only takes videos, so these
 * are read from the same signed-in web API it uses and saved as photos, plus a video of the
 * photos over the post's song when it has one.
 */
object InstaPhotos {
    class NeedsLogin : Exception("Hace falta la sesión de Instagram")

    data class Result(val files: List<File>, val author: String, val title: String)

    private const val SITE = "https://www.instagram.com"
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private val CODE_RE = Regex("""/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""")

    fun shortcode(url: String): String? = CODE_RE.find(url)?.groupValues?.get(1)

    /** Only `/p/` posts can mix photos with clips; reels and IGTV are a single clip. */
    fun isCarouselLink(url: String): Boolean = "/p/" in url

    /** The numeric media id behind a post's short code. */
    fun mediaId(code: String): String {
        val public = if (code.length > 28) code.dropLast(28) else code
        var n = java.math.BigInteger.ZERO
        val base = java.math.BigInteger.valueOf(64)
        for (c in public) n = n.multiply(base).add(java.math.BigInteger.valueOf(ALPHABET.indexOf(c).toLong()))
        return n.toString()
    }

    private fun cookieHeader(): String = CookieManager.getInstance().getCookie(SITE).orEmpty()

    private fun cookie(name: String): String? =
        cookieHeader().split(';').map { it.trim() }.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    private fun open(ctx: Context, url: String, api: Boolean): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000
        c.readTimeout = 60000
        c.setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(ctx))
        if (api) {
            c.setRequestProperty("Cookie", cookieHeader())
            c.setRequestProperty("X-IG-App-ID", "936619743392459")
            c.setRequestProperty("X-ASBD-ID", "198387")
            c.setRequestProperty("X-IG-WWW-Claim", "0")
            c.setRequestProperty("X-Requested-With", "XMLHttpRequest")
            c.setRequestProperty("Origin", SITE)
            c.setRequestProperty("Referer", "$SITE/")
            c.setRequestProperty("Accept", "*/*")
            cookie("csrftoken")?.let { c.setRequestProperty("X-CSRFToken", it) }
        }
        return c
    }

    internal fun download(ctx: Context, url: String, to: File) {
        val c = open(ctx, url, api = false)
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode} al bajar el archivo")
            c.inputStream.use { input -> to.outputStream().use { input.copyTo(it) } }
        } finally {
            c.disconnect()
        }
    }

    private fun bestImage(media: JSONObject): String? {
        val list = media.optJSONObject("image_versions2")?.optJSONArray("candidates") ?: return null
        var best: JSONObject? = null
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            if (best == null || o.optInt("width") * o.optInt("height") > best.optInt("width") * best.optInt("height")) best = o
        }
        return best?.optString("url")?.takeIf { it.isNotEmpty() }
    }

    private fun bestVideo(media: JSONObject): String? {
        val list = media.optJSONArray("video_versions") ?: return null
        var best: JSONObject? = null
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            if (best == null || o.optInt("width") * o.optInt("height") > best.optInt("width") * best.optInt("height")) best = o
        }
        return best?.optString("url")?.takeIf { it.isNotEmpty() }
    }

    private fun musicInfo(item: JSONObject): JSONObject? =
        item.optJSONObject("music_metadata")?.optJSONObject("music_info")
            ?: item.optJSONObject("clips_metadata")?.optJSONObject("music_info")

    /** One picture or clip of a post: where to get it and the suffix that keeps carousel items apart. */
    data class Slot(val video: Boolean, val url: String, val suffix: String)

    /** The items of a post in order: a carousel's entries, or the post itself. Items with no usable media are left out. */
    fun slots(item: JSONObject): List<Slot> {
        val medias = item.optJSONArray("carousel_media")?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) } }
            ?: listOf(item)
        return medias.mapIndexedNotNull { i, media ->
            val suffix = if (medias.size > 1) "_${i + 1}" else ""
            val video = if (media.optInt("media_type") == 2) bestVideo(media) else null
            val image = bestImage(media)
            when {
                video != null -> Slot(true, video, suffix)
                image != null -> Slot(false, image, suffix)
                else -> null
            }
        }
    }

    /**
     * Null when the link is not a post this can read; throws [NeedsLogin] without a session.
     * With [photosOnly] the clips are skipped (yt-dlp already saved them) and a post without photos gives null.
     */
    fun fetch(ctx: Context, url: String, workDir: File, photosOnly: Boolean = false, onStep: (String) -> Unit): Result? {
        val code = shortcode(url) ?: return null
        if (cookie("sessionid").isNullOrEmpty()) throw NeedsLogin()
        onStep("Leyendo el post de Instagram…")
        val c = open(ctx, "$SITE/api/v1/media/${mediaId(code)}/info/", api = true)
        val body = try {
            val status = c.responseCode
            if (status == 401 || status == 403) throw NeedsLogin()
            if (status !in 200..299) error("Instagram ha respondido $status")
            c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
        val item = JSONObject(body).optJSONArray("items")?.optJSONObject(0) ?: return null
        val user = item.optJSONObject("user")?.optString("username").orEmpty().ifEmpty { "instagram" }
        val title = item.optJSONObject("caption")?.optString("text").orEmpty().lineSequence().firstOrNull().orEmpty().take(120)

        val all = slots(item)
        val wanted = if (photosOnly) all.filter { !it.video } else all
        if (wanted.isEmpty()) return null
        val photos = mutableListOf<File>()
        val files = mutableListOf<File>()
        wanted.forEachIndexed { i, slot ->
            onStep("Bajando ${i + 1} de ${wanted.size}…")
            if (slot.video) {
                files += File(workDir, "${user}_$code${slot.suffix}.mp4").also { download(ctx, slot.url, it) }
            } else {
                val ext = if (".webp" in slot.url.substringBefore('?')) "webp" else "jpg"
                val f = File(workDir, "${user}_$code${slot.suffix}.$ext").also { download(ctx, slot.url, it) }
                files += f
                photos += f
            }
        }

        val music = if (photosOnly) null else musicInfo(item)
        val audioUrl = music?.optJSONObject("music_asset_info")?.optString("progressive_download_url").orEmpty()
        if (photos.isNotEmpty() && audioUrl.isNotEmpty()) {
            onStep("Montando las fotos con su música…")
            val audio = File(workDir, "audio.tmp")
            val consumption = music?.optJSONObject("music_consumption_info")
            val made = runCatching {
                download(ctx, audioUrl, audio)
                val out = File(workDir, "${user}_${code}_musica.mp4")
                if (PhotoVideo.make(
                        photos, audio,
                        consumption?.optLong("audio_asset_start_time_in_ms") ?: 0L,
                        consumption?.optLong("overlap_duration_in_ms") ?: 0L,
                        out,
                    )
                ) out else null
            }.getOrNull()
            audio.delete()
            if (made != null) files.add(0, made)
        }
        return Result(files, user, title)
    }
}
