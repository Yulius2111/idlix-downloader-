package com.maglev.browser

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.animation.DecelerateInterpolator
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/** Riak lingkaran di titik sentuh: membesar dan memudar 300 ms. Tidak menangkap sentuhan. */
class RippleView(ctx: Context) : View(ctx) {
    private class R(val x: Float, val y: Float, var p: Float = 0f)
    private val list = ArrayList<R>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val maxR = 100 * ctx.resources.displayMetrics.density

    init { isClickable = false; isFocusable = false }

    fun add(x: Float, y: Float) {
        val r = R(x, y)
        list.add(r)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300; interpolator = DecelerateInterpolator()
            addUpdateListener { r.p = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) { list.remove(r); invalidate() }
            })
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        for (r in list.toList()) {
            paint.color = Color.argb((0.45f * (1f - r.p) * 255).toInt(), 255, 255, 255)
            c.drawCircle(r.x, r.y, maxR * r.p, paint)
        }
    }
}

/**
 * Hitung ketukan beruntun (disalin dari KataKlik, debounce 300 ms):
 * 1x = onSingle (play/pause), Nx = onMulti(N-1) (mundur N-1 subtitle).
 * Hanya ketukan satu jari yang dihitung; cubit, geser, dan tekan lama tidak.
 * Pendengar hanya mengamati sentuhan (tidak menelan), jadi bar kontrol tetap bisa dipakai.
 */
class TapGestures(
    act: Activity,
    private val ripple: RippleView,
    private val blocked: () -> Boolean,
    private val onSingle: () -> Unit,
    private val onMulti: (Int) -> Unit,
    private val swipe: SwipeControls,
) {
    private val h = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(act).scaledTouchSlop
    private var count = 0
    private val fire = Runnable {
        val n = count
        count = 0
        if (n == 1) onSingle() else if (n >= 2) onMulti(n - 1)
    }

    fun attach(v: View) {
        var downX = 0f; var downY = 0f; var downT = 0L
        var tap = false
        var one = false; var swiping = false
        v.setOnTouchListener { _, e ->
            fun moved() = abs(e.x - downX) > slop || abs(e.y - downY) > slop
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { one = true; swiping = false; tap = true; downX = e.x; downY = e.y; downT = e.eventTime }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> { tap = false; one = false; swipe.end() }
                MotionEvent.ACTION_MOVE -> {
                    if (e.pointerCount > 1 || moved() || e.eventTime - downT > 400L) tap = false
                    val dy = downY - e.y
                    // geser tegak; tepi atas/bawah diabaikan (gesture sistem)
                    if (one && !swiping && !blocked() && abs(dy) > slop * 2 && abs(dy) > abs(e.x - downX) * 1.5f &&
                        downY > v.height * 0.1f && downY < v.height * 0.9f) {
                        swiping = true
                        swipe.start(downX < v.width / 2f)
                    }
                    if (one && swiping) swipe.move(dy / (v.height * 0.8f))
                }
                MotionEvent.ACTION_UP -> {
                    if (tap && !moved() && e.eventTime - downT <= 400L && !blocked()) register(downX, downY)
                    tap = false
                    swipe.end()
                }
            }
            true   // ditelan: PlayerView tidak pernah memunculkan kontrol karena ketukan
        }
    }

    private fun register(x: Float, y: Float) {
        ripple.add(x, y)
        count++
        h.removeCallbacks(fire)
        h.postDelayed(fire, 300)
    }

    fun cancel() { h.removeCallbacks(fire) }
}

/** Waktu mulai tiap baris subtitle (ms) dari teks SRT atau VTT. */
object SubtitleCues {
    private val TIME = Regex("(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})[,.](\\d{3})\\s*-->")

    fun starts(raw: String): List<Long> = TIME.findAll(raw).map { m ->
        val g = m.groupValues
        ((g[1].toLongOrNull() ?: 0L) * 3600 + g[2].toLong() * 60 + g[3].toLong()) * 1000 + g[4].toLong()
    }.toList().distinct().sorted()
}
