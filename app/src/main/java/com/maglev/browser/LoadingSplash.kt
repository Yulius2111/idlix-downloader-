package com.maglev.browser

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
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

    // progres: perkiraan dari rata-rata waktu sebelumnya, dipatok oleh kejadian nyata
    private var prefs: android.content.SharedPreferences? = null
    private var stageAt = 0L
    private var from = 0f
    private var to = 0.8f
    private var key = "t_link"
    private var shown = 0f

    private fun now() = android.os.SystemClock.elapsedRealtime()

    fun begin(c: Context) {
        prefs = c.applicationContext.getSharedPreferences("shell", Context.MODE_PRIVATE)
        stageAt = now(); from = 0f; to = 0.8f; key = "t_link"; shown = 0f
    }

    private fun average() = prefs?.getLong(key, if (key == "t_link") 12000L else 3000L) ?: 8000L

    private fun remember() {
        val took = now() - stageAt
        prefs?.edit()?.putLong(key, (average() * 2 + took) / 3)?.apply()
    }

    /** Link sudah ditemukan: lanjut ke tahap menunggu gambar pertama. */
    fun linkFound() { remember(); stageAt = now(); from = maxOf(shown, 0.8f); to = 1f; key = "t_play" }

    fun played() = remember()

    fun progress(): Float {
        val x = (now() - stageAt).toFloat() / average().coerceAtLeast(500L)
        // lurus sampai 90% dari tahap ini, lalu melambat supaya tidak pernah penuh sebelum waktunya
        val part = if (x < 0.9f) x else 0.9f + 0.09f * (1f - 1f / (1f + (x - 0.9f)))
        shown = maxOf(shown, from + (to - from) * part)
        return shown
    }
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

    fun load(name: String, logoUrl: String, backUrl: String) {
        job?.cancel()
        title = name; logo = null; back = null; onChange?.invoke()
        val pageLogo = image(logoUrl)
        val pageBack = image(backUrl)
        job = scope.launch {
            // masing-masing tampil begitu selesai, tidak saling menunggu
            launch { logo = pageLogo.await(); onChange?.invoke() }
            launch { back = pageBack.await()?.takeIf { it.width > it.height }; onChange?.invoke() }
        }.also { first ->
            scope.launch {
                first.join()
                if (job !== first || (logo != null && back != null) || name.isBlank()) return@launch
                val id = imdb(name) ?: return@launch
                val l = logo ?: image("https://images.metahub.space/logo/medium/$id/img").await()
                val g = back ?: image("https://images.metahub.space/background/medium/$id/img").await()
                if (job === first) { logo = l; back = g; onChange?.invoke() }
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

/** Layar loading: background digelapkan, logo berdenyut. */
class LoadingSplash(c: Context) : FrameLayout(c) {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val back = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val logo = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER; alpha = 0.25f }
    private val fill = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val tick = object : Runnable {
        override fun run() { fill.setImageLevel((Art.progress() * 10000).toInt()); postDelayed(this, 40) }
    }
    private val name = TextView(c).apply { setTextColor(Color.WHITE); textSize = 28f; gravity = Gravity.CENTER }
    private val center = FrameLayout(c).apply { addView(logo, LayoutParams(-1, -1)); addView(fill, LayoutParams(-1, -1)); addView(name, LayoutParams(-1, -1)) }
    private val pulse = ObjectAnimator.ofPropertyValuesHolder(center,
        PropertyValuesHolder.ofFloat(View.SCALE_X, 0.9f, 1.08f), PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.9f, 1.08f)
    ).apply { duration = 900; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE }

    init {
        setBackgroundColor(Color.BLACK)
        isClickable = true
        addView(back, LayoutParams(-1, -1))
        addView(View(c).apply { setBackgroundColor(0x66000000) }, LayoutParams(-1, -1))
        addView(center, LayoutParams(dp(320), dp(130), Gravity.CENTER))
    }

    private fun refresh() {
        back.setImageBitmap(Art.back)
        logo.setImageBitmap(Art.logo)
        fill.setImageDrawable(Art.logo?.let {
            android.graphics.drawable.ClipDrawable(android.graphics.drawable.BitmapDrawable(resources, it),
                Gravity.LEFT, android.graphics.drawable.ClipDrawable.HORIZONTAL)
        })
        fill.setImageLevel((Art.progress() * 10000).toInt())
        name.text = if (Art.logo == null) Art.title else ""
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Art.onChange = { refresh() }; refresh(); pulse.start(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); pulse.cancel(); super.onDetachedFromWindow() }
}
