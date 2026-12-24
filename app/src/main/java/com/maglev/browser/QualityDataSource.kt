package com.maglev.browser

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/** Saat pemutar meminta master playlist, buang semua kualitas selain yang dipilih. Permintaan lain diteruskan apa adanya. */
class QualityDataSource(
    private val upstream: DataSource,
    private val master: String,
    private val height: () -> Int,
) : DataSource {
    private var data: ByteArray? = null
    private var pos = 0
    private var end = 0

    override fun addTransferListener(listener: TransferListener) = upstream.addTransferListener(listener)

    override fun open(dataSpec: DataSpec): Long {
        data = null
        val h = height()
        if (h <= 0 || dataSpec.uri.toString() != master) return upstream.open(dataSpec)
        upstream.open(dataSpec)
        val bytes = filter(String(DataSourceUtil.readToEnd(upstream), Charsets.UTF_8), h).toByteArray(Charsets.UTF_8)
        data = bytes
        pos = dataSpec.position.toInt().coerceAtMost(bytes.size)
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) bytes.size
              else (pos + dataSpec.length).toInt().coerceAtMost(bytes.size)
        return (end - pos).toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val d = data ?: return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        if (pos >= end) return C.RESULT_END_OF_INPUT
        val n = minOf(length, end - pos)
        d.copyInto(buffer, offset, pos, pos + n)
        pos += n
        return n
    }

    // uri asli dipertahankan supaya alamat relatif di dalam playlist tetap benar
    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders() = upstream.responseHeaders
    override fun close() { data = null; upstream.close() }

    private fun heightOf(line: String): Int =
        Regex("RESOLUTION=\\d+[xX](\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("NAME=\"[^\"]*?(\\d{3,4})").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun filter(text: String, h: Int): String {
        val lines = text.lines()
        // kalau resolusi itu tidak ada, jangan ubah apa pun
        if (lines.none { it.startsWith("#EXT-X-STREAM-INF:") && heightOf(it) == h }) return text
        val out = StringBuilder()
        var skip = false
        for (line in lines) {
            if (line.startsWith("#EXT-X-STREAM-INF:")) skip = heightOf(line) != h
            if (!skip) out.append(line).append('\n')
            if (skip && line.isNotBlank() && !line.startsWith("#")) skip = false
        }
        return out.toString()
    }

    class Factory(private val upstream: DataSource.Factory, private val master: String, private val height: () -> Int) : DataSource.Factory {
        override fun createDataSource(): DataSource = QualityDataSource(upstream.createDataSource(), master, height)
    }
}
