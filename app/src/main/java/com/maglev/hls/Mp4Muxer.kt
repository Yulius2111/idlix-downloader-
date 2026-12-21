package com.maglev.hls

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.datasource.FileDataSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.inspector.MediaExtractorCompat
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.SeekableMuxerOutput
import java.io.FileInputStream
import java.io.FileOutputStream
import androidx.media3.muxer.Mp4Muxer as Media3Muxer
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Remux HLS (MPEG-TS atau fMP4) -> MP4 tanpa re-encode, extractor + muxer Media3.
 * Codec yang bisa di-mux ke MP4: H.264 (avc), H.265 (hevc), AAC.
 */
object Mp4Muxer {

    private const val SAMPLE_BUFFER = 8 * 1024 * 1024
    private val MUXABLE = setOf("video/avc", "video/hevc", "audio/mp4a-latm")

    private class Lane(val extractor: MediaExtractorCompat, val dstTrack: Int)

    /** Gabungkan potongan berurutan menjadi satu file (init segment dulu, lalu segmen). */
    fun concat(parts: List<File>, out: File, check: () -> Unit) {
        out.delete()
        out.outputStream().buffered(256 * 1024).use { os ->
            val buf = ByteArray(128 * 1024)
            for (p in parts) {
                p.inputStream().use { ins ->
                    while (true) {
                        check()
                        val n = ins.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                    }
                }
            }
        }
    }

    fun trackMimes(f: File): List<String> {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(f.absolutePath)
            (0 until ex.trackCount).mapNotNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
        } finally {
            ex.release()
        }
    }

    /** Daftar codec di tiap file, untuk log: menjelaskan kenapa audio tidak masuk. */
    fun describe(inputs: List<File>): String {
        val mimes = inputs.flatMap { f ->
            val ex = MediaExtractor()
            try {
                ex.setDataSource(f.absolutePath)
                (0 until ex.trackCount).mapNotNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
            } finally {
                ex.release()
            }
        }
        val verdict = when {
            "audio/mp4a-latm" in mimes -> "audio AAC ikut"
            mimes.any { it.startsWith("audio/") } -> "PERINGATAN: audio bukan AAC, tidak bisa masuk MP4"
            else -> "PERINGATAN: tidak ada track audio; pilih alamat master playlist dari 📁"
        }
        return "Codec: ${mimes.joinToString().ifEmpty { "tidak terbaca" }} → $verdict"
    }

    private fun open(f: File, streams: MutableList<AutoCloseable>): MediaExtractorCompat {
        val input = FileInputStream(f)
        streams += input
        // Dua flag ini menentukan apakah hasilnya bisa diputar decoder hardware.
        val factory = DefaultExtractorsFactory().setTsExtractorFlags(
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        )
        val ex = MediaExtractorCompat(factory, FileDataSource.Factory())
        streams += AutoCloseable { ex.release() }
        ex.setDataSource(input.fd)
        return ex
    }

    /**
     * Gabungkan satu video dan satu audio dari [inputs] (audio boleh di file terpisah) menjadi MP4 [dest].
     *
     */
    private fun remux(inputs: List<File>, dest: File, audioOnly: Boolean, check: () -> Unit) {
        val open = ArrayList<AutoCloseable>()
        var muxer: Media3Muxer? = null
        try {
            val out = FileOutputStream(dest)
            open += out
            val mux = Media3Muxer.Builder(SeekableMuxerOutput.of(out))
                .setSampleBatchingEnabled(true)
                .setSampleCopyingEnabled(true)
                .setAttemptStreamableOutputEnabled(false)
                .build()
            muxer = mux

            val lanes = ArrayList<Lane>()
            var haveVideo = false
            var haveAudio = false
            for (f in inputs) {
                val probe = open(f, open)
                for (i in 0 until probe.trackCount) {
                    val mime = probe.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime !in MUXABLE || (audioOnly && !mime.startsWith("audio/"))) continue
                    val isVideo = mime.startsWith("video/")
                    if (if (isVideo) haveVideo else haveAudio) continue
                    // Satu extractor per track supaya interleaving akurat.
                    val ex = open(f, open)
                    ex.selectTrack(i)
                    val format = MediaFormatUtil.createFormatFromMediaFormat(ex.getTrackFormat(i))
                    lanes += Lane(ex, mux.addTrack(format))
                    if (isVideo) haveVideo = true else haveAudio = true
                }
            }
            if (lanes.isEmpty()) throw IOException("Tidak ada track H.264/H.265/AAC yang bisa di-remux")

            fun alive() = lanes.filter { it.extractor.sampleTrackIndex >= 0 }
            val base = alive().minOfOrNull { it.extractor.sampleTime } ?: 0L
            val buffer = ByteBuffer.allocate(SAMPLE_BUFFER)

            while (true) {
                check()
                val lane = alive().minByOrNull { it.extractor.sampleTime } ?: break
                val ex = lane.extractor
                buffer.clear()
                val size = ex.readSampleData(buffer, 0)
                if (size < 0) {
                    ex.advance()
                    continue
                }
                val t = ex.sampleTime
                val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                    MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                mux.writeSampleData(lane.dstTrack, buffer, BufferInfo(maxOf(0L, t - base), size, flags))
                ex.advance()
            }

            muxer = null
            mux.close()
        } finally {
            runCatching { muxer?.close() }
            open.asReversed().forEach { runCatching { it.close() } }
        }
    }

    /** MP4 dibuat di cache dulu, lalu disalin ke Downloads (Android 10+) atau folder Movies milik app. */
    fun muxToDownloads(ctx: Context, inputs: List<File>, displayName: String, check: () -> Unit, audioOnly: Boolean = false): Uri {
        val tmp = File(ctx.cacheDir, "mux_${System.nanoTime()}.mp4")
        try {
            remux(inputs, tmp, audioOnly, check)
            if (Build.VERSION.SDK_INT < 29) {
                val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir
                dir.mkdirs()
                return Uri.fromFile(tmp.copyTo(File(dir, displayName), overwrite = true))
            }
            val resolver = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, if (audioOnly) "audio/mp4" else "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Gagal membuat file di folder Downloads")
            try {
                val os = resolver.openOutputStream(uri, "w") ?: throw IOException("Gagal membuka file output")
                os.use { out ->
                    tmp.inputStream().use { ins ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            check()
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
            return uri
        } finally {
            tmp.delete()
        }
    }
}
