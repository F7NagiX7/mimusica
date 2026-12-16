package com.caleb.mimusica.nowplaying

import android.app.Activity
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * Puente Java -> Kotlin/Compose para la pantalla Now Playing.
 * MainActivity sigue siendo una Activity normal en Java; aquí se le ponen a mano los "dueños" de
 * ciclo de vida y de estado guardado que Compose necesita, y se devuelve un ComposeView para meterlo en las vistas.
 * Fase 0: solo un degradado de prueba (comprueba que Compose dibuja de verdad dentro de la app).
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
        fun destroy() { registry.currentState = Lifecycle.State.DESTROYED }
    }

    /** Crea el fondo en Compose para [activity]. Llamable desde Java: Backdrop.create(activity). */
    @JvmStatic
    fun create(activity: Activity): View {
        val root = activity.window.decorView
        val owner = Owner()
        root.setViewTreeLifecycleOwner(owner)
        root.setViewTreeSavedStateRegistryOwner(owner)
        return ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { Probe() }
        }
    }
}

@androidx.compose.runtime.Composable
private fun Probe() {
    Canvas(Modifier.fillMaxSize()) {
        // Rojo arriba, azul abajo: se comprueba por píxeles en el emulador.
        drawRect(
            Brush.verticalGradient(
                listOf(Color(0xFFFF0000), Color(0xFF0000FF)),
                startY = 0f, endY = size.height,
            )
        )
        drawCircle(Color(0xFF00FF00), radius = size.minDimension * 0.15f, center = Offset(size.width / 2, size.height / 2))
    }
}
