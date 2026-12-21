package com.maglev.browser

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max

/**
 * Subtitle sendiri yang kata-katanya bisa diketuk (disalin dari KataKlik):
 * ketuk kata -> video pause, kata berwarna, gelembung terjemahan di atas kata.
 * Ketuk di luar kata dan gelembung -> gelembung tutup, video lanjut.
 */
class CaptionOverlay(
    private val act: Activity,
    private val history: WordHistory,
    private val pausePlayer: () -> Unit,
    private val resumePlayer: () -> Unit,
) {
    private val WORD = Regex("[\\w’'-]+")
    private val ACCENT = 0xFF4DD0E1.toInt()
    private val BUBBLE_BG = 0xFF344154.toInt()
    private val d = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private lateinit var root: FrameLayout
    private val caption = OutlineText(act)
    private var bottomDp = 24
    private var controls = false
    private val scrim = View(act)
    private val bubble = LinearLayout(act)
    private val meaningView = TextView(act)
    private val arrow = ArrowView(act, BUBBLE_BG)

    private var text = ""
    private var sel: IntRange? = null
    private var popupWord = ""
    private var anchorX = 0f
    private var anchorTop = 0f
    var popupOpen = false
        private set

    private class ArrowView(ctx: Context, private val color: Int) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            p.color = color
            val path = Path().apply { moveTo(0f, 0f); lineTo(width.toFloat(), 0f); lineTo(width / 2f, height.toFloat()); close() }
            c.drawPath(path, p)
        }
    }

    /** Pasang lapisan ke root (di atas PlayerView, di bawah tombol lain yang ditambahkan sesudahnya). */
    fun attach(root: FrameLayout) {
        this.root = root
        scrim.visibility = View.GONE
        scrim.setOnClickListener { closePopup(true) }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))

        caption.apply {
            textSize = 20f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply { setColor(0x80000000.toInt()); cornerRadius = dp(6).toFloat() }
            visibility = View.GONE
        }
        val slop = ViewConfiguration.get(act).scaledTouchSlop
        var dx = 0f; var dy = 0f
        caption.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.x; dy = e.y }
                MotionEvent.ACTION_UP -> if (abs(e.x - dx) < slop && abs(e.y - dy) < slop) onTapCaption(e.x, e.y)
            }
            true
        }
        root.addView(caption, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(90); leftMargin = dp(24); rightMargin = dp(24)
        })

        meaningView.apply {
            setTextColor(Color.WHITE); gravity = Gravity.CENTER; maxWidth = dp(340)
            setPadding(dp(24), dp(10), dp(24), dp(10))
            background = GradientDrawable().apply { setColor(BUBBLE_BG); cornerRadius = dp(14).toFloat() }
        }
        bubble.orientation = LinearLayout.VERTICAL
        bubble.addView(meaningView, LinearLayout.LayoutParams(-2, -2))
        bubble.addView(arrow, LinearLayout.LayoutParams(dp(18), dp(9)))
        bubble.setOnClickListener { }              // ketuk di gelembung: tetap pause
        bubble.visibility = View.GONE
        bubble.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
        root.addView(bubble, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
    }

    /** Gaya: ukuran (sp), garis tepi (dp), latar hitam 0..100 %, jarak dari bawah (dp). */
    fun style(size: Int, outline: Int, bg: Int, bottom: Int) {
        caption.textSize = size.toFloat()
        caption.stroke = outline * d
        (caption.background as GradientDrawable).setColor(Color.argb(bg * 255 / 100, 0, 0, 0))
        bottomDp = bottom
        move()
        caption.invalidate()
    }

    /** Saat bar kontrol tampil, subtitle tidak boleh tertutup. */
    fun setControls(shown: Boolean) { controls = shown; move() }

    private fun move() {
        val lp = caption.layoutParams as FrameLayout.LayoutParams
        lp.bottomMargin = dp(if (controls) max(bottomDp, 90) else bottomDp)
        caption.layoutParams = lp
    }

    /** Contoh teks saat menu pengaturan dibuka dan belum ada subtitle. */
    fun preview(on: Boolean) {
        if (on && text.isBlank()) { caption.text = "Contoh subtitle"; caption.visibility = View.VISIBLE }
        else if (!on) { render(); caption.visibility = if (text.isBlank()) View.GONE else View.VISIBLE }
    }

    /** Teks subtitle yang sedang tampil ("" = kosong). */
    fun setText(t: String) {
        if (t == text) return
        text = t
        if (popupOpen) closePopup(false)
        sel = null
        caption.visibility = if (t.isBlank()) View.GONE else View.VISIBLE
        render()
    }

    private fun render() {
        val s = SpannableString(text)
        sel?.let { if (it.last < s.length) s.setSpan(ForegroundColorSpan(ACCENT), it.first, it.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        caption.text = s
    }

    private fun onTapCaption(x: Float, y: Float) {
        val l = caption.layout ?: return
        val off = caption.getOffsetForPosition(x, y)
        val m = WORD.findAll(text).firstOrNull { off in it.range || off == it.range.last + 1 } ?: return
        val first = m.range.first
        val line = l.getLineForOffset(first)
        val ax = if (line == l.getLineForOffset(m.range.last))
            (l.getPrimaryHorizontal(first) + l.getPrimaryHorizontal(m.range.last + 1)) / 2f
        else (l.getPrimaryHorizontal(first) + l.getLineRight(line)) / 2f
        anchorX = caption.x + caption.totalPaddingLeft + ax - caption.scrollX
        anchorTop = caption.y + caption.totalPaddingTop + l.getLineTop(line) - caption.scrollY
        translate(m.value, m.range)
    }

    private fun translate(word: String, range: IntRange) {
        val key = WordTranslate.keyOf(word)
        if (key.isEmpty()) return
        pausePlayer()                       // ketuk kata: selalu pause
        popupWord = word
        sel = range
        popupOpen = true
        render()
        scrim.visibility = View.VISIBLE
        showBubble("…", first = true)
        WordTranslate.get(key) { res, err ->
            if (!popupOpen || popupWord != word) return@get
            val m = res?.trim().orEmpty()
            if (m.isNotEmpty()) history.save(word, m)
            showBubble(if (m.isNotEmpty()) m else (err ?: "Tidak ada hasil"), first = false)
        }
    }

    private fun showBubble(msg: String, first: Boolean) {
        meaningView.text = msg
        meaningView.textSize = if (msg.length > 40) 14f else 22f
        if (first) { bubble.alpha = 0f; bubble.visibility = View.VISIBLE }
        bubble.post { place() }
    }

    private fun place() {
        if (!popupOpen || bubble.width == 0) return
        val margin = dp(8).toFloat(); val gap = dp(8).toFloat()
        val w = bubble.width.toFloat(); val h = bubble.height.toFloat()
        val x = (anchorX - w / 2f).coerceIn(margin, max(margin, root.width - w - margin))
        val y = max(margin, anchorTop - h - gap)
        bubble.translationX = x
        bubble.translationY = y
        arrow.translationX = (anchorX - x - dp(9)).coerceIn(dp(10).toFloat(), max(dp(10).toFloat(), w - dp(28)))
        bubble.alpha = 1f
    }

    /** Tutup gelembung; resume = true -> video lanjut. */
    fun closePopup(resume: Boolean) {
        if (!popupOpen) return
        popupOpen = false
        sel = null
        popupWord = ""
        scrim.visibility = View.GONE
        bubble.visibility = View.GONE
        render()
        if (resume) resumePlayer()
    }
}

/** TextView dengan garis tepi hitam. */
class OutlineText(ctx: Context) : TextView(ctx) {
    var stroke = 0f

    override fun onDraw(c: Canvas) {
        val l = layout
        if (l != null && stroke > 0f) {
            val old = paint.color
            paint.style = Paint.Style.STROKE; paint.strokeWidth = stroke * 2; paint.strokeJoin = Paint.Join.ROUND
            paint.color = Color.BLACK
            c.save(); c.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat()); l.draw(c); c.restore()
            paint.style = Paint.Style.FILL; paint.color = old
        }
        super.onDraw(c)
    }
}
