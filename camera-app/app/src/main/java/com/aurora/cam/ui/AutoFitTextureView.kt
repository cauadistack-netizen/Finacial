package com.aurora.cam.ui

import android.content.Context
import android.util.AttributeSet
import android.view.TextureView

/** TextureView que mantém a proporção do sensor (largura cheia, altura proporcional). */
class AutoFitTextureView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : TextureView(ctx, attrs) {
    /** altura/largura em retrato (ex.: 4:3 => 1.333) */
    private var ratio = 4f / 3f

    fun setAspect(heightOverWidth: Float) {
        ratio = heightOverWidth
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (w * ratio).toInt())
    }
}
