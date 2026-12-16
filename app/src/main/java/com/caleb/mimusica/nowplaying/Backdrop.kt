package com.caleb.mimusica.nowplaying

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/*
 * Parte adaptada de BitChord (GPL-3.0): ArtworkMeshBackdrop.kt (fundido entre mallas, dibujo de la malla, velo).
 * Esta obra derivada se distribuye bajo GPL-3.0. Ver LICENSE y NOTICE.md.
 */

private const val MESH_FADE_MS = 900
private val FallbackBackdrop = Color(0xFF121212)

/**
 * Puente Java -> Kotlin/Compose para la pantalla Now Playing.
 * MainActivity sigue siendo una Activity normal en Java; aquí se le ponen a mano los "dueños" de
 * ciclo de vida y de estado guardado que Compose necesita.
 */
object Backdrop {
    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)
        init {
            controller.performAttach()
            controller.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry
    }

    /** Crea el fondo para [activity]. Desde Java: Backdrop.create(this). Meter handle.getView() detrás de los controles. */
    @JvmStatic
    fun create(activity: Activity): BackdropHandle {
        val root = activity.window.decorView
        if (root.getTag(TAG_OWNER) == null) {
            val owner = Owner()
            root.setViewTreeLifecycleOwner(owner)
            root.setViewTreeSavedStateRegistryOwner(owner)
            root.setTag(TAG_OWNER, owner)
        }
        val state = BackdropState()
        val view = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { MeshBackdrop(state) }
        }
        return BackdropHandle(view, state)
    }

    private val TAG_OWNER = "com.caleb.mimusica.nowplaying.owner".hashCode() or 0x7f000000
}

internal class BackdropState {
    var mesh by mutableStateOf<ArtworkMesh?>(null)
    var seamPx by mutableIntStateOf(0)
}

class BackdropHandle internal constructor(val view: View, private val state: BackdropState) {
    private val main = Handler(Looper.getMainLooper())
    private val token = AtomicInteger()
    @Volatile private var current: ArtworkMesh? = null

    /** Se ejecuta en el hilo principal cuando ya hay una malla nueva (para repintar las barras). */
    @JvmField var onReady: Runnable? = null

    /** Dónde termina la portada (px desde arriba de este fondo): ahí empieza la malla. */
    fun setSeam(px: Int) { state.seamPx = px.coerceAtLeast(0) }

    /** Cambia la portada. null = sin portada (vuelve al fondo liso). Se procesa en segundo plano. */
    fun setArt(art: Bitmap?, seed: Int) {
        val mine = token.incrementAndGet()
        if (art == null || art.isRecycled) {
            current = null
            state.mesh = null
            main.post { onReady?.run() }
            return
        }
        val src: Bitmap = try {
            if (art.config == null || art.config == Bitmap.Config.HARDWARE) art.copy(Bitmap.Config.ARGB_8888, false) ?: return
            else art
        } catch (_: Throwable) { return }
        worker.execute {
            val mesh = try {
                val scale = MESH_PX / maxOf(src.width, src.height).toFloat()
                val small = if (scale < 1f) Bitmap.createScaledBitmap(
                    src, maxOf(1, (src.width * scale).roundToInt()), maxOf(1, (src.height * scale).roundToInt()), true,
                ) else src
                ArtworkMesh.of(small, seed)
            } catch (_: Throwable) { null }
            main.post {
                if (mine != token.get()) return@post
                current = mesh
                state.mesh = mesh
                onReady?.run()
            }
        }
    }

    /** Cómo se ve el fondo de arriba a abajo, para tomar el color de las barras. null si no hay malla. */
    fun preview(seamFrac: Float): Bitmap? = current?.preview(seamFrac)

    private companion object {
        val worker = Executors.newSingleThreadExecutor()
    }
}

@Composable
internal fun MeshBackdrop(state: BackdropState) {
    val mesh = state.mesh
    // La malla en pantalla y la que entra encima, como en BitChord: dos estados porque lo que se funde son dos imágenes.
    var shown by remember { mutableStateOf(mesh) }
    var incoming by remember { mutableStateOf<ArtworkMesh?>(null) }
    var fadingToFallback by remember { mutableStateOf(false) }
    val fade = remember { Animatable(0f) }

    LaunchedEffect(mesh) {
        incoming?.let { shown = it }
        incoming = null
        fadingToFallback = false
        val current = shown
        if (mesh === current) return@LaunchedEffect
        if (current == null) { shown = mesh; return@LaunchedEffect }
        incoming = mesh
        fadingToFallback = mesh == null
        fade.snapTo(0f)
        fade.animateTo(1f, tween(MESH_FADE_MS, easing = FastOutSlowInEasing))
        shown = mesh
        incoming = null
        fadingToFallback = false
    }

    Canvas(Modifier.fillMaxSize().background(FallbackBackdrop)) {
        val seamY = state.seamPx.toFloat().coerceIn(0f, size.height)
        val baseAlpha = if (fadingToFallback) 1f - fade.value else 1f
        shown?.let { drawMesh(it, seamY, baseAlpha) }
        incoming?.let { drawMesh(it, seamY, fade.value) }
        // Velo oscuro que se hace más fuerte hacia abajo, para que el texto blanco se lea (valores de BitChord).
        drawRect(
            brush = Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.06f), Color.Black.copy(alpha = 0.30f))),
        )
    }
}

/** Dibuja la malla: la cuadrícula desde la costura hacia abajo, y su primera fila mantenida desde ahí hacia arriba. */
private fun DrawScope.drawMesh(mesh: ArtworkMesh, seamY: Float, alpha: Float) {
    if (alpha <= 0.001f) return
    val image = mesh.image
    val width = size.width.roundToInt()
    if (seamY > 0.5f) {
        drawImage(
            image = image,
            srcOffset = IntOffset.Zero, srcSize = IntSize(image.width, 1),
            dstOffset = IntOffset.Zero, dstSize = IntSize(width, seamY.roundToInt()),
            alpha = alpha, filterQuality = FilterQuality.Low,
        )
    }
    drawImage(
        image = image,
        srcOffset = IntOffset.Zero, srcSize = IntSize(image.width, image.height),
        dstOffset = IntOffset(0, seamY.roundToInt()), dstSize = IntSize(width, (size.height - seamY).roundToInt()),
        alpha = alpha, filterQuality = FilterQuality.Low,
    )
}
