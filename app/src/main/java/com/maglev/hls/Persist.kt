package com.maglev.hls

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Daftar unduhan disimpan ke disk supaya bisa dilanjutkan setelah app ditutup. */
internal object Persist {
    private fun file(c: Context) = File(c.filesDir, "downloads.json")

    @Synchronized
    fun save(c: Context, list: List<DownloadItem>) {
        runCatching {
            val a = JSONArray()
            list.forEach { i ->
                a.put(JSONObject().put("id", i.id).put("name", i.name).put("url", i.url)
                    .put("headers", JSONObject(i.headers)).put("variant", i.variantUrl ?: "")
                    .put("audio", i.audioUrl ?: "").put("par", i.parallelism).put("audioOnly", i.audioOnly)
                    .put("subs", JSONArray(i.subtitles)).put("status", i.status.name).put("done", i.done)
                    .put("total", i.total).put("bytes", i.bytes).put("out", i.outputUri ?: "").put("error", i.error ?: ""))
            }
            val tmp = File(c.filesDir, "downloads.tmp")
            tmp.writeText(a.toString())
            tmp.renameTo(file(c))
        }
    }

    fun load(c: Context): List<DownloadItem> = runCatching {
        val a = JSONArray(file(c).readText())
        List(a.length()) { n ->
            val o = a.getJSONObject(n)
            val h = o.getJSONObject("headers")
            val subs = o.getJSONArray("subs")
            val st = Status.valueOf(o.getString("status"))
            DownloadItem(
                id = o.getString("id"), name = o.getString("name"), url = o.getString("url"),
                headers = h.keys().asSequence().associateWith { h.getString(it) },
                variantUrl = o.optString("variant").ifEmpty { null }, audioUrl = o.optString("audio").ifEmpty { null },
                parallelism = o.getInt("par"), audioOnly = o.optBoolean("audioOnly"),
                subtitles = List(subs.length()) { subs.getString(it) },
                // Yang masih berjalan saat app mati menjadi "dijeda".
                status = if (st == Status.QUEUED || st == Status.DOWNLOADING || st == Status.MUXING) Status.PAUSED else st,
                done = o.getInt("done"), total = o.getInt("total"), bytes = o.getLong("bytes"),
                outputUri = o.optString("out").ifEmpty { null }, error = o.optString("error").ifEmpty { null },
            )
        }
    }.getOrDefault(emptyList())
}

/** Perkiraan sisa ukuran dan waktu, kosong kalau belum bisa dihitung. */
fun DownloadItem.eta(): String {
    if (done <= 0 || total <= done || speedBps <= 0) return ""
    val left = (bytes * total / done - bytes).coerceAtLeast(0L)
    val sec = left / speedBps
    val time = if (sec >= 3600) "${sec / 3600} j ${sec % 3600 / 60} mnt" else if (sec >= 60) "${sec / 60} mnt" else "$sec dtk"
    return "sisa ~${left / 1048576} MB, ±$time"
}

/** Pindahkan hasil ke folder pilihan pengguna; kalau gagal, file tetap di Download. */
internal fun moveToChosenFolder(c: Context, src: Uri, name: String): Uri {
    val tree = c.getSharedPreferences("shell", Context.MODE_PRIVATE).getString("tree", null) ?: return src
    var made: Uri? = null
    return try {
        val t = Uri.parse(tree)
        val dir = DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t))
        val mime = when {
            name.endsWith(".m4a") -> "audio/mp4"
            name.endsWith(".mp4") -> "video/mp4"
            else -> "application/octet-stream" // subtitle: nama dan ekstensi tidak diubah sistem
        }
        val dst = DocumentsContract.createDocument(c.contentResolver, dir, mime, name)!!
        made = dst
        c.contentResolver.openInputStream(src)!!.use { i -> c.contentResolver.openOutputStream(dst)!!.use { i.copyTo(it) } }
        runCatching { c.contentResolver.delete(src, null, null) }
        dst
    } catch (_: Exception) {
        made?.let { runCatching { DocumentsContract.deleteDocument(c.contentResolver, it) } }
        src
    }
}
