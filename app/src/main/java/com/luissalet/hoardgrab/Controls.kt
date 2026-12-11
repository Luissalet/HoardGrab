package com.luissalet.hoardgrab

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.bottomnavigation.BottomNavigationView

class Controls(private val activity: MainActivity) {
    private val prefs = Preferences.prefs(activity)
    private fun button(id: Int) = activity.findViewById<MaterialButton>(id)
    private val nav = activity.findViewById<BottomNavigationView>(R.id.nav)
    private val pages = mapOf(
        R.id.navHome to R.id.downloadPage, R.id.navQueue to R.id.queue,
        R.id.navLibrary to R.id.libraryPage, R.id.navSettings to R.id.settings,
    )
    var formatOverride: Format? = null
        private set

    init {
        nav.setOnItemSelectedListener { item ->
            pages.forEach { (key, page) -> activity.findViewById<View>(page).isVisible = key == item.itemId }
            activity.findViewById<TextView>(R.id.pageTitle).text =
                if (item.itemId == R.id.navHome) "Hoard Grab" else item.title
            activity.currentFocus?.clearFocus()
            val root = activity.findViewById<View>(R.id.root)
            androidx.core.view.WindowInsetsControllerCompat(activity.window, root)
                .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
            true
        }
        button(R.id.recent).setOnClickListener { show(R.id.navLibrary) }
        button(R.id.pause).setOnClickListener {
            if (Transfers.state.value.hold.isBlank())
                Transfers.update { it.copy(hold = "Cola en pausa") }
            else Transfers.resume(activity)
        }
        listOf(R.id.wifi to "wifi", R.id.battery to "battery", R.id.space to "space",
            R.id.prefix to "prefix", R.id.quick to "quick", R.id.dedup to "dedup").forEach { (id, key) ->
            activity.findViewById<MaterialSwitch>(id).apply {
                isChecked = prefs.getBoolean(key, key == "quick")
                setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply() }
            }
        }
        button(R.id.format).setOnClickListener {
            choose("Para esta descarga", listOf("Según ajustes") + Format.entries.map { it.label }) {
                formatOverride = Format.entries.getOrNull(it - 1)
                refresh()
            }
        }
        button(R.id.defaultFormat).setOnClickListener {
            choose("Formato predeterminado", Format.entries.map { it.label }) {
                prefs.edit().putString("format", Format.entries[it].name).apply()
                refresh()
            }
        }
        button(R.id.siteFormat).setOnClickListener {
            val sites = Links.platforms
            choose("Formato por plataforma", sites.map { "$it · " + Preferences.format(activity, it).label }) { i ->
                val key = "format." + sites[i]
                choose(sites[i], listOf("Predeterminado") + Format.entries.map { it.label }) {
                    prefs.edit().putString(key, Format.entries.getOrNull(it - 1)?.name).apply()
                    refresh()
                }
            }
        }
        button(R.id.folders).setOnClickListener {
            choose("Organizar carpetas", folders.values.toList()) {
                prefs.edit().putString("folders", folders.keys.elementAt(it)).apply()
                refresh()
            }
        }
        button(R.id.theme).setOnClickListener {
            choose("Tema", themes.values.toList()) {
                val theme = themes.keys.elementAt(it)
                prefs.edit().putInt("theme", theme).apply()
                AppCompatDelegate.setDefaultNightMode(theme)
                refresh()
            }
        }
        refresh()
    }

    private val folders get() = mapOf("" to "Una carpeta", "platform" to "Plataforma", "author" to "Autor", "month" to "Mes")
    private val themes get() = mapOf(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM to "Sistema",
        AppCompatDelegate.MODE_NIGHT_YES to "Oscuro", AppCompatDelegate.MODE_NIGHT_NO to "Claro")

    fun show(id: Int) { nav.selectedItemId = id }

    fun resetFormat() {
        formatOverride = null
        refresh()
    }

    fun refresh() {
        button(R.id.format).text = "Formato · " + (formatOverride?.label ?: "Según ajustes")
        button(R.id.defaultFormat).text = "Predeterminado · " + Format.read(prefs.getString("format", null)).label
        button(R.id.folders).text = "Carpetas · " + folders[prefs.getString("folders", "")]
        button(R.id.theme).text = "Tema · " + themes[prefs.getInt("theme", AppCompatDelegate.MODE_NIGHT_YES)]
    }

    private fun choose(title: String, labels: List<String>, action: (Int) -> Unit) {
        MaterialAlertDialogBuilder(activity).setTitle(title).setItems(labels.toTypedArray()) { _, i ->
            action(i)
        }.show()
    }

    fun renderQueue(state: QueueState, active: String?) {
        val panel = activity.findViewById<LinearLayout>(R.id.jobs)
        panel.removeAllViews()
        if (state.items.isEmpty()) nav.removeBadge(R.id.navQueue)
        else nav.getOrCreateBadge(R.id.navQueue).number = state.items.size
        fun caption(text: String) {
            panel.addView(TextView(activity).apply { this.text = text; setPadding(12, 24, 12, 24) })
        }
        button(R.id.pause).apply {
            isVisible = state.ready.isNotEmpty() || state.hold.isNotEmpty()
            text = if (state.hold.isBlank()) "Pausar cola" else "Reanudar"
        }
        if (state.hold.isNotEmpty()) caption(state.hold)
        if (state.items.isEmpty()) caption("No hay descargas pendientes.")
        for (item in state.items) {
            val running = item.url == active
            val status = when {
                running -> "En curso"
                item.error.isNotEmpty() -> "Error · " + item.error
                else -> "Pendiente"
            }
            panel.addView(MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "${item.site} · ${item.format.label}\n${item.url.substringAfter("://").take(72)}\n$status"
                textAlignment = View.TEXT_ALIGNMENT_TEXT_START
                setSingleLine(false)
                val padding = (14 * resources.displayMetrics.density).toInt()
                setPaddingRelative(padding, padding, padding, padding)
                setOnClickListener { actions(item) }
            })
        }
    }

    private fun actions(item: Transfer) {
        val actions = linkedMapOf<String, () -> Unit>()
        if (item.url == GrabState.current.value?.url) {
            actions["Cancelar descarga"] = { DownloadService.cancel(activity) }
        } else {
            if (item.error.isNotBlank()) {
                actions["Reintentar"] = {
                    Transfers.update { it.add(listOf(item.copy(error = ""))) }
                    if (Transfers.state.value.hold.isEmpty()) DownloadService.start(activity)
                }
            } else {
                actions["Descargar a continuación"] = {
                    Transfers.update { state ->
                        val rest = (state.items - item).toMutableList()
                        val active = GrabState.current.value?.url
                        rest.add(if (active == null) 0 else rest.indexOfFirst { it.url == active } + 1, item)
                        state.copy(items = rest)
                    }
                }
            }
            actions["Quitar de la cola"] = { Transfers.update { it.finish(item, null) } }
        }
        choose(item.site, actions.keys.toList()) { i ->
            val stillActive = item.url == GrabState.current.value?.url
            if (item in Transfers.state.value.items && stillActive == actions.containsKey("Cancelar descarga"))
                actions.values.elementAt(i).invoke()
        }
    }
}
