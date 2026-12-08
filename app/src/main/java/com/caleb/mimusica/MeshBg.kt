package com.caleb.mimusica

import android.content.Context
import android.view.View
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Fondo "malla" del reproductor (técnica del Now Playing de Apple Music / BitChord):
 * 4 manchas de color de la carátula, degradados radiales sobre una base oscura,
 * capa escalada 1.3 y desenfocada (RenderEffect en Android 12+), velo negro vertical.
 * Los colores llegan ya ajustados desde Java (MainActivity.palette4).
 */
object MeshBg {
    private val colors = mutableStateOf(IntArray(0))

    @JvmStatic
    fun create(ctx: Context): View = ComposeView(ctx).apply {
        setContent { Mesh(colors.value) }
    }

    @JvmStatic
    fun set(c: IntArray) {
        colors.value = c
    }
}

private val Fallback = intArrayOf(0xFF3A1C71.toInt(), 0xFFD76D77.toInt(), 0xFF2B5876.toInt(), 0xFFFFAF7B.toInt())
private const val DRIFT = (PI * 0.45).toFloat()

@Composable
private fun Mesh(cols: IntArray) {
    val src = if (cols.size >= 4) cols else Fallback
    // La portada tapa la parte de arriba: los 2 colores más presentes van a las manchas de abajo, que son las que se ven.
    val arr = intArrayOf(src[2], src[3], src[1], src[0])
    val spec = tween<Color>(1400)
    val a0 by animateColorAsState(Color(arr[0]), spec, label = "m0")
    val a1 by animateColorAsState(Color(arr[1]), spec, label = "m1")
    val a2 by animateColorAsState(Color(arr[2]), spec, label = "m2")
    val a3 by animateColorAsState(Color(arr[3]), spec, label = "m3")
    val base by animateColorAsState(dimmed(src[0]), spec, label = "base")
    val phase = remember { Animatable(0f) }
    LaunchedEffect(cols) {
        phase.animateTo(phase.value + DRIFT, tween(8000, easing = FastOutSlowInEasing))
    }
    val anchors = listOf(Offset(0.20f, 0.25f), Offset(0.80f, 0.20f), Offset(0.75f, 0.80f), Offset(0.25f, 0.75f))
    val speeds = listOf(1f, -0.7f, 0.85f, -1.15f)
    Canvas(
        Modifier
            .fillMaxSize()
            .graphicsLayer { scaleX = 1.3f; scaleY = 1.3f }
            .background(base)
            .blur(64.dp)
    ) {
        val drift = phase.value
        val list = listOf(a0, a1, a2, a3)
        list.forEachIndexed { i, color ->
            val c = Offset(
                (anchors[i].x + 0.16f * cos(drift * speeds[i] + i * 1.7f)) * size.width,
                (anchors[i].y + 0.16f * sin(drift * speeds[i] * 0.9f + i * 2.3f)) * size.height
            )
            val r = size.maxDimension * 0.62f
            drawCircle(
                brush = Brush.radialGradient(listOf(color.copy(alpha = 0.85f), color.copy(alpha = 0f)), center = c, radius = r),
                radius = r,
                center = c
            )
        }
        drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.10f), Color.Black.copy(alpha = 0.38f))))
    }
}

private fun dimmed(argb: Int): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(argb, hsl)
    hsl[2] = 0.12f
    return Color(ColorUtils.HSLToColor(hsl))
}
