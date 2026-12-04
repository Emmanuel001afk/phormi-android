package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiKeyboardInputRulesTest {
    @Test fun ordinaryCharactersAndEmptyEditor() {
        assertEquals(0, PhormiKeyboardInputRules.deletionLength(""))
        assertEquals(1, PhormiKeyboardInputRules.deletionLength("hello"))
        assertEquals(2, PhormiKeyboardInputRules.deletionLength("hi\r\n"))
    }
    @Test fun emojiAndCombiningSequencesAreNotSplit() {
        for (cluster in listOf("😀", "👍🏽", "👨‍👩‍👧‍👦", "🇳🇬", "1️⃣", "ọ\u0301", "a\u0301\u0323")) {
            assertEquals(cluster, cluster.length, PhormiKeyboardInputRules.deletionLength("prefix $cluster"))
        }
    }
    @Test fun regionalIndicatorsDeleteOneFlagAtATime() {
        assertEquals(4, PhormiKeyboardInputRules.deletionLength("🇳🇬🇬🇧"))
        assertEquals(2, PhormiKeyboardInputRules.deletionLength("🇳"))
    }
    @Test fun wordExtractionPreservesCombiningMarks() {
        assertEquals("dúpẹ\u0301", PhormiKeyboardInputRules.currentWord("mo dúpẹ\u0301"))
        assertEquals("don't", PhormiKeyboardInputRules.currentWord("don't"))
        assertEquals("", PhormiKeyboardInputRules.currentWord("hello "))
    }
    @Test fun capitalLettersAreOnlyExpectedAtSentenceStarts() {
        for (before in listOf("", "Teh", "hi. Teh", "hi! Teh", "hi? Teh", "hi... Teh", "hi,\nTeh", "“Hi.” Teh", "1. Teh", "hi\r\nTeh"))
            assertTrue("'$before' should start a sentence", PhormiKeyboardInputRules.startsSentence(before))
        for (before in listOf("Hello Teh", "hi teh", "Meet Femi", "hi, Femi", "• Femi", "hi - Femi", "hi 😀 Femi"))
            assertFalse("'$before' should not start a sentence", PhormiKeyboardInputRules.startsSentence(before))
    }
    @Test fun layoutsContainActualCharacters() {
        assertEquals("azertyuiop", PhormiKeyboardLayouts.rows("fr").first())
        assertTrue(PhormiKeyboardLayouts.rows("ar").joinToString("").contains('ض'))
        assertTrue(PhormiKeyboardLayouts.rows("ru").joinToString("").contains('я'))
        assertTrue(PhormiKeyboardLayouts.alternatives("o", "yo").contains("ọ"))
        assertFalse(PhormiKeyboardLayouts.supported.contains("ja"))
    }
    @Test fun symbolCategoriesFillFullRowsOfTenKeys() {
        // Twelve categories, each a full 3x10 grid, so the SYMBOLS page looks like a keyboard
        // page instead of a scrolling list of chips.
        assertTrue("expected at least 12 symbol sets", PhormiKeyboardLayouts.symbolCategories.size >= 12)
        PhormiKeyboardLayouts.symbolCategories.forEach { (name, symbols) ->
            val codePoints = mutableListOf<Int>()
            var index = 0
            while (index < symbols.length) {
                codePoints += symbols.codePointAt(index)
                index += Character.charCount(symbols.codePointAt(index))
            }
            assertEquals("$name should offer 30 distinct symbols", 30L, codePoints.distinct().size.toLong())
            val rows = PhormiKeyboardLayouts.symbolRows(symbols)
            assertEquals("$name should lay out as 3 rows", 3L, rows.size.toLong())
            rows.forEach { row -> assertEquals("$name rows hold ten keys", 10L, row.size.toLong()) }
        }
        assertTrue(PhormiKeyboardLayouts.symbolCategories.getValue("Currency").contains('₦'))
        assertEquals(listOf("€", "£"), PhormiKeyboardLayouts.symbolAlternatives("$").take(2))
        assertTrue(PhormiKeyboardLayouts.symbolAlternatives("§").isEmpty())
    }
    @Test fun predictionsRunInEveryTextFieldThatIsNotAMaskedSecret() {
        // Function, not memory: search boxes, incognito fields, no-suggestions requests,
        // visible passwords and address bars all get suggestions and autocorrect.
        for (input in listOf(
            android.text.InputType.TYPE_CLASS_TEXT,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_FILTER,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
            assertTrue("inputType $input should predict", PhormiKeyboardInputRules.predictsForInput(input))
    }
    @Test fun predictionsStayOffInMaskedSecretsAndNonTextFields() {
        for (input in listOf(
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            android.text.InputType.TYPE_CLASS_NUMBER,
            android.text.InputType.TYPE_CLASS_PHONE,
            0))
            assertFalse("inputType $input must not predict", PhormiKeyboardInputRules.predictsForInput(input))
    }
    @Test fun predictionBlockerNamesTheReason() {
        assertEquals("password field", PhormiKeyboardInputRules.predictionBlockerFor(
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertEquals("not a text field", PhormiKeyboardInputRules.predictionBlockerFor(
            android.text.InputType.TYPE_CLASS_NUMBER))
        assertNull(PhormiKeyboardInputRules.predictionBlockerFor(android.text.InputType.TYPE_CLASS_TEXT))
        // Address bars, no-suggestion requests and visible passwords are function, not secrets.
        assertNull(PhormiKeyboardInputRules.predictionBlockerFor(
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI))
        assertNull(PhormiKeyboardInputRules.predictionBlockerFor(
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        assertNull(PhormiKeyboardInputRules.predictionBlockerFor(
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
    }
    @Test fun passwordDetectionFollowsTheDeclaredFieldKind() {
        assertTrue(PhormiKeyboardInputRules.isPasswordInput(
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(PhormiKeyboardInputRules.isPasswordInput(
            android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertFalse(PhormiKeyboardInputRules.isPasswordInput(
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertFalse(PhormiKeyboardInputRules.isPasswordInput(android.text.InputType.TYPE_CLASS_TEXT))
    }
}
