package com.neutrino.photos.tv

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import kotlinx.coroutines.channels.Channel

/** What to play on the left, how on the right. Every choice is kept as it is made, for the screensaver. */
@Composable
fun SlideshowSetupScreen(graph: TvGraph, onStart: () -> Unit, onBack: () -> Unit) {
    val options by graph.slideshow.options.collectAsState()
    val albums by graph.albums.albums.collectAsState()
    val context = LocalContext.current
    val start = remember { FocusRequester() }
    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) { runCatching { start.requestFocus() } }
    LaunchedEffect(Unit) { graph.albums.load() }

    Row(Modifier.fillMaxSize().then(SafeArea), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
        Column(Modifier.width(320.dp).fillMaxHeight()) {
            Heading("Photos")
            LazyColumn(Modifier.weight(1f).padding(top = 8.dp)) {
                item { Choice("Everything", null, options.source == SlideshowOptions.Source.Everything) { graph.slideshow.set(options.copy(source = SlideshowOptions.Source.Everything)) } }
                item { Choice("Favorites", null, options.source == SlideshowOptions.Source.Favorites) { graph.slideshow.set(options.copy(source = SlideshowOptions.Source.Favorites)) } }
                items(albums, key = { it.id }) { album ->
                    Choice(album.title, "${album.photoCount}", (options.source as? SlideshowOptions.Source.Album)?.id == album.id) {
                        graph.slideshow.set(options.copy(source = SlideshowOptions.Source.Album(album.id, album.title)))
                    }
                }
            }
        }
        Column(Modifier.weight(1f)) {
            Heading("Slideshow")
            Column(Modifier.padding(top = 8.dp)) {
                Choice("Start", null, true, Modifier.focusRequester(start), onStart)
                Choice("Each photo", "${options.seconds} seconds", false) {
                    val all = SlideshowOptions.SECONDS
                    graph.slideshow.set(options.copy(seconds = all[(all.indexOf(options.seconds) + 1) % all.size]))
                }
                Choice("Shuffle", onOff(options.shuffle), false) { graph.slideshow.set(options.copy(shuffle = !options.shuffle)) }
                Choice("Slow zoom", onOff(options.motion), false) { graph.slideshow.set(options.copy(motion = !options.motion)) }
                Choice("Show dates", onOff(options.dates), false) { graph.slideshow.set(options.copy(dates = !options.dates)) }
            }
            // Many TVs, TCL's among them, have no screen for choosing a screensaver.
            val picker = remember { Intent(Settings.ACTION_DREAM_SETTINGS).takeIf { it.resolveActivity(context.packageManager) != null } }
            if (picker != null) Choice("Use as this TV’s screensaver", null, false) { runCatching { context.startActivity(picker) } }
            Text("The screensaver plays the same photos, the same way.", Modifier.padding(start = 12.dp, top = 16.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun onOff(on: Boolean) = if (on) "On" else "Off"

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(start = 12.dp), fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)

@Composable
private fun Choice(label: String, value: String?, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick, modifier.fillMaxWidth().padding(vertical = 2.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            androidx.tv.material3.Text(label, Modifier.weight(1f), fontSize = 18.sp, maxLines = 1)
            value?.let { androidx.tv.material3.Text(it, fontSize = 16.sp) }
        }
    }
}

/** The slideshow by remote: left and right step, OK pauses, Back leaves. */
@Composable
fun SlideshowScreen(graph: TvGraph, onBack: () -> Unit) {
    val options by graph.slideshow.options.collectAsState()
    var paused by remember { mutableStateOf(false) }
    val keys = remember { Channel<SlideshowKey>(Channel.CONFLATED) }
    val focus = remember { FocusRequester() }
    val view = LocalView.current
    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) { focus.requestFocus() }
    // Playing keeps the TV awake; paused, it may go to its screensaver like any still screen.
    DisposableEffect(paused) {
        view.keepScreenOn = !paused
        onDispose { view.keepScreenOn = false }
    }
    Box(
        Modifier.fillMaxSize().focusRequester(focus).onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            when (event.key) {
                Key.DirectionRight, Key.MediaNext -> keys.trySend(SlideshowKey.NEXT)
                Key.DirectionLeft, Key.MediaPrevious -> keys.trySend(SlideshowKey.BACK)
                Key.DirectionCenter, Key.Enter, Key.MediaPlayPause -> paused = !paused
                Key.MediaPlay -> paused = false
                Key.MediaPause -> paused = true
                else -> return@onKeyEvent false
            }
            true
        }.focusable(),
    ) {
        Slideshow(graph, options, keys, paused)
        if (paused) Text("Paused", Modifier.align(Alignment.TopEnd).then(SafeArea).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp)).padding(horizontal = 16.dp, vertical = 8.dp), color = Color.White, fontSize = 18.sp)
    }
}
