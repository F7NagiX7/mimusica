package com.caleb.mimusica.nowplaying

import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.PathInterpolator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/*
 * Parte adaptada de BitChord (GPL-3.0): ArtworkMeshBackdrop.kt (fundido entre mallas, dibujo de la malla, velo).
 * Esta obra derivada se distribuye bajo GPL-3.0. Ver LICENSE y NOTICE.md.
 */

private const val MESH_FADE_MS = 900
private val FallbackBackdrop = Color(0xFF121212)
private const val SNAP_W = 24
private const val SNAP_H = 48

/** Estilos del fondo: 0 = malla 6x6 de la portada (por defecto), 1 = 4 manchas de color (MeshGradient). */
const val STYLE_MESH = 0
const val STYLE_GRADIENT = 1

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
            setContent { if (state.style == STYLE_GRADIENT) GradientBackdrop(state) else MeshBackdrop(state) }
        }
        return BackdropHandle(view, state)
    }

    private val TAG_OWNER = "com.caleb.mimusica.nowplaying.owner".hashCode() or 0x7f000000
}

internal class BackdropState {
    var mesh by mutableStateOf<ArtworkMesh?>(null)
    var colors by mutableStateOf<IntArray?>(null)
    var seamPx by mutableIntStateOf(0)
    var style by mutableIntStateOf(STYLE_MESH)
    /** Fase (radianes) a la que se asientan las manchas; sube un poco con cada canción. */
    var phase by mutableFloatStateOf(0f)
}

class BackdropHandle internal constructor(val view: View, private val state: BackdropState) {
    private val main = Handler(Looper.getMainLooper())
    private val token = AtomicInteger()

    /** Se ejecuta en el hilo principal cuando ya hay fondo nuevo (para repintar las barras). */
    @JvmField var onReady: Runnable? = null

    // ---- imagen pequeña de cómo se ve el fondo, que usa el vidrio (y las barras) ----
    private val shown = IntArray(SNAP_W * SNAP_H) { FallbackBackdrop.toArgbInt() }
    private var from = shown.copyOf()
    private var to = shown.copyOf()
    private val snapBmp: Bitmap = Bitmap.createBitmap(SNAP_W, SNAP_H, Bitmap.Config.ARGB_8888).also {
        it.setPixels(shown, 0, SNAP_W, 0, 0, SNAP_W, SNAP_H)
    }
    private val glasses = ArrayList<WeakReference<Drawable>>()
    private var snapRaster: BlobRaster? = null
    private var firstSnap = true
    private val snapAnim = ValueAnimator.ofFloat(0f, 1f).apply {
        interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
        addUpdateListener { blend(it.animatedFraction) }
    }

    fun setSeam(px: Int) {
        state.seamPx = px.coerceAtLeast(0)
        rebuildSnapshot(animate = false)
    }

    /** 0 = malla de la portada, 1 = manchas de color. */
    fun setStyle(style: Int) {
        if (state.style == style) return
        state.style = style
        rebuildSnapshot(animate = true)
        onReady?.run()
    }

    /** Cambia la portada. null = sin portada (vuelve al fondo liso). Se procesa en segundo plano. */
    fun setArt(art: Bitmap?, seed: Int) {
        val mine = token.incrementAndGet()
        if (art == null || art.isRecycled) {
            state.mesh = null
            state.colors = null
            rebuildSnapshot(animate = true)
            main.post { onReady?.run() }
            return
        }
        val src: Bitmap = try {
            if (art.config == null || (android.os.Build.VERSION.SDK_INT >= 26 && art.config == Bitmap.Config.HARDWARE)) art.copy(Bitmap.Config.ARGB_8888, false) ?: return
            else art
        } catch (_: Throwable) { return }
        // Caché por canción (como el meshCache por URL de BitChord): volver a una canción ya vista es instantáneo.
        val key = cacheKey(src, seed)
        cache[key]?.let { hit ->
            state.mesh = hit.first
            state.colors = hit.second
            state.phase += DRIFT_RADIANS
            rebuildSnapshot(animate = true)
            main.post { onReady?.run() }
            return
        }
        worker.execute {
            var mesh: ArtworkMesh? = null
            var colors: IntArray? = null
            try {
                val scale = MESH_PX / maxOf(src.width, src.height).toFloat()
                val small = if (scale < 1f) Bitmap.createScaledBitmap(
                    src, maxOf(1, (src.width * scale).roundToInt()), maxOf(1, (src.height * scale).roundToInt()), true,
                ) else src
                mesh = ArtworkMesh.of(small, seed)
                colors = ArtworkColors.of(small)
            } catch (_: Throwable) { }
            main.post {
                if (mine != token.get()) return@post
                if (mesh != null && colors != null) cache[key] = mesh to colors
                state.mesh = mesh
                state.colors = colors
                state.phase += DRIFT_RADIANS
                rebuildSnapshot(animate = true)
                onReady?.run()
            }
        }
    }

    /** Cómo se ve el fondo de arriba a abajo (24x48), para tomar el color de las barras. null si aún no hay portada. */
    fun preview(@Suppress("UNUSED_PARAMETER") seamFrac: Float): Bitmap? {
        if (state.mesh == null && state.colors == null) return null
        return Bitmap.createBitmap(to, SNAP_W, SNAP_H, Bitmap.Config.ARGB_8888)
    }

    /**
     * Fondo de vidrio esmerilado para una vista: se ve el fondo de Now Playing desenfocado detrás de ella.
     * [radiusPx] esquinas, [strokePx] grosor del borde, [dim] 0..255 de negro encima (para que el texto blanco se lea).
     */
    @JvmOverloads
    fun glass(radiusPx: Float, strokePx: Float = 2f, dim: Int = 0): Drawable {
        val g = FrostedGlass(this, radiusPx, strokePx, dim)
        glasses.removeAll { it.get() == null }
        glasses += WeakReference(g)
        return g
    }

    /** Fondo liso de pantalla completa (la imagen del fondo estirada + velo oscuro de BitChord) para ponerlo como background de una vista. */
    fun flat(): Drawable {
        val g = FlatBackdrop(this)
        glasses += WeakReference<Drawable>(g)
        return g
    }

    internal fun snapshot(): Bitmap = snapBmp

    private fun seamFracNow(): Float {
        val h = if (view.height > 0) view.height else view.resources.displayMetrics.heightPixels
        return state.seamPx / h.toFloat().coerceAtLeast(1f)
    }

    private fun rebuildSnapshot(animate: Boolean) {
        val mesh = state.mesh
        val target: IntArray = when {
            state.style == STYLE_GRADIENT && state.colors != null -> gradientPixels()
            mesh != null -> mesh.previewPixels(seamFracNow(), SNAP_W, SNAP_H)
            else -> IntArray(SNAP_W * SNAP_H) { FallbackBackdrop.toArgbInt() }
        }
        snapAnim.cancel()
        System.arraycopy(shown, 0, from, 0, shown.size)
        to = target
        if (!animate || firstSnap) {
            firstSnap = false
            System.arraycopy(target, 0, shown, 0, shown.size)
            push()
        } else {
            snapAnim.duration = (if (state.style == STYLE_GRADIENT) COLOR_FADE_MS else MESH_FADE_MS).toLong()
            snapAnim.start()
        }
    }

    private fun gradientPixels(): IntArray {
        val src = state.colors ?: ArtworkColors.fallback
        val tuned = IntArray(4) { ArtworkColors.tuned(src[it]) }
        val raster = snapRaster ?: BlobRaster(72, 128).also { snapRaster = it }
        raster.render(tuned, ArtworkColors.dimmed(tuned[0]), state.phase, blurRadius = 12)
        // Solo se ve el centro (el fondo se escala x1.3), así que se recorta antes de reducir.
        val cw = (72 / 1.3f).toInt(); val ch = (128 / 1.3f).toInt()
        val crop = Bitmap.createBitmap(raster.bitmap, (72 - cw) / 2, (128 - ch) / 2, cw, ch)
        val small = Bitmap.createScaledBitmap(crop, SNAP_W, SNAP_H, true)
        val out = IntArray(SNAP_W * SNAP_H)
        small.getPixels(out, 0, SNAP_W, 0, 0, SNAP_W, SNAP_H)
        return out
    }

    private fun blend(t: Float) {
        for (i in shown.indices) shown[i] = lerpArgb(from[i], to[i], t)
        push()
    }

    private fun push() {
        snapBmp.setPixels(shown, 0, SNAP_W, 0, 0, SNAP_W, SNAP_H)
        val it = glasses.iterator()
        while (it.hasNext()) {
            val g = it.next().get()
            if (g == null) it.remove() else g.invalidateSelf()
        }
    }

    /** Huella barata de la imagen (16 píxeles) + la canción: si cambias la carátula de la misma canción, la clave cambia. */
    private fun cacheKey(bmp: Bitmap, seed: Int): Long {
        var h = 1125899906842597L
        val w = bmp.width; val ht = bmp.height
        for (i in 0 until 16) h = 31 * h + bmp.getPixel((i * 7 + 3) % w, (i * 11 + 5) % ht)
        return h xor (seed.toLong() shl 32) xor (w.toLong() * 131 + ht)
    }

    private companion object {
        val worker = Executors.newSingleThreadExecutor()
        /** Las últimas 8 mallas y paletas. Solo se toca desde el hilo principal. */
        val cache = object : LinkedHashMap<Long, Pair<ArtworkMesh, IntArray>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Pair<ArtworkMesh, IntArray>>?) = size > 8
        }
    }
}

private fun Color.toArgbInt(): Int =
    (0xFF shl 24) or ((red * 255f).roundToInt() shl 16) or ((green * 255f).roundToInt() shl 8) or (blue * 255f).roundToInt()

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
