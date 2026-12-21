package com.maglev.engine.browser

import android.net.Uri
import android.webkit.CookieManager
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TreeMap

/**
 * Log live lalu lintas WebView untuk Manager → Fix → Log live.
 *
 * Tujuannya melihat apa yang BENAR-BENAR dikirim pemutar di halaman (header, cookie, query token) dan apa jawaban
 * server (200/401/...), supaya unduhan Maglev bisa meniru yang berhasil. Dua sumber digabung per alamat:
 *  - sisi permintaan: WebViewClient.shouldInterceptRequest (semua permintaan, termasuk Referer/Origin/Range),
 *  - sisi jawaban: hook fetch/XHR di halaman ([SCRIPT]) dan WebViewClient.onReceivedHttpError (kode >= 400).
 *
 * Kredensial tidak pernah dicatat: query hanya NAMA parameternya, cookie hanya NAMA-nya, header hanya nama, dan
 * Referer/Origin hanya host. Hanya berjalan selama [enabled] menyala; isi hanya di memori (maks [MAX] baris).
 */
object NetLog {
    const val OBJECT = "__maglevNetLog"

    @Volatile var enabled = false
    /** Diisi view: apakah hook JS terpasang di WebView yang sekarang. */
    @Volatile var jsHook = false

    private const val MAX = 800
    private val lock = Any()
    private val lines = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val sigByKey = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 400
    }
    private val recentResp = object : LinkedHashMap<String, Long>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 200
    }

    private class Stat {
        val codes = TreeMap<Int, Int>()
        var lastOk: String? = null
        var lastBad: String? = null
        fun total() = codes.values.sum()
    }
    private val hosts = LinkedHashMap<String, Stat>()

    private class Parts(val host: String, val fullPath: String, val query: List<String>) {
        val shortPath: String get() = if (fullPath.length > 36) "…" + fullPath.takeLast(35) else fullPath
    }

    private fun parts(url: String): Parts {
        val u = runCatching { Uri.parse(url) }.getOrNull()
        val host = u?.host ?: url.substringAfter("://").substringBefore('/').substringBefore('?')
        val path = u?.path.orEmpty()
        val q = runCatching { u?.queryParameterNames?.toList() }.getOrNull().orEmpty()
        return Parts(host, path, q)
    }

    private fun hostOnly(v: String): String = v.substringAfter("://").substringBefore('/').substringBefore('?')

    private fun cookieNames(url: String): List<String> =
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
            .split(';').map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }.take(12)

    private fun add(text: String) {
        lines.addLast("${clock.format(Date())} $text")
        while (lines.size > MAX) lines.removeFirst()
    }

    // ---------- sisi permintaan (thread latar WebView) ----------

    fun request(url: String, method: String?, headers: Map<String, String>?, main: Boolean) {
        if (!enabled) return
        val p = parts(url)
        val names = headers?.keys?.map { it.lowercase() }?.sorted().orEmpty()
        fun hv(name: String) = headers?.entries?.firstOrNull { it.key.equals(name, true) }?.value
        val ref = hv("Referer")?.let { hostOnly(it) }
        val org = hv("Origin")?.let { hostOnly(it) }
        val accept = hv("Accept")?.trim()?.lowercase().orEmpty()
        val ck = cookieNames(url)
        val sig = buildString {
            append("header: ").append(names.joinToString(",").ifEmpty { "-" })
            ref?.let { append(" | Referer=").append(it) }
            org?.let { append(" | Origin=").append(it) }
            append(" | Cookie: ").append(if (ck.isEmpty()) "tidak" else ck.joinToString(","))
            append(" | query: ").append(p.query.joinToString(",").ifEmpty { "tidak ada" })
        }
        val noise = !main && (accept.startsWith("image/") || accept.startsWith("text/css") || accept.startsWith("font/"))
        synchronized(lock) {
            sigByKey[p.host + p.fullPath] = sig
            if (!noise) {
                val q = if (p.query.isEmpty()) "" else " ?${p.query.joinToString(",")}"
                val extra = buildString {
                    ref?.let { append(" Ref=").append(it) }
                    org?.let { append(" Org=").append(it) }
                    if ("range" in names) append(" Range")
                    if ("authorization" in names) append(" Auth")
                    if (ck.isNotEmpty()) append(" Cookie(").append(ck.size).append(')')
                }
                add("→ ${method ?: "GET"} ${p.host}${p.shortPath}$q$extra")
            }
        }
    }

    fun blocked(url: String) {
        if (!enabled) return
        val p = parts(url)
        synchronized(lock) { add("⛔ diblokir ${p.host}${p.shortPath}") }
    }

    // ---------- sisi jawaban ----------

    /** onReceivedHttpError: kode >= 400 untuk permintaan apa pun, termasuk yang tidak dilihat hook JS. */
    fun httpError(url: String, method: String?, status: Int, respHeaders: Map<String, String>?, main: Boolean) {
        if (!enabled) return
        val auth = respHeaders?.entries?.firstOrNull { it.key.equals("WWW-Authenticate", true) }
            ?.value?.trim()?.substringBefore(' ')?.take(16)
        val type = respHeaders?.entries?.firstOrNull { it.key.equals("Content-Type", true) }
            ?.value?.substringBefore(';')?.trim().orEmpty().take(40)
        val p = parts(url)
        response("wv", method ?: "GET", p, p.query, status, type, "", if (auth != null) "WWW-Authenticate: $auth" else "", emptyList(), 0)
    }

    /** Pesan dari hook JS di halaman. Tidak dipercaya: ukuran dan isi dibatasi. */
    fun fromPage(data: String?) {
        if (!enabled || data == null || data.length > 4000) return
        val j = runCatching { JSONObject(data) }.getOrNull() ?: return
        val url = j.optString("u").take(600)
        if (!url.startsWith("http")) return
        val q = j.optJSONArray("q")?.let { a -> (0 until minOf(a.length(), 12)).map { a.optString(it).take(24) } }.orEmpty()
        val hs = j.optJSONArray("h")?.let { a -> (0 until minOf(a.length(), 20)).map { a.optString(it).take(30) } }.orEmpty()
        val p = parts(url)
        response(
            "js", j.optString("m", "GET").take(8), p, q, j.optInt("s", 0),
            j.optString("t").take(40), j.optString("l").take(12), j.optString("e").take(60), hs, j.optInt("ms", 0),
        )
    }

    private fun response(
        src: String, method: String, p: Parts, q: List<String>, status: Int,
        type: String, len: String, note: String, jsHeaders: List<String>, ms: Int,
    ) {
        synchronized(lock) {
            // Permintaan yang sama dilaporkan oleh hook JS dan onReceivedHttpError: dihitung sekali.
            val dupKey = "$status ${p.host}${p.fullPath}"
            val now = System.currentTimeMillis()
            val prev = recentResp[dupKey]
            recentResp[dupKey] = now
            if (prev != null && now - prev < 1500) return

            val ok = status in 200..299
            val q2 = if (q.isEmpty()) "" else " ?${q.joinToString(",")}"
            val size = len.toLongOrNull()?.let { " ${it / 1024}KB" }.orEmpty()
            val line = buildString {
                append(if (ok) "✔ " else "✖ ").append("← ").append(if (status == 0) "gagal" else status.toString())
                append(' ').append(method).append(' ').append(p.host).append(p.shortPath).append(q2)
                if (type.isNotEmpty()) append(' ').append(type)
                append(size)
                if (ms > 0) append(' ').append(ms).append("ms")
                if (note.isNotEmpty()) append(" [").append(note).append(']')
            }
            add(line)

            val sig = (sigByKey[p.host + p.fullPath] ?: "permintaan asli tidak terlihat") +
                (if (jsHeaders.isNotEmpty()) " | header yang di-set skrip: ${jsHeaders.joinToString(",")}" else "")
            val st = hosts.getOrPut(p.host) { Stat() }
            st.codes[status] = (st.codes[status] ?: 0) + 1
            if (ok) st.lastOk = "${p.shortPath} → $status; $sig" else st.lastBad = "${p.shortPath} → $status; $sig"
        }
    }

    // ---------- tampilan ----------

    fun count(): Int = synchronized(lock) { lines.size }

    /** Baris terbaru dulu, disaring dengan [filter] (huruf besar/kecil tidak dibedakan), maksimal [limit]. */
    fun snapshot(filter: String, limit: Int): String = synchronized(lock) {
        val f = filter.trim().lowercase()
        lines.asReversed().asSequence().filter { f.isEmpty() || it.lowercase().contains(f) }.take(limit).joinToString("\n")
    }

    fun summary(): String = synchronized(lock) {
        if (hosts.isEmpty()) {
            "Belum ada jawaban server yang tercatat. Putar videonya di browser; barisnya muncul di bawah."
        } else buildString {
            append("RINGKASAN PER HOST\n")
            hosts.entries.sortedByDescending { it.value.total() }.take(6).forEach { (h, s) ->
                append(h).append(" → ")
                append(s.codes.entries.joinToString(", ") { "${if (it.key == 0) "gagal" else it.key.toString()}×${it.value}" })
                append('\n')
                s.lastOk?.let { append("  ✔ sukses terakhir: ").append(it).append('\n') }
                s.lastBad?.let { append("  ✖ ditolak terakhir: ").append(it).append('\n') }
            }
            append("\n(Bandingkan baris ✔ dengan ✖: yang berbeda di header/cookie/query adalah petunjuk penyebab 401.)\n")
        }
    }

    fun clear() = synchronized(lock) {
        TokenClock.clear(); lines.clear(); sigByKey.clear(); recentResp.clear(); hosts.clear()
    }

    /** Hook fetch/XHR, dipasang di halaman (dunia halaman) selagi log menyala. Hanya mengirim nama, bukan nilai. */
    val SCRIPT: String = """
(function(){
  try {
    if (window.__mlNetHook) return;
    var P = window["$OBJECT"];
    if (!P || !P.postMessage) return;
    window.__mlNetHook = 1;
    function send(o){ try { P.postMessage(JSON.stringify(o)); } catch(e){} }
    function d(u){
      try { var x = new URL(String(u), location.href); var q = [];
        x.searchParams.forEach(function(v,k){ q.push(k); });
        return {u: x.origin + x.pathname, q: q};
      } catch(e){ return {u: String(u).split('?')[0], q: []}; }
    }
    function names(h){
      var r = [];
      try {
        if (!h) return r;
        if (typeof h.forEach === 'function') { h.forEach(function(v,k){ r.push(String(k).toLowerCase()); }); }
        else { for (var k in h) r.push(String(k).toLowerCase()); }
      } catch(e){}
      return r.slice(0, 20);
    }
    var F = window.fetch;
    if (F) {
      window.fetch = function(input, init){
        var t0 = Date.now(), m = 'GET', url = '', hs = [];
        try {
          url = (typeof input === 'string') ? input : ((input && input.url) || String(input));
          m = String((init && init.method) || (input && input.method) || 'GET').toUpperCase();
          hs = names((init && init.headers) || (input && input.headers));
        } catch(e){}
        var dd = d(url);
        return F.apply(this, arguments).then(function(r){
          var ct = null, cl = null;
          try { ct = r.headers.get('content-type'); cl = r.headers.get('content-length'); } catch(e){}
          send({m: m, u: dd.u, q: dd.q, s: r.status, t: ct, l: cl, h: hs, ms: Date.now() - t0});
          return r;
        }, function(e){
          send({m: m, u: dd.u, q: dd.q, s: 0, e: String((e && e.message) || e).slice(0, 60), h: hs, ms: Date.now() - t0});
          throw e;
        });
      };
    }
    var X = window.XMLHttpRequest && XMLHttpRequest.prototype;
    if (X) {
      var o = X.open, sh = X.setRequestHeader, sd = X.send;
      X.open = function(m, u){
        try { var dd = d(u); this.__ml = {m: String(m).toUpperCase(), u: dd.u, q: dd.q, h: []}; } catch(e){}
        return o.apply(this, arguments);
      };
      X.setRequestHeader = function(k, v){
        try { if (this.__ml) this.__ml.h.push(String(k).toLowerCase()); } catch(e){}
        return sh.apply(this, arguments);
      };
      X.send = function(){
        var x = this, i = x.__ml, t0 = Date.now();
        if (i) {
          x.addEventListener('loadend', function(){
            var ct = null, cl = null;
            try { ct = x.getResponseHeader('content-type'); cl = x.getResponseHeader('content-length'); } catch(e){}
            send({m: i.m, u: i.u, q: i.q, s: x.status, t: ct, l: cl, h: i.h.slice(0, 20), ms: Date.now() - t0});
          });
        }
        return sd.apply(this, arguments);
      };
    }
  } catch(e){}
})();
"""
}
