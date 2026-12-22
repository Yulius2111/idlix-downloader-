package com.maglev.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import kotlin.math.roundToInt

/** Menu ⋮: Fit/Fill, ganti subtitle, dan gaya subtitle. Semua pilihan disimpan. */
class PlayerSettings(
    private val act: Activity,
    private val overlay: CaptionOverlay,
    private val onFill: (Boolean) -> Unit,
    private val onSubtitle: () -> Unit,
    private val qualities: () -> Triple<List<Int>, Int, Int>,   // daftar, pilihan, yang sedang tampil
    private val onQuality: (Int) -> Unit,
    private val onOpen: (Boolean) -> Unit,
) {
    private val p = act.getSharedPreferences("player", Context.MODE_PRIVATE)
    private fun dp(v: Int) = (v * act.resources.displayMetrics.density).toInt()
    private val GOLD = 0xFFFFC107.toInt()
    val fill get() = p.getBoolean("fill", true)

    fun applyStyle() = overlay.style(
        p.getInt("size", 20), 0,
        if (p.getBoolean("bgOn", true)) p.getInt("bg", 50) else 0, p.getInt("bottom", 24)
    )

    fun button() = TextView(act).apply {
        text = "⋮"; alpha = 0.4f; textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99000000.toInt()) }
        setOnClickListener { show() }
    }

    private fun show() {
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        lateinit var dialog: AlertDialog

        val (list, chosen, playing) = qualities()
        if (list.isNotEmpty()) {
            val row = LinearLayout(act)
            val buttons = ArrayList<Pair<Int, TextView>>()
            fun paint(sel: Int) = buttons.forEach { (h, b) ->
                val on = h == sel
                b.setTextColor(if (on) Color.BLACK else Color.WHITE)
                (b.background as GradientDrawable).setColor(if (on) GOLD else 0xFF333333.toInt())
            }
            list.forEach { h ->
                val b = TextView(act).apply {
                    text = "${h}p"; gravity = Gravity.CENTER; textSize = 13f
                    setPadding(0, dp(8), 0, dp(8))
                    background = GradientDrawable().apply { cornerRadius = dp(6).toFloat() }
                    setOnClickListener { onQuality(h); paint(h) }
                }
                buttons += h to b
                row.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) })
            }
            paint(if (chosen > 0) chosen else playing)
            col.addView(row)
        }

        val group = RadioGroup(act).apply { orientation = RadioGroup.HORIZONTAL }
        val fit = RadioButton(act).apply { text = "Fit"; id = View.generateViewId() }
        val full = RadioButton(act).apply { text = "Fill"; id = View.generateViewId() }
        group.addView(fit); group.addView(full)
        group.check(if (fill) full.id else fit.id)
        group.setOnCheckedChangeListener { _, id ->
            p.edit().putBoolean("fill", id == full.id).apply(); onFill(id == full.id)
        }
        col.addView(group)
        col.addView(Button(act).apply { text = "Ganti subtitle"; setOnClickListener { dialog.dismiss(); onSubtitle() } })

        fun slider(label: String, key: String, def: Int, min: Int, max: Int, unit: String) {
            val title = TextView(act).apply { text = "$label: ${p.getInt(key, def)}$unit" }
            col.addView(title)
            col.addView(SeekBar(act).apply {
                this.max = max - min
                progress = p.getInt(key, def) - min
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) {
                        p.edit().putInt(key, v + min).apply()
                        title.text = "$label: ${v + min}$unit"
                        applyStyle()
                    }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            })
        }
        slider("Ukuran", "size", 20, 12, 40, "")
        col.addView(Switch(act).apply {
            text = "Latar hitam"; isChecked = p.getBoolean("bgOn", true)
            setOnCheckedChangeListener { _, on -> p.edit().putBoolean("bgOn", on).apply(); applyStyle() }
        })
        // nilai = kepekatan latar; transparansi 100 % = bening
        slider("Kepekatan latar", "bg", 50, 0, 100, " %")
        slider("Posisi dari bawah", "bottom", 24, 0, 220, "")

        dialog = AlertDialog.Builder(act)
            .setTitle("Pengaturan").setView(ScrollView(act).apply { addView(col) })
            .setNegativeButton("Tutup", null).create()
        dialog.setOnDismissListener { overlay.preview(false); onOpen(false) }
        dialog.setCanceledOnTouchOutside(false)
        onOpen(true)
        overlay.preview(true)
        dialog.show()
        // menu di kanan, video tidak digelapkan supaya subtitle kelihatan langsung
        dialog.window?.apply {
            setGravity(Gravity.TOP or Gravity.END)
            // sisakan bagian bawah untuk seek bar, dan biarkan bisa disentuh
            setLayout(dp(300), act.window.decorView.height - dp(100))
            addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
    }
}

/** Geser tegak: kiri = kecerahan, kanan = volume. */
class SwipeControls(private val act: Activity, root: FrameLayout) {
    private val audio = act.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var left = false
    private var base = 0f
    private val label = TextView(act).apply {
        setTextColor(Color.WHITE); textSize = 18f; visibility = View.GONE
        val d = act.resources.displayMetrics.density
        setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
        background = GradientDrawable().apply { setColor(0xB0000000.toInt()); cornerRadius = 12 * d }
        root.addView(this, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    fun start(isLeft: Boolean) {
        left = isLeft
        base = if (left) {
            val b = act.window.attributes.screenBrightness
            if (b >= 0f) b else Settings.System.getInt(act.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
        } else audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        label.visibility = View.VISIBLE
    }

    fun move(delta: Float) {
        val v = (base + delta).coerceIn(0f, 1f)
        if (left) {
            act.window.attributes = act.window.attributes.apply { screenBrightness = v.coerceAtLeast(0.01f) }
        } else {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (v * max).roundToInt(), 0)
        }
        label.text = (if (left) "☀ Kecerahan " else "🔊 Volume ") + (v * 100).roundToInt() + "%"
    }

    fun end() { label.visibility = View.GONE }
}
