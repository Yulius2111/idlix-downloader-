package com.maglev.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import com.maglev.hls.Variant
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.maglev.hls.HlsDownloadManager
import kotlinx.coroutines.*
import java.io.File
import java.util.TreeSet
import kotlin.math.max

/**
 * Playerku: putar master m3u8 layar penuh; kualitas dan audio otomatis.
 * Subtitle English dicari otomatis dari addon Stremio; pengaturan ada di tombol ⋮ kanan atas.
 */
class PlayerActivity : Activity() {
    private val scope = MainScope()
    private var player: ExoPlayer? = null
    private var variants: List<Variant> = emptyList()
    private var quality = 0   // 0 = belum dipilih

    private fun heights() = variants.map { it.height }.filter { it > 0 }.distinct()

    private fun playingHeight(): Int {
        val f = player?.videoFormat ?: return 0
        return variants.firstOrNull { it.bandwidth == f.peakBitrate.toLong() }?.height ?: f.height
    }

    /** Muat ulang dari posisi sekarang dengan master yang hanya berisi resolusi [h]. */
    private fun switchQuality(h: Int) {
        val p = player ?: return
        if (h == quality) return
        quality = h
        val playing = p.playWhenReady
        p.setMediaItem(buildItem(), p.currentPosition)
        p.prepare()
        p.playWhenReady = playing
        toast("Memuat ${h}p...", false)
    }

    private lateinit var view: PlayerView
    private var splash: View? = null

    private fun hideSplash(filled: Boolean = false) {
        val s = splash ?: return
        splash = null
        s.animate().alpha(0f).setStartDelay(if (filled) Art.FINISH_MS else 0L).setDuration(220).withEndAction { (s.parent as? FrameLayout)?.removeView(s) }.start()
    }
    private lateinit var overlay: CaptionOverlay
    private lateinit var taps: TapGestures
    private var fileStarts: List<Long> = emptyList()   // awal tiap baris dari file subtitle terpasang
    private val seen = TreeSet<Long>()                 // awal baris yang pernah tampil (cadangan)
    private var lastCue = ""
    private var jumped = false                          // baris pertama setelah seek bisa dari tengah kalimat

    private var url = ""
    private var title = ""
    private var season: Int? = null
    private var episode: Int? = null
    private var year: Int? = null
    private var pageSubs: List<MediaItem.SubtitleConfiguration> = emptyList()
    private var chosen: MediaItem.SubtitleConfiguration? = null
    private var picker: AlertDialog? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String, long: Boolean = true) =
        Toast.makeText(this, s, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    private lateinit var settings: PlayerSettings

    private fun setFill(fill: Boolean) {
        view.resizeMode = if (fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    private fun immersive() {
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = PlayerView(this)
        val ripple = RippleView(this)
        val root = FrameLayout(this).apply { addView(view); addView(ripple, FrameLayout.LayoutParams(-1, -1)) }
        overlay = CaptionOverlay(this, WordHistory(this), { player?.pause() }, { player?.play() }).also { it.attach(root) }
        // video mengisi sampai area kamera/notch (tanpa garis hitam di kiri)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            rotationAnimation = WindowManager.LayoutParams.ROTATION_ANIMATION_CROSSFADE
        }
        settings = PlayerSettings(this, overlay, { setFill(it) }, { changeSubtitle() },
            { Triple(heights(), quality, playingHeight()) }, { switchQuality(it) }) { open ->
            if (open) view.showController() else view.hideController()
        }
        val menuBtn = settings.button()
        root.addView(menuBtn, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(16); rightMargin = dp(24)
        })
        val swipe = SwipeControls(this, root)
        val magnet = intent.getStringExtra("magnet")
        val imdb = intent.getStringExtra("imdb").orEmpty()
        if (magnet != null) {
            val art = "https://images.metahub.space"
            Art.load(intent.getStringExtra("release").orEmpty(),
                if (imdb.isEmpty()) "" else "$art/logo/medium/$imdb/img",
                if (imdb.isEmpty()) "" else "$art/background/medium/$imdb/img")
            Art.begin(this, torrent = true)
        }
        val splash = if (intent.getBooleanExtra("art", false)) LoadingSplash(this) else null
        splash?.let { root.addView(it, FrameLayout.LayoutParams(-1, -1)); this.splash = it }
        setContentView(root)
        view.subtitleView?.visibility = View.GONE   // subtitle digambar CaptionOverlay (kata bisa diketuk)
        immersive()
        if (splash != null) @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        view.findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.visibility = View.GONE
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            overlay.setControls(v == View.VISIBLE)
        })
        setFill(settings.fill)
        settings.applyStyle()
        view.controllerHideOnTouch = false   // ketukan tidak menyembunyikan kontrol (kontrol hilang sendiri)
        taps = TapGestures(this, ripple, { overlay.popupOpen },
            { player?.let { p -> if (p.playWhenReady) p.pause() else p.play() } },
            { back -> previousSubtitle(back) }, swipe)
        taps.attach(view)
        view.controllerAutoShow = false
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)   // indikator saat buffering
        view.controllerShowTimeoutMs = 0
        view.setShowRewindButton(false); view.setShowFastForwardButton(false)
        view.setShowPreviousButton(false); view.setShowNextButton(false)
        view.hideController()

        if (magnet != null) { startTorrent(magnet, imdb, root); return }
        url = intent.getStringExtra("url") ?: return finish()
        title = intent.getStringExtra("title").orEmpty()
        season = intent.getIntExtra("season", -1).takeIf { it >= 0 }
        episode = intent.getIntExtra("episode", -1).takeIf { it >= 0 }
        year = intent.getIntExtra("year", -1).takeIf { it > 0 }
        @Suppress("UNCHECKED_CAST")
        val headers = intent.getSerializableExtra("headers") as? HashMap<String, String> ?: HashMap()
        pageSubs = intent.getStringArrayListExtra("subs").orEmpty().mapNotNull { s ->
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
            variants = hls.preparePlayback(url, headers)
            // default 720p; kalau tidak ada 1080p; selain itu yang terdekat ke 720p
            val ada = heights()
            quality = listOf(720, 1080).firstOrNull { it in ada } ?: ada.minByOrNull { kotlin.math.abs(it - 720) } ?: 0
            launch { while (isActive) { hls.tokens.tick(url); delay(30_000) } }   // juga saat pause
            val http = OkHttpDataSource.Factory(hls.client).setDefaultRequestProperties(headers)
            attach(DefaultMediaSourceFactory(QualityDataSource.Factory(DefaultDataSource.Factory(this@PlayerActivity, http), url) { quality }))
        }
        autoSubtitle()
    }

    private var isTorrent = false
    @Volatile private var readAt = 0L
    private val readBytes = java.util.concurrent.atomic.AtomicLong()
    private var status: TextView? = null

    /** Jalankan mesin torrent, tampilkan jumlah peer di bawah loading, lalu putar dari server lokal. */
    private fun startTorrent(magnet: String, imdb: String, root: FrameLayout) {
        isTorrent = true
        val kind = intent.getStringExtra("type").orEmpty()
        season = intent.getIntExtra("season", -1).takeIf { it >= 0 }
        episode = intent.getIntExtra("episode", -1).takeIf { it >= 0 }
        val info = TextView(this).apply {
            setTextColor(0xCCFFFFFF.toInt()); textSize = 13f; gravity = Gravity.CENTER
            text = "Mencari peer..."
        }
        status = info
        root.addView(info, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(28) })
        scope.launch {
            while (isActive && status != null) {
                delay(1000)
                TorrentEngine.status()?.let {
                    val p = player
                    info.text = if (p == null) it else
                        "$it\ndibaca ${readBytes.get() shr 10} KB  •  posisi ${readAt shr 20} MB  •  status ${p.playbackState}  •  buffer ${p.totalBufferedDuration / 1000} dtk"
                }
            }
        }
        // judul dan tahun untuk subtitle
        scope.launch {
            val meta = withContext(Dispatchers.IO) { TorrentLink.meta(kind, imdb) }
            if (meta != null) { title = meta.first; year = meta.second }
            autoSubtitle()
        }
        scope.launch {
            val r = TorrentEngine.start(this@PlayerActivity, magnet, intent.getIntExtra("fileIdx", -1))
            if (r.url == null) { status = null; info.text = r.error; hideSplash(); toast("Torrent gagal: ${r.error}"); return@launch }
            url = r.url
            val http = DefaultHttpDataSource.Factory()
                .setDefaultRequestProperties(mapOf("Authorization" to r.authorization))
                .setConnectTimeoutMs(30_000).setReadTimeoutMs(60_000)
                .setTransferListener(object : androidx.media3.datasource.TransferListener {
                    override fun onTransferInitializing(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, n: Boolean) {}
                    override fun onTransferStart(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, n: Boolean) { readAt = d.position }
                    override fun onBytesTransferred(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, n: Boolean, bytes: Int) { readBytes.addAndGet(bytes.toLong()) }
                    override fun onTransferEnd(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, n: Boolean) {}
                })
            attach(DefaultMediaSourceFactory(DefaultDataSource.Factory(this@PlayerActivity, http)))
        }
    }

    private fun attach(sources: DefaultMediaSourceFactory) {
            val p = ExoPlayer.Builder(this, DefaultRenderersFactory(this)
                    // audio pakai FFmpeg dulu; decoder bawaan HP dicoba lagi kalau yang utama gagal
                    .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                    .setEnableDecoderFallback(true))
                // cadangan 2 menit supaya pergantian token tidak terasa
                .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(50_000, 120_000, 1500, 3000).build())
                .setMediaSourceFactory(sources).build()
            player = p
            view.player = p
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setPreferredTextLanguages("en", "id", "in")
                .setSelectUndeterminedTextLanguage(true).build()
            p.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    reveal()
                }

                // cadangan kalau sinyal gambar pertama tidak datang: video sudah jalan, loading harus hilang
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) reveal()
                }

                private fun reveal() {
                    status?.let { s -> (s.parent as? FrameLayout)?.removeView(s); status = null }
                    if (this@PlayerActivity.splash != null) { Art.played(); hideSplash(true) }
                }

                override fun onPlayerError(error: PlaybackException) {
                    hideSplash()
                    // sebut format yang gagal supaya ketahuan video atau audio
                    val format = (error as? ExoPlaybackException)
                        ?.takeIf { it.type == ExoPlaybackException.TYPE_RENDERER }?.rendererFormat
                    val detail = format?.let { "\n${it.sampleMimeType} ${it.codecs.orEmpty()} ${it.width}x${it.height}" }.orEmpty()
                    toast("Gagal memutar: ${error.errorCodeName}$detail")
                }

                override fun onPositionDiscontinuity(a: Player.PositionInfo, b: Player.PositionInfo, reason: Int) {
                    jumped = true; lastCue = ""
                }

                // bukti resolusi yang benar-benar tampil
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.height > 0) toast("Tampil: ${videoSize.width}x${videoSize.height}", false)
                }

                override fun onCues(cueGroup: CueGroup) {
                    val t = cueGroup.cues.mapNotNull { it.text?.toString() }.distinct().joinToString("\n")
                        .replace(Regex("<[^>]*>|\\{[^}]*\\}"), "").trim()
                    if (t.isNotEmpty() && t != lastCue) {
                        val at = cueGroup.presentationTimeUs / 1000
                        if (!jumped && at >= 0) seen.add(at)
                        jumped = false
                    }
                    lastCue = t
                    overlay.setText(t)
                }
            })
            p.setMediaItem(buildItem())
            p.prepare()
            p.play()
    }

    private fun buildItem(): MediaItem = MediaItem.Builder().setUri(url)
        .setMimeType(if (isTorrent) null else MimeTypes.APPLICATION_M3U8)   // torrent: format dibaca dari isi file
        .setSubtitleConfigurations(listOfNotNull(chosen) + pageSubs).build()

    /** Cari subtitle English di Stremio, pasang otomatis, dan kasih tahu lewat toast. */
    private fun autoSubtitle() {
        if (title.isBlank()) { toast("Judul tidak terbaca. Ketuk Ganti subtitle untuk cari manual"); return }
        scope.launch {
            val found = try {
                withContext(Dispatchers.IO) { AutoSubtitle.find(cacheDir, title, season, episode, year) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { null }
            if (found == null) {
                toast("Subtitle tidak ketemu. Ketuk Ganti subtitle untuk cari manual")
            } else {
                applySubtitle(found.file)
            }
        }
    }

    /** Mundur [back] baris subtitle. Status play/pause tidak diubah. Tanpa subtitle: mundur 5 detik per kali. */
    private fun previousSubtitle(back: Int) {
        val p = player ?: return
        val t = p.currentPosition
        // daftar dari file hanya dipakai kalau file itu memang yang sedang tampil
        val fileActive = p.currentTracks.groups.any { g ->
            g.type == C.TRACK_TYPE_TEXT && g.isSelected && g.getTrackFormat(0).id?.contains("chosen") == true
        }
        val starts = if (fileActive && fileStarts.isNotEmpty()) fileStarts else seen.toList()
        if (starts.isEmpty()) { p.seekTo(max(0L, t - 5000L * back)); return }
        var cur = 0
        for (i in starts.indices) { if (starts[i] <= t) cur = i else break }
        val to = starts[max(0, cur - back)]
        p.seekTo(to)
    }

    /** Pasang subtitle dari file, lanjut dari posisi sekarang. */
    private fun applySubtitle(file: File) {
        seen.clear()
        fileStarts = try { SubtitleCues.starts(file.readText()) } catch (_: Exception) { emptyList() }
        chosen = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
            .setMimeType(if (file.name.endsWith(".vtt")) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP)
            .setId("chosen").setLanguage("en").setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val p = player ?: return
        val pos = p.currentPosition
        val playing = p.playWhenReady
        p.setMediaItem(buildItem(), pos)
        p.prepare()
        p.playWhenReady = playing
    }

    /** Cari manual: ubah judul/season/episode, atau ambil file dari HP. */
    private fun changeSubtitle() {
        val prefs = getSharedPreferences("shell", MODE_PRIVATE)
        val pk = SubtitlePicker(this, prefs, { SubtitlePicker.Guess(title, season, episode, year) }, { pickLocal() }) { uri ->
            picker?.dismiss()
            uri.path?.let { applySubtitle(File(it)) }
        }
        pk.compact = true
        picker = pk.build().also {
            it.show()
            it.window?.apply { setGravity(Gravity.TOP); setLayout(dp(440), WindowManager.LayoutParams.WRAP_CONTENT) }
        }
    }

    @Suppress("DEPRECATION")
    private fun pickLocal() {
        startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE)
        }, 4713)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 4713 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        scope.launch {
            val f = withContext(Dispatchers.IO) {
                try {
                    val text = contentResolver.openInputStream(uri)?.use { String(it.readBytes(), Charsets.UTF_8) }
                        ?.removePrefix("\uFEFF")
                    if (text == null || "-->" !in text) null else {
                        val ext = if (text.trimStart().startsWith("WEBVTT")) "vtt" else "srt"
                        File(File(cacheDir, "subs").apply { mkdirs() }, "local_${System.currentTimeMillis()}.$ext")
                            .also { it.writeText(text, Charsets.UTF_8) }
                    }
                } catch (_: Exception) { null }
            }
            if (f == null) toast("File subtitle tidak bisa dibaca") else {
                picker?.dismiss(); applySubtitle(f)
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (overlay.popupOpen) overlay.closePopup(true) else super.onBackPressed()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION") overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    override fun onStop() { player?.pause(); super.onStop() }

    override fun onDestroy() {
        scope.cancel()
        taps.cancel()
        picker?.dismiss()
        player?.release()
        if (isTorrent) TorrentEngine.stop()
        super.onDestroy()
    }
}
