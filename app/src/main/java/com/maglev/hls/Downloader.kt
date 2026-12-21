package com.maglev.hls

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// ---------- helper HTTP ----------

internal fun buildRequest(url: String, headers: Map<String, String>): Request =
    Request.Builder().url(url).apply {
        headers.forEach { (k, v) -> header(k.trim(), v.trim()) }
    }.build()

internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response)
        }

        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
    })
}

internal suspend fun OkHttpClient.fetchText(url: String, headers: Map<String, String>): String =
    newCall(buildRequest(url, headers)).await().use { r ->
        if (!r.isSuccessful) throw IOException("HTTP ${r.code} untuk playlist")
        withContext(Dispatchers.IO) { r.body?.string().orEmpty() }
    }

internal suspend fun OkHttpClient.fetchBytes(url: String, headers: Map<String, String>): ByteArray =
    newCall(buildRequest(url, headers)).await().use { r ->
        if (!r.isSuccessful) throw IOException("HTTP ${r.code} untuk kunci")
        withContext(Dispatchers.IO) { r.body?.bytes() ?: ByteArray(0) }
    }

/** Hanya [n] byte pertama sebuah berkas (Range; server yang mengabaikan Range tetap dibaca [n] byte lalu ditutup). */
internal suspend fun OkHttpClient.fetchHead(url: String, headers: Map<String, String>, n: Int = 512): ByteArray {
    val req = buildRequest(url, headers).newBuilder().header("Range", "bytes=0-${n - 1}").build()
    val resp = newCall(req).await()
    // Menutup respons yang belum habis dibaca menulis ke soket (HTTP/2), jadi harus di thread IO, bukan thread utama.
    return withContext(Dispatchers.IO) {
        resp.use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val buf = ByteArray(n)
            var got = 0
            val ins = r.body?.byteStream()
            if (ins != null) while (got < n) {
                val k = ins.read(buf, got, n - got)
                if (k < 0) break
                got += k
            }
            buf.copyOf(got)
        }
    }
}

// ---------- downloader ----------

/** Satu file yang harus diunduh: segmen, atau init segment fMP4. [key] null = tidak terenkripsi. */
class Piece(val file: File, val url: String, val key: KeyInfo?, val iv: ByteArray)

/**
 * Mengunduh potongan secara paralel (dibatasi Semaphore), dengan retry + backoff,
 * dekripsi AES-128-CBC, dan resume (file yang sudah ada dilewati).
 */
class ParallelSegmentDownloader(
    private val client: OkHttpClient,
    private val headers: Map<String, String>,
    private val parallelism: Int = 6,
    private val maxRetries: Int = 4,
) {
    private val keys = HashMap<String, ByteArray>()

    suspend fun download(
        pieces: List<Piece>,
        onBytes: (Long) -> Unit,
        onPieceDone: () -> Unit,
    ) {
        for (uri in pieces.mapNotNull { it.key?.uri }.distinct()) {
            val k = client.fetchBytes(uri, headers)
            if (k.size != 16) throw IOException("Panjang kunci AES tidak valid: ${k.size} byte")
            keys[uri] = k
        }

        val gate = Semaphore(parallelism.coerceIn(1, 16))
        coroutineScope {
            pieces.mapIndexed { n, piece ->
                async(Dispatchers.IO) {
                    gate.withPermit { fetchPiece(n, piece, onBytes) }
                    onPieceDone()
                }
            }.awaitAll()
        }
    }

    private suspend fun fetchPiece(n: Int, piece: Piece, onBytes: (Long) -> Unit) {
        val target = piece.file
        if (target.exists() && target.length() > 0) return // resume

        val tmp = File(target.parentFile, target.name + ".part")
        var last: Exception? = null
        for (attempt in 0..maxRetries) {
            try {
                transfer(piece, tmp, onBytes)
                // HTTP 200 berisi kosong atau halaman HTML akan merusak gabungan: coba lagi, jangan disimpan.
                val head = tmp.inputStream().use { ins ->
                    val b = ByteArray(64)
                    b.copyOf(maxOf(0, ins.read(b)))
                }
                if (head.isEmpty()) throw IOException("respons kosong (0 byte)")
                if (StreamAnalyst.describeWrongContent(head) == "halaman HTML") throw IOException("berisi halaman HTML, bukan media")
                if (!tmp.renameTo(target)) throw IOException("Gagal mengganti nama ${tmp.name}")
                return
            } catch (e: CancellationException) {
                tmp.delete()
                throw e
            } catch (e: Exception) {
                last = e
                tmp.delete()
                if (attempt < maxRetries) delay(600L * (attempt + 1))
            }
        }
        throw IOException("Potongan #$n gagal setelah ${maxRetries + 1} percobaan: ${last?.message}", last)
    }

    private suspend fun transfer(piece: Piece, tmp: File, onBytes: (Long) -> Unit) {
        client.newCall(buildRequest(piece.url, headers)).await().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Body kosong")
            val raw: InputStream = body.byteStream()

            val input: InputStream = piece.key?.let { k ->
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(keys.getValue(k.uri), "AES"),
                    IvParameterSpec(piece.iv)
                )
                CipherInputStream(raw, cipher)
            } ?: raw

            val ctx = currentCoroutineContext()
            tmp.outputStream().use { out ->
                input.use { ins ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        ctx.ensureActive()
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        onBytes(n.toLong())
                    }
                }
            }
        }
    }
}
