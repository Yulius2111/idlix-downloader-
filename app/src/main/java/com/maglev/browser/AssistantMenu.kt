package com.maglev.browser

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import kotlin.math.*

private const val BLUE = 0xFF29B6F6.toInt()

/** Tombol assistant mengambang dan panel menunya. Hanya UI; aksi diberikan oleh Activity. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class AssistantMenu(
    c: Context,
    private val prefs: SharedPreferences,
    private val address: EditText,
    home: () -> Unit, bookmark: () -> Unit, scan: () -> Unit, download: () -> Unit, settings: () -> Unit, play: () -> Unit,
) : FrameLayout(c) {
    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private val size = dp(60)
    private val knob = Knob(c)
    private val panel = FrameLayout(c)
    private val homeItem = Item(c, 0, "Home", home)
    private val scanItem = Item(c, 2, "Scan", scan)
    private val downItem = Item(c, 3, "Download", download)
    private val settingsItem = Item(c, 4, "Settings", settings)
    private val playItem = Item(c, 5, "playerku", play).apply { active = true; visibility = View.GONE }
    private var lastW = 0
    /** Scanner HTML: posisi tombol saat digeser (koordinat layar) dan saat dilepas. */
    var onDrag: ((Float, Float) -> Unit)? = null
    var onDrop: (() -> Unit)? = null
    var onWebDev: (() -> Unit)? = null
    private val devItem = Item(c, 6, "WebDev") { onWebDev?.invoke() }
    private val panelH get() = if (devItem.visibility == View.VISIBLE) 370 else 290
    fun setScanner(on: Boolean) {
        devItem.visibility = if (on) View.VISIBLE else View.GONE
        panel.layoutParams = panel.layoutParams.also { it.height = dp(panelH) }
    }
    private var lastH = 0
    val isOpen get() = panel.visibility == View.VISIBLE
    private val idle = Runnable { knob.animate().alpha(.5f).setDuration(600).start() }

    init {
        panel.background = GradientDrawable().apply {
            setColor(0xF22C333D.toInt()); cornerRadius = 32f * d; setStroke(dp(1), 0x33FFFFFF)
        }
        panel.isClickable = true
        panel.visibility = View.GONE
        address.background = GradientDrawable().apply {
            setColor(0x22FFFFFF); cornerRadius = 22f * d; setStroke(dp(1), 0x44FFFFFF)
        }
        address.setOnFocusChangeListener { v, f ->
            (v.background as GradientDrawable).setStroke(dp(if (f) 2 else 1), if (f) BLUE else 0x44FFFFFF)
            if (f) panel.animate().y(dp(8).toFloat()).setDuration(180).start() // hindari keyboard
        }
        panel.addView(address, LayoutParams(dp(260), dp(44)).apply { leftMargin = dp(20); topMargin = dp(20) })
        fun put(v: View, x: Int, y: Int) = panel.addView(v, LayoutParams(dp(84), dp(76)).apply {
            leftMargin = dp(x - 42); topMargin = dp(y - 30)
        })
        put(homeItem, 62, 134); put(Item(c, 1, "Bookmark", bookmark), 150, 108); put(scanItem, 238, 134)
        put(downItem, 102, 224); put(settingsItem, 198, 224); put(playItem, 244, 224)
        put(devItem, 150, 310); devItem.visibility = View.GONE
        addView(panel, LayoutParams(dp(300), dp(290)))
        addView(knob, LayoutParams(size, size))
        setOnClickListener { close() }
        isClickable = false
        knob.postDelayed(idle, 3000)
    }

    /** Biru hanya kalau playlist master ditemukan. */
    fun setMaster(found: Boolean) {
        scanItem.active = found; scanItem.invalidate()
        knob.badge = found; knob.invalidate()
        playItem.visibility = if (found) View.VISIBLE else View.GONE
        bottomRow(found)
    }

    /** Baris bawah: Download, Settings, playerku (rapi di tengah, dua atau tiga tombol). */
    private fun bottomRow(three: Boolean) {
        val xs = if (three) listOf(56, 150, 244) else listOf(102, 198)
        listOf(downItem, settingsItem).forEachIndexed { i, v ->
            (v.layoutParams as LayoutParams).leftMargin = dp(xs[i] - 42); v.requestLayout()
        }
        (playItem.layoutParams as LayoutParams).leftMargin = dp(244 - 42); playItem.requestLayout()
    }
    fun setDownloads(n: Int) {
        downItem.label = if (n > 0) "Download $n" else "Download"; downItem.active = n > 0; downItem.invalidate()
    }

    private fun place(animate: Boolean) {
        if (width == 0) return
        val right = prefs.getBoolean("fabRight", true)
        val hide = if (prefs.getBoolean("fabTuck", false)) size / 2 else -dp(6)
        val x = (if (right) width - size + hide else -hide).toFloat()
        val y = prefs.getFloat("fabY", .7f) * (height - size)
        if (animate) knob.animate().x(x).y(y).setDuration(220).start() else { knob.x = x; knob.y = y }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val w = r - l
        val h = b - t
        if (w == lastW && h == lastH) return
        val rotated = w != lastW
        lastW = w; lastH = h
        post {
            place(false)
            if (isOpen && rotated) close() else if (isOpen && address.hasFocus()) panel.y = dp(8).toFloat()
        }
    }

    fun open() {
        val s = min(1f, min((width - dp(16)) / dp(300).toFloat(), (height - dp(16)) / dp(panelH).toFloat()))
        panel.x = (width - dp(300)) / 2f
        panel.y = (knob.y + size / 2 - dp(145)).coerceIn(dp(8).toFloat(), max(dp(8), height - dp(panelH + 8)).toFloat())
        panel.visibility = View.VISIBLE
        panel.alpha = 0f; panel.scaleX = s * .85f; panel.scaleY = s * .85f
        panel.animate().alpha(1f).scaleX(s).scaleY(s).setDuration(200).start()
        knob.visibility = View.GONE
        isClickable = true
        setBackgroundColor(0x44000000)
    }

    fun close() {
        if (!isOpen) return
        address.clearFocus()
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        panel.visibility = View.GONE
        knob.visibility = View.VISIBLE
        isClickable = false
        background = null
        knob.removeCallbacks(idle); knob.postDelayed(idle, 3000)
    }

    private fun leftOnScreen() = IntArray(2).also { getLocationOnScreen(it) }[0]
    private fun topOnScreen() = IntArray(2).also { getLocationOnScreen(it) }[1]

    private inner class Knob(c: Context) : View(c) {
        var badge = false
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private var wave = 0f
        private var dx = 0f
        private var dy = 0f
        private var sx = 0f
        private var sy = 0f
        private var moved = false
        private val pulse = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1800; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE
            addUpdateListener { wave = it.animatedValue as Float; invalidate() }
        }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); pulse.start() }
        override fun onDetachedFromWindow() { pulse.cancel(); super.onDetachedFromWindow() }

        override fun onDraw(cv: Canvas) {
            val r = width / 2f
            fun dot(rad: Float, color: Int) { p.color = color; cv.drawCircle(r, r, rad, p) }
            val on = isPressed
            dot(r, 0xAA3A424E.toInt())
            dot(r * (.76f + .06f * wave), if (on) 0x6629B6F6 else 0x44FFFFFF)
            dot(r * (.62f + .04f * wave), if (on) 0xAA29B6F6.toInt() else 0x77FFFFFF)
            dot(r * .48f, if (on) BLUE else 0xFFF2F3F5.toInt())
            if (badge) { p.color = BLUE; cv.drawCircle(width - 9 * d, 9 * d, 7 * d, p) }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    removeCallbacks(idle); animate().cancel(); alpha = 1f
                    sx = e.rawX; sy = e.rawY; dx = x - e.rawX; dy = y - e.rawY
                    moved = false; isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(e.rawX - sx, e.rawY - sy) > ViewConfiguration.get(context).scaledTouchSlop) moved = true
                    if (moved) {
                        x = e.rawX + dx
                        y = (e.rawY + dy).coerceIn(0f, (this@AssistantMenu.height - size).toFloat())
                        onDrag?.invoke(e.rawX + dx + size / 2f + leftOnScreen(), e.rawY + dy + size / 2f + topOnScreen())
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isPressed = false
                    if (moved) {
                        val w = this@AssistantMenu.width
                        prefs.edit().putBoolean("fabRight", x + size / 2 > w / 2)
                            // didorong melewati tepi = sembunyi setengah
                            .putBoolean("fabTuck", x < -size / 5 || x > w - size * 4 / 5)
                            .putFloat("fabY", y / max(1, this@AssistantMenu.height - size)).apply()
                        place(true)
                        onDrop?.invoke()
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) open()
                    postDelayed(idle, 3000)
                }
            }
            invalidate()
            return true
        }
    }

    private inner class Item(c: Context, private val kind: Int, var label: String, click: () -> Unit) : View(c) {
        var active = false
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        init { isClickable = true; contentDescription = label; setOnClickListener { close(); click() } }
        override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }

        override fun onDraw(cv: Canvas) {
            val color = if (isPressed || active) BLUE else Color.WHITE
            p.color = color
            if (color == BLUE) p.setShadowLayer(8 * d, 0f, 0f, BLUE) else p.clearShadowLayer()
            p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.textSize = 13 * d
            cv.drawText(label, width / 2f, 62 * d, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * d
            p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            cv.save(); cv.translate(width / 2f - 20 * d, 0f); cv.scale(d, d)
            p.strokeWidth = 2.5f
            val s = Path()
            fun line(vararg v: Int) { s.moveTo(v[0].toFloat(), v[1].toFloat()); for (i in 2 until v.size step 2) s.lineTo(v[i].toFloat(), v[i + 1].toFloat()) }
            when (kind) {
                0 -> { line(3, 20, 20, 5, 37, 20); line(8, 17, 8, 36, 32, 36, 32, 17); line(17, 36, 17, 26, 23, 26, 23, 36) }
                1 -> { line(20, 3, 25, 15, 38, 16, 28, 25, 31, 38, 20, 31, 9, 38, 12, 25, 2, 16, 15, 15); s.close() }
                2 -> { line(4, 13, 4, 4, 13, 4); line(27, 4, 36, 4, 36, 13); line(36, 27, 36, 36, 27, 36); line(13, 36, 4, 36, 4, 27); line(6, 20, 34, 20) }
                3 -> { line(13, 12, 5, 12, 5, 37, 35, 37, 35, 12, 27, 12); line(20, 2, 20, 27); line(12, 20, 20, 28, 28, 20) }
                5 -> { s.addCircle(20f, 20f, 18f, Path.Direction.CW); line(15, 11, 29, 20, 15, 29); s.close() }
                6 -> { line(12, 10, 3, 20, 12, 30); line(28, 10, 37, 20, 28, 30); line(23, 7, 17, 33) }
                else -> {
                    s.addCircle(20f, 20f, 13f, Path.Direction.CW); s.addCircle(20f, 20f, 4f, Path.Direction.CW)
                    for (i in 0 until 10) {
                        val a = i * PI / 5
                        s.moveTo(20 + 14 * cos(a).toFloat(), 20 + 14 * sin(a).toFloat())
                        s.lineTo(20 + 18 * cos(a).toFloat(), 20 + 18 * sin(a).toFloat())
                    }
                }
            }
            cv.drawPath(s, p); cv.restore()
        }
    }
}
