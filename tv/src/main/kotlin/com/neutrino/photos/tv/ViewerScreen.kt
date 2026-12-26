package com.neutrino.photos.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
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
 */
@Composable
fun ViewerScreen(graph: TvGraph, photos: List<MediaItem>, start: Int, onBack: (Int) -> Unit) {
    var index by remember { mutableIntStateOf(start) }
    var forward by remember { mutableStateOf(true) }
    var caption by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    BackHandler { onBack(index) }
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
            when (event.key) {
                Key.DirectionRight -> { forward = true; index = minOf(index + 1, photos.lastIndex) }
                Key.DirectionLeft -> { forward = false; index = maxOf(index - 1, 0) }
                Key.DirectionUp -> caption = true
                Key.DirectionDown -> caption = false
                Key.DirectionCenter, Key.Enter -> caption = !caption
                else -> return@onKeyEvent false
            }
            true
        }.focusable(),
    ) {
        val item = photos[index]
        key(item.id) { Page(graph, item) }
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
        else Cover(graph, item, Modifier.fillMaxSize(), ContentScale.Fit)
        val note = failure ?: if (isPhoto) null else "Videos can’t be played on the TV yet."
        if (note != null) Text(note, Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 24.dp, vertical = 12.dp), color = Color.White, fontSize = 20.sp)
        else if (image == null) CircularProgressIndicator(Modifier.align(Alignment.BottomEnd).padding(48.dp), color = Color.White)
    }
}
