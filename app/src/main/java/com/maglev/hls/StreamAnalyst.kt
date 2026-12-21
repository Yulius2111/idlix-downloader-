package com.maglev.hls

/** Jenis kontainer segmen di balik playlist. */
enum class Container { FMP4, MPEG_TS }

/**
 * Hasil analisis playlist sebelum unduhan dimulai.
 *
 * [disguiseExts] berisi ekstensi segmen/init yang bukan ekstensi media sungguhan (js, css, jpg, html, svg, ...).
 * Playlist tetap bisa diunduh apa adanya karena parser memakai isi playlist, bukan nama berkas; profil ini dipakai
 * untuk memilih pemeriksaan isi berkas ([StreamAnalyst.matches]) dan untuk pesan error yang jelas.
 */
data class StreamProfile(
    val isMaster: Boolean,
    val hlsVersion: Int?,
    val container: Container?,
    val hasInitSegment: Boolean,
    val variantCount: Int,
    val separateAudio: Boolean,
    val disguiseExts: Set<String>,
    val packager: String?,
) {
    val disguised: Boolean get() = disguiseExts.isNotEmpty()

    /** Ringkasan satu baris untuk log atau UI. Tanpa URL, karena token di URL adalah kredensial. */
    val summary: String
        get() = buildString {
            append(if (isMaster) "master" else "media")
            hlsVersion?.let { append(" · HLS v$it") }
            container?.let { append(" · ${if (it == Container.FMP4) "fMP4" else "MPEG-TS"}") }
            if (separateAudio) append(" · audio terpisah")
            if (isMaster) append(" · $variantCount kualitas")
            if (disguised) append(" · disamarkan sebagai ${disguiseExts.sorted().joinToString("/")}")
        }
}

/**
 * Analis playlist HLS: murni Kotlin, tanpa Android dan tanpa jaringan.
 *
 * Penyamaran dikenali dari isi, bukan dari pola nama tertentu (`config-123456.json`, `chunk-N.js`): nama seperti
 * itu bisa berganti kapan saja, sedangkan `#EXTM3U`, `#EXT-X-MAP` dan byte pertama segmen tidak bisa disamarkan
 * tanpa merusak pemutar.
 */
object StreamAnalyst {

    private val REAL_MEDIA_EXTS = setOf("ts", "m4s", "mp4", "m4a", "m4v", "aac", "ac3", "ec3", "mp3", "cmfv", "cmfa", "m2ts", "vtt", "webvtt")
    private val FMP4_EXTS = setOf("m4s", "mp4", "m4a", "m4v", "cmfv", "cmfa")
    private val attrRegex = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")
    private val packagerRegex = Regex("""(?i)(shaka[- ]packager)[^\n]*?(v?\d+(?:\.\d+)+)""")

    /** Null kalau [text] bukan playlist M3U8. */
    fun analyze(text: String): StreamProfile? {
        val raw = text.removePrefix("\uFEFF")
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty() || !lines.first().startsWith("#EXTM3U")) return null

        val version = lines.firstOrNull { it.startsWith("#EXT-X-VERSION:") }
            ?.substringAfter(':')?.trim()?.toIntOrNull()
        val packager = packagerRegex.find(raw)?.let { "${it.groupValues[1]} ${it.groupValues[2]}" }
        val isMaster = lines.any { it.startsWith("#EXT-X-STREAM-INF") }

        if (isMaster) {
            val variants = lines.count { it.startsWith("#EXT-X-STREAM-INF") }
            val audio = lines.any { it.startsWith("#EXT-X-MEDIA:") && attrs(it.substringAfter(':'))["TYPE"]?.uppercase() == "AUDIO" && attrs(it.substringAfter(':')).containsKey("URI") }
            // Master: nama variant juga dicek, karena penyamar memberi ekstensi palsu pada playlist anak.
            val uris = lines.filter { !it.startsWith("#") }
            return StreamProfile(true, version, null, false, variants, audio, fakeExts(uris), packager)
        }

        val mapUri = lines.firstOrNull { it.startsWith("#EXT-X-MAP:") }?.let { attrs(it.substringAfter(':'))["URI"] }
        val segUris = lines.filter { !it.startsWith("#") }
        val container = when {
            mapUri != null -> Container.FMP4
            segUris.isEmpty() -> null
            segUris.count { extOf(it) in FMP4_EXTS } * 2 > segUris.size -> Container.FMP4
            else -> Container.MPEG_TS
        }
        val disguise = fakeExts(segUris + listOfNotNull(mapUri))
        return StreamProfile(false, version, container, mapUri != null, 0, false, disguise, packager)
    }

    /**
     * Apakah awal berkas [head] cocok dengan [expected]? Dipakai pada segmen pertama dan init segment sebelum
     * ratusan segmen diunduh: halaman HTML/JSON (token kedaluwarsa, User-Agent salah, diblokir CDN) yang dibalas
     * HTTP 200 akan lolos pemeriksaan status tapi merusak hasil gabungan.
     */
    fun matches(head: ByteArray, expected: Container, isInit: Boolean = false): Boolean {
        if (head.size < 8) return false
        return when (expected) {
            Container.MPEG_TS -> {
                val ts = head[0] == 0x47.toByte() && (head.size <= 188 || head[188] == 0x47.toByte())
                // HLS audio-only boleh berupa AAC mentah: diawali tag ID3 atau sinkronisasi ADTS (0xFFF).
                val id3 = head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()
                val adts = head[0] == 0xFF.toByte() && (head[1].toInt() and 0xF0) == 0xF0
                ts || id3 || adts
            }
            Container.FMP4 -> {
                val box = String(head, 4, 4, Charsets.ISO_8859_1)
                if (isInit) box == "ftyp" || box == "styp" || box == "moov"
                else box == "moof" || box == "styp" || box == "sidx" || box == "ftyp"
            }
        }
    }

    /** Menebak isi berkas yang salah, untuk pesan error. */
    fun describeWrongContent(head: ByteArray): String {
        val t = String(head, 0, minOf(head.size, 64), Charsets.ISO_8859_1).trimStart().lowercase()
        return when {
            t.startsWith("<!doctype") || t.startsWith("<html") -> "halaman HTML"
            t.startsWith("{") || t.startsWith("[") -> "JSON"
            t.startsWith("#extm3u") -> "playlist M3U8"
            head.isEmpty() -> "respons kosong"
            else -> "data yang bukan media"
        }
    }

    /** Ekstensi palsu (bukan media/playlist sungguhan) pada daftar URI. */
    fun disguiseExtsOf(uris: List<String>): Set<String> = fakeExts(uris)

    private fun fakeExts(uris: List<String>): Set<String> =
        uris.mapNotNull { extOf(it) }.filter { it !in REAL_MEDIA_EXTS && it != "m3u8" }.toSet()

    private fun extOf(uri: String): String? {
        val seg = uri.substringBefore('#').substringBefore('?').substringAfterLast('/')
        val dot = seg.lastIndexOf('.')
        if (dot < 0 || dot == seg.length - 1) return null
        return seg.substring(dot + 1).lowercase().takeIf { it.length in 1..7 && it.all { c -> c.isLetterOrDigit() } }
    }

    private fun attrs(s: String): Map<String, String> =
        attrRegex.findAll(s).associate { m -> m.groupValues[1] to m.groupValues[2].trim().removeSurrounding("\"") }
}
