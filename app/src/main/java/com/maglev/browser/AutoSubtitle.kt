package com.maglev.browser

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream

/** Cari subtitle English otomatis lewat addon Stremio OpenSubtitles v3 (judul dicocokkan lewat Cinemeta). */
object AutoSubtitle {
    class Found(val info: String, val file: File)

    private val BASE = SubtitlePicker.MANIFEST.removeSuffix("/manifest.json")
    private const val CINEMETA = "https://v3-cinemeta.strem.io"

    /** Blocking, panggil dari thread IO. Mengembalikan null kalau tidak ada. */
    fun find(cacheDir: File, title: String, season: Int?, episode: Int?, year: Int?): Found? {
        val series = season != null && episode != null
        val type = if (series) "series" else "movie"
        val metas = JSONObject(String(http("$CINEMETA/catalog/$type/top/search=${Uri.encode(title)}.json")))
            .optJSONArray("metas") ?: JSONArray()
        val list = (0 until metas.length()).map { metas.getJSONObject(it) }
        fun yearOf(m: JSONObject) = Regex("(19|20)\\d{2}").find(m.optString("year").ifBlank { m.optString("releaseInfo") })?.value?.toIntOrNull()
        val ordered = if (year != null) list.sortedBy { if (yearOf(it) == year) 0 else 1 } else list
        for (m in ordered.take(3)) {
            val id = m.optString("id")
            if (!id.startsWith("tt")) continue
            val vid = if (series) "$id:$season:$episode" else id
            val arr = try {
                JSONObject(String(http("$BASE/subtitles/$type/$vid.json"))).optJSONArray("subtitles")
            } catch (_: IOException) { null } ?: continue
            var tries = 0
            val english = (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { it.optString("lang").lowercase().let { l -> l == "eng" || l == "en" } }
                .sortedBy {
                    val e = it.optString("SubEncoding").uppercase().replace("-", "")
                    if (e == "UTF8") 0 else if ("ASCII" in e) 1 else 2
                }
            for (o in english) {
                if (++tries > 4) break
                val enc = o.optString("SubEncoding").ifBlank { null }
                val file = try { download(cacheDir, o.optString("url"), enc) } catch (_: IOException) { null } ?: continue
                val y = m.optString("year").ifBlank { m.optString("releaseInfo") }
                val label = "${m.optString("name")} $y".trim() + if (series) " S$season E$episode" else ""
                return Found(label, file)
            }
        }
        return null
    }

    private fun download(cacheDir: File, url: String, enc: String?): File? {
        if (url.isBlank()) return null
        var bytes = http(url)
        if (bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte())
            bytes = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
        val cs = try { enc?.let { Charset.forName(it) } } catch (_: Exception) { null } ?: Charsets.UTF_8
        val text = String(bytes, cs).removePrefix("\uFEFF")
        if ("-->" !in text) return null
        val ext = if (text.trimStart().startsWith("WEBVTT")) "vtt" else "srt"
        val dir = File(cacheDir, "subs").apply { mkdirs() }
        return File(dir, "auto_${System.currentTimeMillis()}.$ext").also { it.writeText(text, Charsets.UTF_8) }
    }

    private fun http(url: String, hops: Int = 0): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 25000; c.instanceFollowRedirects = false
        val code = c.responseCode
        if (code in 300..399 && hops < 5) {
            val loc = c.getHeaderField("Location") ?: throw IOException("redirect tanpa tujuan")
            return http(URL(URL(url), loc).toString(), hops + 1)
        }
        if (code !in 200..299) throw IOException("HTTP $code")
        return c.inputStream.use { it.readBytes() }
    }
}
