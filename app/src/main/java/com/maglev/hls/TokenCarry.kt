package com.maglev.hls

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap

/**
 * Sebagian server menaruh token di query playlist induk, sedangkan URI anak (kualitas, segmen, kunci)
 * ditulis tanpa token. Resolusi URL standar membuang query itu, sehingga anak dibalas 401/403.
 *
 * Query playlist yang berhasil dibuka diingat per host. Kalau permintaan lain ke host yang sama ditolak,
 * permintaan diulang dengan parameter induk yang belum ada. Token tidak pernah dikirim ke host lain.
 */
internal class TokenCarry : Interceptor {

    /** host -> (folder playlist -> URL playlist yang membawa query) */
    private val parents = ConcurrentHashMap<String, ConcurrentHashMap<String, HttpUrl>>()

    /** Host yang sudah terbukti butuh token induk: langsung dipasang supaya tidak dua kali minta. */
    private val needing: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()

    fun usedFor(url: String): Boolean = url.toHttpUrlOrNull()?.host?.let { it in needing } == true

    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val url = req.url
        val host = "${url.host}:${url.port}"
        val withToken = merged(url, host)

        if (withToken != null && url.host in needing) {
            val r = chain.proceed(req.newBuilder().url(withToken).build())
            if (r.isSuccessful) return remember(r)
            r.close()
        }

        val first = chain.proceed(req)
        if ((first.code != 401 && first.code != 403) || withToken == null) return remember(first)

        first.close()
        val second = chain.proceed(req.newBuilder().url(withToken).build())
        if (second.isSuccessful) needing.add(url.host)
        return remember(second)
    }

    /**
     * Segmen dan kunci sering ada di host lain daripada playlist (CDN berputar) dan tanpa query, padahal token ada di
     * query playlist. Host yang DISEBUT oleh playlist yang sudah terbuka dianggap milik penyedia yang sama, jadi
     * query playlist boleh dikirim ke sana, tetap hanya setelah permintaan polos ditolak (401/403).
     * Host lain yang tidak disebut playlist tidak pernah menerima token.
     */
    fun adopt(playlistUrl: String, uris: List<String>) {
        val pu = playlistUrl.toHttpUrlOrNull() ?: return
        val phost = "${pu.host}:${pu.port}"
        val parent = parents[phost]?.entries
            ?.maxByOrNull { it.key.commonPrefixWith(dirOf(pu)).length }?.value
            ?: pu.takeIf { it.querySize > 0 }
            ?: return
        if (parent.querySize == 0) return
        for (u in uris) {
            val h = u.toHttpUrlOrNull() ?: continue
            val key = "${h.host}:${h.port}"
            if (key == phost) continue
            parents.getOrPut(key) { ConcurrentHashMap() }.putIfAbsent(dirOf(h), parent)
        }
    }

    /** [url] ditambah parameter dari playlist induk terdekat, atau null kalau tidak ada yang bisa ditambahkan. */
    private fun merged(url: HttpUrl, host: String): HttpUrl? {
        val dir = dirOf(url)
        val parent = parents[host]?.entries
            ?.maxByOrNull { it.key.commonPrefixWith(dir).length }?.value ?: return null
        val missing = parent.queryParameterNames - url.queryParameterNames
        if (missing.isEmpty()) return null
        return url.newBuilder().apply {
            missing.forEach { name ->
                parent.queryParameterValues(name).forEach { addQueryParameter(name, it) }
            }
        }.build()
    }

    private fun remember(r: Response): Response {
        val url = r.request.url
        if (r.isSuccessful && url.query != null) {
            // Dikenali dari isinya, bukan dari nama berkas.
            val isPlaylist = runCatching { r.peekBody(16).string() }.getOrDefault("")
                .removePrefix("\uFEFF").trimStart().startsWith("#EXTM3U")
            if (isPlaylist) {
                parents.getOrPut("${url.host}:${url.port}") { ConcurrentHashMap() }[dirOf(url)] = url
            }
        }
        return r
    }

    private fun dirOf(url: HttpUrl) = url.encodedPath.substringBeforeLast('/') + "/"
}
