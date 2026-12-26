package com.maglev.browser

import android.content.Context
import android.util.Base64
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Jembatan ke mesin torrent librqbit (native/maglev-core/src/torrent.rs). */
object TorrentEngine {
    class Result(val url: String?, val authorization: String, val error: String)

    private val password = UUID.randomUUID().toString()
    private val loaded = try { System.loadLibrary("maglev_core"); true } catch (_: Throwable) { false }

    @JvmStatic private external fun nativeStart(dir: String, password: String, magnet: String, file: Int): String
    @JvmStatic private external fun nativeStats(): String
    @JvmStatic private external fun nativeStop(): String

    suspend fun start(c: Context, magnet: String, file: Int): Result = withContext(Dispatchers.IO) {
        if (!loaded) return@withContext Result(null, "", "mesin torrent tidak termuat")
        try {
            val dir = File(c.externalCacheDir ?: c.cacheDir, "torrent")
            val j = JSONObject(nativeStart(dir.absolutePath, password, magnet, file))
            if (!j.optBoolean("ok")) Result(null, "", j.optString("message"))
            else {
                val free = (c.externalCacheDir ?: c.cacheDir).usableSpace
                if (j.optLong("size") > free) {
                    nativeStop()
                    Result(null, "", "memori HP tidak cukup untuk file ${j.optLong("size") shr 20} MB")
                } else {
                    val auth = "Basic " + Base64.encodeToString("yuhuu:${j.getString("password")}".toByteArray(), Base64.NO_WRAP)
                    Result(j.getString("url"), auth, "")
                }
            }
        } catch (e: Throwable) {
            Result(null, "", e.message ?: "mesin torrent error")
        }
    }

    /** Baris status untuk layar loading, null kalau belum ada data. */
    fun status(): String? {
        if (!loaded) return null
        val j = try { JSONObject(nativeStats()) } catch (_: Throwable) { return null }
        if (!j.has("peers")) return null
        // "mbps" dari librqbit dihitung dalam MiB per detik
        return "${j.optInt("peers")} peer  •  ${"%.1f".format(j.optDouble("mbps"))} MB/s  •  ${j.optLong("done") shr 20} MB"
    }

    fun stop() {
        if (loaded) try { nativeStop() } catch (_: Throwable) {}
    }
}
