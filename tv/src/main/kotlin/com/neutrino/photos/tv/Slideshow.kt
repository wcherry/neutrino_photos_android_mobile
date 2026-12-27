package com.neutrino.photos.tv

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neutrino.photos.core.media.SlideOrder
import com.neutrino.photos.core.model.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** What the slideshow plays, and how. The screensaver uses the same. */
data class SlideshowOptions(
    val source: Source = Source.Everything,
    val seconds: Int = 10,
    val shuffle: Boolean = true,
    val motion: Boolean = true,
    val dates: Boolean = false,
) {
    sealed interface Source {
        data object Everything : Source
        data object Favorites : Source
        data class Album(val id: String, val title: String) : Source
    }

    companion object {
        val SECONDS = listOf(5, 10, 20, 30, 60)
    }
}

/** [SlideshowOptions] kept on this TV, and forgotten with the account: an album's name is private too. */
class SlideshowStore(private val prefs: SharedPreferences) {
    private val _options = MutableStateFlow(read())
    val options: StateFlow<SlideshowOptions> = _options

    fun set(options: SlideshowOptions) {
        _options.value = options
        val (kind, album) = when (val s = options.source) {
            SlideshowOptions.Source.Everything -> "all" to null
            SlideshowOptions.Source.Favorites -> "favorites" to null
            is SlideshowOptions.Source.Album -> "album" to s
        }
        prefs.edit().putString("$KEY.source", kind).putString("$KEY.album", album?.id).putString("$KEY.albumTitle", album?.title)
            .putInt("$KEY.seconds", options.seconds).putBoolean("$KEY.shuffle", options.shuffle)
            .putBoolean("$KEY.motion", options.motion).putBoolean("$KEY.dates", options.dates).apply()
    }

    fun clear() {
        prefs.edit().apply { for (k in listOf("source", "album", "albumTitle", "seconds", "shuffle", "motion", "dates")) remove("$KEY.$k") }.commit()
        _options.value = SlideshowOptions()
    }

    private fun read(): SlideshowOptions {
        val default = SlideshowOptions()
        val album = prefs.getString("$KEY.album", null)
        return SlideshowOptions(
            source = when (prefs.getString("$KEY.source", null)) {
                "favorites" -> SlideshowOptions.Source.Favorites
                "album" -> album?.let { SlideshowOptions.Source.Album(it, prefs.getString("$KEY.albumTitle", null).orEmpty()) } ?: default.source
                else -> default.source
            },
            seconds = prefs.getInt("$KEY.seconds", default.seconds).takeIf { it in SlideshowOptions.SECONDS } ?: default.seconds,
            shuffle = prefs.getBoolean("$KEY.shuffle", default.shuffle),
            motion = prefs.getBoolean("$KEY.motion", default.motion),
            dates = prefs.getBoolean("$KEY.dates", default.dates),
        )
    }

    private companion object { const val KEY = "nphototv.slideshow" }
}

enum class SlideshowKey { NEXT, BACK, PAUSE }

private class Slide(val item: MediaItem, val image: ImageBitmap, val number: Int)

/** Finds the photos for [options] and plays them until it leaves the screen. */
@Composable
fun Slideshow(graph: TvGraph, options: SlideshowOptions, keys: Channel<SlideshowKey>, paused: Boolean) {
    val timeline by graph.timeline.collectAsState()
    var photos by remember { mutableStateOf<List<MediaItem>?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(options.source, timeline != null) {
        while (photos == null) {
            // An album that can't be read is waited for. Playing everything instead could put on the
            // room's screen just what the album was chosen to leave out.
            note = try {
                val found = graph.slides(options.source)
                if (found == null) null else if (found.isEmpty()) "There are no photos here yet." else { photos = found; null }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "This album can’t be loaded right now."
            }
            if (photos == null) delay(RETRY_MILLIS)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val ready = photos
        if (ready != null) Player(graph, ready, options, keys, paused)
        else note?.let { Text(it, color = Color.White, fontSize = 22.sp) } ?: CircularProgressIndicator(color = Color.White)
    }
}

@Composable
private fun Player(graph: TvGraph, photos: List<MediaItem>, options: SlideshowOptions, keys: Channel<SlideshowKey>, paused: Boolean) {
    var slide by remember { mutableStateOf<Slide?>(null) }
    var stuck by remember { mutableStateOf(false) }

    LaunchedEffect(photos, options, paused) {
        val order = graph.slideOrder(photos, options)
        var number = slide?.number ?: 0
        var failures = 0
        var forward = true
        // Resuming from a pause gives the photo showing its full time again.
        var index = if (slide == null) order.next() else -1
        while (true) {
            if (index >= 0) {
                val item = photos[index]
                val image = graph.slide(item)
                if (image == null) {
                    failures++
                    // Offline with nothing kept, or a key that opens none of it: slow down rather than spin.
                    if (failures >= minOf(MANY, photos.size)) { stuck = slide == null; delay(RETRY_MILLIS) }
                    // The server is probably gone: go on with what this TV has, trying a new one now and then.
                    val kept = if (failures >= 2) withContext(Dispatchers.IO) { graph.content.kept(photos) } else emptyList()
                    index = if (kept.isNotEmpty()) kept.random() else if (forward) order.next() else order.back()
                    if (photos.size == 1) delay(RETRY_MILLIS)
                    continue
                }
                // What fills the screen beside it; not worth holding the photo back for.
                graph.scope.async { graph.images.loadCover(item) }.let { cover -> withTimeoutOrNull(COVER_MILLIS) { cover.await() } }
                failures = 0
                stuck = false
                slide = Slide(item, image, ++number)
            }
            val shownAt = SystemClock.elapsedRealtime()
            val ahead = launch {
                for (i in order.peek(2)) try {
                    graph.images.loadPhoto(photos[i], graph::viewable)
                    graph.images.loadCover(photos[i])
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Skipped when its turn comes.
                }
            }
            val key = if (paused) keys.receive() else withTimeoutOrNull(options.seconds * 1000L - (SystemClock.elapsedRealtime() - shownAt)) { keys.receive() }
            // Off the photo's way when a key wants it now; a photo already arriving is left to finish.
            if (key != null) ahead.cancel()
            forward = key != SlideshowKey.BACK
            index = if (forward) order.next() else order.back()
        }
    }

    val current = slide
    if (current == null) {
        if (stuck) Text("These photos can’t be opened right now.", color = Color.White, fontSize = 22.sp) else CircularProgressIndicator(color = Color.White)
        return
    }
    Crossfade(current, animationSpec = tween(FADE_MILLIS), label = "slide") { shown -> SlidePage(graph, shown, options, paused) }
}

@Composable
private fun SlidePage(graph: TvGraph, slide: Slide, options: SlideshowOptions, paused: Boolean) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(paused, options.motion) {
        if (options.motion && !paused) {
            val whole = options.seconds * 1000 + 2 * FADE_MILLIS
            progress.animateTo(1f, tween(((1 - progress.value) * whole).toInt().coerceAtLeast(1), easing = LinearEasing))
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // The photo is never cropped to the screen; its own cover, dimmed, fills what it leaves.
        graph.images.cover(slide.item)?.let { Image(it, null, Modifier.fillMaxSize().alpha(0.25f), contentScale = ContentScale.Crop) }
        Image(slide.image, slide.item.displayName, Modifier.fillMaxSize().graphicsLayer {
            // In on one, out on the next, drifting a different way each time.
            val p = if (slide.number % 2 == 0) progress.value else 1 - progress.value
            val zoom = if (options.motion) 1f + 0.08f * p else 1f
            scaleX = zoom; scaleY = zoom
            if (options.motion) translationX = size.width * 0.02f * (if (slide.number % 4 < 2) p else -p)
        }, contentScale = ContentScale.Fit)
        if (options.dates) Text(
            DATE.format(slide.item.timelineDate.atZone(ZoneId.systemDefault())), Modifier.align(Alignment.BottomStart).padding(horizontal = 48.dp, vertical = 27.dp),
            color = Color.White, fontSize = 22.sp, style = TextStyle(shadow = Shadow(Color.Black, blurRadius = 8f)),
        )
    }
}

private val DATE = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
private const val FADE_MILLIS = 1200
private const val RETRY_MILLIS = 15_000L
private const val COVER_MILLIS = 2_000L
private const val MANY = 10
