package com.luissalet.hoardgrab

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Environment
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class Format(val label: String) {
    AUTO("Original"), HD("Hasta 1080p"), COMPACT("Hasta 720p"), AUDIO("Solo audio · M4A");

    companion object {
        fun read(key: String?) = entries.firstOrNull { it.name == key } ?: AUTO
    }
}

object Preferences {
    fun prefs(ctx: Context) = ctx.getSharedPreferences("preferences", 0)

    fun format(ctx: Context, site: String) = with(prefs(ctx)) {
        Format.read(getString("format.$site", getString("format", null)))
    }

    /** Evaluate restrictions at the start of each item, never interrupt a file being written. */
    fun hold(ctx: Context): String? {
        val prefs = prefs(ctx)
        if (prefs.getBoolean("wifi", false)) {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            if (cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true)
                return "Conéctate a una red wifi y pulsa Reanudar."
        }
        val battery = ctx.getSystemService(BatteryManager::class.java)
        if (prefs.getBoolean("battery", false) && !battery.isCharging &&
            battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 0..19)
            return "Batería por debajo del 20 %. Conecta el cargador y pulsa Reanudar."
        if (prefs.getBoolean("space", false) && Environment.getDataDirectory().usableSpace < 512L * 1024 * 1024)
            return "Quedan menos de 512 MB. Libera espacio y pulsa Reanudar."
        return null
    }
}

data class Transfer(val url: String, val format: Format, val error: String = "", val selection: String = "") {
    val site get() = Links.platform(url)
}

data class QueueState(val items: List<Transfer> = emptyList(), val hold: String = "") {
    val ready get() = items.filter { it.error.isEmpty() }
    fun add(incoming: List<Transfer>): QueueState {
        val keys = incoming.map { it.url }.toSet()
        return copy(items = (items.filterNot { it.error.isNotEmpty() && it.url in keys } + incoming).distinctBy { it.url })
    }

    fun finish(item: Transfer, error: String?): QueueState {
        val remaining = items - item
        return copy(items = if (error == null) remaining else remaining + item.copy(error = error))
    }

    fun encode(): String {
        val array = JSONArray()
        items.forEach {
            array.put(JSONObject().put("url", it.url).put("format", it.format.name).put("error", it.error).put("selection", it.selection))
        }
        return JSONObject().put("items", array).put("hold", hold).toString()
    }

    companion object {
        fun decode(raw: String): QueueState {
            val obj = JSONObject(raw)
            val array = obj.getJSONArray("items")
            return QueueState(List(array.length()) {
                val row = array.getJSONObject(it)
                Transfer(row.getString("url"), Format.read(row.optString("format")), row.optString("error"), row.optString("selection"))
            }, obj.optString("hold"))
        }
    }
}

/** Main-thread mutations. An interrupted entry remains pending until explicitly resumed. */
object Transfers {
    val state = MutableStateFlow(QueueState())
    private lateinit var context: Context

    fun init(ctx: Context) {
        if (::context.isInitialized) return
        context = ctx.applicationContext
        val raw = context.getSharedPreferences("downloads", 0).getString("queue", null) ?: return
        val restored = runCatching { QueueState.decode(raw) }.getOrNull() ?: return
        update {
            if (restored.ready.isNotEmpty() && restored.hold.isBlank())
                restored.copy(hold = "Descargas interrumpidas. Reanuda para volver a intentarlo.")
            else restored
        }
    }

    fun update(transform: (QueueState) -> QueueState) {
        val next = transform(state.value)
        context.getSharedPreferences("downloads", 0).edit().putString("queue", next.encode()).apply()
        state.value = next
        GrabState.pending.value = next.ready.size
    }

    fun resume(ctx: Context) {
        update { it.copy(hold = "") }
        if (state.value.ready.isNotEmpty()) DownloadService.start(ctx)
    }
}
