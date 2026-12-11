package com.luissalet.hoardgrab

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ViewerActivity : AppCompatActivity() {
    private var video: VideoView? = null
    private var position = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: return finish()
        val root = FrameLayout(this)
        setContentView(root)
        root.padForSystemBars()
        if (intent.type?.startsWith("image/") == true) {
            val image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            root.addView(image)
            lifecycleScope.launch {
                val drawable = withContext(Dispatchers.IO) {
                    runCatching {
                        ImageDecoder.decodeDrawable(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                            val size = maxOf(info.size.width, info.size.height)
                            decoder.setTargetSampleSize(maxOf(1, (size + 3071) / 3072))
                        }
                    }.getOrNull()
                } ?: return@launch unavailable()
                image.setImageDrawable(drawable)
                (drawable as? AnimatedImageDrawable)?.start()
            }
        } else {
            position = savedInstanceState?.getInt("position") ?: 0
            val audio = intent.type?.startsWith("audio/") == true
            val player = VideoView(this)
            video = player
            root.addView(player, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            val controller = MediaController(this)
            player.setMediaController(controller)
            player.setOnErrorListener { _, _, _ -> unavailable(); true }
            player.setOnPreparedListener {
                if (position > 0) player.seekTo(position)
                if (audio) controller.show(0)
            }
            player.setVideoURI(uri)
            player.start()
        }
        val close = com.google.android.material.button.MaterialButton(this)
        close.text = "Cerrar"
        close.setOnClickListener { finish() }
        root.addView(close, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
    }

    private fun unavailable() {
        Toast.makeText(this, "No se puede reproducir. Prueba «Abrir con otra app».", Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onPause() {
        video?.let {
            position = it.currentPosition
            it.pause()
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("position", position)
        super.onSaveInstanceState(outState)
    }
}
