package com.luissalet.hoardgrab

import android.content.Context
import android.webkit.WebSettings
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Photo posts on X: yt-dlp only takes videos, so the pictures are read from the public tweet
 * endpoint that X's own embeds use (no sign-in needed) and saved at their original size.
 */
object TweetPhotos {
    private val ID_RE = Regex("""/status(?:es)?/(\d+)""")
    private val FORMAT_RE = Regex("""[?&]format=(\w+)""")
    private const val DIGITS = "0123456789abcdefghijklmnopqrstuvwxyz"

    fun statusId(url: String): String? = ID_RE.find(url)?.groupValues?.get(1)

    /** The token X's embeds send: the id scaled by pi, written in base 36 without zeros or the point. */
    fun token(id: String): String {
        val x = id.toDouble() / 1e15 * Math.PI
        var whole = x.toLong()
        var frac = x - whole
        val head = StringBuilder()
        while (whole > 0) {
            head.append(DIGITS[(whole % 36).toInt()])
            whole /= 36
        }
        val out = StringBuilder(head.reverse().ifEmpty { StringBuilder("0") })
        repeat(12) {
            frac *= 36
            val d = frac.toInt()
            out.append(DIGITS[d])
            frac -= d
        }
        return out.toString().replace("0", "")
    }

    /** `https://pbs.twimg.com/media/ID.jpg` -> the same picture at original size. */
    fun original(url: String): String {
        val clean = url.substringBefore('?')
        val ext = clean.substringAfterLast('.', "jpg")
        return "${clean.substringBeforeLast('.')}?format=$ext&name=orig"
    }

    /** The file type of a picture link, from its `format=` or its own extension. */
    fun extension(url: String): String {
        FORMAT_RE.find(url)?.let { return it.groupValues[1].lowercase() }
        val last = url.substringBefore('?').substringAfterLast('/')
        return if ('.' in last) last.substringAfterLast('.').lowercase() else "jpg"
    }

    data class Tweet(val photos: List<String>, val author: String, val title: String)

    /** Null when the tweet has no photos. */
    fun parse(json: JSONObject): Tweet? {
        val arr = json.optJSONArray("photos") ?: return null
        val urls = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("url")?.takeIf { u -> u.isNotEmpty() } }
        if (urls.isEmpty()) return null
        val author = json.optJSONObject("user")?.optString("screen_name").orEmpty().ifEmpty { "x" }
        val title = json.optString("text").lineSequence().firstOrNull().orEmpty().take(120)
        return Tweet(urls.map { original(it) }, author, title)
    }

    /** Null when the link is not a tweet with photos. Network or format errors also give null: the caller keeps its own message. */
    fun fetch(ctx: Context, url: String, workDir: File, onStep: (String) -> Unit): InstaPhotos.Result? {
        val id = statusId(url) ?: return null
        onStep("Leyendo el post de X…")
        val c = URL("https://cdn.syndication.twimg.com/tweet-result?id=$id&token=${token(id)}&lang=en").openConnection() as HttpURLConnection
        val body = try {
            c.connectTimeout = 20000
            c.readTimeout = 60000
            c.setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(ctx))
            if (c.responseCode !in 200..299) {
                android.util.Log.w("HoardGrab", "x photos: tweet endpoint answered ${c.responseCode}")
                return null
            }
            c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
        val tweet = parse(JSONObject(body)) ?: return null
        val files = tweet.photos.mapIndexed { i, photo ->
            onStep("Bajando ${i + 1} de ${tweet.photos.size}…")
            val suffix = if (tweet.photos.size > 1) "_${i + 1}" else ""
            File(workDir, "${tweet.author}_$id$suffix.${extension(photo)}").also { InstaPhotos.download(ctx, photo, it) }
        }
        return InstaPhotos.Result(files, tweet.author, tweet.title)
    }
}