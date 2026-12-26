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
  function start(url, path, thumb){
    if (done === path) return;
    done = path;
    MaglevPlayTap.postMessage(JSON.stringify({tap: true, url: url, title: '', logo: '', back: '', thumb: thumb || ''}));
  }
  // kirim lebih awal supaya gambar sudah diunduh sebelum Play diketuk
  // Stremio: data torrent ada di alamat #/player/...; link magnet biasa ditangkap saat diketuk
  var torrent = '';
  function stremio(){
    var h = location.hash;
    if (h.indexOf('#/player/') !== 0) { torrent = ''; return; }
    if (h === torrent) return;
    torrent = h;
    MaglevPlayTap.postMessage(JSON.stringify({tap: true, url: location.href, title: '', logo: '', back: '', thumb: ''}));
  }
  window.addEventListener('hashchange', stremio);
  window.addEventListener('popstate', stremio);
  setInterval(stremio, 500);   // kalau situs ganti alamat tanpa hashchange
  document.addEventListener('click', function(e){
    var a = e.isTrusted && e.target.closest && e.target.closest('a[href^="magnet:"]');
    if (!a) return;
    e.preventDefault(); e.stopPropagation();
    MaglevPlayTap.postMessage(JSON.stringify({tap: true, url: a.href, title: '', logo: '', back: '', thumb: ''}));
  }, true);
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
    if (a && auto.test(a.search)) {
      var img = a.querySelector('img');
      done = ''; start(a.href, a.pathname, img ? (img.currentSrc || img.src) : '');
    }
  }, true);
})();
"""

    /**
     * Semua frame: video web hanya boleh jalan setelah playernya sendiri diketuk. Autoplay situs/Shaka langsung
     * dipause, tetapi playlist tetap dimuat sehingga link tetap terdeteksi.
     */
    private const val HOLD = """
(function(){
  if (window.__maglevHold) return;
  var ok = false;
  var box = 'video,.shaka-video-container,[data-shaka-player-container],.shaka-controls-container,.jwplayer,.video-js,.plyr';
  function inPlayer(t){
    if (!t || !t.closest) return false;
    if (t.closest(box)) return true;
    // tombol buatan situs yang menumpuk di atas video
    for (var n = t, i = 0; n && n !== document.body && i < 4; n = n.parentElement, i++) if (n.querySelector('video')) return true;
    return false;
  }
  function check(e){
    var m = e.target;
    // video hiasan (bisu dan berulang) dibiarkan
    if (!ok && m && m.pause && !(m.muted && m.loop)) m.pause();
  }
  function hold(){
    ok = false;
    document.querySelectorAll('video,audio').forEach(function(m){ if (!(m.muted && m.loop)) m.pause(); });
    for (var i = 0; i < window.frames.length; i++) window.frames[i].postMessage('maglev-hold', '*');
  }
  window.addEventListener('click', function(e){ if (e.isTrusted && inPlayer(e.target)) ok = true; }, true);
  document.addEventListener('play', check, true);
  document.addEventListener('playing', check, true);
  document.addEventListener('visibilitychange', function(){ if (document.hidden) hold(); });
  window.addEventListener('message', function(e){ if (e.data === 'maglev-hold') hold(); });
  window.__maglevHold = hold;
})();
"""

    fun install(w: WebView, onArt: (title: String, logo: String, back: String, tap: Boolean, url: String, thumb: String) -> Unit) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(w, HOLD, setOf("*"))
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        WebViewCompat.addWebMessageListener(w, "MaglevPlayTap", setOf("*")) { _, m, _, main, _ ->
            if (!main) return@addWebMessageListener
            val j = try { JSONObject(m.data ?: "") } catch (_: Exception) { return@addWebMessageListener }
            onArt(j.optString("title"), j.optString("logo"), j.optString("back"), j.optBoolean("tap"), j.optString("url"), j.optString("thumb"))
        }
        WebViewCompat.addDocumentStartJavaScript(w, SCRIPT, setOf("*"))
    }
}
