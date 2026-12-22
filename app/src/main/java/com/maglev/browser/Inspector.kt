package com.maglev.browser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.*
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject

/** Scanner HTML: geser assistant ke elemen, lepas = salin kode. Panel bawah: kode live dan daftar blokir. */
class Inspector(
    private val act: Activity,
    private val prefs: SharedPreferences,
    private val browser: ViewGroup,
    private val column: LinearLayout,
) {
    private val d = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private var rules = JSONArray(prefs.getString("kwRules", "[]"))
    private var hovered: JSONObject? = null
    private var overWeb = false
    private var last = 0L
    private var seq = 0
    private var tab = 0
    private var panel: LinearLayout? = null
    private val content = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(act).apply { addView(content) }
    private var handler: ScriptHandler? = null
    private var handlerWeb: WebView? = null

    var enabled: Boolean
        get() = prefs.getBoolean("kwScan", false)
        set(v) {
            prefs.edit().putBoolean("kwScan", v).apply()
            if (!v) closePanel()
            sync()
        }

    private fun findWeb(v: View): WebView? = when (v) {
        is WebView -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findWeb(v.getChildAt(it)) }
        else -> null
    }
    private val web get() = findWeb(browser)

    /** Pasang aturan ke halaman sekarang dan ke setiap halaman sesudah refresh. */
    fun sync() {
        val w = web ?: return
        val js = AGENT + ";window.__kw.set(" + (if (enabled) rules.toString() else "[]") + ");"
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            if (handlerWeb === w) handler?.remove()
            handler = if (enabled) WebViewCompat.addDocumentStartJavaScript(w, js, setOf("*")) else null
            handlerWeb = w
        }
        w.evaluateJavascript(js, null)
    }

    fun hover(rawX: Float, rawY: Float) {
        if (!enabled) return
        val w = web ?: return
        val now = SystemClock.uptimeMillis()
        if (now - last < 80) return
        last = now
        val at = IntArray(2).also { w.getLocationOnScreen(it) }
        val x = rawX - at[0]
        val y = rawY - at[1] - dp(45)          // sedikit di atas jari supaya kelihatan
        overWeb = x >= 0 && y >= 0 && x <= w.width && y <= w.height
        @Suppress("DEPRECATION") val s = w.scale
        val mine = ++seq
        val call = if (overWeb) "window.__kw.at(${x / s},${y / s})" else "window.__kw.clear()"
        w.evaluateJavascript("$AGENT;$call") { r ->
            if (mine != seq || r == null || !r.startsWith("{")) return@evaluateJavascript
            hovered = JSONObject(r)
            if (tab == 0) render()
        }
    }

    fun drop() {
        if (!enabled) return
        seq++
        web?.evaluateJavascript("window.__kw&&window.__kw.clear()", null)
        val h = hovered ?: return
        if (!overWeb) return
        overWeb = false
        copy(h.getString("html"))
        add(h)
        render()
    }

    private fun copy(s: String) {
        act.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("html", s.take(100_000)))
        Toast.makeText(act, "Kode disalin", Toast.LENGTH_SHORT).show()
    }

    private fun add(o: JSONObject) {
        for (i in 0 until rules.length()) rules.getJSONObject(i).let {
            if (it.optString("host") == o.optString("host") && it.optString("html") == o.optString("html")) return
        }
        o.remove("parent")
        rules.put(o.put("off", false))
        save()
    }

    private fun save() { prefs.edit().putString("kwRules", rules.toString()).apply(); sync() }

    fun togglePanel() {
        if (panel != null) return closePanel()
        val bar = LinearLayout(act)
        fun btn(label: String, click: () -> Unit) = bar.addView(Button(act).apply {
            text = label; setOnClickListener { click() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        btn("HTML") { tab = 0; render() }
        btn("Hapus") { tab = 1; render() }
        btn("Refresh") { sync(); web?.reload() }
        btn("✕") { closePanel() }
        panel = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF1B1B1F.toInt())
            addView(bar)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        column.addView(panel, LinearLayout.LayoutParams(-1, 0, 1f))
        render()
    }

    private fun closePanel() {
        panel?.let { it.removeView(scroll); column.removeView(it) }
        panel = null
    }

    private fun code(s: CharSequence) = TextView(act).apply {
        text = s; setTextColor(0xFFDDDDDD.toInt()); textSize = 11f; typeface = Typeface.MONOSPACE
        setPadding(dp(8), dp(4), dp(8), dp(4))
    }

    private fun render() {
        if (panel == null) return
        content.removeAllViews()
        if (tab == 0) {
            val h = hovered ?: return content.addView(code("Geser tombol assistant ke elemen di web."))
            val html = h.getString("html")
            val around = h.optString("parent")
            val start = around.indexOf(html)
            val full = if (start < 0) html else around
            val s = SpannableString(full)
            val from = maxOf(start, 0)
            s.setSpan(BackgroundColorSpan(0xFF1565C0.toInt()), from, from + html.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val t = code(s)
            content.addView(code(h.optString("sel")).apply { setTextColor(Color.CYAN) })
            content.addView(t)
            t.post { t.layout?.let { scroll.scrollTo(0, t.top + it.getLineTop(it.getLineForOffset(from))) } }
            return
        }
        content.addView(Button(act).apply {
            text = "＋ Semua script halaman ini"
            setOnClickListener {
                web?.evaluateJavascript("$AGENT;window.__kw.scripts()") { r ->
                    val a = JSONArray(r)
                    for (i in 0 until a.length()) add(a.getJSONObject(i))
                    render()
                }
            }
        })
        for (i in rules.length() - 1 downTo 0) {
            val o = rules.getJSONObject(i)
            val row = LinearLayout(act)
            row.addView(Switch(act).apply {
                text = if (o.optBoolean("off")) "Diblokir " else "Aktif "
                setTextColor(Color.WHITE)
                isChecked = !o.optBoolean("off")
                setOnCheckedChangeListener { _, on -> o.put("off", !on); save(); render() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Button(act).apply {
                text = "▶ Aksi"
                setOnClickListener { web?.evaluateJavascript("$AGENT;window.__kw.run($o)", null) }
            })
            row.addView(Button(act).apply { text = "Salin"; setOnClickListener { copy(o.optString("html")) } })
            row.addView(Button(act).apply { text = "Buang"; setOnClickListener { rules.remove(i); save(); render() } })
            content.addView(row)
            content.addView(code(o.optString("host") + "\n" + o.optString("html").take(300)))
        }
    }

    private companion object {
        val AGENT = """
(function(){
if(window.__kw)return;
var rules=[],box=null,style=null,off=[];
function path(e){var p=[];while(e&&e.nodeType===1&&e!==document.documentElement){
 if(e.id){p.unshift('#'+CSS.escape(e.id));break;}
 var n=1,s=e;while((s=s.previousElementSibling))if(s.tagName===e.tagName)n++;
 p.unshift(e.tagName.toLowerCase()+':nth-of-type('+n+')');e=e.parentElement;}return p.join('>');}
function info(e){var sc=e.tagName==='SCRIPT';return{host:location.host,sel:path(e),script:sc,
 src:sc?(e.getAttribute('src')||''):'',text:sc?e.textContent.slice(0,20000):'',
 html:e.outerHTML.slice(0,20000),parent:e.parentElement?e.parentElement.outerHTML.slice(0,40000):''};}
function blocked(s){return off.some(function(r){return r.script&&(r.src?s.getAttribute('src')===r.src:s.textContent.slice(0,20000)===r.text);});}
function kill(n){if(n.tagName==='SCRIPT'&&blocked(n)){n.type='javascript/blocked';n.remove();}}
function paint(){
 if(!style){style=document.createElement('style');}
 style.textContent=off.filter(function(r){return !r.script;}).map(function(r){return r.sel+'{display:none!important}';}).join('\n');
 if(!style.isConnected&&document.documentElement)document.documentElement.appendChild(style);}
new MutationObserver(function(m){m.forEach(function(x){x.addedNodes.forEach(kill);});
 if(off.length&&style&&!style.isConnected)paint();}).observe(document,{childList:true,subtree:true});
function clear(){if(box){box.remove();box=null;}}
window.__kw={
 set:function(a){rules=a;off=rules.filter(function(r){return r.off&&r.host===location.host;});
  document.querySelectorAll('script').forEach(kill);paint();},
 at:function(x,y){clear();var v=window.visualViewport;if(v){x+=v.offsetLeft;y+=v.offsetTop;}
  var e=document.elementFromPoint(x,y);if(!e)return null;var r=e.getBoundingClientRect();
  box=document.createElement('div');
  box.style.cssText='position:fixed;pointer-events:none;z-index:2147483647;background:rgba(41,182,246,.35);border:2px solid #29b6f6;left:'+r.left+'px;top:'+r.top+'px;width:'+r.width+'px;height:'+r.height+'px';
  document.documentElement.appendChild(box);return info(e);},
 clear:clear,
 scripts:function(){return Array.prototype.map.call(document.scripts,function(s){var o=info(s);delete o.parent;return o;});},
 run:function(r){if(r.script){var s=document.createElement('script');if(r.src)s.src=r.src;else s.textContent=r.text;
   document.documentElement.appendChild(s);return;}
  var e=document.querySelector(r.sel);if(e){e.scrollIntoView({block:'center'});e.click();}}
};
})()
"""
    }
}
