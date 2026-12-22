package com.maglev.browser

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * Hitung ketukan beruntun (disalin dari KataKlik, debounce 300 ms):
 * 1x = onSingle (play/pause), Nx = onMulti(N-1) (mundur N-1 subtitle).
 * Hanya ketukan satu jari yang dihitung; cubit, geser, dan tekan lama tidak.
 * Pendengar hanya mengamati sentuhan (tidak menelan), jadi bar kontrol tetap bisa dipakai.
 */
class TapGestures(
    act: Activity,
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
                    if (tap && !moved() && e.eventTime - downT <= 400L && !blocked()) register()
                    tap = false
                    swipe.end()
                }
            }
            true   // ditelan: PlayerView tidak pernah memunculkan kontrol karena ketukan
        }
    }

    private fun register() {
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
