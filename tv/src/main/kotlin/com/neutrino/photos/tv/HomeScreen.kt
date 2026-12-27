package com.neutrino.photos.tv

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neutrino.photos.core.media.FlatTimeline
import com.neutrino.photos.core.media.Memories
import com.neutrino.photos.core.model.Album
import com.neutrino.photos.core.model.MediaItem
import java.time.LocalDate
import java.time.ZoneId

/** A row draws [shown], some of [photos]; opening one goes on through all of them. */
class PhotoRow(val key: String, val title: String, val photos: List<MediaItem>, val shown: List<MediaItem> = photos.take(SHOWN), val captions: List<String>? = null, val more: Boolean = false) {
    companion object {
        const val SHOWN = 40
        private const val A_YEAR = 10
        const val RECENT = "recent"
        const val FAVORITES = "favorites"

        /** Goes through the whole library: not for the main thread. */
        fun of(timeline: FlatTimeline, today: LocalDate): List<PhotoRow> = listOfNotNull(
            Memories.of(timeline.photos, today)?.let { memories ->
                // One busy day would push every other year off the end.
                val years = memories.photos.groupBy { LocalDate.ofInstant(it.timelineDate, ZoneId.systemDefault()).year }.mapValues { it.value.take(A_YEAR) }
                PhotoRow("memories", if (memories.exact) "On this day" else "This week in past years", memories.photos,
                    years.values.flatten(), years.flatMap { (year, photos) -> photos.map { year.toString() } })
            },
            PhotoRow(RECENT, "Recent", timeline.photos, more = timeline.photos.size > SHOWN),
            timeline.photos.filter { it.isStarred }.takeIf { it.isNotEmpty() }?.let { PhotoRow(FAVORITES, "Favorites", it, more = it.size > SHOWN) },
        )
    }
}

/** Where Home was scrolled and focused, kept while something else is on screen. */
@Stable
class HomeState {
    val list = LazyListState()
    private val rows = HashMap<String, LazyListState>()
    /** The row and the item in it that focus returns to; null for the first photo. */
    var focused by mutableStateOf<Pair<String, String>?>(null)

    fun row(key: String) = rows.getOrPut(key) { LazyListState() }
}

private const val ALBUMS = "albums"
private const val MENU = "menu"
private const val MORE = "more"

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    graph: TvGraph, state: HomeState, rows: List<PhotoRow>, albums: List<Album>, notice: String?,
    onOpen: (PhotoRow, Int) -> Unit, onMore: (PhotoRow) -> Unit, onAlbum: (Album) -> Unit,
    onAll: () -> Unit, onSlideshow: () -> Unit, onSettings: () -> Unit,
) {
    val request = remember { FocusRequester() }
    // Only what is still there can take focus back: a refresh, or time away, may have removed it. When
    // it goes while it has the focus, the system would give that to the menu, away from the photos.
    val target = remember(rows, albums) {
        val (row, item) = state.focused ?: (null to null)
        val there = when (row) {
            null -> false
            MENU -> true
            ALBUMS -> albums.any { it.id == item }
            else -> rows.firstOrNull { it.key == row }?.let { r -> (item == MORE && r.more) || r.shown.any { it.id == item } } ?: false
        }
        if (there) state.focused!! else rows.first().let { it.key to it.shown.first().id }
    }
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(target) {
        if (entered && state.focused == target) return@LaunchedEffect
        if (state.focused != target) {
            state.list.scrollToItem(0)
            state.row(target.first).scrollToItem(0)
        }
        entered = true
        // Focus can only go to what has been laid out.
        repeat(FOCUS_FRAMES) {
            withFrameNanos { }
            if (runCatching { request.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    fun place(row: String, item: String) = Modifier
        .then(if (target == row to item) Modifier.focusRequester(request) else Modifier)
        .onFocusChanged { if (it.isFocused) state.focused = row to item }

    CompositionLocalProvider(LocalBringIntoViewSpec provides Pivot) {
        LazyColumn(Modifier.fillMaxSize(), state.list, contentPadding = PaddingValues(vertical = 27.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            item(MENU) {
                Row(Modifier.padding(horizontal = 48.dp).focusRestorer(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    MenuButton("All photos", Icons.Filled.PhotoLibrary, place(MENU, "all"), onAll)
                    MenuButton("Slideshow", Icons.Filled.Slideshow, place(MENU, "slideshow"), onSlideshow)
                    MenuButton("Settings", Icons.Filled.Settings, place(MENU, "settings"), onSettings)
                    notice?.let { Text(it, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            for (row in rows) item(row.key) {
                Shelf(row.title, state.row(row.key)) {
                    itemsIndexed(row.shown, key = { _, it -> it.id }) { i, item ->
                        Column(Modifier.width(TILE)) {
                            Cell(graph, item, place(row.key, item.id)) { onOpen(row, row.photos.indexOf(item)) }
                            row.captions?.getOrNull(i)?.let { Caption(it) }
                        }
                    }
                    if (row.more) item(MORE) {
                        Cell(null, place(row.key, MORE).width(TILE), { onMore(row) }) {
                            Text("See all", Modifier.align(Alignment.Center), fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
            if (albums.isNotEmpty()) item(ALBUMS) {
                Shelf("Albums", state.row(ALBUMS)) {
                    itemsIndexed(albums, key = { _, it -> it.id }) { _, album ->
                        Column(Modifier.width(TILE)) {
                            var cover by remember(album.id) { mutableStateOf<MediaItem?>(null) }
                            LaunchedEffect(album.id, album.coverPhotoId) { cover = graph.albumCover(album) }
                            Cell(cover?.let { graph to it }, place(ALBUMS, album.id), { onAlbum(album) })
                            Caption(album.title)
                            Text(if (album.photoCount == 1) "1 item" else "${album.photoCount} items", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

private val TILE = 132.dp
private const val FOCUS_FRAMES = 30

@Composable
private fun Shelf(title: String, state: LazyListState, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column {
        Text(title, Modifier.padding(start = 48.dp, bottom = 8.dp), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
        // Coming back to a row goes to where it was left, not to whatever is above or below.
        LazyRow(Modifier.focusRestorer(), state, contentPadding = PaddingValues(horizontal = 48.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun Caption(text: String) =
    Text(text, Modifier.padding(top = 8.dp), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground)

@Composable
private fun MenuButton(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    androidx.tv.material3.Button(onClick, modifier, colors = androidx.tv.material3.ButtonDefaults.colors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface)) {
        androidx.tv.material3.Icon(icon, null, Modifier.size(18.dp))
        androidx.tv.material3.Text(label, Modifier.padding(start = 8.dp), fontSize = 15.sp)
    }
}
