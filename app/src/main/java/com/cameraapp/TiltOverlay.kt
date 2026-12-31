package com.cameraapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/** Marks what tilt-shift will keep sharp: lines around the band, haze where the blur goes. */
class TiltOverlay(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    private val haze = Paint()
    private val line = Paint().apply {
        color = context.getColor(R.color.accent)
        strokeWidth = resources.displayMetrics.density
    }
    private var centre = 0.5f
    private var half = 0f

    fun mark(centre: Float, width: TiltWidth) {
        visibility = if (width == TiltWidth.OFF) GONE else VISIBLE
        this.centre = centre
        half = width.half
        invalidate()
    }

    /** Asks for no room of its own, so that the picture alone sets the size of the stage. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(resolveSize(0, widthMeasureSpec), resolveSize(0, heightMeasureSpec))

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val top = (centre - half) * h
        val bottom = (centre + half) * h
        val ramp = TiltShift.RAMP * h
        haze.shader = LinearGradient(0f, top, 0f, top - ramp, CLEAR, HAZE, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, width.toFloat(), top, haze)
        haze.shader = LinearGradient(0f, bottom, 0f, bottom + ramp, CLEAR, HAZE, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, bottom, width.toFloat(), h, haze)
        canvas.drawLine(0f, top, width.toFloat(), top, line)
        canvas.drawLine(0f, bottom, width.toFloat(), bottom, line)
    }

    private companion object {
        const val CLEAR = 0x00FFFFFF
        const val HAZE = 0x59FFFFFF
    }
}
