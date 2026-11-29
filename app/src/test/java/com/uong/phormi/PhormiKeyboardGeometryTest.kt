package com.uong.phormi

import org.junit.Assert.*
import org.junit.Test

/** Window/card geometry of the floating keyboard; pure math, no Android framework needed. */
class PhormiKeyboardGeometryTest {
    private val screenW = 1080
    private val screenH = 2280
    private val margin = 26 // ~10dp at 2.625x
    private val panelW = 842
    private val panelH = 700

    @Test fun `default offsets centre the card horizontally and rest it on the bottom edge`() {
        val placement = PhormiKeyboardGeometry.floating(screenW, screenH, panelW, panelH, margin, 0f, 0f)
        val window = placement.window
        val panel = placement.panel
        assertEquals(panelW + 2 * margin, window[2])
        assertEquals(panelH + 2 * margin, window[3])
        assertEquals((screenW - window[2]) / 2f, window[0].toFloat(), 1f)
        assertEquals(screenH - window[3], window[1])
        // The card sits inside the window by exactly the shadow margin.
        assertEquals(window[0] + margin, panel[0])
        assertEquals(window[1] + margin, panel[1])
        assertEquals(panelW, panel[2])
        assertEquals(panelH, panel[3])
    }

    @Test fun `extreme offsets hug the screen edges without leaving it`() {
        val topLeft = PhormiKeyboardGeometry.floating(screenW, screenH, panelW, panelH, margin, -0.9f, 1f)
        assertEquals(0, topLeft.window[0])
        assertEquals(0, topLeft.window[1])
        val bottomRight = PhormiKeyboardGeometry.floating(screenW, screenH, panelW, panelH, margin, 0.9f, 0f)
        assertEquals(screenW - bottomRight.window[2], bottomRight.window[0])
        assertEquals(screenH - bottomRight.window[3], bottomRight.window[1])
        // Out-of-range values are treated like the nearest extreme.
        assertEquals(topLeft.window[0], PhormiKeyboardGeometry.floating(screenW, screenH, panelW, panelH, margin, -5f, 1f).window[0])
        assertEquals(0.9f, PhormiKeyboardGeometry.clampOffsetX(3f), 0f)
        assertEquals(0f, PhormiKeyboardGeometry.clampOffsetY(-1f), 0f)
    }

    @Test fun `a persisted offset reproduces the released card position`() {
        for (x in listOf(-0.9f, -0.45f, 0f, 0.3f, 0.9f)) for (y in listOf(0f, 0.25f, 0.7f, 1f)) {
            val placed = PhormiKeyboardGeometry.floating(screenW, screenH, panelW, panelH, margin, x, y)
            val (ox, oy) = PhormiKeyboardGeometry.offsetsFor(screenW, screenH, placed.panel[0], placed.panel[1], placed.panel[2], placed.panel[3], margin)
            assertEquals("offsetX round trip for $x", x, ox, 0.01f)
            assertEquals("offsetY round trip for $y", y, oy, 0.005f)
        }
    }

    @Test fun `dragging keeps the window on screen`() {
        val dragged = PhormiKeyboardGeometry.windowForPanel(screenW, screenH, -400, -400, panelW, panelH, margin)
        assertEquals(0, dragged.window[0])
        assertEquals(0, dragged.window[1])
        assertEquals(margin, dragged.panel[0])
        assertEquals(margin, dragged.panel[1])
        val far = PhormiKeyboardGeometry.windowForPanel(screenW, screenH, screenW * 2, screenH * 2, panelW, panelH, margin)
        assertEquals(screenW - far.window[2], far.window[0])
        assertEquals(screenH - far.window[3], far.window[1])
    }

    @Test fun `oversized cards are clamped to leave the shadow margin`() {
        val fitted = PhormiKeyboardGeometry.fitPanel(screenW, screenW, margin, 220 * 2)
        assertEquals(screenW - 2 * margin, fitted)
        val tiny = PhormiKeyboardGeometry.fitPanel(10, screenW, margin, 300)
        assertEquals(300, tiny)
        val huge = PhormiKeyboardGeometry.floating(screenW, screenH, screenW * 2, screenH * 2, margin, 0f, 0f)
        assertTrue(huge.window[0] >= 0 && huge.window[1] >= 0)
        assertEquals(huge.window[2] - 2 * margin, huge.panel[2])
    }

    @Test fun `width scale maps a dragged card back into the preference range`() {
        val available = screenW
        assertEquals(0.78f, PhormiKeyboardGeometry.widthScaleFor(842, available, 0.55f, 1.0f), 0.001f)
        assertEquals(1.0f, PhormiKeyboardGeometry.widthScaleFor(screenW * 2, available, 0.55f, 1.0f), 0f)
        assertEquals(0.55f, PhormiKeyboardGeometry.widthScaleFor(10, available, 0.55f, 1.0f), 0f)
        assertEquals(0.55f, PhormiKeyboardGeometry.widthScaleFor(10, 0, 0.55f, 1.0f), 0f)
    }
}
