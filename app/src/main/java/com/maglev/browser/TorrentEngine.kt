package com.maglev.browser

import android.content.Context
import android.util.Base64
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.libtorrent4j.AlertListener
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType

/**
 * Streaming torrent: libtorrent4j mengunduh berurutan, ExoPlayer memutar lewat server range
 * lokal (127.0.0.1, pakai kata sandi acak). Byte baru dikirim setelah potongannya lolos cek hash.
 */
object TorrentEngine {
    class Result(val url: String?, val authorization: String, val error: String)

    private class Stream(val handle: TorrentHandle, val file: File, val offset: Long, val size: Long, val pieceLength: Int)

    private val authorization = "Basic " +
        Base64.encodeToString("yuhuu:${UUID.randomUUID()}".toByteArray(), Base64.NO_WRAP)

    private var session: SessionManager? = null
    private var server: ServerSocket? = null
    @Volatile private var current: Stream? = null
    @Volatile private var generation = 0

    suspend fun start(c: Context, magnet: String, file: Int): Result {
        val mine = synchronized(this) { ++generation }
        return withContext(Dispatchers.IO) {
            try {
                open(c, magnet, file, mine)
            } catch (e: Throwable) {   // termasuk library native gagal dimuat
                Result(null, "", e.message ?: "mesin torrent error")
            }
        }
    }

    private fun engine(dir: File): SessionManager = synchronized(this) {
        session ?: run {
            // sisa unduhan dari proses sebelumnya dibuang supaya memori HP tidak penuh
            dir.deleteRecursively()
            dir.mkdirs()
            SessionManager().also {
                it.start()
                it.uploadRateLimit(128 * 1024)   // unggah dibatasi supaya kuota tidak cepat habis
                session = it
            }
        }
    }

    private fun check(mine: Int) { if (mine != generation) throw IllegalStateException("dibatalkan") }

    private fun open(c: Context, magnet: String, wanted: Int, mine: Int): Result {
        val root = c.externalCacheDir ?: c.cacheDir
        val dir = File(root, "torrent")
        val s = engine(dir)
        removeCurrent()
        val data = s.fetchMagnet(magnet, 90, File(c.cacheDir, "magnet").apply { mkdirs() })
            ?: return Result(null, "", "tidak ada peer yang menjawab, coba torrent lain")
        check(mine)
        val info = TorrentInfo(data)
        val files = info.files()
        val index = wanted.takeIf { it in 0 until files.numFiles() }
            ?: (0 until files.numFiles())
                .filter { files.fileName(it).substringAfterLast('.').lowercase() in VIDEO }
                .maxByOrNull { files.fileSize(it) }
            ?: return Result(null, "", "tidak ada file video di torrent ini")
        val size = files.fileSize(index)
        if (size > root.usableSpace) return Result(null, "", "memori HP tidak cukup untuk file ${size shr 20} MB")

        // pegangan torrent diambil dari pemberitahuan "torrent ditambahkan"
        val added = LinkedBlockingQueue<TorrentHandle>()
        val listener = object : AlertListener {
            override fun types() = intArrayOf(AlertType.ADD_TORRENT.swig())
            override fun alert(alert: Alert<*>) {
                s.find((alert as AddTorrentAlert).handle().infoHash())?.let { added.offer(it) }
            }
        }
        s.addListener(listener)
        val h = try {
            s.download(info, dir)
            added.poll(15, TimeUnit.SECONDS)
        } finally {
            s.removeListener(listener)
        } ?: return Result(null, "", "torrent tidak bisa ditambahkan")
        if (mine != generation) { s.remove(h, SessionHandle.DELETE_FILES); check(mine) }

        // hanya file yang diputar yang diunduh, berurutan dari depan
        h.prioritizeFiles(Array(files.numFiles()) { if (it == index) Priority.DEFAULT else Priority.IGNORE })
        h.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        val stream = Stream(h, File(dir, files.filePath(index)), files.fileOffset(index), size, info.pieceLength())
        current = stream
        // potongan terakhir diminta lebih awal: indeks MKV/MP4 sering ada di ujung file
        h.setPieceDeadline(((stream.offset + size - 1) / stream.pieceLength).toInt(), 1500)
        return Result("http://127.0.0.1:${listen()}/stream/$mine", authorization, "")
    }

    private fun listen(): Int = synchronized(this) {
        val open = server ?: ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")).also { socket ->
            server = socket
            thread(isDaemon = true, name = "torrent-http") {
                while (!socket.isClosed) {
                    val client = try { socket.accept() } catch (_: Exception) { break }
                    thread(isDaemon = true) { client.use { try { serve(it) } catch (_: Exception) {} } }
                }
            }
        }
        open.localPort
    }

    private fun serve(client: Socket) {
        val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val request = input.readLine() ?: return
        val headers = generateSequence { input.readLine()?.takeIf { it.isNotEmpty() } }
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val out = client.getOutputStream()
        fun head(status: String, extra: String) =
            out.write("HTTP/1.1 $status\r\n${extra}Connection: close\r\n\r\n".toByteArray())
        if (headers["authorization"] != authorization) return head("401 Unauthorized", "")
        val mine = generation
        val stream = current ?: return head("404 Not Found", "")

        val range = headers["range"]?.removePrefix("bytes=")
        val from = range?.substringBefore('-')?.toLongOrNull() ?: 0L
        val to = minOf(range?.substringAfter('-')?.toLongOrNull() ?: (stream.size - 1), stream.size - 1)
        if (from > to) return head("416 Range Not Satisfiable", "Content-Range: bytes */${stream.size}\r\n")
        val common = "Content-Type: application/octet-stream\r\nAccept-Ranges: bytes\r\nContent-Length: ${to - from + 1}\r\n"
        if (range == null) head("200 OK", common)
        else head("206 Partial Content", "${common}Content-Range: bytes $from-$to/${stream.size}\r\n")
        if (request.startsWith("HEAD")) return

        val h = stream.handle
        val last = ((stream.offset + stream.size - 1) / stream.pieceLength).toInt()
        val window = (8L * 1024 * 1024 / stream.pieceLength).toInt().coerceIn(3, 32)
        val buffer = ByteArray(64 * 1024)
        var position = from
        var asked = -1
        var disk: RandomAccessFile? = null
        h.clearPieceDeadlines()
        try {
            while (position <= to) {
                val absolute = stream.offset + position
                val piece = (absolute / stream.pieceLength).toInt()
                if (piece != asked) {
                    asked = piece
                    for (i in 0 until window) if (piece + i <= last && !h.havePiece(piece + i)) h.setPieceDeadline(piece + i, 500 + i * 250)
                }
                while (!h.havePiece(piece)) {
                    if (mine != generation || client.isClosed) return
                    Thread.sleep(50)
                }
                if (mine != generation) return
                val pieceEnd = (piece + 1L) * stream.pieceLength - stream.offset
                val length = minOf(buffer.size.toLong(), pieceEnd - position, to - position + 1).toInt()
                val f = disk ?: RandomAccessFile(stream.file, "r").also { disk = it }
                f.seek(position)
                f.readFully(buffer, 0, length)
                out.write(buffer, 0, length)
                position += length
            }
        } finally {
            disk?.close()
        }
    }

    private fun removeCurrent() {
        val old = current ?: return
        current = null
        remove(old)
    }

    private fun remove(old: Stream) {
        try { session?.remove(old.handle, SessionHandle.DELETE_FILES) } catch (_: Throwable) {}
    }

    /** Baris status untuk layar loading, null kalau belum ada data. */
    fun status(): String? {
        val stream = current ?: return null
        return try {
            val s = stream.handle.status()
            "${s.numPeers()} peer  •  ${"%.1f".format(s.downloadPayloadRate() / 1048576.0)} MB/s  •  ${s.totalDone() shr 20} MB"
        } catch (_: Throwable) { null }
    }

    fun stop() {
        synchronized(this) { generation++ }
        val old = current ?: return
        current = null
        thread { remove(old) }
    }

    private val VIDEO = setOf("mkv", "mp4", "webm", "avi", "mov", "m4v", "ts")
}
