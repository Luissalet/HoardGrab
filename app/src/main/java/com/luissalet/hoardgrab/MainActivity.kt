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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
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
    private lateinit var adapter: HistoryAdapter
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
            val sources = History.sources(this)
            if (sources.isNotEmpty()) selectLinks(sources, exporting = true)
        }

        adapter = HistoryAdapter(lifecycleScope, ::openItem, ::itemMenu)
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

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
        val urls = Links.extractAll(intent.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: intent.dataString)
        if (urls.isEmpty()) return
        selection?.dismiss()
        urlField.setText(urls.joinToString("\n"))
        if (urls.size > 1 && intent.getBooleanExtra(REVIEW, false)) selectLinks(urls)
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
        if (hasFocus) pasteClipboard(force = false)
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
            0 -> toast("Pega un enlace de X o Instagram")
            1 -> enqueue(urls)
            else -> selectLinks(urls)
        }
    }

    private fun enqueue(urls: List<String>) {
        DownloadService.enqueue(this, urls)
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
            adapter.submit(items)
            findViewById<View>(R.id.btnSources).visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun openItem(item: History.Item) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(item.uri), item.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(i) }.onFailure { toast("El archivo ya no está") }
    }

    private fun itemMenu(item: History.Item, anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Compartir")
            menu.add(0, 2, 1, "Abrir el post original")
            menu.add(0, 3, 2, "Copiar enlace")
            menu.add(0, 4, 3, "Quitar de la lista")
            menu.add(0, 5, 4, "Borrar el archivo")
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
                    5 -> {
                        val ok = runCatching { contentResolver.delete(Uri.parse(item.uri), null, null) }.getOrDefault(0) > 0
                        History.remove(this@MainActivity, item.uri)
                        toast(if (ok) "Archivo borrado" else "Quitado de la lista (bórralo desde la galería)")
                    }
                }
                true
            }
        }.show()
    }

    private fun snack(msg: String) = Snackbar.make(findViewById(R.id.root), msg, Snackbar.LENGTH_LONG).show()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
