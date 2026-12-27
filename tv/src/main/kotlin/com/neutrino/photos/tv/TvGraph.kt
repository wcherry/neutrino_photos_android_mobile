package com.neutrino.photos.tv

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import com.neutrino.photos.core.api.PhotosApi
import com.neutrino.photos.core.media.FlatTimeline
import com.neutrino.photos.core.media.Grouping
import com.neutrino.photos.core.media.SlideOrder
import com.neutrino.photos.core.media.Timeline
import com.neutrino.photos.core.model.Album
import com.neutrino.photos.core.model.MediaItem
import com.neutrino.photos.core.service.AlbumService
import com.neutrino.photos.core.service.MediaContentService
import com.neutrino.photos.core.service.PhotoLibrary
import com.neutrino.photos.core.service.Video
import com.neutrino.shared.android.NeutrinoAccount
import com.neutrino.shared.core.api.ApiException
import com.neutrino.shared.core.api.NeutrinoApps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Every long-lived object, built once per process. Main-thread confined. */
class TvGraph(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val account = NeutrinoAccount(context, NeutrinoApps.photosTv, "NeutrinoPhotosTV-Android/${BuildConfig.VERSION_NAME}") { http, auth -> PhotosApi(http, auth) }
    val content = MediaContentService(account.api, { account.keys.keyring() }, File(context.cacheDir, "photos"), CACHE_BYTES)
    val library = PhotoLibrary(account.api, scope, File(context.noBackupFilesDir, "photos/library.json"), readCacheNow = false, includeDrive = true)
    val images = TvImages(content)
    val albums = AlbumService(account.api, scope)
    val slideshow = SlideshowStore(account.settings.prefs)
    /** The ids last seen in the slideshow's album, to play it offline. */
    private val albumFile = File(context.noBackupFilesDir, "photos/slideshow-album.txt")
    private var order: Triple<List<MediaItem>, Boolean, SlideOrder>? = null

    private val albumCovers = HashMap<String, Pair<Int, MediaItem>>()

    /** The library as the grid draws it; null until the TV has looked. */
    private val _timeline = MutableStateFlow<FlatTimeline?>(null)
    val timeline: StateFlow<FlatTimeline?> = _timeline

    private var refreshing: Job? = null
    private var refreshedAt = 0L
    private var previewIndex: Job? = null
    val setup = TvSetup(account, scope)

    private val prefs = account.settings.prefs

    init {
        content.onDownloaded = { Log.i(LOG_TAG, "${it.bytes / 1024} KB: network ${it.waitMillis} ms, decrypt ${it.openMillis} ms") }
        account.onSignOut(::wipe)
        // A wipe the process did not live to finish.
        if (!account.auth.isSignedIn && prefs.contains(KEY_USER)) wipe()
        scope.launch {
            account.signedIn.collect { signedIn ->
                if (signedIn) account.auth.userId?.let { prefs.edit().putString(KEY_USER, it).commit() }
            }
        }
        // Off the main thread throughout: sorting tens of thousands of photos takes this processor a while.
        scope.launch(Dispatchers.Default) { library.items.collect { rebuild(it) } }
        scope.launch(Dispatchers.IO) { content.trimThumbnails(THUMBNAIL_BYTES) }
        if (account.auth.isSignedIn && account.keys.hasKey) {
            scope.launch { runCatching { account.keys.pullKeyFile() }.onSuccess { account.keyringChanged() } }
        }
    }

    private fun rebuild(items: List<MediaItem>) {
        // Empty before the first answer means "not known yet", which the screen words differently.
        if (items.isEmpty() && _timeline.value == null) return
        _timeline.value = FlatTimeline(Timeline.sections(Timeline.visible(items), Grouping.MONTH))
    }

    /** Asks the server what the library holds now, at most every [REFRESH_MILLIS]. */
    fun refresh(force: Boolean = false) {
        if (refreshing?.isActive == true) return
        if (!force && refreshedAt != 0L && SystemClock.elapsedRealtime() - refreshedAt < REFRESH_MILLIS) return
        scope.launch { albums.load() }
        previewIndex = scope.launch(Dispatchers.Default) { content.refreshPreviewIndex() }
        refreshing = scope.launch(Dispatchers.Default) {
            val start = SystemClock.elapsedRealtime()
            library.restore()
            Log.i(LOG_TAG, "saved library: ${library.items.value.size} items in ${SystemClock.elapsedRealtime() - start} ms")
            library.load()
            if (library.error.value == null && !library.unreachable.value) {
                refreshedAt = SystemClock.elapsedRealtime()
                if (library.items.value.isEmpty()) _timeline.value = FlatTimeline(emptyList())
                Log.i(LOG_TAG, "library: ${library.items.value.size} items, ${library.items.value.count { it.isDriveOnly }} only in Drive, in ${refreshedAt - start} ms")
            }
        }
    }

    /** The preview when there is one. Waits for the list of them, or a new TV would fetch the whole original. */
    suspend fun viewable(item: MediaItem): File {
        if (item.fileId !in content.previews && content.cachedOriginal(item) == null) previewIndex?.join()
        return content.viewable(item)
    }

    /** The album last opened: Back from one of its photos returns to it without asking again. */
    private var opened: Pair<String, FlatTimeline>? = null

    /** Opened again from Home, an album is asked for afresh. */
    fun closeAlbum() { opened = null }

    fun openedAlbum(id: String): FlatTimeline? = opened?.takeIf { it.first == id }?.second

    /** The photos of an album, or the favorites in [library] when [album] is null, by month. */
    suspend fun collection(album: String?, library: FlatTimeline): FlatTimeline = withContext(Dispatchers.Default) {
        val photos = if (album == null) library.photos.filter { it.isStarred } else Timeline.visible(albums.items(album).filter { it.deletedAt == null })
        FlatTimeline(Timeline.sections(photos, Grouping.MONTH))
    }.also { if (album != null) opened = album to it }

    /** The album's own cover, or its first photo when it names none that is still in the library. */
    suspend fun albumCover(album: Album): MediaItem? {
        albumCovers[album.id]?.let { (count, item) -> if (count == album.photoCount && (album.coverPhotoId == null || album.coverPhotoId == item.id)) return item }
        val named = album.coverPhotoId?.let { id -> withContext(Dispatchers.Default) { library.items.value.firstOrNull { it.id == id } } }
        val cover = named ?: if (album.photoCount == 0) null else try {
            albums.items(album.id).firstOrNull { it.deletedAt == null }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return cover?.also { albumCovers[album.id] = album.photoCount to it }
    }

    /** What OK plays for [item]: the video itself, or what a Live or Motion Photo recorded around it. */
    suspend fun playable(item: MediaItem, progress: (Float) -> Unit): Video {
        if (item.kind == MediaItem.Kind.VIDEO) return content.video(item, progress)
        val clip = withContext(Dispatchers.Default) { Timeline.clipOf(item, library.items.value) }
        return if (clip != null) content.video(clip, progress) else Video.Stored(content.motionClip(item, null))
    }

    /** The photos of [source], newest first; null while the library is still loading. */
    suspend fun slides(source: SlideshowOptions.Source): List<MediaItem>? {
        val photos = when (source) {
            SlideshowOptions.Source.Everything -> timeline.value?.photos ?: return null
            SlideshowOptions.Source.Favorites -> timeline.value?.photos?.filter { it.isStarred } ?: return null
            is SlideshowOptions.Source.Album -> albumPhotos(source.id) ?: return null
        }
        return photos.filter { it.kind == MediaItem.Kind.PHOTO }
    }

    /**
     * An album from the server, or by the ids last seen in it when the server can't be reached or is
     * slow to answer. The request runs on past that, so the ids are right the next time.
     */
    private suspend fun albumPhotos(id: String): List<MediaItem>? {
        val asked = scope.async {
            runCatching {
                albums.items(id).filter { it.deletedAt == null }.also { items ->
                    withContext(Dispatchers.IO) { runCatching { albumFile.parentFile?.mkdirs(); albumFile.writeText((listOf(id) + items.map { it.id }).joinToString("\n")) } }
                }
            }
        }
        val answer = withTimeoutOrNull(ALBUM_MILLIS) { asked.await() }
        if (answer == null || answer.exceptionOrNull() is ApiException.Network) {
            val saved = withContext(Dispatchers.IO) { runCatching { albumFile.readLines() }.getOrDefault(emptyList()) }
            if (saved.firstOrNull() == id) {
                val ids = saved.drop(1).toSet()
                return timeline.value?.photos?.filter { it.id in ids }
            }
        }
        return asked.await().getOrThrow()
    }

    /**
     * A photo for the slideshow, or null when it doesn't come in time. The load is the graph's, not
     * the caller's: a request stuck on a dead connection can't be interrupted, only left behind.
     */
    suspend fun slide(item: MediaItem): ImageBitmap? {
        val load = scope.async { runCatching { images.loadPhoto(item, ::viewable) } }
        return withTimeoutOrNull(SLIDE_MILLIS) { load.await() }?.getOrElse {
            Log.i(LOG_TAG, "slide skipped: ${it.javaClass.simpleName}")
            null
        }
    }

    /** Kept across a pause, so resuming goes on from the same place in the same shuffle. */
    fun slideOrder(photos: List<MediaItem>, options: SlideshowOptions): SlideOrder {
        order?.let { (of, shuffle, kept) -> if (of === photos && shuffle == options.shuffle) return kept }
        return SlideOrder(photos.size, options.shuffle).also { order = Triple(photos, options.shuffle, it) }
    }

    /**
     * Forgets the account: keyring, photos and listing. The phone apps keep the keyring on sign-out,
     * so signing back in needs no recovery kit. A TV must not, because ending its session from another
     * device is how a TV that has left the house is dealt with, and setting it up again is one scan.
     */
    private fun wipe() {
        prefs.getString(KEY_USER, null)?.let(account.keyringStore::remove)
        refreshing?.cancel()
        previewIndex?.cancel()
        refreshedAt = 0L
        library.reset()
        content.clear()
        images.clear()
        albums.reset()
        albumCovers.clear()
        opened = null
        slideshow.clear()
        order = null
        albumFile.delete()
        _timeline.value = null
        prefs.edit().remove(KEY_USER).commit()
        account.keyringChanged()
    }

    /** Takes this TV off the account, here and in its device list. */
    suspend fun removeThisTv() {
        account.auth.revoke()
        account.signOut()
    }

    companion object {
        const val LOG_TAG = "NeutrinoTV"
        private const val CACHE_BYTES = 300L * 1024 * 1024
        private const val THUMBNAIL_BYTES = 200L * 1024 * 1024
        private const val REFRESH_MILLIS = 10 * 60 * 1000L
        private const val ALBUM_MILLIS = 5_000L
        private const val SLIDE_MILLIS = 15_000L
        /** Whose keyring is on this TV: at sign-out the session that would say is already gone. */
        private const val KEY_USER = "nphototv.user"
    }
}

class TvApplication : Application() {
    lateinit var graph: TvGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = TvGraph(this)
    }
}

val Context.graph: TvGraph get() = (applicationContext as TvApplication).graph
