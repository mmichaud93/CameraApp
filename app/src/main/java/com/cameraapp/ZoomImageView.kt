package com.cameraapp

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView
import kotlin.math.min

/** Fits a picture to the screen; pinch or double tap to look closer, drag to move about. */
@SuppressLint("AppCompatCustomView") // The app does not use AppCompat.
class ZoomImageView(context: Context, attrs: AttributeSet?) : ImageView(context, attrs) {

    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f

    val isZoomed get() = zoom > 1.01f

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomTo(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    })
    private val touch = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomTo(if (isZoomed) 1f else 4f, e.x, e.y)
            return true
        }
        override fun onScroll(from: MotionEvent?, to: MotionEvent, dx: Float, dy: Float): Boolean {
            panX -= dx
            panY -= dy
            place()
            return true
        }
    })

    init { scaleType = ScaleType.MATRIX }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        zoom = 1f
        panX = 0f
        panY = 0f
        place()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        place()
    }

    @SuppressLint("ClickableViewAccessibility") // Taps do nothing; only pinch, drag and double tap.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        touch.onTouchEvent(event)
        return true
    }

    /** Zooms so that the point under the fingers stays under them. */
    private fun zoomTo(value: Float, x: Float, y: Float) {
        val next = value.coerceIn(1f, 12f)
        val change = next / zoom
        panX = (x - width / 2f) * (1 - change) + panX * change
        panY = (y - height / 2f) * (1 - change) + panY * change
        zoom = next
        place()
    }

    private fun place() {
        val picture = drawable ?: return
        val w = picture.intrinsicWidth.toFloat()
        val h = picture.intrinsicHeight.toFloat()
        if (width == 0 || height == 0 || w <= 0 || h <= 0) return
        val scale = min(width / w, height / h) * zoom
        val spareX = maxOf(0f, (w * scale - width) / 2)
        val spareY = maxOf(0f, (h * scale - height) / 2)
        panX = panX.coerceIn(-spareX, spareX)
        panY = panY.coerceIn(-spareY, spareY)
        imageMatrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate((width - w * scale) / 2 + panX, (height - h * scale) / 2 + panY)
        }
    }
}
