package com.cameraapp

import android.content.Context
import android.util.AttributeSet
import android.view.TextureView

/** A preview fixed at 3:4, so its size never changes under a running camera session. */
class PreviewView(context: Context, attrs: AttributeSet?) : TextureView(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        if (height == 0 || width * 4 <= height * 3) {
            setMeasuredDimension(width, width * 4 / 3)
        } else {
            setMeasuredDimension(height * 3 / 4, height)
        }
    }
}
