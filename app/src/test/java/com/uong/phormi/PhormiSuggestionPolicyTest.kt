package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiSuggestionPolicyTest {
    private val local = listOf(
        PhormiSuggestionPolicy.Item("Kotlin documentation", "History", "https://kotlinlang.org/docs", PhormiSuggestionPolicy.Kind.HISTORY),
        PhormiSuggestionPolicy.Item("Kotlin favorite", "Favorite", "https://kotlinlang.org/docs", PhormiSuggestionPolicy.Kind.FAVORITE),
        PhormiSuggestionPolicy.Item("Other", "History", "https://example.org/kotlin", PhormiSuggestionPolicy.Kind.HISTORY)
    )

    @Test fun searchesMatchTitlesAndUrlsDeduplicateAndKeepLocalFirst() {
        val rows = PhormiSuggestionPolicy.combine("kotLIN", local, listOf("kotlin tutorial", "Kotlin Tutorial", "kotlin jobs"), "Google")
        assertEquals(listOf("Kotlin documentation", "Other", "kotlin tutorial", "kotlin jobs"), rows.map { it.title })
        assertEquals(PhormiSuggestionPolicy.Kind.ONLINE, rows.last().kind)
        assertTrue(PhormiSuggestionPolicy.combine(" ", local, listOf("anything"), "Google").isEmpty())
    }

    @Test fun preventsObviousAddressesFromBeingSent() {
        for (text in listOf("https://site.example/path", "example.com", "name@example.com", "localhost", "127.0.0.1", "foo/bar", "foo?token", "hello\nworld", "x", "x".repeat(101))) {
            assertNull(text, PhormiSuggestionPolicy.onlineQuery(text))
        }
        assertEquals("kotlin tutorial", PhormiSuggestionPolicy.onlineQuery(" kotlin tutorial "))
    }

    @Test fun onlySelectedSupportedProviderReceivesEncodedQuery() {
        val google = PhormiSuggestionPolicy.provider("Google", "café recipes")!!
        assertEquals("https://suggestqueries.google.com/complete/search?client=firefox&q=caf%C3%A9+recipes", google.url)
        assertTrue(PhormiSuggestionPolicy.provider("Bing", "hello world")!!.url.startsWith("https://api.bing.com/"))
        assertTrue(PhormiSuggestionPolicy.provider("DuckDuckGo", "hello world")!!.url.startsWith("https://duckduckgo.com/"))
        assertTrue(PhormiSuggestionPolicy.provider("YouTube", "hello world")!!.url.contains("ds=yt"))
        assertNull(PhormiSuggestionPolicy.provider("Phormi Search", "hello world"))
        assertNull(PhormiSuggestionPolicy.provider("Brave", "hello world"))
    }

    @Test fun parsesResponsesAndHandlesBadOrOversizedData() {
        val provider = PhormiSuggestionPolicy.provider("Google", "cat")!!
        assertEquals(listOf("cat videos", "cat food"), PhormiSuggestionPolicy.parseOnline(provider, """["cat",["cat videos","CAT VIDEOS","cat food",""]]"""))
        assertTrue(PhormiSuggestionPolicy.parseOnline(provider, "invalid").isEmpty())
        assertTrue(PhormiSuggestionPolicy.parseOnline(provider, "x".repeat(PhormiSuggestionPolicy.MAX_RESPONSE_CHARS + 1)).isEmpty())
        val objects = provider.copy(objectResponse = true)
        assertEquals(listOf("cat food"), PhormiSuggestionPolicy.parseOnline(objects, """[{"phrase":"cat food"}]"""))
    }

    @Test fun resultCountIsBoundedEvenWithoutOnlineSuggestions() {
        val many = (1..30).map { PhormiSuggestionPolicy.Item("foo $it", "History", "https://example.com/$it", PhormiSuggestionPolicy.Kind.HISTORY) }
        assertEquals(8, PhormiSuggestionPolicy.combine("foo", many, emptyList(), null).size)
        assertEquals(8, PhormiSuggestionPolicy.combine("foo", many, (1..30).map { "foo search $it" }, "Google").size)
    }
}
