package com.maglev.browser

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.maglev.hls.HlsDownloadManager
import kotlinx.coroutines.*

/** Playerku: putar master m3u8 layar penuh; kualitas, audio, dan subtitle otomatis. */
class PlayerActivity : Activity() {
    private val scope = MainScope()
    private var player: ExoPlayer? = null

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val view = PlayerView(this)
        setContentView(view)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        view.findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.visibility = View.GONE

        val url = intent.getStringExtra("url") ?: return finish()
        @Suppress("UNCHECKED_CAST")
        val headers = intent.getSerializableExtra("headers") as? HashMap<String, String> ?: HashMap()
        val subs = intent.getStringArrayListExtra("subs").orEmpty().mapNotNull { s ->
            val path = Uri.parse(s).path.orEmpty().lowercase()
            val mime = when {
                path.endsWith(".vtt") -> MimeTypes.TEXT_VTT
                path.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
                else -> return@mapNotNull null
            }
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(s)).setMimeType(mime).setLanguage("id").build()
        }
        val hls = HlsDownloadManager.get(this)
        scope.launch {
            hls.preparePlayback(url, headers)
            val source = OkHttpDataSource.Factory(hls.client).setDefaultRequestProperties(headers)
            val p = ExoPlayer.Builder(this@PlayerActivity)
                .setMediaSourceFactory(DefaultMediaSourceFactory(source)).build()
            player = p
            view.player = p
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setPreferredTextLanguages("id", "in", "en")
                .setSelectUndeterminedTextLanguage(true).build()
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    Toast.makeText(this@PlayerActivity, "Gagal memutar: ${error.errorCodeName}", Toast.LENGTH_LONG).show()
                }
            })
            p.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8)
                .setSubtitleConfigurations(subs).build())
            p.prepare()
            p.play()
        }
    }

    override fun onStop() { player?.pause(); super.onStop() }

    override fun onDestroy() {
        scope.cancel()
        player?.release()
        super.onDestroy()
    }
}
