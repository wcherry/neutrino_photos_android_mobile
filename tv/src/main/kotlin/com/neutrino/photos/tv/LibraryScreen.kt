package com.neutrino.photos.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MotionPhotosOn
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import com.neutrino.photos.core.media.FlatTimeline
import com.neutrino.photos.core.model.Album
import com.neutrino.photos.core.model.MediaItem
import com.neutrino.shared.core.api.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.LocalDate

private const val COLUMNS = 6

/** What can be on screen over Home. Each is left by Back, to the one under it. */
private sealed interface Screen {
    data object All : Screen
    /** Favorites, or one album: the photos are fetched when it opens. */
    data class Collection(val title: String, val album: Album?) : Screen
    /** The photos as they were when one was opened, so a refresh doesn't move them under the viewer. */
    data class Viewer(val photos: List<MediaItem>, val start: Int) : Screen
    data object SlideshowSetup : Screen
    data object Playing : Screen
    data object Settings : Screen
}

/** Home, and whatever was opened from it. */
@Composable
fun LibraryScreen(graph: TvGraph) {
    val timeline by graph.timeline.collectAsState()
    val error by graph.library.error.collectAsState()
    val unreachable by graph.library.unreachable.collectAsState()
    val albums by graph.albums.albums.collectAsState()
    val stack = remember { mutableStateListOf<Screen>() }
    val home = remember { HomeState() }
    /** The photo each grid's focus returns to. */
    val focused = remember { mutableStateMapOf<Screen, String>() }
    var today by remember { mutableStateOf(LocalDate.now()) }
    val rows by produceState<List<PhotoRow>?>(null, timeline, today) {
        val from = timeline
        value = if (from == null || from.photos.isEmpty()) null else withContext(Dispatchers.Default) { PhotoRow.of(from, today) }
    }

    LifecycleStartEffect(Unit) {
        today = LocalDate.now()
        graph.refresh()
        onStopOrDispose { }
    }

    fun open(screen: Screen) { stack += screen }
    fun back() { stack.removeLastOrNull() }
    val top = stack.lastOrNull()
    val shown = timeline
    val notice = if (unreachable) "Offline" else null
    BackHandler(top is Screen.All || top is Screen.Collection) { focused.remove(top); graph.closeAlbum(); back() }

    @Composable
    fun Photos(screen: Screen, of: FlatTimeline, title: String?) = Grid(
        graph, of, focused[screen], title, notice, onFocused = { focused[screen] = it },
        onOpen = { open(Screen.Viewer(of.photos, it)) }, onSlideshow = { open(Screen.SlideshowSetup) }, onSettings = { open(Screen.Settings) },
    )

    when {
        top is Screen.Playing -> SlideshowScreen(graph) { back() }
        top is Screen.SlideshowSetup -> SlideshowSetupScreen(graph, onStart = { open(Screen.Playing) }, onBack = { back() })
        top is Screen.Settings -> SettingsScreen(graph) { back() }
        top is Screen.Viewer -> ViewerScreen(graph, top.photos, top.start) { index ->
            back()
            val under = stack.lastOrNull()
            if (under != null) focused[under] = top.photos[index].id
            // On Home it is the row's tile, when they are still within the row.
            else home.focused?.let { (row, _) -> if (rows?.any { r -> r.key == row && r.shown.any { it.id == top.photos[index].id } } == true) home.focused = row to top.photos[index].id }
        }
        shown == null && (error != null || unreachable) -> Message("Couldn’t load your library", if (unreachable) "The server can’t be reached. Check this TV’s connection." else error) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                FocusedButton("Try again") { graph.refresh(force = true) }
                androidx.tv.material3.Button(onClick = { open(Screen.Settings) }) { androidx.tv.material3.Text("Settings") }
            }
        }
        shown == null -> Message("Loading your library…", "The first time can take a minute.", busy = true)
        shown.photos.isEmpty() -> Message("No photos yet", "Photos you add on your phone or the web will show here.") { FocusedButton("Settings") { open(Screen.Settings) } }
        top is Screen.All -> Photos(top, shown, null)
        top is Screen.Collection -> CollectionScreen(graph, top.album, shown) { Photos(top, it, top.title) }
        else -> rows?.let { ready ->
            HomeScreen(graph, home, ready, albums, notice,
                onOpen = { row, i -> open(Screen.Viewer(row.photos, i)) },
                onMore = { row -> open(if (row.key == PhotoRow.FAVORITES) Screen.Collection(row.title, null) else Screen.All) },
                onAlbum = { open(Screen.Collection(it.title, it)) },
                onAll = { open(Screen.All) }, onSlideshow = { open(Screen.SlideshowSetup) }, onSettings = { open(Screen.Settings) })
        }
    }
}

/** An album's photos, or the favorites when [album] is null, once they are here. */
@Composable
private fun CollectionScreen(graph: TvGraph, album: Album?, library: FlatTimeline, content: @Composable (FlatTimeline) -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    var photos by remember { mutableStateOf(album?.let { graph.openedAlbum(it.id) }) }
    LaunchedEffect(attempt) {
        if (photos != null) return@LaunchedEffect
        failure = null
        try {
            photos = graph.collection(album?.id, library)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = if (e is ApiException.Network) "The server can’t be reached. Check this TV’s connection." else e.message ?: "Try again in a moment."
        }
    }
    val ready = photos
    when {
        ready != null && ready.photos.isNotEmpty() -> content(ready)
        ready != null -> Message("Nothing here yet", "Press Back to go home.")
        failure != null -> Message("Couldn’t open this album", failure) { FocusedButton("Try again") { attempt++ } }
        else -> Message("Opening…", "", busy = true)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Grid(graph: TvGraph, timeline: FlatTimeline, focusedId: String?, title: String?, notice: String?, onFocused: (String) -> Unit, onOpen: (Int) -> Unit, onSlideshow: () -> Unit, onSettings: () -> Unit) {
    // Where to start, and where a month chosen on the left leads: one photo at a time is the target.
    val start = remember { timeline.photos.indexOfFirst { it.id == focusedId }.coerceAtLeast(0) }
    var target by remember { mutableIntStateOf(start) }
    var jumps by remember { mutableIntStateOf(0) }
    var current by remember { mutableIntStateOf(timeline.sectionOf(start)) }
    val request = remember { FocusRequester() }
    val rail = remember { FocusRequester() }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = above(timeline, start))

    LaunchedEffect(jumps) {
        val photo = target.coerceIn(timeline.photos.indices)
        val cell = timeline.cellOf(photo)
        if (jumps > 0) grid.scrollToItem(above(timeline, photo))
        // Focus can only go to a cell that has been laid out.
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.any { it.index == cell } }.first { it }
        withFrameNanos { }
        runCatching { request.requestFocus() }
    }

    Row(Modifier.fillMaxSize()) {
        Rail(timeline, current, title, notice, rail, onSlideshow, onSettings) { section ->
            target = timeline.sections[section].photo
            jumps++
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides Pivot) { LazyVerticalGrid(
            GridCells.Fixed(COLUMNS), Modifier.weight(1f).fillMaxHeight(), grid,
            contentPadding = PaddingValues(start = 16.dp, end = 48.dp, top = 27.dp, bottom = 27.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(
                timeline.cells.size,
                key = { i -> when (val c = timeline.cells[i]) { is FlatTimeline.Cell.Header -> "s-${c.section.key}"; is FlatTimeline.Cell.Photo -> c.item.id } },
                span = { i -> GridItemSpan(if (timeline.cells[i] is FlatTimeline.Cell.Header) maxLineSpan else 1) },
                contentType = { i -> timeline.cells[i] is FlatTimeline.Cell.Header },
            ) { i ->
                when (val cell = timeline.cells[i]) {
                    is FlatTimeline.Cell.Header -> Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), Arrangement.spacedBy(12.dp), Alignment.Bottom) {
                        Text(cell.section.title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
                        cell.section.subtitle?.let { Text(it, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    is FlatTimeline.Cell.Photo -> {
                        val section = timeline.sectionOf(cell.index)
                        val first = (cell.index - timeline.sections[section].photo) % COLUMNS == 0
                        Cell(graph, cell.item, Modifier
                            .then(if (cell.index == target) Modifier.focusRequester(request) else Modifier)
                            // Left from the first column always lands on this month, not on whichever is level with it.
                            .then(if (first) Modifier.onPreviewKeyEvent { e ->
                                if (e.key == Key.DirectionLeft && e.type == KeyEventType.KeyDown) { runCatching { rail.requestFocus() }; true } else false
                            } else Modifier)
                            .onFocusChanged { if (it.isFocused) { current = section; onFocused(cell.item.id) } },
                        ) { onOpen(cell.index) }
                    }
                }
            }
        } }
    }
}

/**
 * Keeps the focused row a third of the way down rather than at whichever edge it was reached from, so
 * the rows ahead are on screen, and laid out for the next press to land on.
 */
@OptIn(ExperimentalFoundationApi::class)
internal object Pivot : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - (containerSize - size) / 3
}

/** The cell to put at the top so the photo at [index] has its month's title, or the row before it, above. */
private fun above(timeline: FlatTimeline, index: Int): Int {
    val section = timeline.sections.getOrNull(timeline.sectionOf(index)) ?: return 0
    val row = (index - section.photo) / COLUMNS
    return if (row == 0) section.cell else section.cell + 1 + (row - 1) * COLUMNS
}

/** Slideshow and Settings, or the [title] of an album, then every month: OK on one takes the grid there. */
@Composable
private fun Rail(timeline: FlatTimeline, current: Int, title: String?, notice: String?, request: FocusRequester, onSlideshow: () -> Unit, onSettings: () -> Unit, onMonth: (Int) -> Unit) {
    val list = rememberLazyListState(maxOf(0, current - 4))
    var inside by remember { mutableStateOf(false) }
    // Follows the grid, but holds still while someone is choosing.
    LaunchedEffect(current) { if (!inside) list.scrollToItem(maxOf(0, current - 4)) }
    Column(Modifier.width(216.dp).fillMaxHeight().padding(start = 40.dp, top = 27.dp).onFocusChanged { inside = it.hasFocus }) {
        if (title != null) Text(title, Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground)
        else {
            RailItem("Slideshow", icon = Icons.Filled.Slideshow, onClick = onSlideshow)
            RailItem("Settings", icon = Icons.Filled.Settings, onClick = onSettings)
        }
        notice?.let { Text(it, Modifier.padding(start = 12.dp, top = 4.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        LazyColumn(Modifier.weight(1f).padding(top = 12.dp), list, contentPadding = PaddingValues(bottom = 27.dp)) {
            items(timeline.sections.size, key = { timeline.sections[it].key }) { i ->
                RailItem(timeline.sections[i].title, selected = i == current, modifier = if (i == current) Modifier.focusRequester(request) else Modifier) { onMonth(i) }
            }
        }
    }
}

@Composable
private fun RailItem(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, selected: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick, modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent,
            contentColor = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            focusedContainerColor = Color.White, focusedContentColor = Color.Black,
        ),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            icon?.let { androidx.tv.material3.Icon(it, null, Modifier.size(18.dp)) }
            androidx.tv.material3.Text(label, fontSize = 15.sp, maxLines = 1)
        }
    }
}

@Composable
internal fun Cell(graph: TvGraph, item: MediaItem, modifier: Modifier, onClick: () -> Unit) = Cell(graph to item, modifier, onClick)

/** A square to press: a photo with its marks, or with no [photo] just [content]. */
@Composable
internal fun Cell(photo: Pair<TvGraph, MediaItem>?, modifier: Modifier, onClick: () -> Unit, content: @Composable BoxScope.() -> Unit = {}) {
    Surface(
        onClick, modifier.aspectRatio(1f),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(6.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(3.dp, Color.White), shape = RoundedCornerShape(6.dp))),
        colors = ClickableSurfaceDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        photo?.let { (graph, item) ->
            Cover(graph, item, Modifier.fillMaxSize(), ContentScale.Crop)
            when {
                item.kind == MediaItem.Kind.VIDEO -> Badge(Icons.Filled.PlayCircle, Modifier.align(Alignment.TopEnd))
                item.isMotion -> Badge(Icons.Filled.MotionPhotosOn, Modifier.align(Alignment.TopEnd))
            }
            if (item.isStarred) Badge(Icons.Filled.Star, Modifier.align(Alignment.BottomStart))
        }
        content()
    }
}

/** An item's cover, or an icon while it has none. */
@Composable
internal fun Cover(graph: TvGraph, item: MediaItem, modifier: Modifier, contentScale: ContentScale) {
    var cover by remember(item.fileId) { mutableStateOf(graph.images.cover(item)) }
    LaunchedEffect(item.fileId, item.thumbnailUrl) {
        if (cover == null) {
            // Held Down, rows go by faster than they can be fetched: only what stays is asked for.
            delay(PASSING_MILLIS)
            cover = graph.images.loadCover(item)
        }
    }
    val image = cover
    if (image != null) Image(image, item.displayName, modifier, contentScale = contentScale)
    else Box(modifier, contentAlignment = Alignment.Center) {
        Icon(if (item.kind == MediaItem.Kind.VIDEO) Icons.Filled.PlayCircle else Icons.Outlined.Image, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private const val PASSING_MILLIS = 80L

@Composable
private fun Badge(icon: ImageVector, modifier: Modifier) =
    Icon(icon, null, modifier.padding(6.dp).size(18.dp).background(Color.Black.copy(alpha = 0.4f), CircleShape).padding(1.dp), tint = Color.White)
