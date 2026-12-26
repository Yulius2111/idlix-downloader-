package com.maglev.engine.browser

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/** Memberi tahu aplikasi saat tombol Play di halaman diketuk. Klik tetap diteruskan ke halaman. */
object PlayTap {
    private const val SCRIPT = """
(function(){
  if (window.top !== window) return;
  document.addEventListener('click', function(e){
    if (!e.isTrusted || !e.target.closest || !e.target.closest('button[aria-label="Play"]')) return;
    var logo = document.querySelector('img.object-contain[src*="image.tmdb.org"]');
    var back = document.querySelector('img[src*="image.tmdb.org/t/p/original"],img[src*="image.tmdb.org/t/p/w1280"]');
    var og = document.querySelector('meta[property="og:image"]');
    MaglevPlayTap.postMessage(JSON.stringify({
      title: logo ? logo.alt : '',
      logo: logo ? logo.src : '',
      back: back ? back.src : (og ? og.content : '')
    }));
  }, true);
})();
"""

    fun install(w: WebView, onTap: (title: String, logo: String, back: String) -> Unit) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        WebViewCompat.addWebMessageListener(w, "MaglevPlayTap", setOf("*")) { _, m, _, main, _ ->
            if (!main) return@addWebMessageListener
            val j = try { JSONObject(m.data ?: "") } catch (_: Exception) { return@addWebMessageListener }
            onTap(j.optString("title"), j.optString("logo"), j.optString("back"))
        }
        WebViewCompat.addDocumentStartJavaScript(w, SCRIPT, setOf("*"))
    }
}
