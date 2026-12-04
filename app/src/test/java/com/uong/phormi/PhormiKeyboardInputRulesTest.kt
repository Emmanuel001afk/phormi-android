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
    @Test fun predictionsRunInOrdinaryAndNoLearningTextFields() {
        // Function, not memory: search boxes and incognito fields forbid learning, not correcting.
        for (input in listOf(
            android.text.InputType.TYPE_CLASS_TEXT,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_FILTER,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE))
            assertTrue("inputType $input should predict", PhormiKeyboardInputRules.predictsForInput(input))
    }
    @Test fun predictionsStayOffInSecretAddressAndNonTextFields() {
        for (input in listOf(
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            android.text.InputType.TYPE_CLASS_NUMBER,
            android.text.InputType.TYPE_CLASS_PHONE,
            0))
            assertFalse("inputType $input must not predict", PhormiKeyboardInputRules.predictsForInput(input))
    }
    @Test fun predictionBlockerNamesTheReason() {
        assertEquals("password field", PhormiKeyboardInputRules.predictionBlockerFor(
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertEquals("address field", PhormiKeyboardInputRules.predictionBlockerFor(
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI))
        assertEquals("field asks for no suggestions", PhormiKeyboardInputRules.predictionBlockerFor(
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        assertEquals("not a text field", PhormiKeyboardInputRules.predictionBlockerFor(
            android.text.InputType.TYPE_CLASS_NUMBER))
        assertNull(PhormiKeyboardInputRules.predictionBlockerFor(android.text.InputType.TYPE_CLASS_TEXT))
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
