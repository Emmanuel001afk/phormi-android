package com.uong.phormi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Gboard-style frame for the floating keyboard.
 *
 * The panel itself is a rounded, elevated card (see `PhormiKeyboardServiceV2.floatingRoot`).
 * This overlay sits on top of it and only intercepts the four corner zones, which resize the
 * panel; everything else — every key, the toolbar and the suggestion strip — stays live typing
 * surface. The slim handle strip above the toolbar moves the panel through [beginMove] /
 * [moveTo] / [endMove].
 *
 * Nothing is drawn while the panel rests (no outline, no handles). While a move/resize gesture
 * is active a thin accent outline and the corner handles appear, exactly like Gboard.
 *
 * Every change is applied straight to the IME window via [onLiveRect] (no view rebuilds
 * mid-gesture) and committed once when the finger lifts via [onCommit], which persists the
 * geometry and re-renders the keys once for the new size.
 */
class PhormiKeyboardResizeOverlay(
    context: Context,
    /** Current panel rect as [x, y, width, height] in screen pixels. */
    private val startRect: () -> IntArray,
    private val onLiveRect: (x: Int, y: Int, width: Int, height: Int) -> Unit,
    private val onCommit: () -> Unit,
    /** Transparent margin the IME window keeps around the panel (for the shadow), in px. */
    private val edgeInset: () -> Int = { 0 }
) : View(context) {

    private enum class Handle { NONE, MOVE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = PhormiUiColors.accent(context)
        alpha = 220
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = PhormiUiColors.accent(context)
        alpha = 235
    }
    private var handle = Handle.NONE
    private var startRawX = 0f
    private var startRawY = 0f
    private var rectX = 0
    private var rectY = 0
    private var rectW = 0
    private var rectH = 0

    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    // Compact on purpose: the bottom corners sit over the "?123"/"Enter" keys, and every dp of
    // radius is key surface that no longer types. 14dp still leaves an easy target for a thumb.
    private val cornerRadius get() = dp(14f)

    val gestureActive: Boolean get() = handle != Handle.NONE

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (handle == Handle.NONE) return
        val inset = dp(1f)
        canvas.drawRoundRect(RectF(inset, inset, width - inset, height - inset), dp(22f), dp(22f), outlinePaint)
        // Corner resize handles, shown only for the duration of the gesture. The card clips to its
        // 22dp rounded outline, so the dots sit far enough in to stay inside the arc.
        val dotInset = dp(10f)
        val r = dp(4f)
        canvas.drawCircle(dotInset, dotInset, r, handlePaint)
        canvas.drawCircle(width - dotInset, dotInset, r, handlePaint)
        canvas.drawCircle(dotInset, height - dotInset, r, handlePaint)
        canvas.drawCircle(width - dotInset, height - dotInset, r, handlePaint)
    }

    /** Start a move gesture from an external drag surface (the handle strip). */
    fun beginMove(rawX: Float, rawY: Float) {
        val start = startRect()
        rectX = start.getOrElse(0) { 0 }
        rectY = start.getOrElse(1) { 0 }
        rectW = start.getOrElse(2) { width }
        rectH = start.getOrElse(3) { height }
        startRawX = rawX
        startRawY = rawY
        handle = Handle.MOVE
        invalidate()
    }

    /** Continue a gesture started with [beginMove]. */
    fun moveTo(rawX: Float, rawY: Float) {
        if (handle != Handle.MOVE) return
        applyDrag(rawX - startRawX, rawY - startRawY)
    }

    /** Finish a gesture started with [beginMove]. */
    fun endMove() {
        if (handle == Handle.NONE) return
        onCommit()
        handle = Handle.NONE
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                handle = pickHandle(event.x, event.y)
                if (handle == Handle.NONE) return false
                startRawX = event.rawX
                startRawY = event.rawY
                val start = startRect()
                rectX = start.getOrElse(0) { 0 }
                rectY = start.getOrElse(1) { 0 }
                rectW = start.getOrElse(2) { width }
                rectH = start.getOrElse(3) { height }
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (handle == Handle.NONE) return false
                applyDrag(event.rawX - startRawX, event.rawY - startRawY)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (handle == Handle.NONE) return false
                onCommit()
                handle = Handle.NONE
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                return true
            }
        }
        return false
    }

    private fun applyDrag(dx: Float, dy: Float) {
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val density = resources.displayMetrics.density
        val screenHeightDp = (screenH / density).toInt().coerceAtLeast(240)
        val screenWidthDp = (screenW / density).toInt().coerceAtLeast(240)
        // Same floors the persisted geometry uses (see PhormiKeyboardMetrics.floatingHeightDp):
        // the shared base height at the minimum preset, never below the floating panel's own
        // minimum so four key rows always fit.
        val baseFloor = (PhormiKeyboardMetrics.baseHeightDp(screenWidthDp, screenHeightDp) *
            PhormiKeyboardMetrics.MIN_HEIGHT_SCALE * density).toInt()
        val minHeight = max(dp(PhormiKeyboardMetrics.FLOATING_MIN_HEIGHT_DP), baseFloor)
        val minWidth = dp(220)
        // The IME window is the panel plus the shadow margin on every side; the panel must
        // therefore stay that far away from the screen edges for the window to remain on screen.
        val inset = edgeInset()
        var x = rectX
        var y = rectY
        var w = rectW
        var h = rectH
        when (handle) {
            Handle.MOVE -> { x += dx.toInt(); y += dy.toInt() }
            Handle.TOP_LEFT -> { x += dx.toInt(); w -= dx.toInt(); y += dy.toInt(); h -= dy.toInt() }
            Handle.TOP_RIGHT -> { w += dx.toInt(); y += dy.toInt(); h -= dy.toInt() }
            Handle.BOTTOM_LEFT -> { x += dx.toInt(); w -= dx.toInt(); h += dy.toInt() }
            Handle.BOTTOM_RIGHT -> { w += dx.toInt(); h += dy.toInt() }
            Handle.NONE -> return
        }
        w = w.coerceIn(minWidth, max(screenW - 2 * inset, minWidth))
        h = h.coerceIn(minHeight, max(screenH - 2 * inset, minHeight))
        x = x.coerceIn(inset, max(screenW - w - inset, inset))
        y = y.coerceIn(inset, max(screenH - h - inset, inset))
        onLiveRect(x, y, w, h)
        invalidate()
    }

    private fun pickHandle(x: Float, y: Float): Handle {
        val corner = cornerRadius
        if (distance(x, y, 0f, 0f) <= corner) return Handle.TOP_LEFT
        if (distance(x, y, width.toFloat(), 0f) <= corner) return Handle.TOP_RIGHT
        if (distance(x, y, 0f, height.toFloat()) <= corner) return Handle.BOTTOM_LEFT
        if (distance(x, y, width.toFloat(), height.toFloat()) <= corner) return Handle.BOTTOM_RIGHT
        return Handle.NONE
    }

    private fun distance(x1: Float, y1: Float, x2: Float, y2: Float): Float = sqrt((x1 - x2) * (x1 - x2) + (y1 - y2) * (y1 - y2))

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt().coerceAtLeast(1)
}
