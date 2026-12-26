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

    fun load(name: String, logoUrl: String, backUrl: String) {
        job?.cancel()
        title = name; logo = null; back = null; onChange?.invoke()
        job = MainScope().launch {
            logo = bitmap(logoUrl)
            back = bitmap(backUrl)?.takeIf { it.width > it.height }   // poster tegak tidak dipakai
            onChange?.invoke()
            if ((logo == null || back == null) && name.isNotBlank()) {
                val id = imdb(name) ?: return@launch
                if (logo == null) logo = bitmap("https://images.metahub.space/logo/medium/$id/img")
                if (back == null) back = bitmap("https://images.metahub.space/background/medium/$id/img")
                onChange?.invoke()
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
    private val logo = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val name = TextView(c).apply { setTextColor(Color.WHITE); textSize = 28f; gravity = Gravity.CENTER }
    private val open = TextView(c).apply {
        text = "Lihat halaman"; setTextColor(Color.WHITE); setPadding(dp(20), dp(12), dp(20), dp(12)); visibility = View.GONE
    }
    private val center = FrameLayout(c).apply { addView(logo, LayoutParams(-1, -1)); addView(name, LayoutParams(-1, -1)) }
    private val pulse = ObjectAnimator.ofPropertyValuesHolder(center,
        PropertyValuesHolder.ofFloat(View.SCALE_X, 0.9f, 1.08f), PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.9f, 1.08f)
    ).apply { duration = 900; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE }

    init {
        setBackgroundColor(Color.BLACK)
        isClickable = true
        addView(back, LayoutParams(-1, -1))
        addView(View(c).apply { setBackgroundColor(0x66000000) }, LayoutParams(-1, -1))
        addView(center, LayoutParams(dp(320), dp(130), Gravity.CENTER))
        addView(open, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
    }

    fun offerPage(click: () -> Unit) { open.visibility = View.VISIBLE; open.setOnClickListener { click() } }

    private fun refresh() {
        back.setImageBitmap(Art.back)
        logo.setImageBitmap(Art.logo)
        name.text = if (Art.logo == null) Art.title else ""
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); Art.onChange = { refresh() }; refresh(); pulse.start() }
    override fun onDetachedFromWindow() { pulse.cancel(); super.onDetachedFromWindow() }
}
