package com.maglev.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class WordEntry(val word: String, val meaning: String)

/** Riwayat kata yang pernah diterjemahkan (disalin dari KataKlik, tanpa Compose). */
class WordHistory(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("playerku_words", Context.MODE_PRIVATE)
    val items = ArrayList<WordEntry>()

    init {
        try {
            val arr = JSONArray(prefs.getString("wordHistory", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val w = o.optString("word"); val m = o.optString("meaning")
                if (w.isNotEmpty() && m.isNotEmpty()) items.add(WordEntry(w, m))
            }
        } catch (_: Exception) {}
    }

    fun save(word: String, meaning: String) {
        if (word.isEmpty() || meaning.isEmpty()) return
        val idx = items.indexOfFirst { it.word.lowercase() == word.lowercase() }
        if (idx >= 0) items[idx] = WordEntry(word, meaning) else items.add(WordEntry(word, meaning))
        persist()
    }

    fun clear() { items.clear(); persist() }

    fun remove(word: String) {
        items.removeAll { it.word.lowercase() == word.lowercase() }
        persist()
    }

    private fun persist() {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("word", it.word).put("meaning", it.meaning)) }
        prefs.edit().putString("wordHistory", arr.toString()).apply()
    }
}
