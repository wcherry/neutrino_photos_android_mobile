package com.neutrino.photos.tv

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import com.neutrino.shared.android.ui.auth.UnencryptedServerNotice
import com.neutrino.shared.android.LocalNeutrinoAccount
import com.neutrino.shared.android.ui.NeutrinoBrand
import com.neutrino.shared.android.ui.NeutrinoTheme
import com.neutrino.shared.android.ui.TrustRow
import com.neutrino.shared.android.ui.neutrinoColorScheme

val TvBrand = NeutrinoBrand(
    name = "Neutrino Photos",
    tagline = "Your photo library, encrypted end to end",
    primary = Color(0xFFFF375F),
    secondary = Color(0xFFFF9F0A),
    icon = R.drawable.ic_launcher_art,
    trustRows = listOf(
        TrustRow(Icons.Filled.Lock, "End-to-end encrypted", Color(0xFF34C759)),
        TrustRow(Icons.Filled.Key, "Only you hold your keys", Color(0xFF5856D6)),
    ),
)

@Composable
fun TvTheme(content: @Composable () -> Unit) {
    // Always dark: it is lit by the room, not held in the hand.
    NeutrinoTheme(TvBrand, neutrinoColorScheme(TvBrand, dark = true)) {
        // The TV buttons read their own theme, whose default is a light one: focus would be the dark button.
        androidx.tv.material3.MaterialTheme(colorScheme = androidx.tv.material3.darkColorScheme(), content = content)
    }
}

/** The one activity. A `FragmentActivity` because the shared sign-in screens expect one. */
class TvActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CompositionLocalProvider(LocalNeutrinoAccount provides graph.account) {
                TvTheme { Root(::keepAwake) }
            }
        }
    }

    /** The code must not be covered by the screensaver while someone finds their phone. */
    private fun keepAwake(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

@Composable
private fun Root(keepAwake: (Boolean) -> Unit) {
    val graph = LocalContext.current.graph
    val signedIn by graph.account.signedIn.collectAsState()
    val keyring by graph.account.keyringVersion.collectAsState()
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when {
            !signedIn -> SetupScreen(graph, keepAwake)
            // Signed in by password: the key has to be typed too.
            key(keyring) { !graph.account.keys.hasKey } -> KeyScreen(graph)
            else -> key(graph.account.auth.userId) { LibraryScreen(graph) }
        }
        // Also after setup by code: the phone chose the server, and this TV uses it too.
        if (signedIn) UnencryptedServerNotice()
    }
}
