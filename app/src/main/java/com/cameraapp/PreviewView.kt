package com.cameraapp

import android.content.Context
import android.content.res.Configuration
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AttributeSet
import android.view.Surface
import android.view.TextureView

/** A preview fixed at 3:4 upright and 4:3 on its side, the shape of the sensor. */
class PreviewView(context: Context, attrs: AttributeSet?) : TextureView(context, attrs) {

    private var displayRotation = Surface.ROTATION_0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val sideways = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val (across, down) = if (sideways) 4 to 3 else 3 to 4
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        if (height == 0 || width * down <= height * across) {
            setMeasuredDimension(width, width * down / across)
        } else {
            setMeasuredDimension(height * across / down, height)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyTurn()
    }

    /** Keeps the picture upright when the screen is at [rotation]. */
    fun turn(rotation: Int) {
        displayRotation = rotation
        applyTurn()
    }

    private fun applyTurn() {
        if (width == 0 || height == 0) return
        setTransform(previewMatrix(width.toFloat(), height.toFloat(), displayRotation))
    }

    companion object {
        /**
         * The camera feeds an upright picture for an upright phone and TextureView stretches it over
         * the view. On its side, undo the stretch, then turn the picture against the phone.
         */
        fun previewMatrix(width: Float, height: Float, rotation: Int): Matrix {
            val matrix = Matrix()
            val x = width / 2
            val y = height / 2
            if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
                val upright = RectF(x - height / 2, y - width / 2, x + height / 2, y + width / 2)
                matrix.setRectToRect(RectF(0f, 0f, width, height), upright, Matrix.ScaleToFit.FILL)
            }
            val degrees = when (rotation) {
                Surface.ROTATION_90 -> 270f
                Surface.ROTATION_180 -> 180f
                Surface.ROTATION_270 -> 90f
                else -> 0f
            }
            matrix.postRotate(degrees, x, y)
            return matrix
        }
    }
}
