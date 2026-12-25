package com.maglev.browser

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Terjemah kata Inggris -> Indonesia lewat DeepL API Free (satu arah, butuh internet). Hasil di-cache. */
object WordTranslate {
    private const val ENDPOINT = "https://api-free.deepl.com/v2/translate"
    private const val API_KEY = "ba06320f-96c6-4d2e-806c-f06f43778ec6:fx"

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
                val body = JSONObject()
                    .put("text", JSONArray().put(key))      // hanya 1 kata yang diketuk
                    .put("source_lang", "EN")
                    .put("target_lang", "ID")
                    .toString().toByteArray(Charsets.UTF_8)
                val c = URL(ENDPOINT).openConnection() as HttpURLConnection
                c.connectTimeout = 10000; c.readTimeout = 15000
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Authorization", "DeepL-Auth-Key $API_KEY")
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body) }
                val code = c.responseCode
                if (code == 200) {
                    val json = c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
                    res = JSONObject(json).getJSONArray("translations")
                        .getJSONObject(0).optString("text").trim().ifEmpty { null }
                } else {
                    err = when (code) {
                        403 -> "API key DeepL ditolak."
                        429 -> "Terlalu banyak permintaan, coba lagi."
                        456 -> "Kuota DeepL habis."
                        else -> "DeepL gagal (HTTP $code)."
                    }
                }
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
