package com.uong.phormi

import org.junit.Assert.assertEquals
import org.junit.Test

class PhormiKeyboardGeometryTest {
    @Test fun dockedInsetTakesTheStrongestReading() {
        assertEquals(16, PhormiKeyboardGeometry.dockedInsetPx(0, 0, 0, 0, 16, 360))
        assertEquals(144, PhormiKeyboardGeometry.dockedInsetPx(144, 0, 0, 0, 16, 360))
        assertEquals(144, PhormiKeyboardGeometry.dockedInsetPx(0, 144, 0, 0, 16, 360))
        assertEquals(144, PhormiKeyboardGeometry.dockedInsetPx(0, 0, 144, 0, 16, 360))
        assertEquals(144, PhormiKeyboardGeometry.dockedInsetPx(0, 0, 0, 144, 16, 360))
        assertEquals(144, PhormiKeyboardGeometry.dockedInsetPx(96, 144, 48, 0, 16, 360))
    }

    @Test fun dockedInsetFallsBackToTheFloorWhenEveryChannelIsSilent() {
        assertEquals(48, PhormiKeyboardGeometry.dockedInsetPx(0, 0, 0, 0, 48, 360))
        assertEquals(144, PhormiKeyboardGeometry.dockedInsetPx(0, 0, 0, 0, 144, 360))
    }

    @Test fun dockedInsetIsCappedSoABadProbeCannotEatTheScreen() {
        assertEquals(360, PhormiKeyboardGeometry.dockedInsetPx(0, 9999, 0, 0, 16, 360))
        assertEquals(48, PhormiKeyboardGeometry.dockedInsetPx(0, 0, 0, 0, 48, 48))
    }

    @Test fun floatingOffsetsStayInsideTheTrack() {
        assertEquals(-0.9f, PhormiKeyboardGeometry.clampOffsetX(-3f), 0f)
        assertEquals(0.9f, PhormiKeyboardGeometry.clampOffsetX(3f), 0f)
        assertEquals(0f, PhormiKeyboardGeometry.clampOffsetY(-1f), 0f)
        assertEquals(1f, PhormiKeyboardGeometry.clampOffsetY(2f), 0f)
    }

    @Test fun draggedPanelKeepsItsShadowMarginOnScreen() {
        val placed = PhormiKeyboardGeometry.windowForPanel(1080, 2340, -50, 2300, 900, 400, 30)
        assertEquals(0, placed.window[0])
        assertEquals(30, placed.panel[0])
        assertEquals(2340 - 460, placed.window[1])
        assertEquals(900, placed.panel[2])
        assertEquals(400, placed.panel[3])
    }

    @Test fun persistedOffsetsRoundTripThePanelPosition() {
        val (x, y) = PhormiKeyboardGeometry.offsetsFor(1080, 2340, 120, 900, 800, 500, 30)
        val back = PhormiKeyboardGeometry.floating(1080, 2340, 800, 500, 30, x, y)
        assertEquals(120, back.panel[0])
        assertEquals(900, back.panel[1])
    }
}
