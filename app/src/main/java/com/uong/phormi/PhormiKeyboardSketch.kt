package com.uong.phormi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View

/**
 * Freehand sketch pad for the IME: signatures, doodles, arrows, "draw what you mean".
 * Strokes are kept as paths so undo is one list removal and the export re-renders them
 * crisply onto signature paper (white sheet) at the view's current size.
 */
class PhormiKeyboardSketch(context: Context) : View(context) {
    private data class Stroke(val color: Int, val widthPx: Float, val path: Path)

    private val strokes = mutableListOf<Stroke>()
    private var live: Path? = null
    var penColor: Int = COLOR_BLACK
    var penWidthPx: Float = 6f
    private val paint = Paint().apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        isAntiAlias = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> live = Path().apply { moveTo(event.x, event.y) }
            MotionEvent.ACTION_MOVE -> live?.let { it.lineTo(event.x, event.y); invalidate() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                live?.let { strokes.add(Stroke(penColor, penWidthPx, it)) }
                live = null
                invalidate()
            }
        }
        return true
    }

    fun undo() {
        if (live != null) live = null else if (strokes.isNotEmpty()) strokes.removeAt(strokes.size - 1)
        invalidate()
    }

    fun clear() {
        strokes.clear()
        live = null
        invalidate()
    }

    fun isEmpty(): Boolean = strokes.isEmpty() && live == null

    private fun drawStrokes(canvas: Canvas) {
        for (stroke in strokes) {
            paint.color = stroke.color
            paint.strokeWidth = stroke.widthPx
            canvas.drawPath(stroke.path, paint)
        }
        live?.let {
            paint.color = penColor
            paint.strokeWidth = penWidthPx
            canvas.drawPath(it, paint)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawStrokes(canvas)
    }

    /** The drawing on signature paper: a white sheet carrying the strokes as drawn. */
    fun export(): Bitmap? {
        if (isEmpty() || width <= 0 || height <= 0) return null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(COLOR_PAPER)
        drawStrokes(canvas)
        return bitmap
    }

    companion object {
        const val COLOR_PAPER = 0xFFF8F9FB.toInt()
        const val COLOR_BLACK = 0xFF141B22.toInt()
        /** Dark inks that stay readable on the paper sheet and on white documents. */
        val PENS = listOf(COLOR_BLACK, 0xFF1D4ED8.toInt(), 0xFFB91C1C.toInt(), 0xFF047857.toInt())
    }
}
