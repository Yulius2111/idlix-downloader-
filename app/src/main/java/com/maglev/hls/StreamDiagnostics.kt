package com.maglev.hls

/** Penjelasan satu kegagalan: judul singkat, kemungkinan penyebab (paling mungkin dulu) dan langkah perbaikan. */
data class Diagnosis(val title: String, val causes: List<String>, val fixes: List<String>) {
    fun asText(): String = buildString {
        append(title)
        if (causes.isNotEmpty()) { append("\n\nKemungkinan penyebab:"); causes.forEach { append("\n• $it") } }
        if (fixes.isNotEmpty()) { append("\n\nCoba:"); fixes.forEach { append("\n• $it") } }
    }
}

/**
 * Menerjemahkan pesan error unduhan HLS menjadi penyebab dan solusi. Murni Kotlin: bekerja dari teks pesan error
 * yang dibuat [M3u8Parser], [ParallelSegmentDownloader], [Mp4Muxer], [StreamAnalyst] dan OkHttp.
 */
object StreamDiagnostics {

    private val httpRe = Regex("""HTTP (\d{3})""")
    private const val TOKEN_FIX = "Putar videonya lagi di halaman, lalu pilih ulang dari tombol 📁 supaya token baru ikut terbawa"

    fun explain(error: String?): Diagnosis {
        val e = error?.trim().orEmpty()
        val low = e.lowercase()
        if (e.isEmpty()) return unknown("Error tidak diketahui")

        // Segmen gagal di tengah jalan: jelaskan penyebab di dalamnya, lalu tambahkan konteks "di tengah jalan".
        if (low.startsWith("potongan #")) {
            val inner = explain(e.substringAfter(": ", e))
            return Diagnosis(
                "Satu potongan gagal diunduh setelah beberapa kali percobaan",
                inner.causes + "Token segmen bisa kedaluwarsa saat unduhan lama, atau jaringan terputus di tengah jalan",
                listOf("Potongan yang sudah selesai tetap tersimpan: tekan \"Coba lagi\" untuk melanjutkan") + inner.fixes,
            )
        }

        httpRe.find(e)?.let { m -> return http(m.groupValues[1].toInt(), e) }

        return when {
            "berisi" in low && "bukan media" in low -> Diagnosis(
                e.substringBefore(" (").ifBlank { "Berkas bukan media" },
                listOf(
                    "Token/tanda tangan URL kedaluwarsa; server membalas halaman error dengan HTTP 200",
                    "User-Agent, Referer atau Origin berbeda dari yang dipakai browser",
                    "CDN memblokir klien non-browser (anti-bot, hotlink protection, batas IP)",
                    "Cookie sesi belum ada karena halaman player belum dibuka",
                ),
                listOf(TOKEN_FIX, "Jalankan Analyst manual untuk melihat isi balasan tiap percobaan header"),
            )
            "bukan playlist m3u8" in low -> Diagnosis(
                "Balasan server bukan playlist M3U8",
                listOf(
                    "Link kedaluwarsa dan server mengirim halaman HTML/JSON error",
                    "Halaman login, captcha atau pengalihan iklan",
                    "Alamat yang dipilih sebenarnya bukan playlist (misalnya file .json biasa)",
                    "Header (UA/Referer/Origin) ditolak sehingga server memberi balasan palsu",
                ),
                listOf(TOKEN_FIX, "Pilih item lain di daftar 📁 yang bertipe m3u8"),
            )
            "enkripsi" in low && "belum didukung" in low -> Diagnosis(
                "Enkripsi playlist belum didukung",
                listOf(
                    "SAMPLE-AES, atau DRM (Widevine/FairPlay/PlayReady): kunci tidak bisa diambil lewat HTTP biasa",
                    "METHOD lain selain AES-128",
                ),
                listOf("Stream berDRM tidak bisa diunduh oleh Yuhuu Idlix", "Kalau hanya AES-128 yang diharapkan, jalankan Analyst untuk melihat METHOD dan KEYFORMAT sebenarnya"),
            )
            "ext-x-key tanpa uri" in low || "panjang kunci aes" in low -> Diagnosis(
                "Kunci enkripsi tidak bisa dipakai",
                listOf(
                    "Server kunci membalas HTML/JSON (token kunci kedaluwarsa) alih-alih 16 byte",
                    "Kunci hanya diberikan lewat cookie atau header khusus",
                    "KEYFORMAT bukan \"identity\" (kunci berbungkus DRM)",
                ),
                listOf(TOKEN_FIX, "Pastikan halaman player sudah dibuka sehingga cookie sesi ada"),
            )
            "byterange" in low -> Diagnosis(
                "Playlist memakai BYTERANGE",
                listOf("Segmen berupa potongan byte dalam satu berkas besar; parser Yuhuu Idlix belum mendukungnya"),
                listOf("Belum ada solusi di sisi pengguna; fitur ini perlu ditambahkan di parser"),
            )
            "playlist live" in low -> Diagnosis(
                "Playlist live (tanpa EXT-X-ENDLIST)",
                listOf("Siaran langsung atau VOD yang belum selesai diproses server", "Playlist event yang terus bertambah"),
                listOf("Tunggu sampai playlist selesai (ada ENDLIST) lalu coba lagi"),
            )
            "tanpa variant" in low || "tidak berisi segmen" in low -> Diagnosis(
                "Playlist kosong",
                listOf(
                    "Video belum siap di server atau sudah dihapus",
                    "Playlist iklan/placeholder, bukan video utama",
                    "Token kedaluwarsa sehingga server memberi playlist kosong",
                ),
                listOf(TOKEN_FIX, "Pilih playlist lain dari daftar 📁"),
            )
            "berganti init segment" in low -> Diagnosis(
                "Init segment berganti di tengah playlist",
                listOf("Playlist menyambung beberapa sumber (misalnya iklan disisipkan) dengan init segment berbeda"),
                listOf("Belum didukung: unduh sumber utama saja kalau tersedia terpisah"),
            )
            "terlalu dalam" in low -> Diagnosis(
                "Master playlist bersarang terlalu dalam",
                listOf("Master menunjuk ke master lain berulang kali, atau saling menunjuk (loop)"),
                listOf("Pilih playlist anak (media playlist) langsung dari daftar 📁"),
            )
            "tidak ada track" in low -> Diagnosis(
                "Tidak ada track yang bisa digabung ke MP4",
                listOf(
                    "Codec tidak didukung (VP9, AV1, Opus, AC-3/E-AC-3); hanya H.264, H.265 dan AAC yang bisa di-remux",
                    "Segmen yang terunduh bukan media (HTML/JSON) atau init segment hilang/rusak",
                    "Stream terenkripsi DRM sehingga isi tidak terbaca",
                    "Salah satu bagian (video/audio) ternyata kosong",
                ),
                listOf("Jalankan Analyst: ia memeriksa CODECS dan byte awal segmen", "Pilih kualitas lain bila ada variant dengan codec berbeda"),
            )
            "muxer" in low || "mpeg4writer" in low || "mediaextractor" in low -> Diagnosis(
                "Gagal menggabung ke MP4",
                listOf(
                    "Sampel rusak atau timestamp tidak berurutan (potongan hilang/tidak lengkap)",
                    "Format sampel di luar yang bisa ditulis MediaMuxer di perangkat ini",
                    "Berkas gabungan terpotong karena penyimpanan penuh",
                ),
                listOf("Coba lagi (potongan lengkap dilewati, hanya penggabungan diulang)", "Bebaskan ruang penyimpanan", "Jalankan Analyst untuk memeriksa kontainer dan codec"),
            )
            "gagal membuat file" in low || "gagal membuka file output" in low -> Diagnosis(
                "Tidak bisa menulis file hasil",
                listOf("Izin penyimpanan ditolak atau MediaStore bermasalah", "Nama file bentrok atau mengandung karakter tak sah", "Penyimpanan penuh"),
                listOf("Bebaskan ruang, ganti nama file saat menyimpan", "Periksa izin penyimpanan aplikasi di Pengaturan"),
            )
            "no space" in low || "enospc" in low || "ruang penyimpanan" in low -> Diagnosis(
                "Penyimpanan penuh",
                listOf("Unduhan butuh ruang sementara sekitar 2–3 kali ukuran video (potongan, gabungan, lalu hasil MP4)"),
                listOf("Hapus berkas, lalu tekan \"Coba lagi\"; potongan yang sudah selesai tidak diunduh ulang"),
            )
            "unable to resolve host" in low || "unknownhost" in low || "nodename" in low -> Diagnosis(
                "Domain server tidak ditemukan",
                listOf("Tidak ada internet atau DNS gagal", "Domain CDN diblokir operator/ISP atau DNS filter", "Node CDN di playlist sudah mati (nama node berganti)"),
                listOf("Periksa koneksi", "Coba DNS pribadi atau VPN", "Ambil ulang playlist agar dapat node CDN yang baru"),
            )
            "timeout" in low || "timed out" in low -> Diagnosis(
                "Waktu tunggu habis",
                listOf("Jaringan lambat atau tidak stabil", "Node CDN lambat atau menahan klien non-browser", "Firewall atau Wi-Fi publik membatasi koneksi paralel"),
                listOf("Coba lagi di jaringan lain", "Ulangi nanti; potongan yang selesai tidak diunduh ulang"),
            )
            "ssl" in low || "trust anchor" in low || "certpath" in low || "handshake" in low || "certificate" in low -> Diagnosis(
                "Gagal membuat koneksi aman (SSL)",
                listOf("Jam/tanggal perangkat salah", "Sertifikat server kedaluwarsa atau tidak tepercaya", "Proxy/VPN/antivirus mencegat koneksi HTTPS"),
                listOf("Setel jam otomatis", "Matikan sementara VPN atau proxy"),
            )
            "cleartext" in low -> Diagnosis(
                "Alamat http:// (tanpa enkripsi) diblokir Android",
                listOf("Playlist menunjuk ke http:// sedangkan aplikasi tidak mengizinkan cleartext"),
                listOf("Izinkan cleartext untuk domain itu di network security config, bila memang diperlukan"),
            )
            "connection reset" in low || "unexpected end of stream" in low || "connection abort" in low || "broken pipe" in low || "stream was reset" in low -> Diagnosis(
                "Koneksi diputus di tengah jalan",
                listOf("Server memutus klien yang dianggap bot atau terlalu banyak koneksi paralel", "Jaringan berpindah (Wi-Fi ke seluler) atau sinyal lemah", "Token segmen kedaluwarsa"),
                listOf("Tekan \"Coba lagi\"", "Pakai jaringan yang lebih stabil"),
            )
            else -> unknown(e)
        }
    }

    /** Semua jenis kegagalan yang dikenali, untuk layar "Kemungkinan gagal" di Manager. */
    fun catalog(): List<Diagnosis> = listOf(
        "HTTP 403 untuk playlist", "HTTP 404", "HTTP 429", "HTTP 503",
        "Bukan playlist M3U8 yang valid",
        "segmen pertama berisi halaman HTML, bukan media",
        "Potongan #12 gagal setelah 5 percobaan: HTTP 403",
        "Enkripsi SAMPLE-AES belum didukung (hanya AES-128)",
        "Panjang kunci AES tidak valid: 312 byte",
        "Segmen BYTERANGE belum didukung",
        "Playlist live (tanpa EXT-X-ENDLIST) tidak didukung",
        "Playlist tidak berisi segmen",
        "Playlist berganti init segment, belum didukung",
        "Struktur playlist terlalu dalam",
        "Tidak ada track H.264/H.265/AAC yang bisa di-remux",
        "MediaMuxer: gagal menulis sampel",
        "Gagal membuat file di folder Downloads",
        "No space left on device",
        "Unable to resolve host",
        "timeout",
        "SSLHandshakeException",
        "unexpected end of stream",
        "Cleartext HTTP traffic not permitted",
    ).map { explain(it) }

    private fun http(code: Int, raw: String): Diagnosis {
        val what = when {
            "playlist" in raw.lowercase() -> "playlist"
            "kunci" in raw.lowercase() -> "kunci"
            else -> "segmen"
        }
        return when (code) {
            401, 403 -> Diagnosis(
                "Server menolak akses ke $what (HTTP $code)",
                listOf(
                    "Token/tanda tangan di URL kedaluwarsa atau hanya berlaku untuk satu sesi",
                    "Referer, Origin atau User-Agent tidak sama dengan yang dipakai pemutar di browser",
                    "Cookie sesi belum ada (halaman player belum dimuat)",
                    "Pemblokiran negara/IP, atau anti-hotlink pada CDN",
                ),
                listOf(TOKEN_FIX, "Tekan \"Coba lagi\": percobaan memakai kandidat header berbeda", "Jalankan Analyst manual untuk melihat kandidat header mana yang diterima"),
            )
            404, 410 -> Diagnosis(
                "$what tidak ditemukan (HTTP $code)",
                listOf(
                    "Link per-sesi sudah tidak berlaku; server menghapusnya",
                    "Video dipindah ke klaster/node CDN lain (awalan jalur dan subdomain berganti)",
                    "Video dihapus dari server",
                    "Alamat playlist anak salah karena path relatif",
                ),
                listOf(TOKEN_FIX, "Buka lagi halaman videonya untuk mendapat alamat terbaru"),
            )
            408 -> Diagnosis("Server menutup permintaan karena terlalu lama (HTTP 408)", listOf("Jaringan lambat"), listOf("Coba lagi"))
            429 -> Diagnosis(
                "Terlalu banyak permintaan (HTTP 429)",
                listOf("CDN membatasi jumlah koneksi atau permintaan per IP", "Beberapa unduhan berjalan bersamaan"),
                listOf("Tunggu beberapa menit lalu \"Coba lagi\"", "Unduh satu per satu"),
            )
            in 500..599 -> Diagnosis(
                "Server bermasalah (HTTP $code)",
                listOf("Node CDN atau server asal sedang gangguan", "Berkas belum tersedia di node itu (cache miss yang gagal)"),
                listOf("Coba lagi beberapa saat kemudian"),
            )
            else -> Diagnosis("Server membalas HTTP $code", listOf("Balasan tak terduga dari server"), listOf("Jalankan Analyst untuk melihat balasan lengkap"))
        }
    }

    private fun unknown(e: String) = Diagnosis(
        e.take(160),
        listOf("Penyebab belum dikenali oleh Yuhuu Idlix"),
        listOf("Buka Detail dan lihat log tahapan", "Jalankan Analyst manual, lalu salin laporannya"),
    )

    // ---------- pemeriksaan isi playlist (dipakai Analyst manual) ----------

    private val codecRe = Regex("CODECS=\"([^\"]*)\"")
    private val supportedCodecPrefix = listOf("avc1", "avc3", "hvc1", "hev1", "mp4a")

    /** Codec pada master playlist yang tidak bisa di-remux ke MP4 (VP9, AV1, Opus, AC-3, ...). */
    fun unsupportedCodecs(playlistText: String): Set<String> =
        codecRe.findAll(playlistText).flatMap { it.groupValues[1].split(',').asSequence() }
            .map { it.trim() }.filter { c -> c.isNotEmpty() && supportedCodecPrefix.none { c.startsWith(it) } }.toSet()

    /** Metode enkripsi dan KEYFORMAT yang dipakai media playlist, mis. "AES-128" atau "SAMPLE-AES (com.apple.streamingkeydelivery)". */
    fun encryptionOf(playlistText: String): List<String> =
        playlistText.lineSequence().map { it.trim() }.filter { it.startsWith("#EXT-X-KEY:") || it.startsWith("#EXT-X-SESSION-KEY:") }
            .mapNotNull { line ->
                val method = Regex("METHOD=([A-Z0-9-]+)").find(line)?.groupValues?.get(1) ?: return@mapNotNull null
                if (method == "NONE") return@mapNotNull null
                val fmt = Regex("KEYFORMAT=\"([^\"]*)\"").find(line)?.groupValues?.get(1)
                if (fmt != null && fmt != "identity") "$method ($fmt)" else method
            }.distinct().toList()
}
