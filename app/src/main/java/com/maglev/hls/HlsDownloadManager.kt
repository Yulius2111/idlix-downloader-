package com.maglev.hls

import android.content.Context
import android.content.Intent
import android.webkit.CookieManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Hasil pengecekan playlist: header yang berhasil dipakai + daftar kualitas (kosong = satu kualitas saja). */
class Probe(val headers: Map<String, String>, val variants: List<Variant>, val profile: StreamProfile? = null)

private class TrackInfo(
    val video: Boolean, val audio: Boolean, val seconds: Double,
    val width: Int = 0, val height: Int = 0, val channels: Int = 0,
)

/** Keterangan satu playlist untuk daftar 📁. */
class StreamInfo(val master: Boolean, val text: String)

internal class Plan(val video: MediaPlaylist, val audio: MediaPlaylist?)

/**
 * Pemegang semua task download HLS. Hidup selama proses hidup; HlsDownloadService (foreground)
 * menjaga proses tetap berjalan ketika app di background.
 */
class HlsDownloadManager private constructor(private val app: Context) {

    companion object {
        @Volatile private var instance: HlsDownloadManager? = null

        fun get(ctx: Context): HlsDownloadManager =
            instance ?: synchronized(this) {
                instance ?: HlsDownloadManager(ctx.applicationContext).also { instance = it }
            }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = ConcurrentHashMap<String, Job>()

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items.asStateFlow()

    private val tokenCarry = TokenCarry()

    /** Cookie WebView untuk alamat yang diminta, dipasang kalau permintaan belum membawa Cookie sendiri. */
    private val base: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request()
            if (req.header("Cookie") != null) {
                chain.proceed(req)
            } else {
                val cookie = runCatching { CookieManager.getInstance().getCookie(req.url.toString()) }.getOrNull()
                if (cookie.isNullOrBlank()) chain.proceed(req)
                else chain.proceed(req.newBuilder().header("Cookie", cookie).build())
            }
        }
        .addInterceptor(tokenCarry)
        .dispatcher(Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 16
        })
        .build()

    /** Penjaga umur token; dipakai player dan unduhan lewat [client]. */
    val tokens = StreamTokenManager(base)
    val client: OkHttpClient = base.newBuilder()
        .apply { interceptors().add(0, TokenRefreshInterceptor(tokens)) }.build()

    init {
        _items.value = Persist.load(app)
        scope.launch {
            var last = _items.value
            while (true) {
                delay(2000)
                val cur = _items.value
                if (cur !== last) { last = cur; saveNow() }
            }
        }
    }

    fun saveNow() = Persist.save(app, _items.value)

    fun pauseAll() = _items.value.filter { it.status == Status.QUEUED || it.status == Status.DOWNLOADING }.forEach { pause(it.id) }

    fun resumeAll() = _items.value.filter { it.status == Status.PAUSED }.forEach { resume(it.id) }

    private fun root() = File(app.getExternalFilesDir("hls") ?: app.filesDir, "tmp").apply { mkdirs() }

    private fun dirFor(id: String) = File(root(), id)

    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    /** Menambah satu baris ke log item. URL ditulis tanpa query karena token adalah kredensial. */
    private fun note(id: String, msg: String) =
        update(id) { it.copy(log = (it.log + "${clock.format(Date())}  $msg").takeLast(200)) }

    private fun update(id: String, f: (DownloadItem) -> DownloadItem) =
        _items.update { list -> list.map { if (it.id == id) f(it) else it } }

    // ---------- API publik ----------

    /** Daftarkan host segmen tiap kualitas/audio agar token ikut saat diputar. */
    suspend fun preparePlayback(url: String, headers: Map<String, String>) = withContext(Dispatchers.IO) {
        val master = runCatching { M3u8Parser.parse(client.fetchText(url, headers), url) as? MasterPlaylist }
            .getOrNull() ?: return@withContext emptyList<Variant>()
        master.variants.flatMap { listOfNotNull(it.url, it.audioUrl) }.distinct().take(8).forEach { u ->
            runCatching {
                val pl = M3u8Parser.parse(client.fetchText(u, headers), u) as MediaPlaylist
                tokenCarry.adopt(u, pl.segments.map { it.url } + pl.segments.mapNotNull { it.key?.uri } + listOfNotNull(pl.initUrl))
            }
        }
        master.variants
    }

    /**
     * Membuka playlist dengan tiap kandidat header (User-Agent berbeda) sampai ada yang diterima server.
     * Melempar error terakhir kalau semuanya ditolak.
     */
    /** Perkiraan ukuran (byte) dari contoh 5 potongan; kalau gagal dari bandwidth. 0 = tidak diketahui. */
    suspend fun estimateSize(v: Variant, headers: Map<String, String>): Long = withContext(Dispatchers.IO) {
        suspend fun media(u: String) = runCatching {
            M3u8Parser.parse(client.fetchText(u, headers), u) as MediaPlaylist
        }.getOrNull()
        suspend fun sampled(pl: MediaPlaylist): Long {
            val n = pl.segments.size
            var bytes = 0L
            var secs = 0.0
            for (i in (0 until 5).map { (n - 1) * (it * 2 + 1) / 10 }.distinct()) {
                if (n == 0) break
                val s = pl.segments[i]
                val size = runCatching {
                    val req = buildRequest(s.url, headers).newBuilder().header("Range", "bytes=0-0").build()
                    client.newCall(req).await().use { r ->
                        if (!r.isSuccessful) 0L
                        else r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: r.body?.contentLength() ?: 0L
                    }
                }.getOrDefault(0L)
                if (size > 1) { bytes += size; secs += s.duration }
            }
            return if (secs > 0) (bytes / secs * pl.segments.sumOf { it.duration }).toLong() else 0L
        }
        val video = media(v.url) ?: return@withContext 0L
        val main = sampled(video)
        if (main == 0L) return@withContext (v.bandwidth * video.segments.sumOf { it.duration } / 8).toLong()
        // BANDWIDTH sudah mencakup audio; contoh potongan belum, jadi audio dihitung sendiri
        main + (v.audioUrl?.let { media(it) }?.let { sampled(it) } ?: 0L)
    }

    suspend fun probe(url: String, candidates: List<Map<String, String>>): Probe {
        var last: Exception? = null
        for (h in candidates) {
            try {
                val text = client.fetchText(url, h)
                val pl = M3u8Parser.parse(text, url)
                return Probe(h, (pl as? MasterPlaylist)?.variants ?: emptyList(), StreamAnalyst.analyze(text))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw (last ?: HlsException("Tidak bisa membuka playlist"))
    }

    fun enqueue(
        name: String,
        url: String,
        headers: Map<String, String>,
        variantUrl: String?,
        audioUrl: String?,
        parallelism: Int,
        audioOnly: Boolean = false,
        subtitles: List<String> = emptyList(),
    ) {
        val id = UUID.randomUUID().toString()
        _items.update {
            it + DownloadItem(
                id = id, name = name, url = url, headers = headers,
                variantUrl = variantUrl, audioUrl = audioUrl, parallelism = parallelism, audioOnly = audioOnly, subtitles = subtitles,
                log = listOf("${clock.format(Date())}  Masuk antrian: ${url.substringBefore('?')} (paralel $parallelism)")
            )
        }
        start(id)
    }

    /** Pause: batalkan koroutine, potongan yang sudah selesai tetap di disk. */
    fun pause(id: String) {
        update(id) { it.copy(status = Status.PAUSED, speedBps = 0) }
        note(id, "Dijeda oleh pengguna")
        jobs.remove(id)?.cancel()
    }

    /** Resume / retry: potongan yang sudah ada dilewati. */
    fun resume(id: String) {
        val st = _items.value.firstOrNull { it.id == id }?.status
        if (st == Status.PAUSED || st == Status.FAILED) {
            update(id) { it.copy(status = Status.QUEUED, error = null) }
            note(id, "Dilanjutkan oleh pengguna")
            start(id)
        }
    }

    /** Cancel: hentikan dan hapus semua file sementara. */
    fun cancel(id: String) {
        val job = jobs.remove(id)
        update(id) { it.copy(status = Status.CANCELED, speedBps = 0) }
        scope.launch {
            job?.cancelAndJoin()
            dirFor(id).deleteRecursively()
        }
    }

    /** Hapus item dari daftar (file .mp4 hasil tidak dihapus). */
    fun remove(id: String) {
        val job = jobs.remove(id)
        _items.update { list -> list.filterNot { it.id == id } }
        scope.launch {
            job?.cancelAndJoin()
            dirFor(id).deleteRecursively()
        }
    }

    /** Bersihkan semua yang sudah selesai, gagal atau dibatalkan dari daftar. */
    fun clearFinished() {
        val gone = _items.value.filter { it.status == Status.DONE || it.status == Status.CANCELED || it.status == Status.FAILED }
        gone.forEach { remove(it.id) }
    }

    // ---------- internal ----------

    private fun start(id: String) {
        ContextCompat.startForegroundService(app, Intent(app, HlsDownloadService::class.java))
        jobs[id] = scope.launch { runTask(id) }
    }

    private suspend fun inspect(url: String, headers: Map<String, String>): TrackInfo? {
        val dir = File(app.cacheDir, "cek_${System.nanoTime()}").apply { mkdirs() }
        return try {
            val pl = M3u8Parser.parse(client.fetchText(url, headers), url) as? MediaPlaylist ?: return null
            tokenCarry.adopt(url, pl.segments.map { it.url } + listOfNotNull(pl.initUrl))
            val first = piecesOf(pl, dir, "c").take(if (pl.initUrl != null) 2 else 1)
            ParallelSegmentDownloader(client, headers, 2, 1).download(first, {}, {})
            val merged = File(dir, "cek.merged")
            Mp4Muxer.concat(first.map { it.file }, merged) {}
            var w = 0
            var h = 0
            var ch = 0
            val ex = android.media.MediaExtractor()
            val mimes = try {
                ex.setDataSource(merged.absolutePath)
                (0 until ex.trackCount).mapNotNull { n ->
                    val f = ex.getTrackFormat(n)
                    if (f.containsKey("width")) w = f.getInteger("width")
                    if (f.containsKey("height")) h = f.getInteger("height")
                    if (f.containsKey("channel-count")) ch = f.getInteger("channel-count")
                    f.getString("mime")
                }
            } finally {
                ex.release()
            }
            TrackInfo(
                mimes.any { it.startsWith("video/") },
                mimes.any { it.startsWith("audio/") },
                pl.segments.sumOf { it.duration },
                w, h, ch,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            dir.deleteRecursively()
        }
    }

    /** "config (z5) · MASTER 1280x720" atau "data (z6) · video 970x720 · 23 menit". */
    suspend fun describeStream(url: String, headers: Map<String, String>): StreamInfo = withContext(Dispatchers.IO) {
        val path = url.substringBefore('?')
        val zone = Regex("/(z\\d+)/").find(path)?.groupValues?.get(1)
        val name = path.substringAfterLast('/').substringBefore('-').substringBefore('.') +
            (zone?.let { " ($it)" } ?: "")
        val master = M3u8Parser.parse(client.fetchText(url, headers), url) as? MasterPlaylist
        if (master != null) {
            val v = master.variants.first()
            StreamInfo(true, "$name · MASTER" + if (v.height > 0) " ${v.width}x${v.height}" else "")
        } else {
            val i = inspect(url, headers)
            val kind = when {
                i == null -> "tidak terbaca"
                i.video && i.audio -> "video+audio ${i.width}x${i.height}"
                i.video -> "video ${i.width}x${i.height}"
                i.audio -> "audio ${i.channels}ch"
                else -> "lainnya"
            }
            StreamInfo(false, "$name · $kind" + (i?.let { " · ${(it.seconds / 60).toInt()} menit" } ?: ""))
        }
    }

    /**
     * Kalau [videoUrl] hanya berisi video, cari di [others] playlist berisi audio saja dengan durasi yang sama.
     * null = videonya sudah bersuara, atau pasangan audio tidak ketemu.
     */
    suspend fun findAudio(videoUrl: String, others: List<String>, headers: Map<String, String>): String? =
        withContext(Dispatchers.IO) {
            val v = inspect(videoUrl, headers)
            if (v == null || !v.video || v.audio) return@withContext null
            others.firstOrNull { url ->
                val a = inspect(url, headers)
                a != null && a.audio && !a.video && kotlin.math.abs(a.seconds - v.seconds) <= maxOf(5.0, v.seconds * 0.02)
            }
        }

    /**
     * Playlist sumber audio. Master: audio terpisah, atau kualitas terendah. Media playlist yang hanya video:
     * cari di [others] master yang memuatnya, lalu playlist audio dengan durasi yang sama.
     */
    suspend fun audioSource(url: String, headers: Map<String, String>, others: List<String> = emptyList()): String {
        val master = M3u8Parser.parse(client.fetchText(url, headers), url) as? MasterPlaylist
        if (master != null) return master.variants.firstNotNullOfOrNull { it.audioUrl } ?: master.variants.last().url
        val info = withContext(Dispatchers.IO) { inspect(url, headers) }
        if (info == null || info.audio || !info.video) return url
        val target = url.substringBefore('?')
        for (other in others) {
            val m = try {
                M3u8Parser.parse(client.fetchText(other, headers), other) as? MasterPlaylist
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: continue
            val v = m.variants.firstOrNull { it.url.substringBefore('?') == target } ?: continue
            v.audioUrl?.let { return it }
        }
        return findAudio(url, others, headers) ?: throw HlsException(
            "Playlist ini hanya video, dan playlist audionya belum terdeteksi. Putar videonya beberapa detik " +
                "(ganti bahasa audio kalau ada), lalu tekan 🎵 lagi, atau pilih alamat master (config-….json)."
        )
    }

    private fun piecesOf(pl: MediaPlaylist, dir: File, prefix: String): List<Piece> {
        val out = ArrayList<Piece>()
        pl.initUrl?.let { out += Piece(File(dir, "${prefix}_init.seg"), it, null, ByteArray(16)) }
        for (s in pl.segments) out += Piece(File(dir, "%s_%05d.seg".format(prefix, s.index)), s.url, s.key, s.iv())
        return out
    }

    private suspend fun runTask(id: String) {
        val item = _items.value.firstOrNull { it.id == id } ?: return
        val dir = dirFor(id).apply { mkdirs() }
        try {
            update(id) { it.copy(status = Status.DOWNLOADING, error = null) }

            note(id, "Membuka playlist…")
            val plan = loadPlan(
                if (!item.audioOnly) item
                else item.copy(url = audioSource(item.url, item.headers), variantUrl = null, audioUrl = null)
            )
            note(id, "Playlist dibaca: ${plan.video.segments.size} segmen video, " +
                (if (plan.video.initUrl != null) "fMP4 (ada init segment)" else "MPEG-TS") +
                (plan.audio?.let { ", audio terpisah ${it.segments.size} segmen" } ?: "") +
                StreamAnalyst.disguiseExtsOf(plan.video.segments.map { it.url } + listOfNotNull(plan.video.initUrl))
                    .takeIf { it.isNotEmpty() }?.let { ", ekstensi samaran ${it.sorted().joinToString("/")}" }.orEmpty())
            val videoPieces = piecesOf(plan.video, dir, "v")
            val audioPieces = plan.audio?.let { piecesOf(it, dir, "a") }.orEmpty()
            val all = videoPieces + audioPieces
            update(id) { it.copy(total = all.size, done = 0) }
            note(id, "Mengunduh ${all.size} potongan…")

            val base = dir.listFiles()
                ?.filter { it.name.endsWith(".seg") }
                ?.sumOf { it.length() } ?: 0L

            val counter = AtomicLong(0)
            val doneCount = AtomicInteger(0)

            coroutineScope {
                val ticker = launch {
                    var last = 0L
                    var speed = 0.0
                    while (true) {
                        delay(1000)
                        val now = counter.get()
                        val inst = (now - last).toDouble()
                        last = now
                        speed = if (speed == 0.0) inst else speed * 0.5 + inst * 0.5
                        update(id) { it.copy(speedBps = speed.toLong(), bytes = base + now) }
                    }
                }
                ParallelSegmentDownloader(client, item.headers, item.parallelism).download(
                    pieces = all,
                    onBytes = { counter.addAndGet(it) },
                    onPieceDone = {
                        val d = doneCount.incrementAndGet()
                        update(id) { it.copy(done = maxOf(it.done, d)) }
                    }
                )
                ticker.cancel()
            }

            update(id) { it.copy(status = Status.MUXING, speedBps = 0, bytes = base + counter.get()) }
            note(id, "Semua potongan selesai (${(base + counter.get()) / 1024} KB), menggabung ke MP4…")

            val job = currentCoroutineContext().job
            val check = { job.ensureActive() }
            val uri = withContext(Dispatchers.IO) {
                val inputs = ArrayList<File>()
                val v = File(dir, "video.merged")
                Mp4Muxer.concat(videoPieces.map { it.file }, v, check)
                inputs += v
                if (audioPieces.isNotEmpty()) {
                    val a = File(dir, "audio.merged")
                    Mp4Muxer.concat(audioPieces.map { it.file }, a, check)
                    inputs += a
                }
                runCatching { note(id, Mp4Muxer.describe(inputs)) }
                val out = Mp4Muxer.muxToDownloads(app, inputs, item.name + if (item.audioOnly) ".m4a" else ".mp4", check, item.audioOnly)
                moveToChosenFolder(app, out, item.name + if (item.audioOnly) ".m4a" else ".mp4")
            }

            val master = try {
                Subtitles.fromMaster(client.fetchText(item.url, item.headers), item.url)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            val subs = Subtitles.save(app, client, master + item.subtitles, item.headers, tokenCarry, item.name)
            note(id, if (subs > 0) "Subtitle tersimpan: $subs" else "Subtitle tidak ditemukan")

            dir.deleteRecursively()
            update(id) { it.copy(status = Status.DONE, speedBps = 0, done = it.total, outputUri = uri.toString()) }
            note(id, "Selesai")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            note(id, "GAGAL: ${e.message ?: e.javaClass.simpleName}")
            note(id, "Diagnosis: ${StreamDiagnostics.explain(e.message ?: e.javaClass.simpleName).title}")
            update(id) {
                it.copy(
                    status = Status.FAILED,
                    speedBps = 0,
                    error = e.message ?: e.javaClass.simpleName
                )
            }
        }
    }

    private suspend fun loadPlan(item: DownloadItem): Plan {
        var url = item.variantUrl ?: item.url
        var audioUrl = item.audioUrl
        repeat(3) {
            when (val pl = M3u8Parser.parse(client.fetchText(url, item.headers), url)) {
                is MasterPlaylist -> {
                    val v = pl.variants.first() // sudah diurutkan: tertinggi dulu
                    url = v.url
                    audioUrl = v.audioUrl
                }
                is MediaPlaylist -> {
                    val a = audioUrl
                    val audio = if (a == null) null
                    else M3u8Parser.parse(client.fetchText(a, item.headers), a) as? MediaPlaylist
                    tokenCarry.adopt(url, pl.segments.map { it.url } + pl.segments.mapNotNull { it.key?.uri } + listOfNotNull(pl.initUrl))
                    if (audio != null && a != null) {
                        tokenCarry.adopt(a, audio.segments.map { it.url } + audio.segments.mapNotNull { it.key?.uri } + listOfNotNull(audio.initUrl))
                    }
                    verifyMedia(pl, item.headers)
                    if (audio != null) verifyMedia(audio, item.headers)
                    return Plan(pl, audio)
                }
            }
        }
        throw HlsException("Struktur playlist terlalu dalam")
    }

    /**
     * Tahap analyst: sebelum ratusan segmen diunduh, init segment dan segmen pertama dicek byte awalnya.
     * Segmen yang disamarkan (chunk-N.js, photo-N.jpg, ...) tetap valid; yang ditolak hanya berkas yang jelas bukan
     * media (halaman HTML/JSON dengan HTTP 200 karena token kedaluwarsa, User-Agent salah, atau diblokir CDN).
     */
    private suspend fun verifyMedia(pl: MediaPlaylist, headers: Map<String, String>) {
        val container = if (pl.initUrl != null) Container.FMP4 else Container.MPEG_TS
        val probes = buildList {
            pl.initUrl?.let { add(Triple("init segment", it, true)) }
            add(Triple("segmen pertama", pl.segments.first().url, false))
        }
        for ((label, url, isInit) in probes) {
            // Segmen terenkripsi tidak bisa dicek sebelum didekripsi.
            if (!isInit && pl.segments.first().key != null) continue
            val head = try {
                client.fetchHead(url, headers)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue // gagal jaringan di sini ditangani retry unduhan biasa
            }
            if (!StreamAnalyst.matches(head, container, isInit)) {
                throw HlsException(
                    "$label berisi ${StreamAnalyst.describeWrongContent(head)}, bukan media " +
                        "(token kedaluwarsa, User-Agent/Referer salah, atau diblokir server)"
                )
            }
        }
    }
}
