package com.luissalet.hoardgrab

import android.Manifest
import android.content.ClipboardManager
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    companion object {
        const val REVIEW = "com.luissalet.hoardgrab.REVIEW"
    }

    private lateinit var urlField: TextInputEditText
    private lateinit var jobCard: MaterialCardView
    private lateinit var jobTitle: TextView
    private lateinit var jobLine: TextView
    private lateinit var jobProgress: LinearProgressIndicator
    private lateinit var btnX: MaterialButton
    private lateinit var btnIg: MaterialButton
    private lateinit var engineText: TextView
    private lateinit var empty: TextView
    private lateinit var library: Library
    private lateinit var controls: Controls
    private var selection: AlertDialog? = null
    private var lastAutoPaste: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).padForSystemBars()
        urlField = findViewById(R.id.url)
        jobCard = findViewById(R.id.jobCard)
        jobTitle = findViewById(R.id.jobTitle)
        jobLine = findViewById(R.id.jobLine)
        jobProgress = findViewById(R.id.jobProgress)
        btnX = findViewById(R.id.btnX)
        btnIg = findViewById(R.id.btnIg)
        engineText = findViewById(R.id.engine)
        empty = findViewById(R.id.empty)

        findViewById<MaterialButton>(R.id.btnPaste).setOnClickListener { pasteClipboard(force = true) }
        findViewById<MaterialButton>(R.id.btnGo).setOnClickListener { go() }
        urlField.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO) { go(); true } else false
        }
        findViewById<MaterialButton>(R.id.btnCancel).setOnClickListener { DownloadService.cancel(this) }
        btnX.setOnClickListener { account(Cookies.Site.X) }
        btnIg.setOnClickListener { account(Cookies.Site.INSTAGRAM) }
        findViewById<MaterialButton>(R.id.btnUpdate).setOnClickListener { updateEngine() }

        findViewById<View>(R.id.btnSources).setOnClickListener {
            val sources = library.sources()
            if (sources.isNotEmpty()) selectLinks(sources, exporting = true)
        }

        controls = Controls(this)
        library = Library(this, HistoryAdapter(lifecycleScope, ::openItem, ::itemMenu))
        findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.latest).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@MainActivity)
            adapter = HistoryAdapter(lifecycleScope, ::openItem, ::itemMenu)
        }
        findViewById<View>(R.id.preview).setOnClickListener {
            val url = Links.extractAll(urlField.text).singleOrNull()
            if (url == null) toast("Introduce un solo enlace para ver la vista previa")
            else preview(url)
        }
        if (Transfers.state.value.items.isNotEmpty() && savedInstanceState == null) controls.show(R.id.navQueue)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(GrabState.current, GrabState.pending) { job, count -> job to count }
                        .collect { (job, count) -> showJob(job, count) }
                }
                launch {
                    GrabState.historyTick.collect {
                        reloadHistory()
                        refreshEngine()
                    }
                }
                launch {
                    combine(Transfers.state, GrabState.current) { state, job -> state to job?.url }
                        .distinctUntilChanged().collect { (state, active) -> controls.renderQueue(state, active) }
                }
                launch { GrabState.messages.collect { snack(it) } }
            }
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        if (savedInstanceState == null) handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    private fun handleIncoming(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra("queue", false)) controls.show(R.id.navQueue)
        val urls = Links.extractAll(intent.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: intent.dataString)
        if (urls.isEmpty()) return
        selection?.dismiss()
        controls.show(R.id.navHome)
        urlField.setText(urls.joinToString("\n"))
        if (intent.getBooleanExtra(REVIEW, false)) {
            if (urls.size > 1) selectLinks(urls)
            else if (urls.first() in History.sources(this)) confirmDuplicate(urls.first())
        }
    }

    override fun onDestroy() {
        selection?.dismiss()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        refreshAccounts()
        refreshEngine()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Android only lets the focused app read the clipboard.
        if (hasFocus && findViewById<View>(R.id.downloadPage).visibility == View.VISIBLE) pasteClipboard(force = false)
    }

    private fun pasteClipboard(force: Boolean) {
        val cb = getSystemService(ClipboardManager::class.java)
        val text = cb.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)
        val urls = Links.extractAll(text)
        if (urls.isEmpty()) {
            if (force) toast("No hay ningún enlace copiado")
            return
        }
        val key = urls.joinToString("\n")
        if (!force && (key == lastAutoPaste || !urlField.text.isNullOrBlank())) return
        lastAutoPaste = key
        val paste = if (force) urls else {
            val saved = History.sources(this).toSet()
            urls.filter { Links.isSupported(it) && it !in saved }
        }
        if (paste.isEmpty()) return
        urlField.setText(paste.joinToString("\n"))
        urlField.setSelection(0)
    }

    private fun go() {
        val urls = Links.extractAll(urlField.text)
        when (urls.size) {
            0 -> toast("Pega un enlace de una publicación")
            1 -> confirmDuplicate(urls.first())
            else -> selectLinks(urls)
        }
    }

    private fun confirmDuplicate(url: String) {
        val existing = History.load(this).firstOrNull { Links.normalize(it.source) == url }
            ?: return enqueue(listOf(url))
        MaterialAlertDialogBuilder(this).setTitle("Ya está en la biblioteca")
            .setMessage(existing.title.ifBlank { existing.name })
            .setPositiveButton("Abrir") { _, _ -> openItem(existing) }
            .setNeutralButton("Descargar de nuevo") { _, _ -> enqueue(listOf(url)) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun preview(url: String) {
        val id = java.util.UUID.randomUUID().toString()
        val progress = MaterialAlertDialogBuilder(this).setTitle("Leyendo publicación…")
            .setNegativeButton("Cancelar", null).show()
        selection = progress
        progress.setOnDismissListener {
            if (selection === progress) selection = null
            Engine.cancel(id)
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Preview.load(this@MainActivity, url, id) } }
            if (!progress.isShowing) return@launch
            progress.dismiss()
            val preview = result.getOrElse {
                snack("Vista previa no disponible. Puedes probar la descarga directa.")
                return@launch
            }
            val builder = MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle(preview.title).setNegativeButton("Cancelar", null)
            val checked = BooleanArray(preview.labels.size) { true }
            if (checked.isNotEmpty()) {
                builder.setMultiChoiceItems(preview.labels.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            } else if (preview.cover != null) {
                val image = android.widget.ImageView(this@MainActivity)
                image.adjustViewBounds = true
                image.setImageBitmap(preview.cover)
                builder.setView(image)
            }
            builder.setPositiveButton("Descargar") { _, _ ->
                when {
                    checked.all { it } -> confirmDuplicate(url)
                    checked.none { it } -> toast("Selecciona al menos un elemento")
                    else -> enqueue(listOf(url), checked.indices.filter { checked[it] }.joinToString(",") { (it + 1).toString() })
                }
            }.show()
        }
    }

    private fun enqueue(urls: List<String>, selection: String = "") {
        DownloadService.enqueue(this, urls, controls.formatOverride, selection)
        controls.resetFormat()
        controls.show(R.id.navQueue)
        urlField.setText("")
    }

    private fun selectLinks(urls: List<String>, exporting: Boolean = false) {
        val saved = if (exporting) emptySet() else History.sources(this).toSet()
        val checked = BooleanArray(urls.size) { exporting || (urls[it] !in saved && Links.isSupported(urls[it])) }
        val labels = urls.map { url ->
            val label = url.substringAfter("://").removePrefix("www.")
            if (url in saved) "En historial · $label" else label
        }
        fun selected() = urls.filterIndexed { index, _ -> checked[index] }
        val title = if (exporting) "Compartir enlaces" else "Descargar"
        lateinit var dialog: AlertDialog
        fun refresh() {
            val count = checked.count { it }
            dialog.setTitle("$title · $count de " + urls.size)
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = count > 0
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.isEnabled = count > 0
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMultiChoiceItems(labels.toTypedArray(), checked) { _, i, value ->
                checked[i] = value
                refresh()
            }
            .setNegativeButton("Cancelar", null)
            .setPositiveButton(if (exporting) "Copiar" else "Descargar") { _, _ ->
                if (exporting) copyLinks(selected().joinToString("\n")) else enqueue(selected())
            }
        if (exporting) {
            builder.setNeutralButton("Compartir") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, selected().joinToString("\n"))
                startActivity(Intent.createChooser(send, null))
            }
        }
        dialog = builder.create()
        selection = dialog
        dialog.setOnDismissListener { if (selection === dialog) selection = null }
        dialog.show()
        refresh()
    }

    private fun copyLinks(text: String) {
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(android.content.ClipData.newPlainText("enlaces", text))
        lastAutoPaste = text
        toast(if ('\n' in text) "Enlaces copiados" else "Enlace copiado")
    }

    private fun showJob(job: GrabState.Current?, pending: Int) {
        jobCard.visibility = if (job == null) View.GONE else View.VISIBLE
        if (job == null) return
        jobTitle.text = buildString {
            append("Descargando de ").append(job.platform)
            if (pending > 1) append("  ·  ").append(pending - 1).append(" en cola")
        }
        jobLine.text = job.line
        if (job.progress >= 0f) {
            jobProgress.isIndeterminate = false
            jobProgress.setProgressCompat(job.progress.toInt(), true)
        } else if (!jobProgress.isIndeterminate) {
            jobProgress.visibility = View.INVISIBLE
            jobProgress.isIndeterminate = true
            jobProgress.visibility = View.VISIBLE
        }
    }

    private fun refreshAccounts() {
        val x = Cookies.isLoggedIn(Cookies.Site.X)
        val ig = Cookies.isLoggedIn(Cookies.Site.INSTAGRAM)
        btnX.text = getString(if (x) R.string.acc_on else R.string.acc_off, "X")
        btnIg.text = getString(if (ig) R.string.acc_on else R.string.acc_off, "Instagram")
        btnX.isChecked = x
        btnIg.isChecked = ig
    }

    private fun account(site: Cookies.Site) {
        if (!Cookies.isLoggedIn(site)) {
            LoginActivity.open(this, site)
            return
        }
        refreshAccounts()
        MaterialAlertDialogBuilder(this)
            .setTitle("Cuenta de ${site.label}")
            .setMessage("La sesión está iniciada y se usa para descargar.")
            .setPositiveButton("Abrir") { _, _ -> LoginActivity.open(this, site) }
            .setNegativeButton("Cerrar sesión") { _, _ ->
                Cookies.logout(site)
                refreshAccounts()
            }
            .setNeutralButton("Volver", null)
            .show()
    }

    private fun refreshEngine() {
        lifecycleScope.launch {
            val v = withContext(Dispatchers.IO) { Engine.version(this@MainActivity) }
            engineText.text = getString(R.string.engine, v ?: "preparando…")
        }
    }

    private fun updateEngine() {
        engineText.text = getString(R.string.engine, "actualizando…")
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Engine.update(this@MainActivity) } }
            r.onSuccess { snack(if (it == "ALREADY_UP_TO_DATE") "yt-dlp ya estaba al día" else "yt-dlp actualizado") }
                .onFailure { snack("No se pudo actualizar: ${it.message}") }
            refreshEngine()
        }
    }

    private fun reloadHistory() {
        lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { History.load(this@MainActivity) }
            library.load(items)
            val latest = findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.latest)
            (latest.adapter as HistoryAdapter).submit(items.take(3))
        }
    }

    private fun openItem(item: History.Item) {
        startActivity(Intent(this, ViewerActivity::class.java).setDataAndType(Uri.parse(item.uri), item.mime))
    }

    private fun external(item: History.Item) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(item.uri), item.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(i) }.onFailure { toast("El archivo ya no está") }
    }

    private fun itemMenu(item: History.Item, anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Compartir")
            menu.add(0, 2, 1, "Abrir el post original")
            menu.add(0, 3, 2, "Copiar enlace")
            menu.add(0, 6, 3, if (item.favorite) "Quitar de favoritos" else "Añadir a favoritos")
            menu.add(0, 7, 4, "Guardar en colección")
            menu.add(0, 8, 5, "Abrir con otra app")
            menu.add(0, 4, 6, "Quitar de la lista")
            menu.add(0, 5, 7, "Borrar el archivo")
            setOnMenuItemClickListener { mi ->
                when (mi.itemId) {
                    1 -> startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType(item.mime)
                                .putExtra(Intent.EXTRA_STREAM, Uri.parse(item.uri))
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            null,
                        ),
                    )
                    2 -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.source))) }
                    3 -> copyLinks(item.source)
                    4 -> History.remove(this@MainActivity, item.uri)
                    6 -> History.edit(this@MainActivity, item.uri) { it.copy(favorite = !it.favorite) }
                    7 -> library.collection(item)
                    8 -> external(item)
                    5 -> MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("¿Borrar también de la galería?").setMessage(item.name)
                        .setNegativeButton("Cancelar", null)
                        .setPositiveButton("Borrar") { _, _ ->
                            val count = runCatching { contentResolver.delete(Uri.parse(item.uri), null, null) }.getOrNull()
                            if (count != null) History.remove(this@MainActivity, item.uri)
                            toast(if (count == null) "No se pudo borrar" else if (count == 0) "El archivo ya no está" else "Archivo borrado")
                        }.show()
                }
                true
            }
        }.show()
    }

    private fun snack(msg: String) = Snackbar.make(findViewById(R.id.root), msg, Snackbar.LENGTH_LONG).show()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
