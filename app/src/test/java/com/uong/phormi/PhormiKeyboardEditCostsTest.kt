package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiKeyboardEditCostsTest {
    private val qwerty = PhormiKeyboardEditCosts.neighbours(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"))
    private val french = PhormiKeyboardEditCosts.neighbours(PhormiKeyboardLayouts.rows("fr"))

    private fun cost(typed: String, candidate: String, neighbours: Map<Char, Set<Char>> = qwerty) =
        PhormiKeyboardEditCosts.cost(typed, candidate, neighbours)

    @Test fun neighboursFollowThePhysicalLayout() {
        assertTrue(qwerty.getValue('e').containsAll(listOf('w', 'r', 's', 'd')))
        assertFalse(qwerty.getValue('e').contains('q'))
        assertFalse(qwerty.getValue('e').contains('o'))
        assertTrue(qwerty.getValue('a').containsAll(listOf('q', 'w', 's', 'z')))
        assertTrue(qwerty.getValue('m').containsAll(listOf('n', 'k', 'j', 'l')))
        assertFalse(qwerty.containsKey('é'))
    }

    @Test fun azertySwapsTheTopLeftCorner() {
        assertTrue(french.getValue('a').containsAll(listOf('z', 'q', 's')))
        assertFalse(french.getValue('a').contains('w'))
        assertTrue(french.getValue('q').contains('a'))
    }

    @Test fun editsArePricedByHowFingersSlip() {
        assertEquals(PhormiKeyboardEditCosts.TRANSPOSITION, cost("teh", "the")!!, 1e-9)
        assertEquals(PhormiKeyboardEditCosts.DOUBLED_LETTER, cost("helo", "hello")!!, 1e-9)
        assertEquals(PhormiKeyboardEditCosts.DOUBLED_LETTER, cost("helllo", "hello")!!, 1e-9)
        assertEquals(PhormiKeyboardEditCosts.ADJACENT_SUBSTITUTION, cost("tge", "the")!!, 1e-9)
        assertEquals(PhormiKeyboardEditCosts.ADJACENT_SUBSTITUTION, cost("gello", "hello")!!, 1e-9)
        assertEquals(PhormiKeyboardEditCosts.OTHER_EDIT, cost("definately", "definitely")!!, 1e-9)
        assertEquals(PhormiKeyboardEditCosts.OTHER_EDIT, cost("wat", "what")!!, 1e-9)
        assertEquals(PhormiKeyboardEditCosts.OTHER_EDIT, cost("tunde", "tune")!!, 1e-9)
        assertNull(cost("tommorow", "tomorrow"))
        assertNull(cost("phormi", "phone"))
        assertNull(cost("test", "test"))
    }

    @Test fun accentVariantsScoreAsTheSameKey() {
        assertEquals('e', PhormiKeyboardEditCosts.baseLetter('é'))
        assertEquals(PhormiKeyboardEditCosts.ADJACENT_SUBSTITUTION, cost("eleve", "éleve", french)!!, 1e-9)
        assertNull(cost("eleve", "élève", french)) // two accents are two edits
        assertEquals(PhormiKeyboardEditCosts.TRANSPOSITION, cost("écahn", "échan", french)!!, 1e-9)
    }

    @Test fun scoreIsFrequencyTimesCloseness() {
        assertEquals(1.0, PhormiKeyboardEditCosts.frequencyWeight(0), 0.0)
        assertEquals(0.5, PhormiKeyboardEditCosts.frequencyWeight(3000), 1e-9)
        assertEquals(0.0, PhormiKeyboardEditCosts.frequencyWeight(6000), 0.0)
        assertEquals(0.0, PhormiKeyboardEditCosts.frequencyWeight(9000), 0.0)
        assertEquals(0.8, PhormiKeyboardEditCosts.score("teh", "the", 0, qwerty), 1e-9)
        assertTrue(PhormiKeyboardEditCosts.score("tunde", "tune", 5900, qwerty) < PhormiKeyboardEditCosts.MIN_AUTOCORRECT_SCORE)
        assertTrue(PhormiKeyboardEditCosts.score("tunde", "tune", 1000, qwerty) > PhormiKeyboardEditCosts.MIN_AUTOCORRECT_SCORE)
        assertEquals(0.0, PhormiKeyboardEditCosts.score("tommorow", "tomorrow", 0, qwerty), 0.0)
    }
}
