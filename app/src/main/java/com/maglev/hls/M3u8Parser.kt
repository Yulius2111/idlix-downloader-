package com.maglev.hls

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class HlsException(message: String) : Exception(message)

data class Variant(
    val url: String,
    val bandwidth: Long,
    val width: Int,
    val height: Int,
    /** Playlist audio terpisah (EXT-X-MEDIA TYPE=AUDIO) kalau kualitas ini memakainya, selain itu null. */
    val audioUrl: String?,
) {
    val label: String
        get() = buildString {
            append(if (height > 0) "${height}p" else "Unknown")
            append(" · ${bandwidth / 1000} kbps")
            if (audioUrl != null) append(" · audio terpisah")
        }
}

data class KeyInfo(val uri: String, val ivHex: String?)

data class Segment(
    val index: Int,
    val url: String,
    val duration: Double,
    val key: KeyInfo?,
    val mediaSequence: Long,
) {
    /** IV 16 byte: dari atribut IV, atau media sequence number (big-endian) sesuai spesifikasi HLS. */
    fun iv(): ByteArray {
        val out = ByteArray(16)
        val hex = key?.ivHex
        if (hex != null) {
            val h = hex.removePrefix("0x").removePrefix("0X").padStart(32, '0').takeLast(32)
            for (i in 0 until 16) out[i] = h.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        } else {
            var s = mediaSequence
            for (i in 15 downTo 8) {
                out[i] = (s and 0xff).toByte()
                s = s shr 8
            }
        }
        return out
    }
}

sealed interface Playlist
data class MasterPlaylist(val variants: List<Variant>) : Playlist

/** [initUrl] diisi untuk segmen fMP4/CMAF (EXT-X-MAP); null untuk MPEG-TS. */
data class MediaPlaylist(val segments: List<Segment>, val initUrl: String?) : Playlist

object M3u8Parser {

    private val attrRegex = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")

    fun parse(rawText: String, baseUrl: String): Playlist {
        val lines = rawText.removePrefix("\uFEFF").lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (lines.isEmpty() || !lines.first().startsWith("#EXTM3U")) {
            throw HlsException("Bukan playlist M3U8 yang valid")
        }
        return if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) parseMaster(lines, baseUrl)
        else parseMedia(lines, baseUrl)
    }

    private fun parseMaster(lines: List<String>, base: String): MasterPlaylist {
        // Rendition audio per GROUP-ID: yang punya URI sendiri, DEFAULT=YES didahulukan.
        val audioByGroup = HashMap<String, String>()
        val audioDefault = HashSet<String>()
        for (line in lines) {
            if (!line.startsWith("#EXT-X-MEDIA:")) continue
            val a = attrs(line.substringAfter(':'))
            if (a["TYPE"]?.uppercase() != "AUDIO") continue
            val group = a["GROUP-ID"] ?: continue
            val uri = a["URI"] ?: continue
            val isDefault = a["DEFAULT"]?.uppercase() == "YES"
            if (group !in audioByGroup || (isDefault && group !in audioDefault)) {
                audioByGroup[group] = resolve(base, uri)
                if (isDefault) audioDefault += group
            }
        }

        val variants = ArrayList<Variant>()
        var pending: Map<String, String>? = null
        for (line in lines) {
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                pending = attrs(line.substringAfter(':'))
            } else if (!line.startsWith("#") && pending != null) {
                val p = pending
                val res = p["RESOLUTION"]?.split('x', 'X')
                variants += Variant(
                    url = resolve(base, line),
                    bandwidth = p["BANDWIDTH"]?.toLongOrNull() ?: p["AVERAGE-BANDWIDTH"]?.toLongOrNull() ?: 0L,
                    width = res?.getOrNull(0)?.toIntOrNull() ?: 0,
                    height = res?.getOrNull(1)?.toIntOrNull()
                        ?: p["NAME"]?.let { Regex("(\\d{3,4})").find(it)?.value?.toIntOrNull() } ?: 0,
                    audioUrl = p["AUDIO"]?.let { audioByGroup[it] },
                )
                pending = null
            }
        }
        if (variants.isEmpty()) throw HlsException("Master playlist tanpa variant")
        // Kualitas tertinggi di urutan pertama.
        return MasterPlaylist(variants.sortedWith(compareByDescending<Variant> { it.height }.thenByDescending { it.bandwidth }))
    }

    private fun parseMedia(lines: List<String>, base: String): MediaPlaylist {
        val segments = ArrayList<Segment>()
        var mediaSeq = 0L
        var key: KeyInfo? = null
        var duration = 0.0
        var ended = false
        var vod = false
        var initUrl: String? = null

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") ->
                    mediaSeq = line.substringAfter(':').trim().toLongOrNull() ?: 0L

                line.startsWith("#EXT-X-PLAYLIST-TYPE:") ->
                    vod = line.substringAfter(':').trim().equals("VOD", ignoreCase = true)

                line.startsWith("#EXT-X-KEY:") -> {
                    val a = attrs(line.substringAfter(':'))
                    when (val method = a["METHOD"]?.uppercase() ?: "NONE") {
                        "NONE" -> key = null
                        "AES-128" -> {
                            val uri = a["URI"] ?: throw HlsException("EXT-X-KEY tanpa URI")
                            key = KeyInfo(resolve(base, uri), a["IV"])
                        }
                        else -> throw HlsException("Enkripsi $method belum didukung (hanya AES-128)")
                    }
                }

                line.startsWith("#EXT-X-MAP:") -> {
                    val a = attrs(line.substringAfter(':'))
                    if (a.containsKey("BYTERANGE")) throw HlsException("EXT-X-MAP dengan BYTERANGE belum didukung")
                    val uri = a["URI"] ?: throw HlsException("EXT-X-MAP tanpa URI")
                    val abs = resolve(base, uri)
                    if (initUrl != null && initUrl != abs) throw HlsException("Playlist berganti init segment, belum didukung")
                    initUrl = abs
                }

                line.startsWith("#EXT-X-BYTERANGE") ->
                    throw HlsException("Segmen BYTERANGE belum didukung")

                line.startsWith("#EXTINF:") ->
                    duration = line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0

                line.startsWith("#EXT-X-ENDLIST") -> ended = true

                !line.startsWith("#") -> {
                    segments += Segment(
                        index = segments.size,
                        url = resolve(base, line),
                        duration = duration,
                        key = key,
                        mediaSequence = mediaSeq + segments.size,
                    )
                    duration = 0.0
                }
            }
        }
        if (segments.isEmpty()) throw HlsException("Playlist tidak berisi segmen")
        if (!ended && !vod) throw HlsException("Playlist live (tanpa EXT-X-ENDLIST) tidak didukung")
        return MediaPlaylist(segments, initUrl)
    }

    private fun attrs(s: String): Map<String, String> =
        attrRegex.findAll(s).associate { m ->
            m.groupValues[1] to m.groupValues[2].trim().removeSurrounding("\"")
        }

    private fun resolve(base: String, ref: String): String =
        base.toHttpUrlOrNull()?.resolve(ref)?.toString() ?: ref
}
