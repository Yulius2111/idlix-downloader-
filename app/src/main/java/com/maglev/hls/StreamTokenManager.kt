package com.maglev.hls

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Token `t=...<exp 10 digit>-<tanda tangan>` hanya berlaku sekitar 60 menit. Di sini link master diambil ulang
 * 10 menit sebelum habis (di belakang layar), lalu permintaan lama dialihkan ke link baru. Token tidak dicatat.
 */
class StreamTokenManager(private val plain: OkHttpClient) {
    private class Source(@Volatile var master: String, val page: String, val headers: Map<String, String>) {
        @Volatile var lastTry = 0L
    }

    private val sources = ConcurrentHashMap<String, Source>()   // path master -> sumber
    private val byPath = ConcurrentHashMap<String, HttpUrl>()   // host+path -> alamat segar
    private val byKey = ConcurrentHashMap<String, String>()     // isi token sebelum waktu -> token terbaru
    private val worker = Executors.newSingleThreadExecutor()

    /** (master lama, halaman, header) -> master baru. Dipasang oleh Activity; blocking. */
    @Volatile var refresher: ((String, String, Map<String, String>) -> String?)? = null

    fun register(master: String, page: String, headers: Map<String, String>) {
        val path = master.toHttpUrlOrNull()?.encodedPath ?: return
        val old = sources[path]
        // link lama dari halaman tidak boleh menimpa yang sudah disegarkan
        val best = if (old != null && expiry(old.master) > expiry(master)) old.master else master
        sources[path] = Source(best, page, headers)
    }

    private fun expiry(url: String) = url.toHttpUrlOrNull()?.let { expiry(it) } ?: 0L
    fun expiry(url: HttpUrl): Long =
        url.queryParameter("t")?.let { EXP.find(it) }?.groupValues?.get(1)?.toLongOrNull()?.times(1000) ?: 0L

    private fun keyOf(t: String) = EXP.find(t)?.let { t.substring(0, it.range.first) }

    /** Alamat terbaru untuk [url]; [url] sendiri kalau tidak ada yang lebih baru. */
    fun latest(url: HttpUrl): HttpUrl {
        byPath[url.host + url.encodedPath]?.let { return it }
        val t = url.queryParameter("t") ?: return url
        val fresh = byKey[keyOf(t) ?: return url] ?: return url
        return if (fresh == t) url else url.newBuilder().setQueryParameter("t", fresh).build()
    }

    private fun sourceFor(url: HttpUrl): Source? =
        sources[url.encodedPath]
            ?: sources.entries.firstOrNull { url.encodedPath.startsWith(it.key.substringBeforeLast('/') + "/") }?.value
            ?: sources.values.singleOrNull()

    /** Cek berkala dari player. */
    fun tick(url: String) { url.toHttpUrlOrNull()?.let { early(latest(it)) } }

    /** Kurang dari 10 menit: segarkan tanpa menahan permintaan. */
    fun early(url: HttpUrl) {
        val src = sourceFor(url) ?: return
        val end = expiry(url).takeIf { it > 0 } ?: expiry(src.master)
        if (end > 0 && end - System.currentTimeMillis() < LEAD_MS && System.currentTimeMillis() - src.lastTry > RETRY_MS)
            worker.execute { refresh(src, false) }
    }

    /** Server menolak: segarkan sekarang dan tunggu. */
    fun now(url: HttpUrl): Boolean = sourceFor(url)?.let { refresh(it, true) } == true

    @Synchronized
    private fun refresh(src: Source, forced: Boolean): Boolean {
        val now = System.currentTimeMillis()
        // thread lain baru saja berhasil atau mencoba
        if (now - src.lastTry < if (forced) 15_000 else RETRY_MS) return expiry(src.master) - now > 60_000
        src.lastTry = now
        return runCatching {
            val new = refresher?.invoke(src.master, src.page, src.headers) ?: return false
            if (new == src.master) return false
            load(src, new)
            src.master = new
            true
        }.getOrDefault(false)
    }

    /** Baca master dan semua playlist baru, catat alamat segar tiap potongan. */
    private fun load(src: Source, url: String) {
        fun text(u: String) = plain.newCall(Request.Builder().url(u).apply {
            src.headers.forEach { (k, v) -> header(k, v) }
        }.build()).execute().use { r -> check(r.isSuccessful); r.body!!.string() }
        fun note(u: String) {
            val h = u.toHttpUrlOrNull() ?: return
            byPath[h.host + h.encodedPath] = h
            h.queryParameter("t")?.let { t -> keyOf(t)?.let { byKey[it] = t } }
        }
        val top = M3u8Parser.parse(text(url), url)
        note(url)
        sources[url.toHttpUrlOrNull()!!.encodedPath] = src
        if (top is MasterPlaylist) top.variants.flatMap { listOfNotNull(it.url, it.audioUrl) }.distinct().forEach { v ->
            runCatching {
                note(v)
                val pl = M3u8Parser.parse(text(v), v) as MediaPlaylist
                (pl.segments.map { it.url } + pl.segments.mapNotNull { it.key?.uri } + listOfNotNull(pl.initUrl)).forEach(::note)
            }
        }
    }

    private companion object {
        val EXP = Regex("(?<!\\d)(\\d{10})(?=-)")
        const val LEAD_MS = 10 * 60_000L
        const val RETRY_MS = 60_000L
    }
}

/** Ganti token di permintaan keluar; segarkan lebih awal, atau sekali lagi kalau ditolak 401/403. */
class TokenRefreshInterceptor(private val tokens: StreamTokenManager) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        var url = tokens.latest(req.url)
        tokens.early(url)
        val end = tokens.expiry(url)
        if (end > 0 && end - System.currentTimeMillis() < 20_000 && tokens.now(url)) url = tokens.latest(req.url)
        val res = chain.proceed(req.newBuilder().url(url).build())
        if (res.code != 401 && res.code != 403) return res
        if (!tokens.now(url)) return res
        res.close()
        return chain.proceed(req.newBuilder().url(tokens.latest(req.url)).build())
    }
}
