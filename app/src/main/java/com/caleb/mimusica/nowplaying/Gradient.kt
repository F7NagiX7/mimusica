package com.caleb.mimusica.nowplaying

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/*
 * Adaptado de BitChord, sharedUi/.../ui/player/MeshGradient.kt (MeshGradientBackground).
 * Licencia original: GNU GPL v3; esta obra derivada también.
 *
 * Cuatro manchas de color con degradado radial (caída suave), escaladas x1.3 y desenfocadas (64 dp), con cambio
 * de color de 1400 ms y un pequeño desplazamiento al cambiar de canción. En Android 12+ el blur es el de Compose
 * (RenderEffect). Por debajo no existe, así que las manchas se dibujan en una imagen pequeña con blur propio
 * y se estiran: se ve igual de suave en cualquier teléfono.
 */

internal const val BLOB_ALPHA = 0.85f
internal const val COLOR_FADE_MS = 1400
internal const val DRIFT_MS = 8000
internal const val DRIFT_RADIANS = (PI * 0.45f).toFloat()
private const val STOPS = 16
private val ANCHORS = arrayOf(floatArrayOf(0.20f, 0.25f), floatArrayOf(0.80f, 0.20f), floatArrayOf(0.75f, 0.80f), floatArrayOf(0.25f, 0.75f))
private val SPEEDS = floatArrayOf(1f, -0.7f, 0.85f, -1.15f)

internal fun smootherStep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * x * (x * (x * 6f - 15f) + 10f)
}

/** Las manchas pintadas en una imagen pequeña (con el blur incluido): sirve de fondo en Android < 12 y para el vidrio. */
internal class BlobRaster(private val w: Int, private val h: Int) {
    val bitmap: Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val px = IntArray(w * h)
    private val tmp = IntArray(w * h)
    private val positions = FloatArray(STOPS + 1) { it / STOPS.toFloat() }

    /** [slots]: 4 colores ya afinados; [base]: color de fondo; [drift]: fase en radianes; [blurRadius] en px de esta imagen. */
    fun render(slots: IntArray, base: Int, drift: Float, blurRadius: Int, scrim: Boolean = true) {
        canvas.drawColor(base)
        val radius = max(w, h) * 0.62f
        for (i in 0 until 4) {
            val cx = (ANCHORS[i][0] + 0.16f * cos(drift * SPEEDS[i] + i * 1.7f)) * w
            val cy = (ANCHORS[i][1] + 0.16f * sin(drift * SPEEDS[i] * 0.9f + i * 2.3f)) * h
            val rgb = slots[i] and 0xFFFFFF
            val colors = IntArray(STOPS + 1) { k ->
                val a = (BLOB_ALPHA * (1f - smootherStep(k / STOPS.toFloat())) * 255f + 0.5f).toInt()
                (a shl 24) or rgb
            }
            paint.shader = RadialGradient(cx, cy, radius, colors, positions, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, radius, paint)
        }
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        repeat(3) {
            boxBlurPass(px, tmp, w, h, blurRadius, horizontal = true)
            boxBlurPass(tmp, px, w, h, blurRadius, horizontal = false)
        }
        if (scrim) {                                        // velo de BitChord: 0.10 arriba -> 0.38 abajo
            for (y in 0 until h) {
                val keep = 1f - (0.10f + 0.28f * (y / (h - 1f)))
                for (x in 0 until w) {
                    val c = px[y * w + x]
                    px[y * w + x] = argb(((c shr 16 and 0xFF) * keep).toInt(), ((c shr 8 and 0xFF) * keep).toInt(), ((c and 0xFF) * keep).toInt())
                }
            }
        }
        bitmap.setPixels(px, 0, w, 0, 0, w, h)
    }
}

@Composable
internal fun GradientBackdrop(state: BackdropState) {
    val source = state.colors ?: ArtworkColors.fallback
    val tuned = remember(source) { IntArray(4) { ArtworkColors.tuned(source[it]) } }
    val spec = tween<Color>(COLOR_FADE_MS)
    val c0 by animateColorAsState(Color(tuned[0]), spec, label = "m0")
    val c1 by animateColorAsState(Color(tuned[1]), spec, label = "m1")
    val c2 by animateColorAsState(Color(tuned[2]), spec, label = "m2")
    val c3 by animateColorAsState(Color(tuned[3]), spec, label = "m3")
    val base by animateColorAsState(Color(ArtworkColors.dimmed(tuned[0])), spec, label = "base")

    // Se mueve un poco cuando se abre el reproductor o cambia la canción, y luego se queda quieto (como BitChord).
    val phase = remember { Animatable(0f) }
    LaunchedEffect(state.phase) {
        phase.animateTo(state.phase, tween(DRIFT_MS, easing = FastOutSlowInEasing))
    }

    val live = Build.VERSION.SDK_INT >= 31
    val raster = remember { if (live) null else BlobRaster(72, 128) }
    val slotsNow = IntArray(4)

    ComposeCanvas(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .graphicsLayer { scaleX = 1.3f; scaleY = 1.3f }
            .background(base)
            .then(if (live) Modifier.blur(64.dp) else Modifier),
    ) {
        slotsNow[0] = c0.toArgb(); slotsNow[1] = c1.toArgb(); slotsNow[2] = c2.toArgb(); slotsNow[3] = c3.toArgb()
        val drift = phase.value
        if (raster != null) {
            raster.render(slotsNow, base.toArgb(), drift, blurRadius = 12)
            drawImage(
                raster.bitmap.asImageBitmap(),
                srcOffset = IntOffset.Zero, srcSize = IntSize(raster.bitmap.width, raster.bitmap.height),
                dstOffset = IntOffset.Zero, dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                filterQuality = FilterQuality.High,
            )
        } else {
            val slots = listOf(c0, c1, c2, c3)
            slots.forEachIndexed { i, color ->
                val center = Offset(
                    (ANCHORS[i][0] + 0.16f * cos(drift * SPEEDS[i] + i * 1.7f)) * size.width,
                    (ANCHORS[i][1] + 0.16f * sin(drift * SPEEDS[i] * 0.9f + i * 2.3f)) * size.height,
                )
                val radius = size.maxDimension * 0.62f
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = Array(STOPS + 1) { k ->
                            val t = k / STOPS.toFloat()
                            t to color.copy(alpha = BLOB_ALPHA * (1f - smootherStep(t)))
                        },
                        center = center, radius = radius,
                    ),
                    radius = radius, center = center,
                )
            }
            drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.10f), Color.Black.copy(alpha = 0.38f))))
        }
    }
}
