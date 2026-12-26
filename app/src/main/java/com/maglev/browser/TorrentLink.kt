package com.maglev.browser

import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.Inflater
import org.json.JSONObject

/** Torrent yang dibaca dari link magnet atau dari alamat player Stremio. */
class TorrentLink(
    val magnet: String, val fileIdx: Int, val name: String,
    val imdb: String, val type: String, val season: Int, val episode: Int,
    val fromStremio: Boolean,
) {
    companion object {
        private val HASH = Regex("[0-9a-fA-F]{40}")
        private val TRACKERS = listOf(
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.demonii.com:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://exodus.desync.com:6969/announce",
        )

        /** Tracker https tidak dipakai: TLS mesin torrent tidak disiapkan untuk Android. */
        private fun usable(t: String) = t.startsWith("udp://") || t.startsWith("http://")

        private fun magnetOf(hash: String, trackers: List<String>) = "magnet:?xt=urn:btih:$hash" +
            (trackers.filter { usable(it) } + TRACKERS).distinct().joinToString("") { "&tr=" + Uri.encode(it) }

        fun parse(url: String): TorrentLink? = try {
            when {
                url.startsWith("magnet:") -> magnet(url)
                "#/player/" in url -> stremio(url)
                else -> null
            }
        } catch (_: Exception) { null }

        private fun magnet(url: String): TorrentLink? {
            fun values(key: String) = url.substringAfter('?', "").split('&')
                .filter { it.startsWith("$key=") }.map { Uri.decode(it.substringAfter('=')) }
            val hash = values("xt").firstOrNull { it.startsWith("urn:btih:") }?.removePrefix("urn:btih:") ?: return null
            val name = values("dn").firstOrNull()?.replace('+', ' ').orEmpty()
            return TorrentLink(magnetOf(hash, values("tr")), -1, name, "", "", -1, -1, false)
        }

        /** #/player/<stream>/<addon>/<meta>/<type>/<metaId>/<videoId>; stream = JSON, zlib, base64. */
        private fun stremio(url: String): TorrentLink? {
            val parts = url.substringAfter("#/player/").substringBefore('?').split('/')
            val packed = Base64.decode(Uri.decode(parts[0]), Base64.DEFAULT)
            val inflater = Inflater().apply { setInput(packed) }
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (!inflater.finished() && out.size() < 100_000) {
                val n = inflater.inflate(buffer)
                if (n == 0) break
                out.write(buffer, 0, n)
            }
            inflater.end()
            val j = JSONObject(out.toString("UTF-8"))
            val hash = j.optString("infoHash")
            if (!HASH.matches(hash)) return null
            val sources = j.optJSONArray("announce") ?: j.optJSONArray("sources")
            val trackers = (0 until (sources?.length() ?: 0)).map { sources!!.optString(it).removePrefix("tracker:") }
            val type = Uri.decode(parts.getOrNull(3).orEmpty())
            val imdb = Uri.decode(parts.getOrNull(4).orEmpty()).takeIf { Regex("tt\\d+").matches(it) }.orEmpty()
            val video = Uri.decode(parts.getOrNull(5).orEmpty()).split(':')
            val name = j.optJSONObject("behaviorHints")?.optString("filename").orEmpty()
                .ifBlank { j.optString("description").substringBefore('\n') }
            return TorrentLink(
                magnetOf(hash, trackers), j.optInt("fileIdx", -1), name, imdb, type,
                video.getOrNull(1)?.toIntOrNull() ?: -1, video.getOrNull(2)?.toIntOrNull() ?: -1, true,
            )
        }

        /** Judul dan tahun dari Cinemeta, untuk mencari subtitle. Jangan dipanggil di thread utama. */
        fun meta(type: String, imdb: String): Pair<String, Int?>? = if (imdb.isEmpty()) null else try {
            val c = URL("https://v3-cinemeta.strem.io/meta/${Uri.encode(type)}/$imdb.json").openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 10000
            val meta = JSONObject(c.inputStream.use { String(it.readBytes()) }).getJSONObject("meta")
            val year = Regex("(19|20)\\d{2}").find(meta.optString("year") + meta.optString("releaseInfo"))?.value?.toIntOrNull()
            meta.optString("name").takeIf { it.isNotBlank() }?.let { it to year }
        } catch (_: Exception) { null }
    }
}
