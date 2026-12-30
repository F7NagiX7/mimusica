package com.caleb.mimusica.nowplaying

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable

/** Fondo de pantalla completa: la imagen del fondo (24x48) estirada y el velo oscuro que se hace más fuerte hacia abajo (valores de BitChord). */
class FlatBackdrop internal constructor(private val src: BackdropHandle) : Drawable() {
    private val bmp = Paint(Paint.FILTER_BITMAP_FLAG)
    private val veil = Paint()

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        veil.shader = LinearGradient(0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(), 0x0F000000, 0x4D000000, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        canvas.drawBitmap(src.snapshot(), null, bounds, bmp)
        canvas.drawRect(bounds, veil)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
