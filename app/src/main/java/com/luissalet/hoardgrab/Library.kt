package com.luissalet.hoardgrab

import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder

data class LibraryFilter(
    val query: String = "",
    val kind: String = "",
    val platform: String = "",
    val favorites: Boolean = false,
    val collection: String = "",
    val since: Long = 0,
) {
    fun matches(item: History.Item): Boolean {
        if (favorites && !item.favorite || since > item.ts) return false
        if (platform.isNotEmpty() && item.platform != platform) return false
        if (collection.isNotEmpty() && item.collection != collection) return false
        if (kind == "gif" && item.mime != "image/gif") return false
        if (kind == "image" && item.mime == "image/gif") return false
        if (kind != "gif" && kind.isNotEmpty() && !item.mime.startsWith("$kind/")) return false
        return listOf(item.title, item.name, item.author, item.source, item.platform, item.collection)
            .any { it.contains(query.trim(), ignoreCase = true) }
    }
}

class Library(private val activity: MainActivity, private val adapter: HistoryAdapter) {
    private val chips = activity.findViewById<LinearLayout>(R.id.chips)
    private val search = activity.findViewById<EditText>(R.id.search)
    private var filter = LibraryFilter()
    private var items = emptyList<History.Item>()
    private var date = "Fecha"
    private val types = mapOf("" to "Todo", "video" to "Vídeo", "image" to "Foto", "gif" to "GIF", "audio" to "Audio")

    init {
        activity.findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(activity)
            adapter = this@Library.adapter
            ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.RIGHT) {
                override fun onMove(list: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder) = false
                override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {
                    val index = holder.bindingAdapterPosition
                    val item = this@Library.adapter.at(index) ?: return
                    this@Library.adapter.notifyItemChanged(index)
                    History.edit(activity, item.uri) { it.copy(favorite = !it.favorite) }
                }
            }).attachToRecyclerView(this)
        }
        search.doAfterTextChanged {
            filter = filter.copy(query = it.toString())
            render()
        }
        rebuild()
    }

    fun load(history: List<History.Item>) {
        items = history
        activity.findViewById<MaterialButton>(R.id.recent).text =
            if (items.isEmpty()) "Abrir biblioteca" else "Biblioteca · ${items.size} archivos"
        render()
    }

    fun sources() = items.filter(filter::matches).map { Links.normalize(it.source) }.distinct()

    private fun render() {
        val shown = items.filter(filter::matches)
        adapter.submit(shown)
        activity.findViewById<TextView>(R.id.libraryCount).text = "${shown.size} de ${items.size}"
        activity.findViewById<View>(R.id.btnSources).visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
        activity.findViewById<TextView>(R.id.empty).apply {
            visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            setText(if (items.isEmpty()) R.string.empty else R.string.no_results)
        }
    }

    private fun chip(title: String, active: Boolean, action: () -> Unit) {
        chips.addView(Chip(activity).apply {
            text = title
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                marginEnd = (6 * resources.displayMetrics.density).toInt()
            }
            isCheckable = true
            isChecked = active
            setOnClickListener {
                action()
                rebuild()
            }
        })
    }

    private fun choose(title: String, labels: List<String>, apply: (Int) -> Unit) {
        MaterialAlertDialogBuilder(activity).setTitle(title).setItems(labels.toTypedArray()) { _, i ->
            apply(i)
            rebuild()
        }.show()
    }

    private fun rebuild() {
        chips.removeAllViews()
        chip("Favoritos", filter.favorites) { filter = filter.copy(favorites = !filter.favorites) }
        chip(types.getValue(filter.kind), filter.kind.isNotEmpty()) {
            choose("Tipo de archivo", types.values.toList()) { filter = filter.copy(kind = types.keys.elementAt(it)) }
        }
        chip(filter.platform.ifEmpty { "Plataforma" }, filter.platform.isNotEmpty()) {
            val sites = items.map { it.platform }.distinct().sorted()
            choose("Plataforma", listOf("Todas") + sites) { filter = filter.copy(platform = sites.getOrNull(it - 1).orEmpty()) }
        }
        chip(filter.collection.ifEmpty { "Colección" }, filter.collection.isNotEmpty()) {
            val names = items.map { it.collection }.filter { it.isNotBlank() }.distinct().sorted()
            choose("Colección", listOf("Todas") + names) { filter = filter.copy(collection = names.getOrNull(it - 1).orEmpty()) }
        }
        chip(date, filter.since > 0) {
            val dates = listOf("Fecha", "Últimas 24 h", "7 días", "30 días")
            choose("Fecha", dates) {
                date = dates[it]
                filter = filter.copy(since = if (it == 0) 0 else System.currentTimeMillis() - listOf(0, 1, 7, 30)[it] * 86400000L)
            }
        }
        if (filter.copy(query = "") != LibraryFilter()) {
            chip("Limpiar", false) { filter = LibraryFilter(); date = "Fecha"; search.text.clear() }
        }
        render()
    }

    fun collection(item: History.Item) {
        val names = items.map { it.collection }.filter { it.isNotBlank() }.distinct().sorted()
        MaterialAlertDialogBuilder(activity).setTitle("Guardar en colección")
            .setItems((listOf("Nueva colección", "Sin colección") + names).toTypedArray()) { _, which ->
                if (which == 0) {
                    val field = EditText(activity).apply { hint = "Nombre"; setSingleLine() }
                    MaterialAlertDialogBuilder(activity).setTitle("Nueva colección").setView(field)
                        .setPositiveButton("Guardar") { _, _ ->
                            val name = field.text.toString().trim()
                            if (name.isNotEmpty()) History.edit(activity, item.uri) { it.copy(collection = name) }
                        }.setNegativeButton("Cancelar", null).show()
                } else History.edit(activity, item.uri) { it.copy(collection = names.getOrNull(which - 2).orEmpty()) }
            }.show()
    }
}
