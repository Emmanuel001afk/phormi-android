package com.uong.phormi

import android.content.Context
import java.util.Locale

/** Small, offline frequency-ordered dictionaries. See docs/third-party/keyboard-dictionaries.md. */
object PhormiKeyboardDictionary {
    private data class Lexicon(val words: List<String>) {
        val rank = words.withIndex().associate { it.value to it.index }
        val byFirst = words.groupBy { it.take(1) }
        val byFirstTwo = words.groupBy { it.take(2) }
    }

    // Only the last few active languages stay in memory. No word list is loaded on app startup.
    private val cache = object : LinkedHashMap<String, Lexicon>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Lexicon>?): Boolean = size > 3
    }

    @Synchronized
    private fun lexicon(context: Context, locale: Locale): Lexicon = cache.getOrPut(locale.language) {
        val fallback = PhormiKeyboardLanguageData.words(locale).map { it.lowercase(locale) }
        val bundled = runCatching {
            context.assets.open("keyboard/words_${locale.language}.txt")
                .bufferedReader(Charsets.UTF_8).useLines { it.filter(String::isNotBlank).toList() }
        }.getOrDefault(emptyList())
        Lexicon((bundled + fallback).distinct())
    }

    fun glideWords(context: Context, locale: Locale): List<String> = lexicon(context, locale).words

    fun contains(context: Context, locale: Locale, word: String): Boolean =
        lexicon(context, locale).rank.containsKey(word.lowercase(locale))

    /**
     * Decode a language's word list ahead of time. The first `completions()` call for a language
     * otherwise pays for reading the asset and building three indexes on the typing thread; a
     * worker thread calling this right after `onStartInput` makes that first key instant.
     */
    fun warm(context: Context, locale: Locale) { runCatching { lexicon(context.applicationContext, locale) } }

    /** A prefix index keeps suggestions fast even on the 20,000-word English list. */
    fun completions(context: Context, locale: Locale, prefix: String, limit: Int = 4): List<String> {
        val clean = prefix.lowercase(locale)
        if (clean.isBlank()) return emptyList()
        val data = lexicon(context, locale)
        val pool = if (clean.length == 1) data.byFirst[clean] else data.byFirstTwo[clean.take(2)]
        return pool.orEmpty().asSequence().filter { it != clean && it.startsWith(clean) }.take(limit).toList()
    }

    /** A bounded candidate pool for glide-trace resolution, keyed by the first letter. */
    fun wordsWithFirst(context: Context, locale: Locale, first: Char, limit: Int = 500): List<String> =
        lexicon(context, locale).byFirst[first.toString().lowercase(locale)].orEmpty().take(limit)

    /**
     * Conservative one-edit correction of unknown words; real dictionary words are never changed.
     * [preferred] lists words the user tends to type after the previous word; such a candidate wins a
     * close race (see [PhormiKeyboardEditCosts.CONTEXT_BONUS]).
     */
    fun closestWord(context: Context, locale: Locale, input: String, preferred: Set<String> = emptySet()): String? {
        return candidateFor(input.lowercase(locale), lexicon(context, locale).rank, locale, preferred)
    }

    /**
     * Confidence (0..1) that the user meant [candidate] when they typed [typed]; 0 unless the two are a
     * single weighted edit apart. Lets the system spell-checker's proposals be vetted with the same
     * yardstick as our own candidates instead of being accepted for merely being one edit away.
     */
    fun confidence(context: Context, locale: Locale, typed: String, candidate: String): Double {
        val a = typed.lowercase(locale); val b = candidate.lowercase(locale)
        val rank = lexicon(context, locale).rank[b] ?: return 0.0
        return PhormiKeyboardEditCosts.score(a, b, rank, PhormiKeyboardEditCosts.neighbours(locale.language))
    }

    /** Exposed to package tests without needing Android asset loading. */
    internal fun candidateFor(word: String, ranks: Map<String, Int>, locale: Locale, preferred: Set<String> = emptySet()): String? {
        if (word.length !in 3..24 || !word.all(Char::isLetter) || word in ranks) return null
        val candidates = LinkedHashSet<String>()
        fun consider(candidate: String) {
            if (ranks[candidate] != null && candidate != word) candidates.add(candidate)
        }
        for (i in 0 until word.lastIndex) {
            if (word[i] != word[i + 1]) {
                val chars = word.toCharArray()
                chars[i] = word[i + 1]; chars[i + 1] = word[i]
                consider(String(chars))
            }
        }
        for (i in word.indices) consider(word.removeRange(i, i + 1))
        val alphabet = when (locale.language) {
            "fr" -> "abcdefghijklmnopqrstuvwxyzàâçéèêëîïôùûüÿœ"
            "es" -> "abcdefghijklmnñopqrstuvwxyzáéíóúü"
            "pt" -> "abcdefghijklmnopqrstuvwxyzáâãàçéêíóôõú"
            "de" -> "abcdefghijklmnopqrstuvwxyzäöüß"
            "tr" -> "abcçdefgğhıijklmnoöprsştuüvyz"
            else -> "abcdefghijklmnopqrstuvwxyz"
        }
        for (i in word.indices) for (letter in alphabet) {
            if (word[i] != letter) consider(word.replaceRange(i, i + 1, letter.toString()))
        }
        for (i in 0..word.length) for (letter in alphabet) {
            consider(word.substring(0, i) + letter + word.substring(i))
        }
        // Rank is frequency order. Each candidate is scored the way LatinIME decides autocorrections:
        // frequency × (1 − edit cost / length), where the edit is cheap for what fingers do on this
        // layout (transposition, missed doubled letter, adjacent-key slip) and full price otherwise.
        // A candidate below MIN_AUTOCORRECT_SCORE loses to the typed word: a rare one-edit neighbour
        // must never silently replace what the user meant. Ties go to the more frequent word; a word
        // the user has typed after the previous word before gets a ranking bonus once past the bar.
        val neighbours = PhormiKeyboardEditCosts.neighbours(locale.language)
        return candidates.asSequence()
            .mapNotNull { candidate ->
                ranks[candidate]?.takeIf { it < PhormiKeyboardEditCosts.MAX_RANK }?.let { candidate to
                    PhormiKeyboardEditCosts.score(word, candidate, it, neighbours) }
            }
            .filter { it.second >= PhormiKeyboardEditCosts.MIN_AUTOCORRECT_SCORE }
            .map { (candidate, score) -> candidate to if (candidate in preferred) score * PhormiKeyboardEditCosts.CONTEXT_BONUS else score }
            .maxWithOrNull(compareBy<Pair<String, Double>> { it.second }.thenBy { -(ranks[it.first] ?: Int.MAX_VALUE) })
            ?.first
    }
}
