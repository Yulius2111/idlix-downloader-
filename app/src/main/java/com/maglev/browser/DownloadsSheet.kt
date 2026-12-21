package com.maglev.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.maglev.hls.DownloadItem
import com.maglev.hls.HlsDownloadManager
import com.maglev.hls.StreamDiagnostics
import com.maglev.hls.Status
import com.maglev.hls.eta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Download manager: daftar unduhan HLS dengan progres langsung, jeda/lanjut/batal dan buka hasil MP4. */
class DownloadsSheet(
    private val act: Activity,
    private val manager: HlsDownloadManager,
    private val scope: CoroutineScope,
    /** Menyalakan/mematikan log live WebView; true = halaman yang terbuka perlu dimuat ulang agar hook aktif. */
    /** Kandidat header (User-Agent/Referer/Origin dari browser) untuk sebuah alamat; dipakai Analyst manual. */
    private val headerCandidates: (String) -> List<Map<String, String>> = { emptyList() },
) {
    private class Row(
        val root: LinearLayout,
        val title: TextView,
        val bar: ProgressBar,
        val status: TextView,
        val primary: TextView,
        val secondary: TextView,
        val tertiary: TextView,
    )

    private val rows = HashMap<String, Row>()
    private lateinit var col: LinearLayout
    private lateinit var empty: TextView
    private var dialog: AlertDialog? = null
    private var collector: Job? = null
    private var analystJob: Job? = null

    val isShowing: Boolean get() = dialog?.isShowing == true

    private fun dp(v: Int) = (v * act.resources.displayMetrics.density).toInt()

    fun show() {
        col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)) }
        empty = TextView(act).apply {
            text = "Belum ada unduhan.\nBuka video, lalu tekan 📁 di kanan bawah dan pilih m3u8."
            setTextColor(Color.GRAY)
            setPadding(dp(12), dp(16), dp(12), dp(16))
        }
        col.addView(empty)
        val d = AlertDialog.Builder(act)
            .setTitle("Unduhan")
            .setView(LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL
                addView(ScrollView(act).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
            })
            .setPositiveButton("Bersihkan", null)
            .setNegativeButton("Tutup", null)
            .setNeutralButton("Jeda/Lanjut semua", null)
            .create()
        d.setOnShowListener {
            // Tombol Bersihkan tidak menutup dialog.
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { manager.clearFinished() }
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                if (manager.items.value.any { it.status == Status.QUEUED || it.status == Status.DOWNLOADING }) manager.pauseAll()
                else manager.resumeAll()
            }
            // Tombol Fix (kiri bawah) juga tidak menutup dialog.
        }
        d.setOnDismissListener { collector?.cancel(); collector = null; rows.clear() }
        dialog = d
        d.show()
        collector = scope.launch { manager.items.collect { render(it) } }
    }

    private fun render(list: List<DownloadItem>) {
        val ids = list.map { it.id }.toSet()
        for (gone in rows.keys.filter { it !in ids }) rows.remove(gone)?.let { col.removeView(it.root) }
        for (item in list) {
            val row = rows.getOrPut(item.id) { newRow().also { col.addView(it.root, 0) } }
            bind(row, item)
        }
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun newRow(): Row {
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        val title = TextView(act).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.WHITE)
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            progressTintList = ColorStateList.valueOf(0xFF64B5F6.toInt())
        }
        val status = TextView(act).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.GRAY)
        }
        fun button() = TextView(act).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF64B5F6.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        val primary = button()
        val secondary = button()
        val tertiary = button()
        val actions = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(tertiary)
            addView(primary)
            addView(secondary)
        }
        root.addView(title)
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))
        root.addView(status)
        root.addView(actions)
        return Row(root, title, bar, status, primary, secondary, tertiary)
    }

    private fun bind(r: Row, i: DownloadItem) {
        r.title.text = i.name + if (i.audioOnly) ".m4a" else ".mp4"
        val indeterminate = i.total == 0 || i.status == Status.MUXING || i.status == Status.QUEUED
        r.bar.isIndeterminate = indeterminate && (i.status == Status.QUEUED || i.status == Status.DOWNLOADING || i.status == Status.MUXING)
        if (!r.bar.isIndeterminate) {
            r.bar.max = maxOf(i.total, 1)
            r.bar.progress = if (i.status == Status.DONE) maxOf(i.total, 1) else i.done
        }
        r.bar.visibility = if (i.status == Status.CANCELED || i.status == Status.FAILED) View.GONE else View.VISIBLE
        r.status.text = when (i.status) {
            Status.QUEUED -> "Menunggu…"
            Status.DOWNLOADING ->
                if (i.total == 0) "Menyiapkan…"
                else "${i.done}/${i.total} potongan · ${size(i.bytes)} · ${size(i.speedBps)}/s"
            Status.MUXING -> "Menggabung ke MP4…"
            Status.PAUSED -> "Dijeda · ${i.done}/${i.total} potongan"
            Status.DONE -> "Selesai · ${size(i.bytes)} · ada di folder Download"
            Status.FAILED -> "Gagal: ${i.error ?: "error tidak diketahui"}"
            Status.CANCELED -> "Dibatalkan"
        }
        if (i.status == Status.DOWNLOADING && i.eta().isNotEmpty()) r.status.append("\n" + i.eta())
        if (i.status == Status.DOWNLOADING || i.status == Status.PAUSED || i.status == Status.FAILED) {
            r.status.append("\n" + com.maglev.engine.browser.TokenClock.text())
        }
        r.status.setTextColor(if (i.status == Status.FAILED) 0xFFEF5350.toInt() else Color.GRAY)

        fun set(v: TextView, text: String?, click: () -> Unit) {
            if (text == null) { v.visibility = View.GONE; return }
            v.visibility = View.VISIBLE
            v.text = text
            v.setOnClickListener { click() }
        }
        set(r.tertiary, "Detail") { manager.items.value.firstOrNull { it.id == i.id }?.let { showDetail(it) } }
        when (i.status) {
            Status.QUEUED, Status.DOWNLOADING -> {
                set(r.primary, "Jeda") { manager.pause(i.id) }
                set(r.secondary, "Batal") { manager.cancel(i.id) }
            }
            Status.MUXING -> {
                set(r.primary, null) {}
                set(r.secondary, "Batal") { manager.cancel(i.id) }
            }
            Status.PAUSED -> {
                set(r.primary, "Lanjut") { manager.resume(i.id) }
                set(r.secondary, "Batal") { manager.cancel(i.id) }
            }
            Status.FAILED -> {
                set(r.primary, "Coba lagi") { manager.resume(i.id) }
                set(r.secondary, "Hapus") { manager.remove(i.id) }
            }
            Status.DONE -> {
                set(r.primary, "Buka") { open(i) }
                set(r.secondary, "Hapus dari daftar") { manager.remove(i.id) }
            }
            Status.CANCELED -> {
                set(r.primary, null) {}
                set(r.secondary, "Hapus") { manager.remove(i.id) }
            }
        }
    }

    // ---------- Analyst manual, Detail dan katalog kegagalan ----------

    private fun chip(label: String, click: () -> Unit) = TextView(act).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(0xFF64B5F6.toInt())
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setOnClickListener { click() }
    }

    private fun mono(text: String) = ScrollView(act).apply {
        addView(TextView(act).apply {
            this.text = text
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.WHITE)
            setTextIsSelectable(true)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        })
    }

    private fun copy(label: String, text: String) {
        (act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(act, "Disalin", Toast.LENGTH_SHORT).show()
    }

    private fun showDetail(i: DownloadItem) {
        val text = buildString {
            append("Nama     : ${i.name}${if (i.audioOnly) ".m4a" else ".mp4"}\n")
            append("Status   : ${i.status}  (${i.done}/${i.total} potongan, ${size(i.bytes)})\n")
            append("Alamat   : ${i.url.substringBefore('?')}\n")
            append("Header   : UA ${if (i.headers.containsKey("User-Agent")) "ya" else "tidak"}, ")
            append("Referer ${if (i.headers.containsKey("Referer")) "ya" else "tidak"}, ")
            append("Origin ${if (i.headers.containsKey("Origin")) "ya" else "tidak"}\n")
            if (i.status == Status.FAILED) {
                append("\nERROR: ${i.error ?: "tidak diketahui"}\n\n")
                append(StreamDiagnostics.explain(i.error).asText())
                append("\n")
            }
            append("\nLOG:\n")
            if (i.log.isEmpty()) append("(kosong)") else i.log.forEach { append(it).append('\n') }
        }
        AlertDialog.Builder(act)
            .setTitle("Detail unduhan")
            .setView(mono(text))
            .setNeutralButton("Salin") { _, _ -> copy("Detail unduhan", text) }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showCatalog() {
        val text = buildString {
            append("Semua kegagalan yang dikenali Maglev, dengan penyebab dan solusinya.\n")
            StreamDiagnostics.catalog().forEachIndexed { n, d ->
                append("\n${n + 1}. ${d.asText()}\n")
            }
        }
        AlertDialog.Builder(act).setTitle("Kemungkinan gagal").setView(mono(text)).setNegativeButton("Tutup", null).show()
    }

    private fun open(i: DownloadItem) {
        val uri = i.outputUri?.let { Uri.parse(it) } ?: return
        try {
            act.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (i.audioOnly) "audio/mp4" else "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(act, "Tidak ada pemutar video. File ada di folder Download.", Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(act, "File ada di folder Download.", Toast.LENGTH_LONG).show()
        }
    }

    private fun size(b: Long): String {
        val kb = b / 1024.0
        return when {
            kb < 1024 -> "%.0f KB".format(kb)
            kb < 1024 * 1024 -> "%.1f MB".format(kb / 1024)
            else -> "%.2f GB".format(kb / 1048576)
        }
    }
}
