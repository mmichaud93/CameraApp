package com.cameraapp

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/** As tall as it is wide, for the gallery grid. */
class SquareFrame(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY))
}
