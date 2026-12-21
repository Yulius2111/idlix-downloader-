package com.maglev.hls

enum class Status { QUEUED, DOWNLOADING, PAUSED, MUXING, DONE, FAILED, CANCELED }

data class DownloadItem(
    val id: String,
    val name: String,
    val url: String,
    val headers: Map<String, String>,
    val variantUrl: String?,
    val audioUrl: String?,
    val parallelism: Int,
    val audioOnly: Boolean = false,
    val subtitles: List<String> = emptyList(),
    val status: Status = Status.QUEUED,
    val done: Int = 0,
    val total: Int = 0,
    val bytes: Long = 0L,
    val speedBps: Long = 0L,
    val error: String? = null,
    /** Alamat file .mp4 hasil (content:// atau file://), terisi saat status DONE. */
    val outputUri: String? = null,
    /** Log tahapan (waktu + kejadian), maksimal 200 baris terakhir. Dipakai tombol Detail di Manager. */
    val log: List<String> = emptyList(),
)

val DownloadItem.isActive: Boolean
    get() = status == Status.QUEUED || status == Status.DOWNLOADING || status == Status.MUXING
