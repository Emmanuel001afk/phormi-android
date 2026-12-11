package com.uong.phormi

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pure keyboard geometry/lettering rules. Keeps keys readable when width/height scale changes. */
object PhormiKeyboardMetrics {
    const val MIN_HEIGHT_SCALE = 0.60f
    const val MAX_HEIGHT_SCALE = 1.40f
    const val MIN_WIDTH_SCALE = 0.55f
    const val MAX_WIDTH_SCALE = 1.00f

    fun baseHeightDp(screenWidthDp: Int, screenHeightDp: Int): Int = when {
        screenHeightDp < 500 -> 260
        screenWidthDp >= 600 -> 340
        else -> 320
    }

    fun windowHeightDp(screenWidthDp: Int, screenHeightDp: Int, heightScale: Float, floating: Boolean): Int {
        val scale = heightScale.coerceIn(MIN_HEIGHT_SCALE, MAX_HEIGHT_SCALE)
        val base = baseHeightDp(screenWidthDp, screenHeightDp)
        val raw = (base * scale).roundToInt() + if (floating) 30 else 0
        val cap = max(240, (screenHeightDp * 0.82f).roundToInt())
        // Keep enough room for three readable key rows after the suggestion/toolbar strips,
        // without making Compact taller than the default window on short screens.
        return raw.coerceIn(220, cap)
    }

    // Vertical chrome above the key rows at scale 1: suggestion strip 36 + toolbar 38 + bottom row 48,
    // plus the floating-only drag handle strip and the root's own padding.
    const val STRIPS_DP = 36 + 38 + 48
    const val FLOATING_HANDLE_DP = 20
    const val PANEL_PADDING_DP = 8
    /** Key box proportions of a floating panel (height ÷ width), matched to Gboard's panel. */
    const val FLOATING_KEY_ASPECT = 1.3f
    const val FLOATING_MIN_HEIGHT_DP = 220
    /** Weighted key rows of a floating panel: a number row above the three letter rows, as in Gboard. */
    const val FLOATING_ROWS = 4

    /** The key rows of a floating panel, in dp at height scale 1. */
    fun floatingRowsDp(screenWidthDp: Int, widthScale: Float): Float {
        val contentWidth = (screenWidthDp * widthScale.coerceIn(MIN_WIDTH_SCALE, MAX_WIDTH_SCALE) - 14f).coerceAtLeast(120f)
        return keyWidthDp(contentWidth, 10) * FLOATING_KEY_ASPECT * FLOATING_ROWS
    }

    /**
     * Height of the floating panel. The docked keyboard is full width, so its height is a fixed
     * base (320dp) scaled by the preset. A floating panel is narrower, and keeping the docked
     * base height there produced tall narrow keys; its height therefore follows the key width
     * (the chrome rows plus [FLOATING_ROWS] rows at Gboard-like proportions), scaled by the same preset.
     */
    fun floatingHeightDp(screenWidthDp: Int, widthScale: Float, heightScale: Float): Int {
        val scale = heightScale.coerceIn(MIN_HEIGHT_SCALE, MAX_HEIGHT_SCALE)
        val raw = (STRIPS_DP + FLOATING_HANDLE_DP + PANEL_PADDING_DP + floatingRowsDp(screenWidthDp, widthScale)) * scale
        return raw.roundToInt().coerceAtLeast(FLOATING_MIN_HEIGHT_DP)
    }

    /** Inverse of [floatingHeightDp]: the height preset that reproduces [heightDp] for a width. */
    fun floatingHeightScaleFor(screenWidthDp: Int, widthScale: Float, heightDp: Int): Float {
        val unit = STRIPS_DP + FLOATING_HANDLE_DP + PANEL_PADDING_DP + floatingRowsDp(screenWidthDp, widthScale)
        return (heightDp.toFloat() / unit).coerceIn(MIN_HEIGHT_SCALE, MAX_HEIGHT_SCALE)
    }

    fun keyMarginHDp(rowKeys: Int): Int = if (rowKeys >= 11) 1 else 2
    fun homeInsetDp(rowKeys: Int, keyWidthDp: Float): Float =
        if (rowKeys <= 1) 0f else (keyWidthDp * 0.5f).coerceIn(6f, 22f)

    fun keyWidthDp(contentWidthDp: Float, rowKeys: Int): Float {
        val keys = rowKeys.coerceAtLeast(1)
        val margin = keyMarginHDp(keys) * 2 * keys
        return ((contentWidthDp - margin) / keys).coerceAtLeast(12f)
    }

    fun keyHeightDp(windowHeightDp: Int, heightScale: Float, rowCount: Int = 3, floating: Boolean = false): Float {
        val scale = heightScale.coerceIn(MIN_HEIGHT_SCALE, MAX_HEIGHT_SCALE)
        // Chrome above the key rows (see [STRIPS_DP], plus the floating handle strip) and the root padding.
        val chrome = STRIPS_DP + if (floating) FLOATING_HANDLE_DP else 0
        return ((windowHeightDp - chrome * scale - PANEL_PADDING_DP * scale) / rowCount.coerceAtLeast(1)).coerceAtLeast(32f)
    }

    /** Lettering follows the smaller of key width/height, then clamps to a readable range. */
    fun keyTextSp(label: String, keyWidthDp: Float, keyHeightDp: Float, fontScale: Float): Float {
        val codePoints = label.codePointCount(0, label.length)
        // The same list the keyboard styles from. Two copies had drifted, and the cost was
        // visible on one key: `↵` was in neither list, so the line break was lettered like a
        // letter - larger than the backspace key beside it - and drawn like one. `=\<`, `123`
        // and `Previous` were in one list and not the other, which changed nothing today only
        // because a three-character label lands in the same branch either way.
        val special = PhormiKeyboardEnterKeys.isFunctionKey(label)
        val base = when {
            codePoints == 1 && !special -> min(keyHeightDp * 0.42f, keyWidthDp * 0.58f).coerceIn(15f, 22f)
            label == "Space" -> min(keyHeightDp * 0.30f, 13f).coerceIn(11f, 13f)
            label.length > 5 -> min(keyHeightDp * 0.26f, 11f).coerceIn(9f, 11f)
            label.length > 3 -> min(keyHeightDp * 0.28f, 12f).coerceIn(10f, 12f)
            else -> min(keyHeightDp * 0.32f, 14f).coerceIn(11f, 14f)
        }
        val accessibility = fontScale.coerceIn(0.9f, 1.25f)
        return (base * accessibility).coerceIn(9f, 24f)
    }
}
