package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class PhormiKeyboardDictionaryTest {
    private val ranks = listOf("help", "hello", "test", "today", "tomorrow")
        .withIndex().associate { it.value to it.index }

    @Test fun repeatedLetterBeatsAnAdjacentSlipBetweenEquallyFrequentWords() {
        // help (rank 0, o→p slip costs 0.8) scores 0.80; hello (rank 1, missed double l costs 0.5) scores 0.90.
        assertEquals("hello", PhormiKeyboardDictionary.candidateFor("helo", ranks, Locale.ENGLISH))
    }

    @Test fun swapsCanBeCorrectedButValidOrDistantWordsStayUntouched() {
        assertEquals("test", PhormiKeyboardDictionary.candidateFor("tset", ranks, Locale.ENGLISH))
        assertNull(PhormiKeyboardDictionary.candidateFor("test", ranks, Locale.ENGLISH))
        assertNull(PhormiKeyboardDictionary.candidateFor("phormi", ranks, Locale.ENGLISH))
    }

    @Test fun threeLetterTranspositionsAreCorrectedWithoutTheHandWrittenTable() {
        val common = mapOf("the" to 0, "ten" to 1, "tea" to 2)
        // "the" (swap, 0.80) beats the more frequent "ten" (h→n slip, 0.73) and "tea" (0.67).
        assertEquals("the", PhormiKeyboardDictionary.candidateFor("teh", common, Locale.ENGLISH))
        assertEquals("and", PhormiKeyboardDictionary.candidateFor("adn", mapOf("and" to 0, "aid" to 1), Locale.ENGLISH))
    }

    @Test fun rareOneEditNeighboursDoNotReplaceWhatTheUserTyped() {
        // tunde -> tune is a plain deletion (cost 1.0): confidence 0.013 at rank 5900, 0.67 at rank 1000.
        assertNull(PhormiKeyboardDictionary.candidateFor("tunde", mapOf("tune" to 5900), Locale.ENGLISH))
        assertNull(PhormiKeyboardDictionary.candidateFor("tunde", mapOf("tune" to 4400), Locale.ENGLISH))
        assertEquals("tune", PhormiKeyboardDictionary.candidateFor("tunde", mapOf("tune" to 1000), Locale.ENGLISH))
        assertNull(PhormiKeyboardDictionary.candidateFor("femi", mapOf("semi" to 5900), Locale.ENGLISH))
    }

    @Test fun previousWordBreaksCloseRacesButNeverLiftsAWeakCandidate() {
        val ranks = mapOf("story" to 5, "store" to 10)
        // Equal edits; the more frequent "story" wins on its own, "store" wins after "the".
        assertEquals("story", PhormiKeyboardDictionary.candidateFor("stor", ranks, Locale.ENGLISH))
        assertEquals("store", PhormiKeyboardDictionary.candidateFor("stor", ranks, Locale.ENGLISH, setOf("store")))
        // A candidate below the threshold stays below it however familiar the context.
        assertNull(PhormiKeyboardDictionary.candidateFor("tunde", mapOf("tune" to 5900), Locale.ENGLISH, setOf("tune")))
    }

    @Test fun twoEditsAreStillOutOfReach() {
        assertNull(PhormiKeyboardDictionary.candidateFor("tommorow", mapOf("tomorrow" to 0), Locale.ENGLISH))
        assertNull(PhormiKeyboardDictionary.candidateFor("ab", mapOf("abc" to 0), Locale.ENGLISH))
    }
}
