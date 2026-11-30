package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiKeyboardNamesTest {
    @Test fun namesOneSlipAwayFromACommonWordAreRecognisedInAnyCase() {
        for (name in listOf("femi", "dayo", "ayo", "ola", "olu", "sade", "toke", "ugo", "ike", "chima", "bello", "musa", "tunde", "bola", "segun", "wale", "ada", "eze", "tobe", "lanre", "temi", "ali"))
            assertTrue(name, PhormiKeyboardNames.isName(name))
        assertTrue(PhormiKeyboardNames.isName("Femi")); assertTrue(PhormiKeyboardNames.isName("FEMI"))
        for (word in listOf("semi", "day", "ago", "old", "same", "tone", "like", "china", "hello", "must", "hello world", "fem", "femis"))
            assertFalse(word, PhormiKeyboardNames.isName(word))
    }

    @Test fun namesAreOfferedWhileTypingButNeverTheTypedWordItself() {
        assertEquals(listOf("femi"), PhormiKeyboardNames.startingWith("fem"))
        assertTrue(PhormiKeyboardNames.startingWith("t").all { it.startsWith("t") && it.length > 1 })
        assertEquals(2, PhormiKeyboardNames.startingWith("t").size)
        assertTrue(PhormiKeyboardNames.startingWith("femi").none { it == "femi" })
        assertTrue(PhormiKeyboardNames.startingWith("").isEmpty())
        assertTrue(PhormiKeyboardNames.startingWith("FEM").contains("femi"))
    }

    @Test fun theListIsCleanLowerCaseLettersOnly() {
        assertTrue(PhormiKeyboardNames.all().size >= 250)
        PhormiKeyboardNames.all().forEach { assertTrue(it, it.matches(Regex("[a-z]+")) && it.length >= 3) }
    }
}
