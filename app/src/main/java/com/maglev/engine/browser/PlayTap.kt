package com.maglev.engine.browser

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * Membaca logo dan background dari halaman, lalu memberi tahu aplikasi saat tombol Play diketuk.
 * Tidak terikat domain: hanya melihat isi halaman. Klik tetap diteruskan ke halaman.
 */
object PlayTap {
    private const val SCRIPT = """
(function(){
  if (window.top !== window) return;
  function read(){
    var logo = document.querySelector('.detail-content img.object-contain, img.object-contain[src*="tmdb.org"]');
    var back = document.querySelector('img.backdrop-img');
    var og = document.querySelector('meta[property="og:image"]');
    return {
      title: logo ? logo.alt : '',
      logo: logo ? (logo.currentSrc || logo.src) : '',
      back: back ? (back.currentSrc || back.src) : (og ? og.content : '')
    };
  }
  function send(tap){ var m = read(); m.tap = tap; MaglevPlayTap.postMessage(JSON.stringify(m)); }
  // kirim lebih awal supaya gambar sudah diunduh sebelum Play diketuk
  var last = '', timer = 0;
  new MutationObserver(function(){
    if (timer) return;
    timer = setTimeout(function(){
      timer = 0;
      if (!document.querySelector('button[aria-label="Play"]')) return;
      var m = read(), key = m.logo + m.back;
      if (key !== last) { last = key; send(false); }
    }, 500);
  }).observe(document, {subtree: true, childList: true, attributes: true, attributeFilter: ['src']});
  document.addEventListener('click', function(e){
    if (e.isTrusted && e.target.closest && e.target.closest('button[aria-label="Play"]')) send(true);
  }, true);
})();
"""

    fun install(w: WebView, onArt: (title: String, logo: String, back: String, tap: Boolean) -> Unit) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        WebViewCompat.addWebMessageListener(w, "MaglevPlayTap", setOf("*")) { _, m, _, main, _ ->
            if (!main) return@addWebMessageListener
            val j = try { JSONObject(m.data ?: "") } catch (_: Exception) { return@addWebMessageListener }
            onArt(j.optString("title"), j.optString("logo"), j.optString("back"), j.optBoolean("tap"))
        }
        WebViewCompat.addDocumentStartJavaScript(w, SCRIPT, setOf("*"))
    }
}
