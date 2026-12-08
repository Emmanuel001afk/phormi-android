package com.uong.phormi

import java.net.URLEncoder

/** One provider contract for fetching result pages and opening the same search in a normal browser page. */
data class PhormiSearchProvider(
    val name: String,
    val fetchUrl: (String) -> String,
    val browseUrl: (String) -> String = fetchUrl
)

object PhormiSearchProviders {
    private fun encode(query: String): String = URLEncoder.encode(query, "UTF-8")

    val all: List<PhormiSearchProvider> = listOf(
        PhormiSearchProvider(
            "Google",
            { q -> "https://www.google.com/search?q=${encode(q)}&num=8" },
            { q -> "https://www.google.com/search?q=${encode(q)}" }
        ),
        PhormiSearchProvider(
            "Bing",
            { q -> "https://www.bing.com/search?q=${encode(q)}&count=8" },
            { q -> "https://www.bing.com/search?q=${encode(q)}" }
        ),
        PhormiSearchProvider(
            "DuckDuckGo",
            { q -> "https://html.duckduckgo.com/html/?q=${encode(q)}" },
            { q -> "https://duckduckgo.com/?q=${encode(q)}" }
        ),
        PhormiSearchProvider("Brave", { q -> "https://search.brave.com/search?q=${encode(q)}" }),
        PhormiSearchProvider("Yahoo", { q -> "https://search.yahoo.com/search?p=${encode(q)}" }),
        PhormiSearchProvider("Ecosia", { q -> "https://www.ecosia.org/search?q=${encode(q)}" }),
        PhormiSearchProvider("Mojeek", { q -> "https://www.mojeek.com/search?q=${encode(q)}" }),
        PhormiSearchProvider("Startpage", { q -> "https://www.startpage.com/sp/search?query=${encode(q)}" }),
        PhormiSearchProvider("Qwant", { q -> "https://www.qwant.com/?q=${encode(q)}&t=web" }),
        PhormiSearchProvider("Yandex", { q -> "https://yandex.com/search/?text=${encode(q)}" }),
        PhormiSearchProvider("Swisscows", { q -> "https://swisscows.com/en/web?query=${encode(q)}" })
    )

    /**
     * Engines the browser offers that Phormi Search does not fetch.
     *
     * A video search is worth opening as a page but has no place in a results page that is
     * about the web, so it stays out of [all] — which the multi-engine consent line counts
     * and the search pipeline iterates — and lives here, where only "open this search in a
     * browser page" can see it. Without it, one caller's engine list drifts from another's:
     * a browser that offers YouTube in its chooser must be able to open a YouTube search.
     */
    private val browseOnly: Map<String, (String) -> String> = mapOf(
        "YouTube" to { q -> "https://www.youtube.com/results?search_query=${encode(q)}" }
    )

    /**
     * The page to open for [name], or null when no such engine is known.
     *
     * One rule for every surface that turns a query into a page: the browser's omnibox, and
     * a Ghost window that has no results renderer of its own.
     */
    fun browseUrl(name: String, query: String): String? =
        all.firstOrNull { it.name == name }?.browseUrl?.invoke(query) ?: browseOnly[name]?.invoke(query)

    /** Every engine the browser offers, whether Phormi Search fetches it or not. */
    val offeredNames: List<String> get() = all.map { it.name } + browseOnly.keys
}
