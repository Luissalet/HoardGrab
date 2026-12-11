package com.luissalet.hoardgrab

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Runs the queue of links one after another in the foreground, so a share keeps going with the app closed. */
class DownloadService : Service() {
    companion object {
        const val ACTION_CANCEL = "com.luissalet.hoardgrab.CANCEL"

        fun enqueue(ctx: Context, urls: List<String>, format: Format? = null, selection: String = "") {
            val incoming = urls.map { Transfer(it, format ?: Preferences.format(ctx, Links.platform(it)), selection = selection) }
            val before = Transfers.state.value.ready.size
            Transfers.update { it.add(incoming) }
            val state = Transfers.state.value
            if (state.ready.size < before + urls.size) GrabState.messages.tryEmit("Ya hay enlaces en cola")
            if (state.hold.isEmpty()) start(ctx)
        }

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java))
        }

        fun cancel(ctx: Context) {
            ctx.startService(Intent(ctx, DownloadService::class.java).setAction(ACTION_CANCEL))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running = false
    @Volatile private var canceled = false
    private var lastStartId = 0
    @Volatile private var currentId: String? = null
    @Volatile private var lastNotify = 0L
    private var needsLogin = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_CANCEL) {
            if (running) {
                canceled = true
                currentId?.let { Engine.cancel(it) }
            } else finish()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            ServiceCompat.startForeground(
                this, Notifs.ID_PROGRESS,
                Notifs.progress(this, "Hoard Grab", "Preparando…", -1f, GrabState.pending.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
            scope.launch { runQueue() }
        }
        return START_NOT_STICKY
    }

    private suspend fun runQueue() {
        while (Transfers.state.value.hold.isEmpty()) {
            val item = Transfers.state.value.ready.firstOrNull() ?: break
            val hold = Preferences.hold(this)
            if (hold != null) {
                Transfers.update { it.copy(hold = hold) }
                GrabState.messages.tryEmit(hold)
                break
            }
            val id = UUID.randomUUID().toString()
            currentId = id
            canceled = false
            report(id, item.url, item.site, -1f, "Preparando el motor…", true)
            val error = withContext(Dispatchers.IO) {
                try {
                    process(item, id)
                    null
                } catch (_: YoutubeDL.CanceledException) {
                    null
                } catch (e: Exception) {
                    if (canceled) null else e.message?.take(240) ?: "No se pudo completar la descarga."
                } finally {
                    File(cacheDir, "grab/$id").deleteRecursively()
                }
            }
            if (error != null) {
                runCatching { Notifs.failed(this, (id.hashCode() and 0x7fffffff) or 2, error) }
                GrabState.messages.tryEmit(error)
            } else if (canceled) GrabState.messages.tryEmit("Descarga cancelada")
            Transfers.update { it.finish(item, error) }
            currentId = null
        }
        GrabState.current.value = null
        running = false
        finish()
    }

    private fun finish() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    private fun report(jobId: String, url: String, platform: String, progress: Float, line: String, force: Boolean = false) {
        GrabState.current.value = GrabState.Current(jobId, url, platform, progress, line)
        val now = System.currentTimeMillis()
        if (!force && now - lastNotify < 700) return
        lastNotify = now
        val text = if (progress >= 0f) "${progress.toInt()} %" else line.take(80)
        runCatching {
            NotificationManagerCompat.from(this).notify(
                Notifs.ID_PROGRESS,
                Notifs.progress(this, "Descargando de $platform", text, progress, GrabState.pending.value),
            )
        }
    }

    private fun process(item: Transfer, jobId: String) {
        val url = item.url
        val notifId = (jobId.hashCode() and 0x7fffffff) or 2
        val platform = Links.platform(url)
        Engine.ensureInit(this)
        if (System.currentTimeMillis() - Engine.lastUpdate(this) > 24L * 3600 * 1000) {
            report(jobId, url, platform, -1f, "Actualizando yt-dlp…", force = true)
            Engine.updateIfStale(this)
        }

        val work = File(cacheDir, "grab/$jobId")
        var updated = false
        var photoPost: InstaPhotos.Result? = null
        var extraPhotos: InstaPhotos.Result? = null
        needsLogin = false
        while (true) {
            if (canceled) return
            work.deleteRecursively()
            work.mkdirs()
            report(jobId, url, platform, -1f, "Buscando el vídeo…", force = true)
            try {
                Engine.download(this, url, jobId, work, item.format, item.selection) { p, line ->
                    report(jobId, url, platform, if (p > 0f) p else -1f, line.trim())
                }
                // A carousel that mixes clips and photos: yt-dlp kept the clips, add the photos.
                if (!canceled && item.selection.isEmpty() && item.format != Format.AUDIO && platform == "Instagram" && InstaPhotos.isCarouselLink(url)) {
                    extraPhotos = instagramPhotos(jobId, url, platform, work, photosOnly = true)
                }
                break
            } catch (e: YoutubeDL.CanceledException) {
                return
            } catch (e: Exception) {
                if (canceled) return
                val failure = Errors.classify(e.message, platform)
                if (item.format == Format.AUDIO || item.selection.isNotEmpty()) error(failure.message)
                val noVideo = Errors.isNoVideo(e.message)
                // A photo post is not a yt-dlp failure: read it straight from Instagram.
                if (platform == "Instagram" && noVideo) {
                    photoPost = instagramPhotos(jobId, url, platform, work)
                    if (photoPost != null) break
                }
                if (platform == "X" && noVideo) {
                    photoPost = tweetPhotos(jobId, url, platform, work)
                    if (photoPost != null) break
                }
                if (failure.retryAfterUpdate && !updated) {
                    updated = true
                    report(jobId, url, platform, -1f, "Fallo; actualizando yt-dlp y reintentando…", force = true)
                    runCatching { Engine.update(this) }
                    continue
                }
                if (platform == "Instagram" && !noVideo) {
                    photoPost = instagramPhotos(jobId, url, platform, work)
                    if (photoPost != null) break
                }
                work.deleteRecursively()
                val message = if (platform == "Instagram" && needsLogin && noVideo)
                    "Para bajar fotos de Instagram inicia sesión en «Cuentas» y repite." else failure.message
                error(message)
            }
        }

        if (canceled) return
        report(jobId, url, platform, 100f, "Guardando en la galería…", force = true)
        val rows = File(work, "meta.tsv").takeIf { it.exists() }?.readLines().orEmpty()
            .mapNotNull { line -> line.split('\t', limit = 4).takeIf { it.size >= 4 } }
        val meta = rows.associate { File(it[0]).name to (it[1] to it[3]) }.toMutableMap()
        (photoPost ?: extraPhotos)?.let { post -> post.files.forEach { meta[it.name] = post.author to post.title } }
        // Clips the phone would otherwise refuse to read (X's GIFs) are repaired in place.
        work.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("mp4", "m4v", "mov") }
            .forEach { Mp4Fix.clearCttsFlags(it) }
        // X serves GIFs as silent clips; save them as real GIFs that loop.
        for (row in rows) {
            if (item.format == Format.AUDIO || "/tweet_video/" !in row[2]) continue
            val clip = File(row[0]).takeIf { it.exists() } ?: continue
            report(jobId, url, platform, 100f, "Convirtiendo a GIF…", force = true)
            val gif = GifMaker.fromVideo(clip) ?: continue
            meta[gif.name] = meta[clip.name] ?: ("" to "")
            clip.delete()
        }
        val files = photoPost?.files?.filter { it.exists() }
            ?: work.walkTopDown().filter { MediaSaver.isMedia(it) }.sortedBy { it.name }.toList()
        if (canceled) return
        if (files.isEmpty()) error("No se ha encontrado nada que guardar en ese enlace.")
        val now = System.currentTimeMillis()
        val saved = mutableListOf<Pair<File, Saved>>()
        val dedup = Preferences.prefs(this).getBoolean("dedup", false)
        val known = if (dedup) History.load(this).groupBy { it.digest } else emptyMap()
        val fingerprints = mutableMapOf<File, String>()
        try {
            for (file in files) {
                if (canceled) error("Descarga cancelada")
                val digest = MediaSaver.digest(file)
                if (dedup && (digest in fingerprints.values || known[digest].orEmpty().any { other ->
                        runCatching {
                            contentResolver.openFileDescriptor(android.net.Uri.parse(other.uri), "r")?.use { true } == true
                        }.getOrDefault(false)
                    })) continue
                fingerprints[file] = digest
                val author = meta[file.name]?.first.orEmpty()
                saved += file to MediaSaver.save(this, file, platform, author)
            }
        } catch (e: Exception) {
            saved.forEach { (_, s) -> runCatching { contentResolver.delete(s.uri, null, null) } }
            throw e
        }
        if (saved.isEmpty()) {
            GrabState.messages.tryEmit("Ya tienes estos archivos en la biblioteca")
            return
        }
        History.add(this, saved.map { (f, s) ->
            val (author, title) = meta[f.name] ?: ("" to "")
            History.Item(s.uri.toString(), s.name, s.mime, title, author, platform, url, now, digest = fingerprints.getValue(f))
        })
        work.deleteRecursively()
        val author = meta[saved.first().first.name]?.first.orEmpty()
        runCatching { Notifs.done(this, notifId, saved.first().second, saved.size, author) }
        GrabState.messages.tryEmit(
            if (saved.size > 1) "${saved.size} archivos guardados" else "Guardado en ${MediaSaver.folderOf(saved.first().second.mime)}",
        )
    }

    private fun tweetPhotos(jobId: String, url: String, platform: String, work: File): InstaPhotos.Result? {
        work.deleteRecursively()
        work.mkdirs()
        return runCatching {
            TweetPhotos.fetch(this, url, work) { step -> report(jobId, url, platform, -1f, step, force = true) }
        }.onFailure { android.util.Log.w("HoardGrab", "x photos: ${it.message}") }.getOrNull()
    }

    /** With [photosOnly] the work folder keeps the clips yt-dlp already saved. */
    private fun instagramPhotos(jobId: String, url: String, platform: String, work: File, photosOnly: Boolean = false): InstaPhotos.Result? {
        if (!photosOnly) {
            work.deleteRecursively()
            work.mkdirs()
        }
        return try {
            InstaPhotos.fetch(this, url, work, photosOnly) { step -> report(jobId, url, platform, -1f, step, force = true) }
        } catch (e: InstaPhotos.NeedsLogin) {
            needsLogin = true
            null
        } catch (e: Exception) {
            null
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Transfers.update { it.copy(hold = "Android ha detenido la descarga. Pulsa Reanudar para reintentar.") }
        finish()
    }

    override fun onDestroy() {
        canceled = true
        if (running) GrabState.current.value = null
        currentId?.let { Engine.cancel(it) }
        scope.cancel()
        super.onDestroy()
    }
}
