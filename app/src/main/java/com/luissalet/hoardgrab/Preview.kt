package com.luissalet.hoardgrab

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.net.URL

data class Preview(val title: String, val labels: List<String>, val cover: Bitmap?) {
    companion object {
        private fun label(item: JSONObject): String {
            val seconds = item.optLong("duration", -1)
            val duration = if (seconds > 0) "%d:%02d".format(seconds / 60, seconds % 60) else ""
            return listOf(item.optString("title").take(100), item.optString("uploader"), duration)
                .filter { it.isNotBlank() && it != "null" }.joinToString(" · ")
        }

        fun load(ctx: Context, url: String, id: String): Preview {
            Engine.ensureInit(ctx)
            val request = YoutubeDLRequest(url)
            request.addOption("--dump-single-json")
            request.addOption("--skip-download")
            if (Links.platform(url) == "YouTube") request.addOption("--no-playlist")
            Cookies.export(ctx)?.let { request.addOption("--cookies", it.absolutePath) }
            val json = JSONObject(YoutubeDL.getInstance().execute(request, id).out.trim())
            val entries = json.optJSONArray("entries")
            val labels = List(entries?.length() ?: 0) { i ->
                val entry = entries?.optJSONObject(i)
                val details = entry?.let { label(it) }.orEmpty()
                "${i + 1} · " + details.ifEmpty { "Elemento" }
            }
            val thumb = json.optString("thumbnail").takeIf { it.startsWith("https://") }
                ?: entries?.optJSONObject(0)?.optString("thumbnail")
            val cover = runCatching {
                if (thumb == null || !thumb.startsWith("https://")) return@runCatching null
                val connection = URL(thumb).openConnection()
                connection.connectTimeout = 4000
                connection.readTimeout = 4000
                connection.getInputStream().use {
                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 2 })
                }
            }.getOrNull()
            return Preview(label(json).ifBlank { Links.platform(url) }, labels, cover)
        }
    }
}
