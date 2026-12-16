package com.caleb.mimusica.nowplaying

import android.graphics.Bitmap
import androidx.palette.graphics.Palette
import kotlin.math.abs
import kotlin.math.min

/*
 * Adaptado de BitChord, sharedUi/.../ui/player/MeshGradient.kt (paletteOf, distinctEnough, expandedToFour, tuned, dimmed).
 * Licencia original: GNU GPL v3; esta obra derivada también.
 * BitChord en Android usa androidx.palette (24 colores); aquí es lo mismo.
 */
internal object ArtworkColors {
    private val Fallback = intArrayOf(0xFF3A1C71.toInt(), 0xFFD76D77.toInt(), 0xFF2B5876.toInt(), 0xFFFFAF7B.toInt())

    /** Los 4 colores de la malla de manchas (ya sin afinar). */
    fun of(bitmap: Bitmap): IntArray {
        fun swatches(clear: Boolean): List<Int> {
            val builder = Palette.from(bitmap).maximumColorCount(24)
            if (clear) builder.clearFilters()
            return builder.generate().swatches.sortedByDescending { it.population }.map { it.rgb }
        }
        val found = swatches(false).ifEmpty { swatches(true) }
        val distinct = ArrayList<Int>()
        found.forEach { c -> if (distinct.none { isClose(it, c) }) distinct += c }
        return when {
            distinct.isEmpty() -> Fallback
            distinct.size >= 4 -> distinct.take(4).toIntArray()
            else -> expandedToFour(distinct)
        }
    }

    val fallback: IntArray get() = Fallback

    /** Sube la saturación y limita la luminosidad: cualquier portada da un fondo rico y no apagado. */
    fun tuned(color: Int): Int {
        val hsl = FloatArray(3)
        rgbToHsl(color, hsl)
        hsl[1] = (hsl[1] * 1.35f).coerceAtMost(1f)
        hsl[2] = hsl[2].coerceIn(0.28f, 0.58f)
        return hslToRgb(hsl[0], hsl[1], hsl[2])
    }

    /** El color base oscuro que va debajo de las manchas. */
    fun dimmed(color: Int): Int {
        val hsl = FloatArray(3)
        rgbToHsl(color, hsl)
        hsl[2] = 0.12f
        return hslToRgb(hsl[0], hsl[1], hsl[2])
    }

    private fun isClose(a: Int, b: Int): Boolean {
        val x = FloatArray(3); val y = FloatArray(3)
        rgbToHsl(a, x); rgbToHsl(b, y)
        val hueGap = abs(x[0] - y[0]).let { min(it, 360f - it) }
        return hueGap < 15f && abs(x[2] - y[2]) < 0.12f
    }

    private fun expandedToFour(base: List<Int>): IntArray {
        val out = base.toMutableList()
        var step = 1
        while (out.size < 4) {
            val src = base[(out.size - base.size) % base.size]
            val hsl = FloatArray(3)
            rgbToHsl(src, hsl)
            hsl[0] = (hsl[0] + 24f * step) % 360f
            hsl[2] = (hsl[2] + 0.12f * step).coerceIn(0.2f, 0.7f)
            out += hslToRgb(hsl[0], hsl[1], hsl[2])
            step++
        }
        return out.toIntArray()
    }
}
