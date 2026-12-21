package com.maglev.engine.browser

import java.net.URLDecoder

/**
 * "Block videos": decides whether a request is for a video FILE, so the browser can refuse it before a byte loads.
 * Pure Kotlin (no Android classes), so it has a plain unit test.
 *
 * A request counts as a video file when the path ends in a video extension (`.mp4`, `.webm`, `.mkv` ...), query and
 * fragment ignored, or when a query value names one (`?file=clip.mp4`, `?url=https%3A%2F%2Fcdn%2Fa.mp4`).
 *
 * Streams are left alone on purpose: an HLS or DASH playlist and its segments (often served under any name at all,
 * such as `.json`, `.jpg` or `.js`) keep playing, and so does a `<video>` element that plays them. Audio is not touched.
 */
object VideoBlock {
    /** Video FILES. Stream playlists and segments (HLS, DASH) are deliberately not here: streams keep playing. */
    val extensions: Set<String> = setOf(
        "mp4", "m4v", "webm", "mkv", "mov", "avi", "flv", "f4v", "wmv", "asf", "3gp", "3g2",
        "mpg", "mpeg", "mpe", "ogv", "vob", "divx", "rm", "rmvb",
    )

    /** True when the address alone says video: the path, or a query value that is itself a video file or address. */
    fun urlIsVideo(url: String): Boolean {
        val noFragment = url.substringBefore('#')
        val path = pathOf(noFragment)
        if (extensionOf(path) in extensions) return true
        val query = noFragment.substringAfter('?', "")
        if (query.isEmpty()) return false
        for (pair in query.split('&', ';')) {
            val value = decode(pair.substringAfter('=', pair))
            // A value like "clip.mp4" or "https://cdn/x/clip.mp4?token=1": look at the part before its own query.
            val bare = value.substringBefore('?').substringBefore('#').trim().trimEnd('/')
            if (bare.length <= 200 && extensionOf(bare) in extensions) return true
        }
        return false
    }

    /** True for a download type that is a video file (`video/mp4`). Stream playlists are not. */
    fun mimeIsVideo(mime: String?): Boolean =
        mime?.substringBefore(';')?.trim()?.lowercase()?.startsWith("video/") == true

    private fun pathOf(urlNoFragment: String): String {
        val noQuery = urlNoFragment.substringBefore('?')
        val afterScheme = noQuery.substringAfter("://", noQuery)
        val slash = afterScheme.indexOf('/')
        return if (slash < 0) "" else afterScheme.substring(slash)
    }

    private fun extensionOf(path: String): String {
        val name = path.substringAfterLast('/').substringBefore(';')
        val dot = name.lastIndexOf('.')
        if (dot < 0 || dot == name.length - 1) return ""
        return name.substring(dot + 1).lowercase()
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: Exception) {
        s
    }
}
