package com.uong.phormi

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure geometry for the IME window, in pixels. The service converts dp → px before calling in,
 * which keeps this object free of Android types so it can be unit tested.
 *
 * Rectangles are `[left, top, width, height]` in screen pixels.
 *
 * **Docked**: the window is `gravity = BOTTOM`, `x = y = 0`, width = `available × widthScale`
 * (centred), height = keyboard content + the navigation-zone inset it extends behind.
 *
 * **Floating**: the window is `gravity = TOP|START` at an explicit position. The window is the
 * panel grown by a transparent margin on every side so the panel's drop shadow has room to
 * render inside the translucent IME window. Only the panel rect is touchable
 * (see `onComputeInsets`); the margin passes touches through to the app underneath.
 */
object PhormiKeyboardGeometry {
    /** Resolved floating placement. [window] is the IME window, [panel] the visible card. */
    data class Floating(val window: IntArray, val panel: IntArray) {
        override fun equals(other: Any?): Boolean = other is Floating && window.contentEquals(other.window) && panel.contentEquals(other.panel)
        override fun hashCode(): Int = 31 * window.contentHashCode() + panel.contentHashCode()
    }

    /**
     * Horizontal placement of a floating panel, persisted across sessions:
     * -0.9 hugs the left screen edge, 0 is centred, 0.9 hugs the right edge.
     */
    fun clampOffsetX(value: Float): Float = value.coerceIn(-0.9f, 0.9f)

    /**
     * Vertical placement of a floating panel: 0 rests on the bottom edge, 1 is pinned to the top.
     */
    fun clampOffsetY(value: Float): Float = value.coerceIn(0f, 1f)

    /** Clamp a desired panel size so it is never below [floor] and still leaves [margin] per side. */
    fun fitPanel(panelPx: Int, screenPx: Int, margin: Int, floor: Int): Int =
        panelPx.coerceIn(floor, max(screenPx - 2 * margin, 1))

    /**
     * Resolve the floating window and panel for the stored offsets.
     *
     * [panelW]/[panelH] are the desired panel sizes; both are clamped so the window (panel plus
     * margin) stays on screen. The panel is inset by [margin] inside the window on every side.
     */
    fun floating(screenW: Int, screenH: Int, panelW: Int, panelH: Int, margin: Int, offsetX: Float, offsetY: Float): Floating {
        val x = clampOffsetX(offsetX)
        val y = clampOffsetY(offsetY)
        val w = min(panelW, screenW - 2 * margin).coerceAtLeast(1)
        val h = min(panelH, screenH - 2 * margin).coerceAtLeast(1)
        val winW = w + 2 * margin
        val winH = h + 2 * margin
        val usableW = max(screenW - winW, 0)
        val usableH = max(screenH - winH, 0)
        // Same mapping the docked→floating toggle and the drag commit use, so a persisted
        // offset lands exactly where the panel was released.
        val left = (((x + 0.9f) / 1.8f) * usableW).roundToInt().coerceIn(0, usableW)
        val top = ((1f - y) * usableH).roundToInt().coerceIn(0, usableH)
        return Floating(intArrayOf(left, top, winW, winH), intArrayOf(left + margin, top + margin, w, h))
    }

    /**
     * Window rect for a panel the user dragged to [left, top, w, h], kept fully on screen.
     * Returns the window rect and the panel rect it actually yields.
     */
    fun windowForPanel(screenW: Int, screenH: Int, left: Int, top: Int, w: Int, h: Int, margin: Int): Floating {
        val pw = min(w, screenW - 2 * margin).coerceAtLeast(1)
        val ph = min(h, screenH - 2 * margin).coerceAtLeast(1)
        val winW = pw + 2 * margin
        val winH = ph + 2 * margin
        val winLeft = (left - margin).coerceIn(0, max(screenW - winW, 0))
        val winTop = (top - margin).coerceIn(0, max(screenH - winH, 0))
        return Floating(intArrayOf(winLeft, winTop, winW, winH), intArrayOf(winLeft + margin, winTop + margin, pw, ph))
    }

    /**
     * Offsets to persist for a panel at [left, top, w, h]: the inverse of [floating], computed
     * from the window position the panel implies so the two never drift apart.
     */
    fun offsetsFor(screenW: Int, screenH: Int, left: Int, top: Int, w: Int, h: Int, margin: Int): Pair<Float, Float> {
        val placed = windowForPanel(screenW, screenH, left, top, w, h, margin).window
        val usableW = max(screenW - placed[2], 0).coerceAtLeast(1)
        val usableH = max(screenH - placed[3], 0).coerceAtLeast(1)
        val x = (placed[0].toFloat() / usableW) * 1.8f - 0.9f
        val y = 1f - placed[1].toFloat() / usableH
        return clampOffsetX(x) to clampOffsetY(y)
    }

    /** Scale a dragged panel width back into the persisted width-scale range. */
    fun widthScaleFor(panelW: Int, availableW: Int, min: Float, max: Float): Float =
        if (availableW <= 0) min else (panelW.toFloat() / availableW).coerceIn(min, max)

    /**
     * The screen-space intersection of a window and the bottom system-navigation zone.
     * System resources describe a whole display's bar, not an inset that every window
     * necessarily overlaps. Counting the whole bar again when Android already placed the
     * IME above it creates a second blank band below the keys.
     */
    fun bottomZoneOverlapPx(windowBottom: Int, screenBottom: Int, zoneHeight: Int): Int {
        if (screenBottom <= 0 || windowBottom <= 0 || zoneHeight <= 0) return 0
        val zone = zoneHeight.coerceAtMost(screenBottom)
        return (windowBottom.coerceAtMost(screenBottom) - (screenBottom - zone)).coerceIn(0, zone)
    }

    /** Visible display frames are in screen coordinates, not window-local coordinates. */
    fun visibleFrameOverlapPx(windowBottom: Int, visibleBottom: Int): Int =
        if (windowBottom <= 0 || visibleBottom <= 0) 0 else (windowBottom - visibleBottom).coerceAtLeast(0)

    /**
     * How far the docked window reaches behind the bottom system zone, from four independent
     * probes, strongest first:
     * - [fromInsets]: what the OS dispatched to the IME window (0 when it dispatches nothing);
     * - [probe]: the part of our own window the system hides below the visible display frame;
     * - [metrics]: the physical display edge minus the height the app configuration is given —
     *   the navigation zone as every app window sees it, even on OEMs whose IME container
     *   swallows insets, visible frames and the `navigation_bar_height` dimen alike;
     * - [resource]: the `navigation_bar_height` dimen, 0 on gesture navigation;
     * - [floor]: a last resort so the lowest row always keeps some clearance — callers raise it
     *   to a standard bar height when the window provably sits at the physical bottom edge.
     * A zero from any single source is "no information", never "there is no navigation bar",
     * so the maximum is the only safe combination.
     */
    fun dockedInsetPx(fromInsets: Int, probe: Int, metrics: Int, resource: Int, floor: Int, cap: Int): Int =
        maxOf(fromInsets, probe, metrics, resource, floor).coerceAtMost(cap)
}
