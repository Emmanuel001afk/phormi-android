package com.uong.phormi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The paragraph key and the send key used to be one key, so a field that needed both had to do
 * without one of them. These tests hold the two apart.
 */
class PhormiKeyboardEnterKeysTest {

    /** A chat composer: multi-line text that declares `IME_ACTION_SEND`. */
    private fun messageBox(action: String = "Send") = PhormiKeyboardEnterKeys.cluster(
        actionText = action,
        canPerformAction = true,
        multiLine = true,
        letterPage = true
    )

    @Test fun `a multi line field that declares Send gets a line break and a send key`() {
        val cluster = messageBox()
        assertTrue("both keys have to exist at once", cluster.hasBoth)
        assertEquals(2, cluster.keys.size)
        assertEquals(PhormiKeyboardEnterKeys.NEWLINE_LABEL, cluster.newline?.label)
        assertEquals("Send", cluster.command?.label)
        // The line break comes first: it is the key you reach for while writing, the action is
        // the one you reach for when you are finished, and the row reads left to right in that
        // order on every layout that has both.
        assertEquals(PhormiKeyboardEnterKeys.KIND_NEWLINE, cluster.keys.first().kind)
        assertEquals(PhormiKeyboardEnterKeys.KIND_ACTION, cluster.keys.last().kind)
    }

    @Test fun `every action word gets both keys, not just Send`() {
        listOf("Go", "Search", "Done", "Next", "send").forEach { action ->
            val cluster = messageBox(action)
            assertTrue("$action in a multi line field needs a line break beside it", cluster.hasBoth)
            assertEquals(action, cluster.command?.label)
        }
    }

    @Test fun `the two keys do different jobs and neither does both`() {
        val cluster = messageBox()
        // One newline key, one command key, and no label appears twice.
        assertEquals(1, cluster.keys.count { it.kind == PhormiKeyboardEnterKeys.KIND_NEWLINE })
        assertEquals(1, cluster.keys.count { it.kind == PhormiKeyboardEnterKeys.KIND_ACTION })
        assertEquals(2, cluster.keys.map { it.label }.distinct().size)
        // The command key is never the glyph, and the glyph is never a command: if they were the
        // same key the row would be back to choosing between a paragraph and sending.
        assertTrue(cluster.command?.label != PhormiKeyboardEnterKeys.NEWLINE_LABEL)
        assertEquals(PhormiKeyboardEnterKeys.NEWLINE_LABEL, cluster.newline?.label)
    }

    @Test fun `a single line field that declares Send gets one key and it is the send key`() {
        val cluster = PhormiKeyboardEnterKeys.cluster("Send", true, false, true)
        assertFalse("a single line field strips a line break, so offering one is a lie", cluster.hasNewline)
        assertNull(cluster.newline)
        assertEquals(1, cluster.keys.size)
        assertEquals(PhormiKeyboardEnterKeys.KIND_ACTION, cluster.command?.kind)
        assertEquals("Send", cluster.command?.label)
        // And the space key gets its full width back, because the row only holds one key.
        assertEquals(PhormiKeyboardEnterKeys.SPACE_LETTERS, cluster.spaceWeight)
    }

    @Test fun `a message box with no action keeps its line break`() {
        val cluster = PhormiKeyboardEnterKeys.cluster("", false, true, true)
        assertEquals(1, cluster.keys.size)
        assertEquals(PhormiKeyboardEnterKeys.KIND_NEWLINE, cluster.newline?.kind)
        assertNull("no action was declared, so no command key belongs here", cluster.command)
        assertTrue(cluster.hasNewline)
    }

    @Test fun `a single line field with no action gets Enter, not a line break`() {
        val cluster = PhormiKeyboardEnterKeys.cluster("", false, false, false)
        assertEquals(1, cluster.keys.size)
        // Enter still has to reach the app - a hardware keyboard would have sent it - but it is
        // not a line break, because the field cannot hold one.
        assertEquals(PhormiKeyboardEnterKeys.KIND_ENTER, cluster.keys.single().kind)
        assertEquals(PhormiKeyboardEnterKeys.NEWLINE_LABEL, cluster.keys.single().label)
        assertFalse(cluster.hasNewline)
        assertFalse(cluster.hasBoth)
    }

    @Test fun `a field that says Enter is not its action is never offered a send button`() {
        // IME_FLAG_NO_ENTER_ACTION: the app labelled the field Send but told the keyboard that
        // Enter means a line break here. Drawing Send would be a button that does nothing.
        val cluster = PhormiKeyboardEnterKeys.cluster("Send", false, true, true)
        assertFalse(cluster.hasBoth)
        assertEquals(PhormiKeyboardEnterKeys.KIND_NEWLINE, cluster.keys.single().kind)
    }

    @Test fun `both keys are paid for by the space bar, not by the rest of the row`() {
        val alone = PhormiKeyboardEnterKeys.cluster("Send", true, false, true)
        val shared = messageBox()
        val aloneOther = PhormiKeyboardEnterKeys.cluster("Done", true, false, false)
        val sharedOther = PhormiKeyboardEnterKeys.cluster("Done", true, true, false)

        // The space key gives up width...
        assertTrue(shared.spaceWeight < alone.spaceWeight)
        assertTrue(sharedOther.spaceWeight < aloneOther.spaceWeight)
        // ...but stays comfortably the widest key in the row, because it is the one you tap most.
        assertTrue("space must not become a stub", shared.spaceWeight >= 2.2f)
        assertTrue(sharedOther.spaceWeight >= 3.0f)

        // The second key costs the row less than a whole key's width, so the page keys, the
        // punctuation and the period keep the sizes the hand already knows.
        val cost = { cluster: PhormiKeyboardEnterKeys.Cluster ->
            cluster.spaceWeight.toDouble() + cluster.keys.sumOf { it.weight.toDouble() }
        }
        assertTrue("letters row gave up ${cost(shared) - cost(alone)}", cost(shared) - cost(alone) <= 0.61)
        assertTrue("other row gave up ${cost(sharedOther) - cost(aloneOther)}", cost(sharedOther) - cost(aloneOther) <= 0.61)

        // Nothing on the bottom row ends up narrower than a letter key. The letter rows above
        // hold ten keys each, so a weight of 1 in a row totalling ten is exactly a letter's
        // width; the letter page's bottom row also carries ?123 and =\< (1.25 each), a
        // punctuation key and a period (1 each), which is 4.5 weight units of its own.
        val letterRowTotal = 4.5f + cost(shared).toFloat()
        assertTrue("bottom row would crowd out a letter key: $letterRowTotal", letterRowTotal <= 10f)

        // And the line break is a real key, not a sliver: at least as wide as a letter key, on
        // either page. A literal, not the policy's own constant - a test that reads the number it
        // is checking would pass whatever the number became.
        assertTrue("line break too narrow on the letter page", shared.newline!!.weight >= 1f)
        assertTrue("line break too narrow on the other pages", sharedOther.newline!!.weight >= 1f)
        // The word key is at least as wide as the glyph key, because `Search` is six characters.
        assertTrue(shared.command!!.weight >= shared.newline!!.weight)
    }

    @Test fun `the other pages get both keys too, since they carry a backspace in the same row`() {
        val cluster = PhormiKeyboardEnterKeys.cluster("Search", true, true, false)
        assertTrue(cluster.hasBoth)
        assertEquals(PhormiKeyboardEnterKeys.SPACE_OTHER_PAGES_SHARED, cluster.spaceWeight)
        // A row that already holds a backspace key cannot afford the letter page's generosity.
        assertTrue(cluster.spaceWeight < PhormiKeyboardEnterKeys.SPACE_OTHER_PAGES)
        assertTrue(cluster.keys.sumOf { it.weight.toDouble() } <= 2.7)
    }

    @Test fun `one list names every function key on the keyboard, including the line break`() {
        listOf(
            PhormiKeyboardEnterKeys.NEWLINE_LABEL, "Space", "⌫", "?123", "=\\<", "ABC", "123",
            "Symbols", "Previous", "Enter", "Go", "Search", "Send", "Next", "Done"
        ).forEach { label ->
            assertTrue("$label is a function key, so it must be styled and lettered as one",
                PhormiKeyboardEnterKeys.isFunctionKey(label))
        }
        // Words are matched as words, in whatever case the app wrote them.
        assertTrue(PhormiKeyboardEnterKeys.isFunctionKey("send"))
        assertTrue(PhormiKeyboardEnterKeys.isFunctionKey("SEARCH"))
        // But a sentence is not a label, and no character key is a function key.
        assertFalse(PhormiKeyboardEnterKeys.isFunctionKey("Send it"))
        assertFalse(PhormiKeyboardEnterKeys.isFunctionKey("a"))
        assertFalse(PhormiKeyboardEnterKeys.isFunctionKey("A"))
        assertFalse(PhormiKeyboardEnterKeys.isFunctionKey("7"))
        assertFalse(PhormiKeyboardEnterKeys.isFunctionKey(","))
        assertFalse(PhormiKeyboardEnterKeys.isFunctionKey("@"))
        assertFalse(PhormiKeyboardEnterKeys.isFunctionKey(""))
    }

    @Test fun `the line break is lettered like a function key, not like a letter`() {
        // Two lists of special labels had drifted apart, and neither named the glyph: the line
        // break key was drawn as a letter and lettered larger than the backspace key beside it.
        val width = 34f
        val height = 52f
        val letter = PhormiKeyboardMetrics.keyTextSp("a", width, height, 1.0f)
        val newline = PhormiKeyboardMetrics.keyTextSp(PhormiKeyboardEnterKeys.NEWLINE_LABEL, width, height, 1.0f)
        val backspace = PhormiKeyboardMetrics.keyTextSp("⌫", width, height, 1.0f)
        val symbolPage = PhormiKeyboardMetrics.keyTextSp("=\\<", width, height, 1.0f)
        assertTrue("the glyph must fit like the other function keys", newline < letter)
        assertEquals("and match the backspace key it sits beside", backspace, newline, 0.001f)
        assertTrue(symbolPage < letter)
        // A word label still shrinks to fit, whatever the row width.
        assertTrue(PhormiKeyboardMetrics.keyTextSp("Search", width, height, 1.0f) <= newline)
    }
}
