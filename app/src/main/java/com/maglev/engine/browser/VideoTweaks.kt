package com.maglev.engine.browser

/**
 * Skrip yang dipasang di setiap frame saat dokumen mulai dimuat:
 * 1. Dua jari digeser ke samping (mode landscape) = ganti video Fit <-> Fill (direntangkan memenuhi layar).
 * 2. Di situs IDLIX, video langsung diputar begitu siap (tanpa menunggu).
 */
object VideoTweaks {
    val SCRIPT = """
(function(){
  if (window.__nsv) return; window.__nsv = 1;
  var topOrigin = location.origin;
  try { if (location.ancestorOrigins && location.ancestorOrigins.length) topOrigin = location.ancestorOrigins[location.ancestorOrigins.length - 1]; } catch (e) {}
  var AUTO = /idlix/i.test(topOrigin);

  function videos() {
    var a = document.getElementsByTagName('video'), out = [];
    for (var i = 0; i < a.length; i++) if (a[i].offsetWidth > 40 && a[i].offsetHeight > 30) out.push(a[i]);
    return out;
  }

  // ---- Fit / Fill ----
  var fill = false;
  function applyFill() {
    var v = videos();
    for (var i = 0; i < v.length; i++) {
      if (fill) v[i].style.setProperty('object-fit', 'fill', 'important');
      else v[i].style.removeProperty('object-fit');
    }
  }
  function toast(t) {
    var d = document.createElement('div');
    d.textContent = t;
    d.style.cssText = 'position:fixed;left:50%;top:12%;transform:translateX(-50%);background:rgba(0,0,0,.7);color:#fff;padding:8px 18px;border-radius:18px;font:600 15px sans-serif;z-index:2147483647;pointer-events:none';
    (document.body || document.documentElement).appendChild(d);
    setTimeout(function () { d.remove(); }, 800);
  }
  function toggleFill() {
    if (!videos().length) return false;
    fill = !fill; applyFill(); toast(fill ? 'Fill' : 'Fit');
    return true;
  }
  setInterval(function () { if (fill) applyFill(); }, 1000);

  var g = null;
  function mid(e) {
    return { x: (e.touches[0].clientX + e.touches[1].clientX) / 2, y: (e.touches[0].clientY + e.touches[1].clientY) / 2 };
  }
  window.addEventListener('touchstart', function (e) {
    if (e.touches.length === 2 && window.innerWidth > window.innerHeight) { var m = mid(e); g = { x: m.x, y: m.y, done: false }; }
    else g = null;
  }, { capture: true, passive: true });
  window.addEventListener('touchmove', function (e) {
    if (!g || g.done || e.touches.length !== 2) return;
    var m = mid(e), dx = m.x - g.x, dy = m.y - g.y;
    if (Math.abs(dx) > 50 && Math.abs(dx) > Math.abs(dy) * 1.5) {
      g.done = true;
      if (toggleFill() && e.cancelable) e.preventDefault();
    }
  }, { capture: true, passive: false });

  // ---- Putar otomatis (IDLIX) ----
  if (AUTO) {
    var started = false, clicks = 0, lastClick = 0, t0 = Date.now();
    document.addEventListener('playing', function () { started = true; }, true);
    window.addEventListener('touchstart', function () { started = true; }, { capture: true, passive: true });
    var SEL = '.vjs-big-play-button,.jw-icon-display,.plyr__control--overlaid,.ytp-large-play-button,[class*="big-play"],[class*="play-btn"],[class*="playBtn"],[aria-label*="play" i],[title*="play" i]';
    function clickPlay(v) {
      var now = Date.now();
      if (now - lastClick < 1500 || clicks >= 6) return;
      lastClick = now; clicks++;
      var b = document.querySelector(SEL);
      if (b) { try { b.click(); return; } catch (e) {} }
      var r = v.getBoundingClientRect();
      var el = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2) || v;
      try { el.click(); } catch (e) {}
    }
    var iv = setInterval(function () {
      if (started || Date.now() - t0 > 120000) { clearInterval(iv); return; }
      var list = videos(); if (!list.length) return;
      var v = list[0];
      if (!v.paused && v.currentTime > 0) { started = true; return; }
      try { var p = v.play(); if (p && p.catch) p.catch(function () { clickPlay(v); }); } catch (e) { clickPlay(v); }
    }, 250);
  }
})();
"""
}
