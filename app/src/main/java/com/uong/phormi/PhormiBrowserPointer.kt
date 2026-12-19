package com.uong.phormi

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.WebView
import java.lang.ref.WeakReference

/**
 * A deliberately in-process page pointer. It never uses an accessibility service, a system
 * overlay, or cross-app input injection. The activity supplies the active visible WebView;
 * all events and coordinates are confined to that exact view and invalidated on lifecycle changes.
 */
class PhormiBrowserPointer(private val activePage: () -> WebView?) {
    private val main = Handler(Looper.getMainLooper())
    private var target: WeakReference<WebView>? = null
    private var icon: PointerDrawable? = null
    private var x = 0f
    private var y = 0f
    private var downAt = 0L
    private var pressed = false
    private var delayedRelease: Runnable? = null

    private class PointerDrawable(private val size: Int) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = size / 11f; strokeJoin = Paint.Join.ROUND }
        private val path = Path().apply {
            moveTo(0f, 0f); lineTo(size * .12f, size * .80f); lineTo(size * .34f, size * .59f)
            lineTo(size * .49f, size * .95f); lineTo(size * .65f, size * .87f)
            lineTo(size * .49f, size * .53f); lineTo(size * .79f, size * .50f); close()
        }
        override fun draw(canvas: Canvas) {
            canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            canvas.drawPath(path, fill); canvas.drawPath(path, outline); canvas.restore()
        }
        override fun setAlpha(alpha: Int) { fill.alpha = alpha; outline.alpha = alpha }
        override fun setColorFilter(filter: android.graphics.ColorFilter?) { fill.colorFilter = filter; outline.colorFilter = filter }
        @Deprecated("Deprecated in Android") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private fun visibleBounds(view: WebView): Rect? {
        if (!view.isAttachedToWindow || !view.isShown || view.width <= 0 || view.height <= 0) return null
        val local = Rect()
        if (!view.getLocalVisibleRect(local)) return null
        val frame = Rect()
        view.getWindowVisibleDisplayFrame(frame)
        val position = IntArray(2)
        view.getLocationOnScreen(position)
        frame.offset(-position[0], -position[1])
        if (!local.intersect(frame) || local.width() <= 0 || local.height() <= 0) return null
        return local
    }

    fun show(): Boolean {
        hide()
        val view = activePage() ?: return false
        val bounds = visibleBounds(view) ?: return false
        target = WeakReference(view)
        val size = (24 * view.resources.displayMetrics.density).toInt().coerceAtLeast(16)
        icon = PointerDrawable(size).also { view.overlay.add(it) }
        x = bounds.exactCenterX(); y = bounds.exactCenterY()
        updateIcon(view, bounds)
        return true
    }

    private fun liveView(): WebView? {
        val view = target?.get() ?: return null
        if (activePage() !== view || visibleBounds(view) == null) { hide(); return null }
        return view
    }

    private fun updateIcon(view: WebView, bounds: Rect) {
        x = x.coerceIn(bounds.left.toFloat(), (bounds.right - 1).toFloat())
        y = y.coerceIn(bounds.top.toFloat(), (bounds.bottom - 1).toFloat())
        val size = (24 * view.resources.displayMetrics.density).toInt().coerceAtLeast(16)
        icon?.setBounds(x.toInt(), y.toInt(), x.toInt() + size, y.toInt() + size)
        view.invalidate()
    }

    fun move(dx: Float, dy: Float): Boolean {
        val view = liveView() ?: return false
        val bounds = visibleBounds(view) ?: return false
        x += dx; y += dy
        updateIcon(view, bounds)
        if (pressed) send(view, MotionEvent.ACTION_MOVE)
        return true
    }

    private fun send(view: WebView, action: Int) {
        val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    fun click(): Boolean {
        val view = liveView() ?: return false
        if (pressed) return false
        downAt = SystemClock.uptimeMillis(); send(view, MotionEvent.ACTION_DOWN)
        // A DOWN may synchronously change the active editor/page. Never send UP to another page.
        if (target?.get() === view && activePage() === view && view.isShown) send(view, MotionEvent.ACTION_UP)
        else send(view, MotionEvent.ACTION_CANCEL)
        return true
    }

    fun beginDrag(): Boolean {
        val view = liveView() ?: return false
        if (pressed) return false
        downAt = SystemClock.uptimeMillis(); pressed = true
        send(view, MotionEvent.ACTION_DOWN)
        return pressed && target?.get() === view && activePage() === view
    }

    fun endDrag(): Boolean {
        val view = liveView() ?: return false
        if (!pressed) return false
        pressed = false; send(view, MotionEvent.ACTION_UP)
        return true
    }

    fun longClick(): Boolean {
        if (!beginDrag()) return false
        delayedRelease = Runnable { delayedRelease = null; endDrag() }.also {
            main.postDelayed(it, ViewConfiguration.getLongPressTimeout().toLong() + 120L)
        }
        return true
    }

    /** Scroll using a bounded touch swipe, not JavaScript or global input injection. */
    fun scroll(dy: Float): Boolean {
        val view = liveView() ?: return false
        if (pressed) return false
        val bounds = visibleBounds(view) ?: return false
        val savedX = x; val savedY = y
        x = bounds.exactCenterX(); y = bounds.exactCenterY()
        downAt = SystemClock.uptimeMillis(); send(view, MotionEvent.ACTION_DOWN)
        if (target?.get() !== view || activePage() !== view || !view.isShown) {
            send(view, MotionEvent.ACTION_CANCEL); return false
        }
        y = (y - dy).coerceIn(bounds.top.toFloat(), (bounds.bottom - 1).toFloat())
        send(view, MotionEvent.ACTION_MOVE); send(view, MotionEvent.ACTION_UP)
        x = savedX; y = savedY; updateIcon(view, bounds)
        return true
    }

    fun hide() {
        delayedRelease?.let(main::removeCallbacks); delayedRelease = null
        val view = target?.get()
        if (view != null && pressed) send(view, MotionEvent.ACTION_CANCEL)
        pressed = false
        icon?.let { drawable -> view?.overlay?.remove(drawable) }
        icon = null; target = null
    }
}

/** Main-thread-only weak bridge; a different app or a paused activity cannot receive input. */
object PhormiBrowserPointerBridge {
    private var owner: WeakReference<MainActivity>? = null
    fun attach(activity: MainActivity) { owner = WeakReference(activity) }
    fun detach(activity: MainActivity) {
        if (owner?.get() === activity) { activity.hideKeyboardPagePointer(); owner = null }
    }
    private fun browser(editorPackage: String?): MainActivity? =
        owner?.get()?.takeIf { editorPackage == it.packageName && !it.isFinishing && !it.isDestroyed }
    fun show(editorPackage: String?): Boolean = browser(editorPackage)?.showKeyboardPagePointer() == true
    fun move(editorPackage: String?, dx: Float, dy: Float): Boolean = browser(editorPackage)?.moveKeyboardPagePointer(dx, dy) == true
    fun click(editorPackage: String?): Boolean = browser(editorPackage)?.clickKeyboardPagePointer() == true
    fun drag(editorPackage: String?, start: Boolean): Boolean = browser(editorPackage)?.dragKeyboardPagePointer(start) == true
    fun longClick(editorPackage: String?): Boolean = browser(editorPackage)?.longClickKeyboardPagePointer() == true
    fun scroll(editorPackage: String?, dy: Float): Boolean = browser(editorPackage)?.scrollKeyboardPagePointer(dy) == true
    fun hide() { owner?.get()?.hideKeyboardPagePointer() }
}
