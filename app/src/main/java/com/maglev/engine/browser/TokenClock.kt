package com.maglev.engine.browser

import android.net.Uri
import android.util.Base64

/** Hitung waktu token `t`. Nilai token hanya dibaca di memori, tidak pernah dicatat. */
object TokenClock {
    private var token: String? = null
    private var since = 0L
    private var expiry = 0L   // ms, 0 = tidak tertulis di token/URL
    private var deadAt = 0L
    private var learned = 0L  // umur token sebelumnya sampai ditolak

    private fun epoch(v: String?): Long {
        val n = v?.toLongOrNull() ?: return 0L
        val ms = if (v.length == 13) n else if (v.length == 10) n * 1000 else return 0L
        return if (ms in 1_700_000_000_000L..2_200_000_000_000L) ms else 0L
    }

    private fun find(u: Uri, t: String): Long {
        for (k in listOf("exp", "expires", "expiry", "e")) epoch(u.getQueryParameter(k)).let { if (it > 0) return it }
        for (part in t.split('.').take(2)) {
            val json = runCatching { String(Base64.decode(part, Base64.URL_SAFE)) }.getOrNull() ?: continue
            Regex("\"exp\"\\s*:\\s*(\\d{10})").find(json)?.let { return epoch(it.groupValues[1]) }
        }
        // Angka waktu di dalam token, hanya kalau masih di masa depan.
        val now = System.currentTimeMillis()
        return Regex("(?<![0-9])\\d{10}(?![0-9])").findAll(t).map { epoch(it.value) }.firstOrNull { it > now } ?: 0L
    }

    @Synchronized fun seen(url: String) {
        val u = runCatching { Uri.parse(url) }.getOrNull() ?: return
        val t = runCatching { u.getQueryParameter("t") }.getOrNull() ?: return
        if (t.length < 16 || t == token) return
        token = t; since = System.currentTimeMillis(); deadAt = 0L; expiry = find(u, t)
    }

    @Synchronized fun rejected(url: String, status: Int) {
        if (status != 401 && status != 403) return
        val t = runCatching { Uri.parse(url).getQueryParameter("t") }.getOrNull()
        if (t == null || t != token || deadAt > 0) return
        deadAt = System.currentTimeMillis(); learned = deadAt - since
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    }

    @Synchronized fun text(): String {
        val now = System.currentTimeMillis()
        if (token == null) return "⏱ Token belum terlihat: putar videonya"
        if (deadAt > 0) return "⏱ Token DITOLAK setelah ${fmt(learned)}: putar ulang video"
        if (expiry > 0) return if (expiry > now) "⏱ Sisa token ±${fmt(expiry - now)}" else "⏱ Token sudah lewat waktu: putar ulang video"
        val last = if (learned > 0) " · token lalu bertahan ${fmt(learned)}" else " · masa berlaku tidak tertulis"
        return "⏱ Umur token ${fmt(now - since)}$last"
    }

    @Synchronized fun clear() { token = null; since = 0L; expiry = 0L; deadAt = 0L; learned = 0L }
}
