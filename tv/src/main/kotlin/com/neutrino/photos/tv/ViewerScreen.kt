package com.neutrino.photos.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MotionPhotosOn
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neutrino.photos.core.model.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * One photo, full screen. Left and right move, up or OK shows its date, Back returns to the grid at
 * the photo last seen. Opens on the cover the grid has, then the preview.
 *
 * OK plays a video or a photo that moves. While a video runs, OK pauses it, left and right skip ten
 * seconds, and Back stops it; left and right leave a moving photo as they would any other.
 */
@Composable
fun ViewerScreen(graph: TvGraph, photos: List<MediaItem>, start: Int, onBack: (Int) -> Unit) {
    var index by remember { mutableIntStateOf(start) }
    var forward by remember { mutableStateOf(true) }
    var caption by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val context = LocalContext.current
    var playback by remember { mutableStateOf<Playback?>(null) }
    val isVideo = photos[index].kind == MediaItem.Kind.VIDEO
    fun play() { caption = false; playback = Playback(context, graph, photos[index]) }
    BackHandler { if (playback != null) playback = null else onBack(index) }
    LaunchedEffect(playback?.ended) { if (playback?.ended == true) playback = null }
    LaunchedEffect(Unit) { focus.requestFocus() }

    // The next two the way they are going, and the one behind: opening one takes this TV about a second.
    LaunchedEffect(index) {
        // After the one showing, which `Page` loads: they would share this TV's processor.
        delay(PASSING_MILLIS)
        withTimeoutOrNull(OWN_TURN_MILLIS) {
            while (photos[index].kind == MediaItem.Kind.PHOTO && graph.images.photo(photos[index]) == null) delay(50)
        }
        val step = if (forward) 1 else -1
        for (i in listOf(index + step, index + 2 * step, index - step)) {
            val item = photos.getOrNull(i)?.takeIf { it.kind == MediaItem.Kind.PHOTO } ?: continue
            try {
                graph.images.loadPhoto(item, graph::viewable)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // It will say why if they reach it.
            }
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val video = playback?.takeIf { isVideo && it.failure == null }
            when (event.key) {
                Key.DirectionRight -> if (video != null) video.forward() else { playback = null; forward = true; index = minOf(index + 1, photos.lastIndex) }
                Key.DirectionLeft -> if (video != null) video.back() else { playback = null; forward = false; index = maxOf(index - 1, 0) }
                Key.DirectionUp -> caption = true
                Key.DirectionDown -> caption = false
                Key.DirectionCenter, Key.Enter, Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> when {
                    // A held button would start and stop it over and over.
                    event.nativeKeyEvent.repeatCount > 0 -> Unit
                    video != null -> video.toggle()
                    playback != null -> playback = null
                    isVideo || photos[index].isMotion -> play()
                    else -> caption = !caption
                }
                else -> return@onKeyEvent false
            }
            true
        }.focusable(),
    ) {
        val item = photos[index]
        val running = playback
        if (running != null) key(running) { VideoStage(running) }
        if (running?.showing != true) key(item.id) { Page(graph, item) }
        if (running == null) PlayHint(item, Modifier.align(if (isVideo) Alignment.Center else Alignment.BottomEnd)) else {
            Progress(running, Modifier.align(Alignment.BottomCenter))
            if (isVideo) VideoTime(running, Modifier.align(Alignment.BottomStart))
        }
        if (caption) Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 48.dp, vertical = 27.dp)) {
            Text(DATE.format(item.timelineDate.atZone(ZoneId.systemDefault())), fontSize = 24.sp, color = Color.White)
            Text("${item.displayName}  ·  ${index + 1} of ${photos.size}", fontSize = 16.sp, color = Color.White.copy(alpha = 0.7f), maxLines = 1)
        }
    }
}

private val DATE = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.FULL, FormatStyle.SHORT)
/** Long enough that holding an arrow doesn't fetch every photo on the way past. */
private const val PASSING_MILLIS = 150L
private const val OWN_TURN_MILLIS = 5_000L

@Composable
private fun Page(graph: TvGraph, item: MediaItem) {
    var photo by remember { mutableStateOf(graph.images.photo(item)) }
    var failure by remember { mutableStateOf<String?>(null) }
    val isPhoto = item.kind == MediaItem.Kind.PHOTO
    if (isPhoto) LaunchedEffect(Unit) {
        if (photo != null) return@LaunchedEffect
        delay(PASSING_MILLIS)
        try {
            photo = graph.images.loadPhoto(item, graph::viewable)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.message ?: "This photo can’t be opened."
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val image = photo
        if (image != null) Image(image, item.displayName, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        // Without a cover it draws an icon, which would show through the play button.
        else if (isPhoto || item.thumbnailUrl != null) Cover(graph, item, Modifier.fillMaxSize(), ContentScale.Fit)
        val note = failure
        if (note != null) Note(note, Modifier.align(Alignment.BottomCenter))
        else if (isPhoto && image == null) CircularProgressIndicator(Modifier.align(Alignment.BottomEnd).padding(48.dp), color = Color.White)
    }
}

@Composable
private fun Note(text: String, modifier: Modifier) =
    Text(text, modifier.padding(bottom = 48.dp).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 24.dp, vertical = 12.dp), color = Color.White, fontSize = 20.sp)

/** What OK will do here, on a video or a photo that moves. */
@Composable
private fun PlayHint(item: MediaItem, modifier: Modifier) {
    if (item.kind == MediaItem.Kind.VIDEO) Icon(Icons.Filled.PlayCircle, "Play", modifier.size(96.dp), tint = Color.White.copy(alpha = 0.9f))
    else if (item.isMotion) Row(
        modifier.padding(horizontal = 48.dp, vertical = 27.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape).padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.MotionPhotosOn, null, Modifier.size(20.dp), tint = Color.White)
        Text(if (item.isLivePhoto) "Live" else "Motion", color = Color.White, fontSize = 14.sp)
    }
}

/** Why nothing is moving yet, or why it won't. */
@Composable
private fun Progress(playback: Playback, modifier: Modifier) {
    val failure = playback.failure
    val downloaded = playback.downloaded
    when {
        failure != null -> Note(failure, modifier)
        downloaded != null -> Note("Downloading… ${(downloaded * 100).toInt()}%", modifier)
        playback.waiting -> CircularProgressIndicator(modifier.padding(48.dp), color = Color.White)
    }
}
