package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiTabErrorPolicyTest {
    @Test fun `local error callbacks keep their failed address but later navigation is real`() {
        val failed = "https://example.com/missing"
        assertTrue(PhormiTabErrorPolicy.isErrorCallback(failed, "data:text/html;charset=utf-8;base64,YQ=="))
        assertTrue(PhormiTabErrorPolicy.isErrorCallback(failed, failed))
        assertTrue(PhormiTabErrorPolicy.isErrorCallback(failed, "about:blank"))
        assertFalse(PhormiTabErrorPolicy.isErrorCallback(null, "data:text/html,hello"))
        assertFalse(PhormiTabErrorPolicy.isErrorCallback(failed, "https://elsewhere.example/"))
    }

    @Test fun `arbitrary data pages stay distinct and do not expose their contents in cards`() {
        val data = "data:text/html;charset=utf-8;base64,SGVsbG8="
        assertEquals(data, PhormiTabOverview.navigationUrl(null, data, null))
        assertEquals("Local HTML page", PhormiTabOverview.displayTitle(data, data))
        assertEquals("Local HTML page", PhormiTabOverview.shortAddress(data))
        assertEquals("My page", PhormiTabOverview.displayTitle("My page", data))
        assertFalse(PhormiTabOverview.isNewTab(data))
    }
}
