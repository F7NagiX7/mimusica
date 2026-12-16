package com.caleb.mimusica.nowplaying

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View

/**
 * Vidrio esmerilado: lo que hay DETRÁS de la superficie (el fondo de Now Playing, ya desenfocado) estirado con filtro
 * dentro de la forma, más un velo claro, un brillo arriba y un borde que va de más claro a menos. Funciona igual en
 * cualquier Android y no cuesta nada por cuadro (la imagen del fondo es de 24x48 y se estira en la GPU).
 * Se usa como fondo de una vista: val vidrio = handle.glass(radioPx, bordePx, oscurecer).
 */
class FrostedGlass internal constructor(
    private val src: BackdropHandle,
    private val radius: Float,
    private val strokePx: Float,
    private val dim: Int,
) : Drawable() {
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val tint = Paint().apply { color = 0x26FFFFFF }
    private val dimPaint = Paint().apply { color = (dim.coerceIn(0, 255) shl 24) }
    private val highlight = Paint()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = strokePx }
    private val path = Path()
    private val grain = Paint().apply { shader = noiseShader }
    private val rect = RectF()
    private val a = IntArray(2)
    private val b = IntArray(2)

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        rect.set(bounds)
        path.reset()
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        highlight.shader = LinearGradient(0f, rect.top, 0f, rect.top + rect.height() * 0.55f, 0x38FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        stroke.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, 0x70FFFFFF, 0x1CFFFFFF, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        if (rect.isEmpty) return
        val snap = src.snapshot()
        canvas.save()
        canvas.clipPath(path)
        val v = callback as? View
        val sv = src.view
        var placed = false
        if (v != null && sv.width > 0 && sv.height > 0) {
            try {
                v.getLocationOnScreen(a)
                sv.getLocationOnScreen(b)
                canvas.save()
                canvas.translate((b[0] - a[0]).toFloat(), (b[1] - a[1]).toFloat())
                canvas.scale(sv.width / snap.width.toFloat(), sv.height / snap.height.toFloat())
                canvas.drawBitmap(snap, 0f, 0f, bitmapPaint)
                canvas.restore()
                placed = true
            } catch (_: Throwable) { }
        }
        if (!placed) canvas.drawBitmap(snap, null, rect, bitmapPaint)
        if (dim > 0) canvas.drawRect(rect, dimPaint)
        canvas.drawRect(rect, tint)
        canvas.drawRect(rect, highlight)
        canvas.drawRect(rect, grain)     // grano muy fino, como el de Haze en BitChord
        canvas.restore()
        val half = strokePx / 2f
        canvas.drawRoundRect(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half, radius, radius, stroke)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        /** Ruido de 64x64 (puntos claros y oscuros casi transparentes) que se repite; lo comparten todos los vidrios. */
        val noiseShader: BitmapShader by lazy {
            val n = 64
            val px = IntArray(n * n)
            val rnd = java.util.Random(7)
            for (i in px.indices) {
                val a = rnd.nextInt(14)                                  // opacidad 0..13 de 255
                px[i] = if (rnd.nextBoolean()) (a shl 24) or 0xFFFFFF else (a shl 24)
            }
            BitmapShader(Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }
    }
}
