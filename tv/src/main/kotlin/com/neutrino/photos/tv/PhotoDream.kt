package com.neutrino.photos.tv

import android.service.dreams.DreamService
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.channels.Channel

/**
 * The slideshow as the TV's screensaver. Any key wakes the TV, so there is nothing to press. Compose
 * expects the lifecycle an activity has and a dream has not, so this keeps one of its own.
 */
class PhotoDream : DreamService(), LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry get() = saved.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        saved.performRestore(null)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        val view = ComposeView(this)
        // Compose looks for its owners from the top of the window down.
        window.decorView.let { it.setViewTreeLifecycleOwner(this); it.setViewTreeSavedStateRegistryOwner(this) }
        view.setContent {
            TvTheme {
                val signedIn by graph.account.signedIn.collectAsState()
                val keyring by graph.account.keyringVersion.collectAsState()
                val options by graph.slideshow.options.collectAsState()
                if (signedIn && key(keyring) { graph.account.keys.hasKey }) Slideshow(graph, options, remember { Channel(Channel.CONFLATED) }, paused = false)
                else Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) {
                    Text("Open Neutrino Photos to set up this screensaver.", color = Color.White.copy(alpha = 0.6f), fontSize = 20.sp)
                }
            }
        }
        setContentView(view)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        if (graph.account.auth.isSignedIn) graph.refresh()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    override fun onDreamingStopped() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onDreamingStopped()
    }

    override fun onDestroy() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }
}
