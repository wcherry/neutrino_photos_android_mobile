package com.neutrino.photos.tv

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.neutrino.photos.core.api.PhotosApi
import com.neutrino.photos.core.media.FlatTimeline
import com.neutrino.photos.core.media.Grouping
import com.neutrino.photos.core.media.Timeline
import com.neutrino.photos.core.model.MediaItem
import com.neutrino.photos.core.service.MediaContentService
import com.neutrino.photos.core.service.PhotoLibrary
import com.neutrino.shared.android.NeutrinoAccount
import com.neutrino.shared.core.api.NeutrinoApps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Every long-lived object, built once per process. Main-thread confined. */
class TvGraph(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val account = NeutrinoAccount(context, NeutrinoApps.photosTv, "NeutrinoPhotosTV-Android/${BuildConfig.VERSION_NAME}") { http, auth -> PhotosApi(http, auth) }
    val content = MediaContentService(account.api, { account.keys.keyring() }, File(context.cacheDir, "photos"), CACHE_BYTES)
    val library = PhotoLibrary(account.api, scope, File(context.noBackupFilesDir, "photos/library.json"), readCacheNow = false)
    val images = TvImages(content)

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
        previewIndex = scope.launch(Dispatchers.Default) { content.refreshPreviewIndex() }
        refreshing = scope.launch(Dispatchers.Default) {
            val start = SystemClock.elapsedRealtime()
            library.restore()
            Log.i(LOG_TAG, "saved library: ${library.items.value.size} items in ${SystemClock.elapsedRealtime() - start} ms")
            library.load()
            if (library.error.value == null && !library.unreachable.value) {
                refreshedAt = SystemClock.elapsedRealtime()
                if (library.items.value.isEmpty()) _timeline.value = FlatTimeline(emptyList())
                Log.i(LOG_TAG, "library: ${library.items.value.size} items in ${refreshedAt - start} ms")
            }
        }
    }

    /** The preview when there is one. Waits for the list of them, or a new TV would fetch the whole original. */
    suspend fun viewable(item: MediaItem): File {
        if (item.fileId !in content.previews && content.cachedOriginal(item) == null) previewIndex?.join()
        return content.viewable(item)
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
