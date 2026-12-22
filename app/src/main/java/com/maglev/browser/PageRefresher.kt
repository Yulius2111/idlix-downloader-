package com.maglev.browser

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.maglev.engine.browser.StreamLinkRefresh
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Ambil link baru: baca HTML halaman dulu, kalau tidak ada muat halaman di WebView tersembunyi. Panggil di luar main. */
object PageRefresher {
    @SuppressLint("SetJavaScriptEnabled")
    fun fresh(c: Context, old: String, page: String, headers: Map<String, String>): String? {
        if (page.isBlank() || Looper.myLooper() == Looper.getMainLooper()) return null
        val ua = headers["User-Agent"] ?: return null
        val quick = StreamLinkRefresh.resolve(page, old, ua, null, headers["Referer"], 10_000)["url"] as? String
        if (quick != null && quick != old) return quick

        val path = URI(old).rawPath
        val done = CountDownLatch(1)
        val main = Handler(Looper.getMainLooper())
        val found = AtomicReference<String?>(null)
        var web: WebView? = null
        // coba tekan tombol putar supaya player halaman meminta link
        val tap = object : Runnable {
            override fun run() {
                web?.evaluateJavascript(
                    "document.querySelectorAll('video,[class*=play],[id*=play]').forEach(function(e){try{e.click()}catch(x){}})", null
                )
                main.postDelayed(this, 4000)
            }
        }
        main.post {
            web = WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = ua
                settings.mediaPlaybackRequiresUserGesture = false
                layout(0, 0, 1080, 1920)
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                        val u = r.url.toString()
                        if (r.url.encodedPath == path && u != old) { found.set(u); done.countDown() }
                        return null
                    }
                }
                loadUrl(page)
            }
            main.postDelayed(tap, 4000)
        }
        done.await(40, TimeUnit.SECONDS)
        main.post { main.removeCallbacks(tap); web?.destroy(); web = null }
        return found.get()
    }
}
