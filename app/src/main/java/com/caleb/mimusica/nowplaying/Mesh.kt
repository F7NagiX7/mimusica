package com.caleb.mimusica.nowplaying

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.random.Random

/*
 * Adaptado de BitChord (https://github.com/kushagrasinghx/BitChord), archivo
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/ArtworkMeshBackdrop.kt
 * Licencia original: GNU GPL v3. Este archivo es una obra derivada y se distribuye bajo la misma licencia.
 * Cambios: ImageBitmap/Coil -> android.graphics.Bitmap; sin caché por URL (la caché es del puente Java).
 *
 * La portada se promedia en una cuadrícula de 6x6; la fila pegada a la portada se conserva y las de abajo se
 * voltean y se rotan de lado (con semilla fija) para que no parezca un reflejo. Se interpola a 32x32 con
 * smoothstep y se le da un blur de 3 pasadas de radio 1 (el desenfoque queda dentro de la textura).
 */

private const val MESH_GRID = 6
internal const val MESH_TEX = 32
private const val MESH_BLUR_RADIUS = 1
private const val MESH_BLUR_PASSES = 3
private const val MESH_SAMPLE = 128
private const val MESH_VIBRANCE = 1.12f
private const val MESH_FLOOR = 0.045f

/** Tamaño al que se reduce la portada antes de promediarla (múltiplo de la cuadrícula, como BitChord). */
internal const val MESH_PX = 120

class ArtworkMesh internal constructor(internal val texels: IntArray) {
    internal val image: ImageBitmap by lazy {
        Bitmap.createBitmap(texels, MESH_TEX, MESH_TEX, Bitmap.Config.ARGB_8888).asImageBitmap()
    }

    /** Color de la textura en (u, v) de 0..1, con interpolación bilineal (igual que el dibujo con filtro). */
    internal fun sample(u: Float, v: Float): Int {
        val fx = (u * MESH_TEX - 0.5f).coerceIn(0f, MESH_TEX - 1f)
        val fy = (v * MESH_TEX - 0.5f).coerceIn(0f, MESH_TEX - 1f)
        val x0 = floor(fx).toInt(); val x1 = (x0 + 1).coerceAtMost(MESH_TEX - 1)
        val y0 = floor(fy).toInt(); val y1 = (y0 + 1).coerceAtMost(MESH_TEX - 1)
        val top = lerpArgb(texels[y0 * MESH_TEX + x0], texels[y0 * MESH_TEX + x1], fx - x0)
        val bottom = lerpArgb(texels[y1 * MESH_TEX + x0], texels[y1 * MESH_TEX + x1], fx - x0)
        return lerpArgb(top, bottom, fy - y0)
    }

    /**
     * Imagen pequeña de cómo se ve el fondo de arriba a abajo (con la costura en [seamFrac] del alto y el velo oscuro),
     * para que las barras de progreso y volumen (en Java) tomen el color que tienen detrás.
     */
    fun preview(seamFrac: Float, w: Int = 16, h: Int = 64): Bitmap =
        Bitmap.createBitmap(previewPixels(seamFrac, w, h), w, h, Bitmap.Config.ARGB_8888)

    internal fun previewPixels(seamFrac: Float, w: Int, h: Int): IntArray {
        val px = IntArray(w * h)
        val seam = seamFrac.coerceIn(0f, 1f)
        for (y in 0 until h) {
            val f = y / (h - 1f)
            val v = if (f < seam || seam >= 1f) 0f else (f - seam) / (1f - seam)
            val scrim = 0.06f + 0.24f * f
            for (x in 0 until w) {
                val c = sample(x / (w - 1f), v)
                px[y * w + x] = argb(
                    ((c shr 16 and 0xFF) * (1f - scrim)).toInt(),
                    ((c shr 8 and 0xFF) * (1f - scrim)).toInt(),
                    ((c and 0xFF) * (1f - scrim)).toInt(),
                )
            }
        }
        return px
    }

    companion object {
        /** Promedia [source] en la malla. Llamar fuera del hilo principal. [seed] fija la rotación de las filas. */
        @JvmStatic
        fun of(source: Bitmap, seed: Int): ArtworkMesh? {
            val width = source.width
            val height = source.height
            if (width < 1 || height < 1) return null

            val cols = MESH_GRID.coerceAtMost(width)
            val rows = MESH_GRID.coerceAtMost(height)
            val rowStep = (height / MESH_SAMPLE).coerceAtLeast(1)
            val colStep = (width / MESH_SAMPLE).coerceAtLeast(1)

            val cells = rows * cols
            val red = LongArray(cells); val green = LongArray(cells); val blue = LongArray(cells)
            val count = IntArray(cells)

            val line = IntArray(width)
            var y = 0
            while (y < height) {
                source.getPixels(line, 0, width, 0, y, width, 1)
                // Se voltea al leer: la fila 0 de la malla es el borde de abajo de la portada.
                val rowBase = ((height - 1 - y) * rows / height) * cols
                var x = 0
                while (x < width) {
                    val cell = rowBase + x * cols / width
                    val pixel = line[x]
                    red[cell] += (pixel shr 16 and 0xFF).toLong()
                    green[cell] += (pixel shr 8 and 0xFF).toLong()
                    blue[cell] += (pixel and 0xFF).toLong()
                    count[cell]++
                    x += colStep
                }
                y += rowStep
            }

            val grid = IntArray(cells) { cell ->
                val n = count[cell].coerceAtLeast(1)
                lifted(argb((red[cell] / n).toInt(), (green[cell] / n).toInt(), (blue[cell] / n).toInt()))
            }
            val texels = grid.rotatedBelowSeam(cols, rows, seed).resampled(cols, rows, MESH_TEX)
            val scratch = IntArray(texels.size)
            repeat(MESH_BLUR_PASSES) {
                boxBlurPass(texels, scratch, MESH_TEX, MESH_TEX, MESH_BLUR_RADIUS, horizontal = true)
                boxBlurPass(scratch, texels, MESH_TEX, MESH_TEX, MESH_BLUR_RADIUS, horizontal = false)
            }
            return ArtworkMesh(texels)
        }
    }
}

/** Todas las filas menos la 0 giran de lado la misma cantidad, y la mitad de las veces se espejan. */
private fun IntArray.rotatedBelowSeam(cols: Int, rows: Int, seed: Int): IntArray {
    if (rows <= 1) return this
    val random = Random(seed)
    val mirror = random.nextBoolean()
    val shift = random.nextInt(cols)
    val out = copyOf()
    for (row in 1 until rows) {
        val base = row * cols
        for (x in 0 until cols) {
            val src = if (mirror) cols - 1 - x else x
            out[base + x] = this[base + (src + shift) % cols]
        }
    }
    return out
}

private fun IntArray.resampled(cols: Int, rows: Int, size: Int): IntArray {
    val out = IntArray(size * size)
    for (ty in 0 until size) {
        val fy = (ty + 0.5f) / size * rows - 0.5f
        val y0 = floor(fy).toInt().coerceIn(0, rows - 1)
        val y1 = (y0 + 1).coerceAtMost(rows - 1)
        val wy = smoothstep(fy - y0)
        for (tx in 0 until size) {
            val fx = (tx + 0.5f) / size * cols - 0.5f
            val x0 = floor(fx).toInt().coerceIn(0, cols - 1)
            val x1 = (x0 + 1).coerceAtMost(cols - 1)
            val wx = smoothstep(fx - x0)
            val top = lerpArgb(this[y0 * cols + x0], this[y0 * cols + x1], wx)
            val bottom = lerpArgb(this[y1 * cols + x0], this[y1 * cols + x1], wx)
            out[ty * size + tx] = lerpArgb(top, bottom, wy)
        }
    }
    return out
}

private fun smoothstep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

internal fun lerpArgb(from: Int, to: Int, t: Float): Int {
    if (t <= 0f) return from
    if (t >= 1f) return to
    fun channel(shift: Int): Int {
        val a = (from shr shift) and 0xFF
        val b = (to shr shift) and 0xFF
        return Math.round(a + (b - a) * t).coerceIn(0, 255)
    }
    return argb(channel(16), channel(8), channel(0))
}

internal fun argb(red: Int, green: Int, blue: Int): Int =
    (0xFF shl 24) or (red.coerceIn(0, 255) shl 16) or (green.coerceIn(0, 255) shl 8) or blue.coerceIn(0, 255)

/** Un toque de saturación (el promedio la apaga) y un piso de luminosidad; no toca las proporciones. */
private fun lifted(color: Int): Int {
    val hsl = FloatArray(3)
    rgbToHsl(color, hsl)
    hsl[1] = (hsl[1] * MESH_VIBRANCE).coerceAtMost(1f)
    hsl[2] = hsl[2].coerceAtLeast(MESH_FLOOR)
    return hslToRgb(hsl[0], hsl[1], hsl[2])
}

internal fun rgbToHsl(color: Int, out: FloatArray) {
    val r = (color shr 16 and 0xFF) / 255f
    val g = (color shr 8 and 0xFF) / 255f
    val b = (color and 0xFF) / 255f
    val max = maxOf(r, g, b); val min = minOf(r, g, b)
    val l = (max + min) / 2f
    var h = 0f; var s = 0f
    if (max != min) {
        val d = max - min
        s = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
        h = when (max) {
            r -> (g - b) / d + (if (g < b) 6f else 0f)
            g -> (b - r) / d + 2f
            else -> (r - g) / d + 4f
        } * 60f
    }
    out[0] = h; out[1] = s; out[2] = l
}

internal fun hslToRgb(h: Float, s: Float, l: Float): Int {
    val c = (1f - abs(2f * l - 1f)) * s
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = l - c / 2f
    val (r, g, b) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return argb(Math.round((r + m) * 255f), Math.round((g + m) * 255f), Math.round((b + m) * 255f))
}

internal fun boxBlurPass(source: IntArray, target: IntArray, width: Int, height: Int, radius: Int, horizontal: Boolean) {
    val major = if (horizontal) width else height
    val minor = if (horizontal) height else width
    val window = radius * 2 + 1
    for (fixed in 0 until minor) {
        var red = 0; var green = 0; var blue = 0
        fun pixel(at: Int): Int {
            val position = at.coerceIn(0, major - 1)
            return if (horizontal) source[fixed * width + position] else source[position * width + fixed]
        }
        for (offset in -radius..radius) {
            val color = pixel(offset)
            red += color shr 16 and 0xFF; green += color shr 8 and 0xFF; blue += color and 0xFF
        }
        for (moving in 0 until major) {
            val index = if (horizontal) fixed * width + moving else moving * width + fixed
            target[index] = argb((red + window / 2) / window, (green + window / 2) / window, (blue + window / 2) / window)
            val leaving = pixel(moving - radius)
            val entering = pixel(moving + radius + 1)
            red += (entering shr 16 and 0xFF) - (leaving shr 16 and 0xFF)
            green += (entering shr 8 and 0xFF) - (leaving shr 8 and 0xFF)
            blue += (entering and 0xFF) - (leaving and 0xFF)
        }
    }
}
