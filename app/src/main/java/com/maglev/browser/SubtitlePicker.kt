package com.maglev.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream

/**
 * Jendela melayang pemilih subtitle, 3 tab:
 * 1 = dari HP, 2 = Stremio OpenSubtitles v3 (addon manifest), 3 = OpenSubtitles gratis tanpa akun.
 * Bahasa hanya English.
 */
class SubtitlePicker(
    private val activity: Activity,
    private val prefs: SharedPreferences,
    private val guess: () -> Guess,
    private val pickLocal: () -> Unit,
    private val deliver: (Uri) -> Unit,
) {
    data class Guess(val title: String, val season: Int?, val episode: Int?, val year: Int? = null)
    private class Sub(val label: String, val url: String, val enc: String?, val ext: String, val fileId: Long = 0L)

    companion object {
        const val MANIFEST = "https://opensubtitles-v3.strem.io/manifest.json"
        private val BASE = MANIFEST.removeSuffix("/manifest.json")
        private const val CINEMETA = "https://v3-cinemeta.strem.io"
        private const val ACCENT = 0xFF4DD0E1.toInt()
        private const val OS_UA = "NoAds v1.0"
        private const val OS_API = "https://api.opensubtitles.com/api/v1"
    }

    private lateinit var dialog: AlertDialog
    private var osToken: String? = null
    private var osHost: String = "api.opensubtitles.com"
    private fun osKey() = prefs.getString("os_key", "")?.trim().orEmpty()
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    /** Mode player: tanpa judul dan tab "Dari HP", input kecil satu baris. */
    var compact = false

    fun build(): AlertDialog {
        val g = guess()
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(if (compact) 4 else 12), dp(12), dp(if (compact) 4 else 8)) }
        val tabs = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val body = FrameLayout(activity)
        val names = arrayOf("Dari HP", "Stremio", "OpenSubtitles")
        val tabViews = names.map { n ->
            TextView(activity).apply {
                text = n; gravity = Gravity.CENTER; setPadding(0, dp(if (compact) 6 else 10), 0, dp(if (compact) 6 else 10))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            }
        }
        val pages = listOf(localPage(), searchPage(g, stremio = true), searchPage(g, stremio = false))
        fun select(i: Int) {
            tabViews.forEachIndexed { k, t -> t.setTextColor(if (k == i) ACCENT else Color.GRAY) }
            body.removeAllViews(); body.addView(pages[i].first)
            pages[i].second()
        }
        tabViews.forEachIndexed { i, t ->
            if (!compact || i > 0) tabs.addView(t, LinearLayout.LayoutParams(0, -2, 1f)); t.setOnClickListener { select(i) }
        }
        root.addView(tabs, -1, -2)
        root.addView(body, LinearLayout.LayoutParams(-1, (activity.resources.displayMetrics.heightPixels * (if (compact) 0.7 else 0.55)).toInt()))
        dialog = AlertDialog.Builder(activity).setTitle(if (compact) null else "Pilih subtitle").setView(root).create()
        select(if (compact) 1 else 0)
        return dialog
    }

    // Tab 1
    private fun localPage(): Pair<LinearLayout, () -> Unit> {
        val p = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        p.addView(Button(activity).apply { text = "Pilih file dari HP"; setOnClickListener { pickLocal() } })
        p.addView(TextView(activity).apply {
            text = "File .srt atau .vtt dari penyimpanan"; setTextColor(Color.GRAY); gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0)
        })
        return p to {}
    }

    // Tab 2 dan 3
    private fun searchPage(g: Guess, stremio: Boolean): Pair<LinearLayout, () -> Unit> {
        val page = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
        val q = EditText(activity).apply {
            setText(g.title); hint = "Judul film / serial"; setSingleLine(); setTextColor(Color.WHITE)
        }
        fun num(hintText: String, v: Int?) = EditText(activity).apply {
            hint = hintText; setText(v?.toString() ?: ""); inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(); setTextColor(Color.WHITE); gravity = Gravity.CENTER
        }
        val se = num("Season", g.season)
        val ep = num("Episode", g.episode)
        val go = Button(activity).apply { text = "Cari" }
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (compact) {
            listOf<TextView>(q, se, ep, go).forEach {
                it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); it.setTextColor(Color.WHITE)
                it.minHeight = 0; it.minimumHeight = 0; it.minWidth = 0; it.minimumWidth = 0
                it.setPadding(dp(8), 0, dp(8), 0)
                it.background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (it === go) 0xFF0277BD.toInt() else 0xFF333333.toInt()); cornerRadius = dp(6).toFloat()
                }
            }
            se.hint = "S"; ep.hint = "E"
            row.addView(q, LinearLayout.LayoutParams(0, dp(34), 4f))
            listOf<TextView>(se, ep, go).forEach {
                row.addView(it, LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(6) })
            }
        } else {
        row.addView(se, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(ep, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(go, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val status = TextView(activity).apply { setTextColor(Color.GRAY); setPadding(0, dp(6), 0, dp(6)) }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        if (!compact) page.addView(q, -1, -2)
        page.addView(row, -1, -2)
        page.addView(status, -1, -2)
        page.addView(ScrollView(activity).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))

        fun ui(block: () -> Unit) = activity.runOnUiThread { if (dialog.isShowing) block() }
        fun fillResults(subs: List<Sub>) {
            list.removeAllViews()
            for (s in subs) list.addView(TextView(activity).apply {
                text = s.label; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(dp(8), dp(12), dp(8), dp(12))
                setOnClickListener { status.visibility = android.view.View.VISIBLE; download(s, status) }
            })
        }
        fun search() {
            val title = q.text.toString().trim()
            if (title.isEmpty()) { status.text = "Isi judul dulu"; return }
            if (!stremio && osKey().isEmpty()) { status.text = "Ketuk \"Akun OpenSubtitles\" di atas untuk memasukkan API key."; return }
            val s = se.text.toString().toIntOrNull()
            val e = ep.text.toString().toIntOrNull()
            status.visibility = android.view.View.VISIBLE
            status.text = "Mencari (English)…"; list.removeAllViews()
            Thread {
                try {
                    val (info, subs) = if (stremio) searchStremio(title, s, e) else searchOs(title, s, e)
                    ui {
                        status.text = if (subs.isEmpty()) "Tidak ketemu. Coba ubah judul (mungkin salah) lalu Cari lagi."
                        else (if (info.isNotEmpty()) "$info\n" else "") + "${subs.size} subtitle English, ketuk untuk memilih"
                        if (compact && subs.isNotEmpty()) status.visibility = android.view.View.GONE
                        fillResults(subs)
                    }
                } catch (t: Throwable) {
                    ui { status.text = "Gagal: ${t.message ?: t.javaClass.simpleName}. Coba ubah judul atau cek koneksi." }
                }
            }.start()
        }
        go.setOnClickListener { search() }
        if (!stremio) page.addView(Button(activity).apply {
            text = if (osKey().isEmpty()) "Akun OpenSubtitles" else "Akun OpenSubtitles ✓"
            setOnClickListener { accountDialog { text = "Akun OpenSubtitles ✓"; search() } }
        }, 0, LinearLayout.LayoutParams(-1, -2))
        q.setOnEditorActionListener { _, _, _ -> search(); true }
        var first = true
        return page to { if (first) { first = false; search() } }
    }

    private fun searchStremio(title: String, s: Int?, e: Int?): Pair<String, List<Sub>> {
        val series = s != null && e != null
        val type = if (series) "series" else "movie"
        val metas = JSONObject(String(http("$CINEMETA/catalog/$type/top/search=${Uri.encode(title)}.json"))).optJSONArray("metas") ?: JSONArray()
        for (i in 0 until minOf(3, metas.length())) {
            val m = metas.getJSONObject(i)
            val id = m.optString("id")
            if (!id.startsWith("tt")) continue
            val vid = if (series) "$id:$s:$e" else id
            val arr = try { JSONObject(String(http("$BASE/subtitles/$type/$vid.json"))).optJSONArray("subtitles") } catch (_: IOException) { null } ?: continue
            val out = ArrayList<Sub>()
            for (k in 0 until arr.length()) {
                val o = arr.getJSONObject(k)
                val lang = o.optString("lang").lowercase()
                if (lang != "eng" && lang != "en") continue
                val enc = o.optString("SubEncoding").ifBlank { null }
                out.add(Sub("English #${out.size + 1}" + (enc?.let { " · $it" } ?: ""), o.optString("url"), enc, "srt"))
            }
            if (out.isNotEmpty()) {
                val year = m.optString("year").ifBlank { m.optString("releaseInfo") }
                return ("${m.optString("name")} ${year}".trim()) to out
            }
        }
        return "" to emptyList()
    }

    private fun accountDialog(saved: () -> Unit) {
        val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        fun field(h: String, key: String, pw: Boolean = false) = EditText(activity).apply {
            hint = h; setSingleLine(); setText(prefs.getString(key, "") ?: "")
            if (pw) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            col.addView(this, -1, -2)
        }
        val k = field("API key (opensubtitles.com)", "os_key")
        val u = field("Username (untuk unduh)", "os_user")
        val pw = field("Password", "os_pass", true)
        AlertDialog.Builder(activity).setTitle("Akun OpenSubtitles").setView(col)
            .setPositiveButton("Simpan") { _, _ ->
                prefs.edit().putString("os_key", k.text.toString().trim()).putString("os_user", u.text.toString().trim())
                    .putString("os_pass", pw.text.toString()).apply()
                osToken = null
                saved()
            }
            .setNegativeButton("Batal", null).show()
    }

    private fun osHeaders(extra: Map<String, String> = emptyMap()) =
        mapOf("Api-Key" to osKey(), "User-Agent" to OS_UA, "Accept" to "application/json") + extra

    private fun searchOs(title: String, s: Int?, e: Int?): Pair<String, List<Sub>> {
        val series = s != null && e != null
        val url = buildString {
            append("$OS_API/subtitles?")
            if (series) append("episode_number=$e&")
            append("languages=en&query=${Uri.encode(title.lowercase())}")
            if (series) append("&season_number=$s")
            append("&type=${if (series) "episode" else "movie"}")
        }
        val data = JSONObject(String(http(url, osHeaders()))).optJSONArray("data") ?: JSONArray()
        val out = ArrayList<Sub>()
        for (i in 0 until data.length()) {
            val a = data.getJSONObject(i).optJSONObject("attributes") ?: continue
            val f = a.optJSONArray("files")?.optJSONObject(0) ?: continue
            val name = a.optString("release").ifBlank { f.optString("file_name") }
            val hi = if (a.optBoolean("hearing_impaired")) " · HI" else ""
            out.add(Sub("$name · ${a.optInt("download_count")}×$hi", "", null, "srt", f.optLong("file_id")))
        }
        out.sortByDescending { Regex("· (\\d+)×").find(it.label)?.groupValues?.get(1)?.toLongOrNull() ?: 0L }
        return "" to out.take(40)
    }

    private fun osLink(fileId: Long): String {
        val user = prefs.getString("os_user", "").orEmpty(); val pass = prefs.getString("os_pass", "").orEmpty()
        if (osToken == null && user.isNotEmpty() && pass.isNotEmpty()) {
            val r = JSONObject(String(http("$OS_API/login", osHeaders(mapOf("Content-Type" to "application/json")), "POST",
                JSONObject().put("username", user).put("password", pass).toString().toByteArray())))
            osToken = r.optString("token").ifBlank { null }
            r.optString("base_url").takeIf { it.isNotBlank() }?.let { osHost = it.removePrefix("https://").removeSuffix("/") }
        }
        val h = osHeaders(buildMap {
            put("Content-Type", "application/json")
            osToken?.let { put("Authorization", "Bearer $it") }
        })
        val r = JSONObject(String(http("https://$osHost/api/v1/download", h, "POST",
            JSONObject().put("file_id", fileId).put("sub_format", "srt").toString().toByteArray())))
        return r.optString("link").ifBlank { throw IOException(r.optString("message", "tidak ada link unduhan")) }
    }

    private fun download(s: Sub, status: TextView) {
        status.text = "Mengunduh…"
        Thread {
            try {
                var bytes = http(if (s.fileId > 0) osLink(s.fileId) else s.url)
                if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte())
                    bytes = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
                val cs = try { s.enc?.let { Charset.forName(it) } } catch (_: Exception) { null } ?: Charsets.UTF_8
                val text = String(bytes, cs).removePrefix("\uFEFF")
                val ext = if (text.trimStart().startsWith("WEBVTT")) "vtt" else "srt"
                val dir = File(activity.cacheDir, "subs").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val f = File(dir, "subtitle_${System.currentTimeMillis()}.$ext")
                f.writeText(text, Charsets.UTF_8)
                activity.runOnUiThread { deliver(Uri.fromFile(f)) }
            } catch (t: Throwable) {
                activity.runOnUiThread { status.text = "Gagal unduh: ${t.message ?: t.javaClass.simpleName}" }
            }
        }.start()
    }

    private fun http(url: String, headers: Map<String, String> = emptyMap(), method: String = "GET", body: ByteArray? = null, hops: Int = 0): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 25000; c.instanceFollowRedirects = false
        c.requestMethod = method
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body) } }
        val code = c.responseCode
        if (code in 300..399 && hops < 5) {
            val loc = c.getHeaderField("Location") ?: throw IOException("redirect tanpa tujuan")
            val keep = code == 307 || code == 308
            return http(URL(URL(url), loc).toString(), headers, if (keep) method else "GET", if (keep) body else null, hops + 1)
        }
        if (code !in 200..299) {
            val msg = try { (c.errorStream ?: c.inputStream).use { String(it.readBytes()) } } catch (_: Exception) { "" }
            val m = try { JSONObject(msg).optString("message") } catch (_: Exception) { "" }
            throw IOException("HTTP $code" + if (m.isNotBlank()) " ($m)" else "")
        }
        return c.inputStream.use { it.readBytes() }
    }
}
