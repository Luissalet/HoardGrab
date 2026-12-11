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
        when (urls.size) {
            0 -> Toast.makeText(this, "No hay ningún enlace en lo compartido", Toast.LENGTH_SHORT).show()
            1 -> {
                DownloadService.enqueue(this, urls)
                Toast.makeText(this, "Descargando de " + Links.platform(urls.first()) + "…", Toast.LENGTH_SHORT).show()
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
