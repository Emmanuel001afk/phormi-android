package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

class PhormiKeyboardMetricsTest {
    @Test fun `base height adapts to landscape and tablet without using one fixed number`() {
        assertEquals(260, PhormiKeyboardMetrics.baseHeightDp(800, 400))
        assertEquals(340, PhormiKeyboardMetrics.baseHeightDp(800, 1280))
        assertEquals(320, PhormiKeyboardMetrics.baseHeightDp(390, 844))
    }

    @Test fun `window height respects scale and screen cap`() {
        val normal = PhormiKeyboardMetrics.windowHeightDp(390, 844, 1.0f, false)
        val large = PhormiKeyboardMetrics.windowHeightDp(390, 844, 1.4f, false)
        val compact = PhormiKeyboardMetrics.windowHeightDp(390, 844, 0.6f, false)
        assertTrue(normal in 220..692)
        assertTrue(large >= normal)
        assertTrue(compact <= normal)
        assertTrue(PhormiKeyboardMetrics.windowHeightDp(390, 400, 1.4f, false) <= 328)
    }

    @Test fun `lettering shrinks with narrow keys and grows with large text preference`() {
        val wide = PhormiKeyboardMetrics.keyTextSp("a", 34f, 52f, 1.0f)
        val narrow = PhormiKeyboardMetrics.keyTextSp("a", 18f, 52f, 1.0f)
        val accessible = PhormiKeyboardMetrics.keyTextSp("a", 34f, 52f, 1.25f)
        assertTrue(narrow < wide)
        assertTrue(accessible > wide)
        assertTrue(wide in 15f..22f)
        assertTrue(PhormiKeyboardMetrics.keyTextSp("Search", 34f, 52f, 1.0f) < wide)
    }

    @Test fun `floating height follows the narrower key width instead of the docked base`() {
        // A 411dp-wide phone with the default floating width (0.78) has ~27dp keys; four rows
        // (number row + three letter rows) at Gboard-like proportions plus the chrome give a card
        // that is clearly shorter than the old base+30dp (350dp), which produced tall narrow keys.
        val height = PhormiKeyboardMetrics.floatingHeightDp(411, 0.78f, 1.0f)
        val keyWidth = PhormiKeyboardMetrics.keyWidthDp(411 * 0.78f - 14f, 10)
        val keyHeight = PhormiKeyboardMetrics.keyHeightDp(height, 1.0f, PhormiKeyboardMetrics.FLOATING_ROWS, floating = true)
        assertTrue("floating card must be shorter than the docked base: $height", height < 320)
        assertTrue("floating card must keep room for its chrome: $height", height > PhormiKeyboardMetrics.STRIPS_DP)
        assertEquals(keyWidth * PhormiKeyboardMetrics.FLOATING_KEY_ASPECT, keyHeight, 0.5f)
        // Wider card → taller card, and the height preset still scales it.
        assertTrue(PhormiKeyboardMetrics.floatingHeightDp(411, 1.0f, 1.0f) > height)
        assertTrue(PhormiKeyboardMetrics.floatingHeightDp(411, 0.78f, 1.2f) > height)
        assertTrue(PhormiKeyboardMetrics.floatingHeightDp(411, 0.55f, 0.6f) >= PhormiKeyboardMetrics.FLOATING_MIN_HEIGHT_DP)
        // The persisted preset must reproduce a dragged card's height.
        val scale = PhormiKeyboardMetrics.floatingHeightScaleFor(411, 0.78f, height)
        assertEquals(height, PhormiKeyboardMetrics.floatingHeightDp(411, 0.78f, scale))
        assertTrue(scale in PhormiKeyboardMetrics.MIN_HEIGHT_SCALE..PhormiKeyboardMetrics.MAX_HEIGHT_SCALE)
        // Docked key rows ignore the floating-only handle strip.
        assertEquals(PhormiKeyboardMetrics.keyHeightDp(320, 1.0f), PhormiKeyboardMetrics.keyHeightDp(320, 1.0f, floating = false), 0f)
        assertTrue(PhormiKeyboardMetrics.keyHeightDp(320, 1.0f) > PhormiKeyboardMetrics.keyHeightDp(320, 1.0f, floating = true))
    }

    @Test fun `row geometry keeps long layouts inside the viewport`() {
        assertEquals(1, PhormiKeyboardMetrics.keyMarginHDp(12))
        assertEquals(2, PhormiKeyboardMetrics.keyMarginHDp(10))
        val width = PhormiKeyboardMetrics.keyWidthDp(360f, 12)
        assertTrue(width >= 12f)
        assertTrue(PhormiKeyboardMetrics.homeInsetDp(9, width) in 6f..22f)
        assertTrue(PhormiKeyboardMetrics.keyHeightDp(320, 1.0f) >= 32f)
    }
}
