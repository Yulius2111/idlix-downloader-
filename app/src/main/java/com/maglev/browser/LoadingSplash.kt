package com.maglev.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Gambar film yang sedang dibuka; dipakai bersama oleh browser dan playerku supaya tidak kedip. */
object Art {
    var title = ""
    var logo: Bitmap? = null
    var back: Bitmap? = null
    var onChange: (() -> Unit)? = null
    private var job: Job? = null
    private var full = false   // background asli sudah ada (bukan thumbnail sementara)
    private var lastThumb = ""

    // progres: satu kurva mulus, lamanya = rata-rata dari ketuk sampai video benar-benar jalan
    private var prefs: android.content.SharedPreferences? = null
    private var startAt = 0L
    private var doneAt = 0L
    private var doneFrom = 0f
    private var expected = DEFAULT_MS

    private fun now() = android.os.SystemClock.elapsedRealtime()

    private fun history(): List<Long> =
        prefs?.getString(historyKey, "").orEmpty().split(",").mapNotNull { it.toLongOrNull() }

    /** Rata-rata riwayat; dengan 5 data atau lebih, yang tercepat dan terlama dibuang. */
    private fun average(): Long {
        val h = history().sorted()
        val used = if (h.size >= 5) h.subList(1, h.size - 1) else h
        return if (used.isEmpty()) DEFAULT_MS else used.sum() / used.size
    }

    private var historyKey = "load_times"

    fun begin(c: Context, torrent: Boolean = false) {
        historyKey = if (torrent) "load_times_bt" else "load_times"
        prefs = c.applicationContext.getSharedPreferences("shell", Context.MODE_PRIVATE)
        expected = average()
        startAt = now(); doneAt = 0L
    }

    /** Video sudah jalan: simpan lamanya (10 terakhir) lalu isi bar sampai penuh. */
    fun played() {
        if (startAt == 0L || doneAt != 0L) return
        doneFrom = progress()
        doneAt = now()
        val took = (doneAt - startAt).coerceIn(1_000L, 120_000L)
        prefs?.edit()?.putString(historyKey, (history() + took).takeLast(10).joinToString(","))?.apply()
    }

    fun progress(): Float {
        if (doneAt != 0L) {
            val t = ((now() - doneAt) / FINISH_MS.toFloat()).coerceIn(0f, 1f)
            return doneFrom + (1f - doneFrom) * t
        }
        // lurus sampai 80%, lalu melambat halus (tanpa patahan) dan tidak pernah penuh sebelum video jalan
        val x = (now() - startAt).toFloat() / expected
        return if (x <= 0.8f) x else 0.8f + 0.19f * (1f - kotlin.math.exp(-(x - 0.8f) / 0.19f))
    }

    const val FINISH_MS = 250L
    private const val FALLBACK_WAIT_MS = 4_000L
    private const val DEFAULT_MS = 10_000L
    private val scope = MainScope()
    // unduhan disimpan supaya prefetch dan loading memakai gambar yang sama
    private val cache = LinkedHashMap<String, Deferred<Bitmap?>>()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun image(url: String): Deferred<Bitmap?> {
        cache[url]?.let { d ->
            if (!d.isCompleted || d.getCompleted() != null) return d
        }
        // ukuran asli TMDB terlalu besar, w1280 gambarnya sama
        val d = scope.async { bitmap(url.replace("/t/p/original/", "/t/p/w1280/")) }
        cache[url] = d
        while (cache.size > 6) cache.remove(cache.keys.first())
        return d
    }

    fun prefetch(logoUrl: String, backUrl: String) {
        if (logoUrl.isNotBlank()) image(logoUrl)
        if (backUrl.isNotBlank()) image(backUrl)
    }

    /** [keep] = true: film yang sama walau tulisan judulnya beda, gambar yang sudah tampil tidak dikosongkan. */
    fun load(name: String, logoUrl: String, backUrl: String, thumbUrl: String = "", keep: Boolean = false) {
        job?.cancel()
        // film yang sama: gambar lama dipertahankan supaya tidak kedip
        if (!keep && !name.equals(title, true)) { logo = null; back = null; full = false }
        if (!keep) lastThumb = thumbUrl
        title = name; onChange?.invoke()
        val pageLogo = image(logoUrl)
        val pageBack = image(backUrl)
        val thumb = if (lastThumb.isBlank()) null else image(lastThumb)
        val locked = keep && full   // background asli sudah tampil: jangan diganti lagi
        job = scope.launch {
            launch { thumb?.await()?.let { if (!full && back == null) { back = it; onChange?.invoke() } } }
            // masing-masing tampil begitu selesai, tidak saling menunggu
            launch { pageLogo.await()?.let { logo = it; onChange?.invoke() } }
            launch { pageBack.await()?.takeIf { !locked && it.width > it.height }?.let { back = it; full = true; onChange?.invoke() } }
        }.also { first ->
            scope.launch {
                first.join()
                // dari Continue: beri waktu gambar asli halaman dulu, supaya tidak ganti dua kali
                if (lastThumb.isNotBlank() && !full) delay(FALLBACK_WAIT_MS)
                if (job !== first || (logo != null && full) || name.isBlank()) return@launch
                val id = imdb(name) ?: return@launch
                val l = logo ?: image("https://images.metahub.space/logo/medium/$id/img").await()
                val g = if (full) back else image("https://images.metahub.space/background/medium/$id/img").await()
                if (job === first) {
                    logo = l
                    if (g != null) { back = g; full = true }
                    onChange?.invoke()
                }
            }
        }
    }

    private fun bytes(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000
        return c.inputStream.use { it.readBytes() }
    }

    private suspend fun bitmap(url: String): Bitmap? = withContext(Dispatchers.IO) {
        if (!url.startsWith("http")) null else try {
            val b = bytes(url)
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(b, 0, b.size, o)
            o.inSampleSize = 1
            while (o.outWidth / o.inSampleSize > 2000) o.inSampleSize *= 2
            o.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(b, 0, b.size, o)
        } catch (_: Exception) { null }
    }

    private suspend fun imdb(name: String): String? = withContext(Dispatchers.IO) {
        listOf("movie", "series").firstNotNullOfOrNull { type ->
            try {
                val json = String(bytes("https://v3-cinemeta.strem.io/catalog/$type/top/search=${Uri.encode(name)}.json"))
                val metas = JSONObject(json).getJSONArray("metas")
                (0 until metas.length()).map { metas.getJSONObject(it) }
                    .firstOrNull { it.optString("name").equals(name, true) }?.optString("id")?.takeIf { it.startsWith("tt") }
            } catch (_: Exception) { null }
        }
    }
}

/** Layar loading: background digelapkan, logo bernapas pelan. */
class LoadingSplash(c: Context) : FrameLayout(c) {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val under = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val back = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val logo = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER; alpha = 0.25f }
    private val fill = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val name = TextView(c).apply { setTextColor(Color.WHITE); textSize = 28f; gravity = Gravity.CENTER }
    private val center = FrameLayout(c).apply { addView(logo, LayoutParams(-1, -1)); addView(fill, LayoutParams(-1, -1)); addView(name, LayoutParams(-1, -1)) }
    private var shownBack: Bitmap? = null
    private var shownLogo: Bitmap? = null
    private var fade = false   // gambar yang sudah ada saat dipasang tampil langsung

    private val tick = object : Runnable {
        override fun run() {
            fill.setImageLevel((Art.progress() * 10000).toInt())
            // fase dari jam sistem: loading di browser dan di playerku selalu seukuran, jadi tidak meloncat
            val phase = (android.os.SystemClock.uptimeMillis() % PERIOD) / PERIOD.toFloat()
            val s = 1f + 0.025f * kotlin.math.sin(phase * 2f * Math.PI.toFloat())
            center.scaleX = s; center.scaleY = s
            postOnAnimation(this)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        isClickable = true
        addView(under, LayoutParams(-1, -1))
        addView(back, LayoutParams(-1, -1))
        addView(View(c).apply { setBackgroundColor(0x66000000) }, LayoutParams(-1, -1))
        addView(center, LayoutParams(dp(320), dp(130), Gravity.CENTER))
    }

    private fun fadeIn(v: View, ms: Long = 250L) { v.alpha = 0f; v.animate().alpha(1f).setDuration(ms).start() }

    private fun refresh() {
        val b = Art.back
        if (b !== shownBack) {
            val swap = shownBack != null
            under.setImageBitmap(if (b == null) null else shownBack)
            back.setImageBitmap(b)
            shownBack = b
            if (fade && b != null) fadeIn(back, if (swap) 600L else 250L)
        }
        val l = Art.logo
        if (l !== shownLogo) {
            shownLogo = l
            logo.setImageBitmap(l)
            fill.setImageDrawable(l?.let {
                android.graphics.drawable.ClipDrawable(android.graphics.drawable.BitmapDrawable(resources, it),
                    Gravity.LEFT, android.graphics.drawable.ClipDrawable.HORIZONTAL)
            })
            if (fade && l != null) fadeIn(center)
        }
        fill.setImageLevel((Art.progress() * 10000).toInt())
        name.text = if (l == null) Art.title else ""
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Art.onChange = { refresh() }; refresh(); fade = true; post(tick)
    }

    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }

    private companion object { const val PERIOD = 3600L }
}
