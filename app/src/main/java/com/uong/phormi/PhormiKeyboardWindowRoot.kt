package com.uong.phormi

import android.content.Context
import android.widget.FrameLayout

/**
 * Root of the Phormi input view.
 *
 * `InputMethodService.setInputView()` always installs the returned view with
 * `MATCH_PARENT × WRAP_CONTENT`, whatever layout params the view carries. A keyboard built
 * from `0dp + weight` rows therefore collapses to the natural text height of its keys and
 * leaves whatever the IME window reserved below it empty — the "keyboard floats above a band"
 * look, and the uneven, cramped rows of the floating panel.
 *
 * This container pins its measured height to the height the IME window was sized to (read
 * lazily on every measure so inset/scale changes apply without rebuilding the tree), so the
 * weighted rows receive the space and the view and the window always agree.
 */
class PhormiKeyboardWindowRoot(context: Context, private val contentHeight: () -> Int) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val target = contentHeight().coerceAtLeast(suggestedMinimumHeight).coerceAtLeast(1)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(target, MeasureSpec.EXACTLY))
    }
}
