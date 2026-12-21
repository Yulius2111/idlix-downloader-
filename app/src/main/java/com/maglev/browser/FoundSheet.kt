package com.maglev.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.util.TypedValue
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.maglev.engine.browser.FoundItem

/**
 * Daftar file yang dideteksi di halaman (tombol 📁 kanan bawah). Stream .m3u8 ada paling atas.
 *
 * [hidden] adalah semua yang disaring dari daftar biasa: gambar, skrip/CSS, segmen .ts, gambar kecil, playlist ganda
 * dan video yang diblokir. Mode "Tersembunyi" menampilkannya; segmen atau playlist yang disamarkan sebagai
 * .js/.jpg/.html juga ada di sini. Item tersembunyi bisa diunduh, dianalisa sebagai playlist, atau disalin alamatnya.
 */
class FoundSheet(
    private val act: Activity,
    private val items: List<FoundItem>,
    private val hidden: List<FoundItem> = emptyList(),
    private val masters: Set<String> = emptySet(),
    private val infos: Map<String, String> = emptyMap(),
    private val onPick: (FoundItem) -> Unit,
) {
    private fun dp(v: Int) = (v * act.resources.displayMetrics.density).toInt()

    private enum class Filter(val label: String) { ALL("Semua"), STREAM("Stream"), VIDEO("Video/audio"), IMAGE("Gambar"), OTHER("Lainnya") }

    private var filter = Filter.ALL
    private var showHidden = showHiddenDefault
    private var limit = PAGE

    private fun rank(i: FoundItem) = when {
        i.url in masters -> -1
        i.stream == "hls" -> 0
        i.stream == "dash" -> 1
        i.kind == "video" -> 2
        i.kind == "audio" -> 3
        i.kind == "document" -> 4
        i.kind == "image" -> 6
        else -> 5
    }

    private fun isHidden(i: FoundItem) = i.source.startsWith("hidden-")

    private fun label(i: FoundItem): String = when {
        i.stream == "hls" -> "▶ HLS (m3u8) → video / audio"
        i.stream == "dash" -> "DASH (.mpd) · belum didukung"
        i.kind == "video" -> "Video · ${i.ext ?: "file"}"
        i.kind == "audio" -> "Audio · ${i.ext ?: "file"}"
        i.kind == "document" -> "Dokumen · ${i.ext ?: "file"}"
        i.kind == "image" -> "Gambar · ${i.ext ?: "file"}"
        i.installer -> "⚠ Installer · ${i.ext ?: "file"}"
        else -> "File · ${i.ext ?: "?"}"
    }

    /** Kenapa item ini tidak muncul di daftar biasa. */
    private fun reason(i: FoundItem): String = when (i.source) {
        "hidden-network" -> if (i.ext == "ts") "segmen TS (disembunyikan karena sudah ada playlist HLS)" else "bukan video/audio menurut alamatnya (bisa segmen atau playlist yang disamarkan)"
        "hidden-page" -> "gambar kecil (di bawah 200 px)"
        "hidden-sniff" -> "playlist ganda atau melebihi batas per server"
        "hidden-videoblock" -> "video ditahan oleh \"Blokir video\""
        else -> "tersembunyi"
    }

    private fun sizeText(b: Long?): String {
        if (b == null || b <= 0) return ""
        val mb = b / 1048576.0
        return if (mb >= 1024) " · %.2f GB".format(mb / 1024) else " · %.1f MB".format(mb)
    }

    private fun matches(i: FoundItem) = when (filter) {
        Filter.ALL -> true
        Filter.STREAM -> i.stream != null
        Filter.VIDEO -> i.stream == null && (i.kind == "video" || i.kind == "audio")
        Filter.IMAGE -> i.kind == "image"
        Filter.OTHER -> i.stream == null && i.kind != "video" && i.kind != "audio" && i.kind != "image"
    }

    private fun copy(text: String) {
        (act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Alamat", text))
        Toast.makeText(act, "Alamat disalin", Toast.LENGTH_SHORT).show()
    }

    fun show() {
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(4), dp(4), dp(4)) }
        val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), dp(2), dp(4), dp(2)) }
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(act).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val dialog = AlertDialog.Builder(act).setTitle("File terdeteksi").setView(root).setNegativeButton("Tutup", null).create()

        lateinit var rebuild: () -> Unit

        fun chip(text: String, on: Boolean, click: () -> Unit) = TextView(act).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(if (on) Color.BLACK else 0xFF64B5F6.toInt())
            setBackgroundColor(if (on) 0xFF64B5F6.toInt() else Color.TRANSPARENT)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { click() }
        }

        rebuild = {
            bar.removeAllViews()
            bar.addView(chip("👁 Tersembunyi (${hidden.size})", showHidden) { showHidden = !showHidden; showHiddenDefault = showHidden; limit = PAGE; rebuild() })
            Filter.values().forEach { f -> bar.addView(chip(f.label, filter == f) { filter = f; limit = PAGE; rebuild() }) }

            // Terbaru dulu di dalam tiap kelompok; sortedBy stabil. Yang biasa di atas yang tersembunyi.
            val knownIds = items.map { it.id }.toSet()
            val all = items + (if (showHidden) hidden.filter { it.id !in knownIds } else emptyList())
            val list = all.reversed().filter(::matches).sortedWith(compareBy<FoundItem>({ isHidden(it) }, { rank(it) }))
            dialog.setTitle("File terdeteksi (${list.size}${if (showHidden) "" else " · ${hidden.size} disembunyikan"})")

            col.removeAllViews()
            if (list.isEmpty()) col.addView(TextView(act).apply {
                text = "Tidak ada item untuk filter ini."
                setTextColor(Color.GRAY); setPadding(dp(12), dp(16), dp(12), dp(16))
            })
            for (item in list.take(limit)) col.addView(row(item, dialog))
            if (list.size > limit) col.addView(TextView(act).apply {
                text = "Tampilkan ${minOf(PAGE, list.size - limit)} lagi (sisa ${list.size - limit})"
                setTextColor(0xFF64B5F6.toInt()); setPadding(dp(12), dp(14), dp(12), dp(14))
                setOnClickListener { limit += PAGE; rebuild() }
            })
        }
        rebuild()
        dialog.show()
    }

    private fun row(item: FoundItem, dialog: AlertDialog): View {
        val host = Uri.parse(item.url).host.orEmpty()
        val hid = isHidden(item)
        val title = when {
            item.stream != null && item.pageTitle.isNotBlank() -> item.pageTitle
            else -> item.name
        }
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                if (hid) hiddenActions(item, dialog) else { dialog.dismiss(); onPick(item) }
            }
            setOnLongClickListener { copy(item.url); true }
        }
        if (item.url in masters) {
            row.setBackgroundColor(0x55E53935)
            row.addView(TextView(act).apply {
                text = "★ MASTER · pilih ini (video + audio)"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(0xFFFF5252.toInt())
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
        }
        row.addView(TextView(act).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(if (hid) 0xFFBBBBBB.toInt() else Color.WHITE)
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        row.addView(TextView(act).apply {
            text = infos[item.url]?.let { "► $it" }
                ?: ((if (hid) "👁 " else "") + label(item) + sizeText(item.size) + " · " + host)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(if (item.stream == "hls") 0xFF64B5F6.toInt() else Color.GRAY)
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (hid) row.addView(TextView(act).apply {
            text = "Tersembunyi: ${reason(item)}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF888888.toInt())
        })
        return row
    }

    private fun hiddenActions(item: FoundItem, dialog: AlertDialog) {
        AlertDialog.Builder(act)
            .setTitle(item.name)
            .setMessage("${label(item)}\nTersembunyi: ${reason(item)}\n\n${item.url.substringBefore('?')}")
            .setNeutralButton("Unduh file") { _, _ -> dialog.dismiss(); onPick(item) }
            .setNegativeButton("Salin alamat") { _, _ -> copy(item.url) }
            .show()
    }

    companion object {
        private const val PAGE = 100
        /** Ingat pilihan "Tersembunyi" selama aplikasi hidup; bawaannya ditampilkan. */
        private var showHiddenDefault = true
    }
}
