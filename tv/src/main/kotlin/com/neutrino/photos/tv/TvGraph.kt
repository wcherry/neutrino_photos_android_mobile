package com.neutrino.photos.tv

import android.app.Application
import android.content.Context
import android.util.Log
import com.neutrino.photos.core.api.PhotosApi
import com.neutrino.photos.core.service.MediaContentService
import com.neutrino.photos.core.service.PhotoLibrary
import com.neutrino.shared.android.NeutrinoAccount
import com.neutrino.shared.core.api.NeutrinoApps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** Every long-lived object, built once per process. Main-thread confined. */
class TvGraph(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val account = NeutrinoAccount(context, NeutrinoApps.photosTv, "NeutrinoPhotosTV-Android/${BuildConfig.VERSION_NAME}") { http, auth -> PhotosApi(http, auth) }
    val content = MediaContentService(account.api, { account.keys.keyring() }, File(context.cacheDir, "photos"), CACHE_BYTES)
    val library = PhotoLibrary(account.api, scope, File(context.noBackupFilesDir, "photos/library.json"))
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
        if (account.auth.isSignedIn && account.keys.hasKey) {
            scope.launch { runCatching { account.keys.pullKeyFile() }.onSuccess { account.keyringChanged() } }
        }
    }

    /**
     * Forgets the account: keyring, photos and listing. The phone apps keep the keyring on sign-out,
     * so signing back in needs no recovery kit. A TV must not, because ending its session from another
     * device is how a TV that has left the house is dealt with, and setting it up again is one scan.
     */
    private fun wipe() {
        prefs.getString(KEY_USER, null)?.let(account.keyringStore::remove)
        content.clear()
        library.reset()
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
        private const val CACHE_BYTES = 500L * 1024 * 1024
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
