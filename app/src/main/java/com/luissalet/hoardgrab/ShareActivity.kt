package com.luissalet.hoardgrab

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/** Keep a single share instant. Review several downloads together. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val urls = Links.extractAll(intent?.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: intent?.dataString)
        val quick = Preferences.prefs(this).getBoolean("quick", true)
        when {
            urls.isEmpty() -> Toast.makeText(this, "No hay ningún enlace en lo compartido", Toast.LENGTH_SHORT).show()
            urls.size == 1 && quick && urls.first() !in History.sources(this) -> {
                DownloadService.enqueue(this, urls)
                Toast.makeText(this, if (Transfers.state.value.hold.isBlank()) "Descargando de " + Links.platform(urls.first()) + "…" else "En cola · descarga en pausa", Toast.LENGTH_SHORT).show()
            }
            else -> startActivity(
                Intent(this, MainActivity::class.java)
                    .putExtra(Intent.EXTRA_TEXT, urls.joinToString("\n"))
                    .putExtra(MainActivity.REVIEW, true),
            )
        }
        finish()
    }
}
