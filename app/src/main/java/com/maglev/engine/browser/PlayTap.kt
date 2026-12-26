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
    var back = document.querySelector('img.backdrop-img, .detail-backdrop img');
    return {
      title: logo ? logo.alt : '',
      logo: logo ? (logo.currentSrc || logo.src) : '',
      back: back ? (back.currentSrc || back.src) : ''
    };
  }
  function send(tap, url){ var m = read(); m.tap = tap; m.url = url || location.href; MaglevPlayTap.postMessage(JSON.stringify(m)); }
  // film lanjutan memakai ?play=1 dan diputar web tanpa tombol Play
  var auto = /[?&]play=1(&|$)/, done = '';
  function start(url, path){
    if (done === path) return;
    done = path;
    MaglevPlayTap.postMessage(JSON.stringify({tap: true, url: url, title: '', logo: '', back: ''}));
  }
  // kirim lebih awal supaya gambar sudah diunduh sebelum Play diketuk
  var last = '', timer = 0;
  new MutationObserver(function(){
    if (auto.test(location.search)) start(location.href, location.pathname);
    else if (done && !document.querySelector('button[aria-label="Play"]')) done = '';
    if (timer) return;
    timer = setTimeout(function(){
      timer = 0;
      if (!document.querySelector('button[aria-label="Play"]') && !auto.test(location.search)) return;
      var m = read(), key = m.logo + m.back;
      if (m.logo + m.back && key !== last) { last = key; send(false); }
    }, 500);
  }).observe(document, {subtree: true, childList: true, attributes: true, attributeFilter: ['src']});
  document.addEventListener('click', function(e){
    if (!e.isTrusted || !e.target.closest) return;
    if (e.target.closest('button[aria-label="Play"]')) { done = location.pathname; send(true); return; }
    var a = e.target.closest('a[href]');
    if (a && auto.test(a.search)) { done = ''; start(a.href, a.pathname); }
  }, true);
})();
"""

    fun install(w: WebView, onArt: (title: String, logo: String, back: String, tap: Boolean, url: String) -> Unit) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        WebViewCompat.addWebMessageListener(w, "MaglevPlayTap", setOf("*")) { _, m, _, main, _ ->
            if (!main) return@addWebMessageListener
            val j = try { JSONObject(m.data ?: "") } catch (_: Exception) { return@addWebMessageListener }
            onArt(j.optString("title"), j.optString("logo"), j.optString("back"), j.optBoolean("tap"), j.optString("url"))
        }
        WebViewCompat.addDocumentStartJavaScript(w, SCRIPT, setOf("*"))
    }
}
