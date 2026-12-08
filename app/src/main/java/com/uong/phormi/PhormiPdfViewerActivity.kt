package com.uong.phormi

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class PhormiPdfViewerActivity : AppCompatActivity() {
    private var descriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var scrollView: android.widget.ScrollView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(PhormiUiColors.background(this@PhormiPdfViewerActivity))
        }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 8, 12, 8)
            setBackgroundColor(PhormiUiColors.surface(this@PhormiPdfViewerActivity))
        }
        val title = TextView(this).apply {
            text = intent.getStringExtra("title").orEmpty().ifBlank { "PDF" }
            setTextColor(PhormiUiColors.text(this@PhormiPdfViewerActivity))
            textSize = 16f
            maxLines = 1
        }
        val close = TextView(this).apply {
            text = "×"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(PhormiUiColors.text(this@PhormiPdfViewerActivity))
            contentDescription = "Close PDF viewer"
            setOnClickListener { finish() }
        }
        bar.addView(title, LinearLayout.LayoutParams(0, 48, 1f))
        bar.addView(close, LinearLayout.LayoutParams(48, 48))
        root.addView(bar)

        val scroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(PhormiUiColors.surfaceSoft(this@PhormiPdfViewerActivity))
        }
        scrollView = scroll
        val pages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(8, 12, 8, 24)
        }
        scroll.addView(pages)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        val uri = intent.getParcelableExtra<Uri>("uri")
        if (uri == null) {
            title.text = "PDF unavailable"
            return
        }
        runCatching {
            descriptor = contentResolver.openFileDescriptor(uri, "r")
            renderer = descriptor?.let { PdfRenderer(it) }
            val pdf = renderer ?: error("Cannot open PDF")
            title.text = "${title.text} · ${pdf.pageCount} pages"
            for (index in 0 until pdf.pageCount) {
                val page = pdf.openPage(index)
                try {
                    val width = (resources.displayMetrics.widthPixels - 32).coerceAtLeast(240)
                    val height = (width.toLong() * page.height / page.width.coerceAtLeast(1)).toInt()
                    val bitmap = Bitmap.createBitmap(width, height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val image = ImageView(this).apply {
                        setImageBitmap(bitmap)
                        adjustViewBounds = true
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        contentDescription = "PDF page ${index + 1}"
                        setBackgroundColor(Color.WHITE)
                    }
                    pages.addView(image, LinearLayout.LayoutParams(width, height).apply { bottomMargin = 12 })
                } finally {
                    page.close()
                }
            }
            restoreReadingPosition(savedInstanceState)
        }.onFailure {
            val openedExternally = PhormiFileOpener.openExternal(this, uri, "application/pdf")
            if (openedExternally) {
                finish()
            } else {
                title.text = "Cannot open PDF"
                pages.removeAllViews()
                pages.addView(TextView(this).apply {
                    text = "Phormi could not render this PDF and no installed PDF app accepted it."
                    setTextColor(PhormiUiColors.text(this@PhormiPdfViewerActivity))
                    textSize = 15f
                    setPadding(24, 32, 24, 32)
                })
            }
        }
    }

    /**
     * Puts the reader back on the page they were reading.
     *
     * Pages are rendered to bitmaps the width of the screen, so a rotation has to
     * re-render the document - which is the right thing: a landscape page should use the
     * landscape width. But the old scroll offset in pixels means nothing at the new width,
     * and dropping the reader back on page one every time they turned the phone is why
     * this screen is allowed to be recreated while the others are not. Stored and restored
     * as a fraction of the document height instead.
     */
    private fun restoreReadingPosition(state: Bundle?) {
        val fraction = state?.getFloat(KEY_READING_POSITION, 0f) ?: 0f
        val scroll = scrollView ?: return
        if (fraction <= 0f) return
        // After layout: the page heights are only known once the images are measured.
        scroll.post {
            val range = (scroll.getChildAt(0)?.height ?: 0) - scroll.height
            if (range > 0) scroll.scrollTo(0, (range * fraction).toInt().coerceIn(0, range))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val scroll = scrollView
        val child = scroll?.getChildAt(0)
        if (scroll != null && child != null) {
            val range = child.height - scroll.height
            if (range > 0) outState.putFloat(KEY_READING_POSITION, scroll.scrollY.toFloat() / range)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        scrollView = null
        renderer?.close()
        renderer = null
        descriptor?.close()
        descriptor = null
        super.onDestroy()
    }

    private companion object {
        /** How far through the document the reader was, as a fraction of its height. */
        const val KEY_READING_POSITION = "pdf_reading_position"
    }
}
