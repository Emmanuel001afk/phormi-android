package com.uong.phormi

import java.net.URLEncoder
import java.util.Locale
import org.json.JSONArray

/** Privacy and presentation rules for ordinary browser search suggestions. */
object PhormiSuggestionPolicy {
    const val MAX_RESULTS = 8
    const val MAX_RESPONSE_CHARS = 65_536

    enum class Kind { HISTORY, SEARCH_HISTORY, FAVORITE, ONLINE }
    data class Item(val title: String, val detail: String, val value: String, val kind: Kind)
    data class Provider(val name: String, val url: String, val objectResponse: Boolean = false)

    /** Only send search-like text, never obvious URLs, email addresses or local paths. */
    fun onlineQuery(input: String): String? {
        val q = input.trim()
        if (q.length !in 2..100 || q.equals("localhost", ignoreCase = true) || q.any { it.isISOControl() || it in ".:/@\\?#" }) return null
        return q
    }

    /** Do not silently send queries to an unrelated engine for unsupported providers. */
    fun provider(name: String, input: String): Provider? {
        val query = onlineQuery(input) ?: return null
        val encoded = URLEncoder.encode(query, "UTF-8")
        return when (name) {
            "Google" -> Provider("Google", "https://suggestqueries.google.com/complete/search?client=firefox&q=$encoded")
            "Bing" -> Provider("Bing", "https://api.bing.com/osjson.aspx?query=$encoded")
            "DuckDuckGo" -> Provider("DuckDuckGo", "https://duckduckgo.com/ac/?q=$encoded&type=list")
            "YouTube" -> Provider("YouTube", "https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=$encoded")
            else -> null
        }
    }

    /** Google/Bing/YouTube return [query, [suggestions]]; DuckDuckGo returns phrase objects. */
    fun parseOnline(provider: Provider, response: String): List<String> {
        if (response.length > MAX_RESPONSE_CHARS) return emptyList()
        return runCatching {
            val json = JSONArray(response)
            val values = if (provider.objectResponse) json else json.optJSONArray(1) ?: JSONArray()
            buildList {
                for (i in 0 until minOf(values.length(), 30)) {
                    val value = if (provider.objectResponse) values.optJSONObject(i)?.optString("phrase") else values.optString(i)
                    val clean = value?.trim().orEmpty()
                    if (clean.isNotEmpty() && clean.length <= 160 && clean.none { it.isISOControl() }) add(clean)
                }
            }.distinctBy { it.lowercase(Locale.ROOT) }.take(MAX_RESULTS)
        }.getOrDefault(emptyList())
    }

    /** Rank matching local pages first, deduplicate URLs and then add distinct online phrases. */
    fun combine(query: String, local: List<Item>, online: List<String>, provider: String?): List<Item> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val seen = mutableSetOf<String>()
        val rows = mutableListOf<Item>()
        for (item in local) {
            if (!item.title.contains(q, ignoreCase = true) && !item.value.contains(q, ignoreCase = true)) continue
            if (!seen.add("url:" + item.value.lowercase(Locale.ROOT))) continue
            rows += item
            if (rows.size >= (if (online.isEmpty()) MAX_RESULTS else MAX_RESULTS / 2)) break
        }
        for (phrase in online) {
            val value = phrase.trim()
            if (value.isEmpty() || !seen.add("query:" + value.lowercase(Locale.ROOT))) continue
            rows += Item(value, "Search suggestion · ${provider.orEmpty()}", value, Kind.ONLINE)
            if (rows.size >= MAX_RESULTS) break
        }
        return rows
    }
}
