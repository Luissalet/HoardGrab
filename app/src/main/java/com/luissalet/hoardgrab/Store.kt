package com.luissalet.hoardgrab

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Live state shared by the service and the screen (same process). */
object GrabState {
    data class Current(
        val jobId: String,
        val url: String,
        val platform: String,
        val progress: Float,
        val line: String,
    )

    val current = MutableStateFlow<Current?>(null)
    val pending = MutableStateFlow(0)
    val historyTick = MutableStateFlow(0L)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
}

data class Saved(val uri: Uri, val name: String, val mime: String)

/** Copies finished files into the public gallery: Movies/Hoard Grab (photos to Pictures/Hoard Grab). */
object MediaSaver {
    private const val FOLDER = "Hoard Grab"
    private val MEDIA_EXT = setOf("mp4", "m4v", "mov", "webm", "mkv", "m4a", "mp3", "aac", "opus", "jpg", "jpeg", "png", "webp", "gif")

    fun digest(file: File): String {
        val hash = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        return android.util.Base64.encodeToString(hash.digest(), android.util.Base64.NO_WRAP)
    }

    fun isMedia(f: File) = f.isFile && f.extension.lowercase() in MEDIA_EXT

    /** Where a file of this type ends up, as shown to the user. */
    fun folderOf(mime: String): String = when {
        mime.startsWith("image/") -> "Pictures/$FOLDER"
        mime.startsWith("audio/") -> "Music/$FOLDER"
        else -> "Movies/$FOLDER"
    }

    fun save(ctx: Context, file: File, platform: String, author: String): Saved {
        val ext = file.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "video/mp4"
        val (collection, dir) = when {
            mime.startsWith("image/") ->
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_PICTURES
            mime.startsWith("audio/") ->
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MUSIC
            else ->
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to Environment.DIRECTORY_MOVIES
        }
        val cr = ctx.contentResolver
        val prefs = Preferences.prefs(ctx)
        val subfolder = when (prefs.getString("folders", null)) {
            "platform" -> platform
            "author" -> author.ifBlank { platform }
            "month" -> java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.ROOT).format(java.util.Date())
            else -> ""
        }.replace(Regex("[^\\p{L}\\p{N} _-]"), "_").trim().take(64)
        val display = if (prefs.getBoolean("prefix", false)) platform + "_" + file.name else file.name
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, display)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, listOf(dir, FOLDER, subfolder).filter { it.isNotEmpty() }.joinToString("/"))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(collection, values) ?: error("No se pudo crear el archivo en la galería")
        try {
            cr.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { cr.delete(uri, null, null) }
            throw e
        }
        return Saved(uri, display, mime)
    }
}

/** The list of finished downloads shown on the main screen. */
object History {
    data class Item(
        val uri: String,
        val name: String,
        val mime: String,
        val title: String,
        val author: String,
        val platform: String,
        val source: String,
        val ts: Long,
        val favorite: Boolean = false,
        val collection: String = "",
        val digest: String = "",
    )

    private const val PREFS = "history"
    private const val MAX = 300

    fun load(ctx: Context): List<Item> {
        val raw = ctx.getSharedPreferences(PREFS, 0).getString("items", null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Item(
                o.optString("uri"), o.optString("name"), o.optString("mime"), o.optString("title"),
                o.optString("author"), o.optString("platform"), o.optString("source"), o.optLong("ts"),
                o.optBoolean("favorite"), o.optString("collection"), o.optString("digest"),
            )
        }
    }

    fun sources(ctx: Context): List<String> = load(ctx).map { Links.normalize(it.source) }
        .filter { it.isNotBlank() }.distinct()

    private fun store(ctx: Context, items: List<Item>) {
        val arr = JSONArray()
        var recent = 0
        items.filter { it.favorite || it.collection.isNotEmpty() || recent++ < MAX }.forEach {
            arr.put(
                JSONObject().put("uri", it.uri).put("name", it.name).put("mime", it.mime).put("title", it.title)
                    .put("author", it.author).put("platform", it.platform).put("source", it.source).put("ts", it.ts)
                    .put("favorite", it.favorite).put("collection", it.collection).put("digest", it.digest),
            )
        }
        ctx.getSharedPreferences(PREFS, 0).edit().putString("items", arr.toString()).apply()
        GrabState.historyTick.value = System.nanoTime()
    }

    @Synchronized
    fun add(ctx: Context, new: List<Item>) = store(ctx, new + load(ctx))

    @Synchronized
    fun edit(ctx: Context, uri: String, change: (Item) -> Item) =
        store(ctx, load(ctx).map { if (it.uri == uri) change(it) else it })

    @Synchronized
    fun remove(ctx: Context, uri: String) = store(ctx, load(ctx).filterNot { it.uri == uri })
}
