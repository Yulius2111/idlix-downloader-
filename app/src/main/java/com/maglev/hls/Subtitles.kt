package com.maglev.hls

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import kotlinx.coroutines.CancellationException
import java.io.File

/** Unduh subtitle (.vtt/.srt, termasuk playlist VTT bersegmen) ke Downloads dengan nama sama seperti video. */
internal object Subtitles {

    /** Subtitle yang tertulis di master playlist (EXT-X-MEDIA TYPE=SUBTITLES). */
    fun fromMaster(text: String, base: String): List<String> = text.lineSequence()
        .filter { it.startsWith("#EXT-X-MEDIA:") && "TYPE=SUBTITLES" in it }
        .mapNotNull { Regex("URI=\"([^\"]*)\"").find(it)?.groupValues?.get(1) }
        .mapNotNull { base.toHttpUrlOrNull()?.resolve(it)?.toString() }
        .toList()

    private suspend fun load(client: OkHttpClient, url: String, h: Map<String, String>, tokens: TokenCarry): String? {
        var text = client.fetchText(url, h).removePrefix("\uFEFF").trimStart()
        if (text.startsWith("#EXTM3U")) {
            val pl = M3u8Parser.parse(text, url) as? MediaPlaylist ?: return null
            tokens.adopt(url, pl.segments.map { it.url })
            val out = StringBuilder("WEBVTT\n\n")
            for (s in pl.segments) {
                client.fetchText(s.url, h).removePrefix("\uFEFF").lineSequence()
                    .filterNot { it.startsWith("WEBVTT") || it.startsWith("X-TIMESTAMP-MAP") }
                    .forEach { out.append(it).append('\n') }
                out.append('\n')
            }
            text = out.toString()
        }
        // Tolak halaman lain, dan VTT gambar pratinjau (storyboard).
        if ("-->" !in text || "#xywh=" in text || text.startsWith("<")) return null
        return text
    }

    /** Mengembalikan jumlah subtitle yang tersimpan. Kegagalan subtitle tidak menggagalkan video. */
    suspend fun save(
        ctx: Context,
        client: OkHttpClient,
        urls: List<String>,
        headers: Map<String, String>,
        tokens: TokenCarry,
        name: String,
    ): Int {
        val seen = HashSet<String>()
        var n = 0
        for (url in urls.distinct().take(20)) {
            try {
                val text = load(client, url, headers, tokens) ?: continue
                if (!seen.add(text)) continue
                val vtt = text.startsWith("WEBVTT")
                val ext = if (vtt) "vtt" else "srt"
                val file = if (n == 0) "$name.$ext" else "$name.${n + 1}.$ext"
                if (Build.VERSION.SDK_INT >= 29) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, file)
                        put(MediaStore.MediaColumns.MIME_TYPE, if (vtt) "text/vtt" else "application/x-subrip")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: continue
                    ctx.contentResolver.openOutputStream(uri, "w")?.use { it.write(text.toByteArray()) } ?: continue
                    moveToChosenFolder(ctx, uri, file) // satu folder dengan videonya
                } else {
                    val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: ctx.filesDir
                    File(dir, file).writeText(text)
                }
                n++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // lanjut ke subtitle berikutnya
            }
        }
        return n
    }
}
