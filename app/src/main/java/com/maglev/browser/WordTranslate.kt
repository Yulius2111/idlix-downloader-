package com.maglev.browser

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Terjemah kata Inggris -> Indonesia lewat endpoint Google Translate (tanpa API key, butuh internet). Hasil di-cache. */
object WordTranslate {
    private val cache = HashMap<String, String>()
    private val main = Handler(Looper.getMainLooper())

    /** Kata mentah dari subtitle -> kunci bersih; kosong kalau bukan kata. */
    fun keyOf(word: String): String =
        word.lowercase().replace('’', '\'').replace(Regex("^[^a-z]+|[^a-z']+$"), "")

    /** cb dipanggil di main thread: (hasil, error). Dari cache dipanggil langsung. */
    fun get(key: String, cb: (String?, String?) -> Unit) {
        cache[key]?.let { cb(it, null); return }
        Thread {
            var res: String? = null
            var err: String? = null
            try {
                val u = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=en&tl=id&dt=t&q=" +
                    URLEncoder.encode(key, "UTF-8")
                val c = URL(u).openConnection() as HttpURLConnection
                c.connectTimeout = 10000; c.readTimeout = 15000
                c.setRequestProperty("User-Agent", "Mozilla/5.0")
                val body = c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
                val segs = JSONArray(body).getJSONArray(0)
                val sb = StringBuilder()
                for (i in 0 until segs.length()) sb.append(segs.getJSONArray(i).optString(0))
                res = sb.toString().trim().ifEmpty { null }
            } catch (e: Exception) {
                err = "Terjemahan gagal, cek koneksi internet."
            }
            main.post {
                if (res != null) cache[key] = res!!
                cb(res, err)
            }
        }.start()
    }
}
