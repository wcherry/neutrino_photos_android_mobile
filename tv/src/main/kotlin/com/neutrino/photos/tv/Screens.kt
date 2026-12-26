package com.neutrino.photos.tv

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.tv.material3.Button
import com.neutrino.photos.core.model.MediaItem
import com.neutrino.shared.android.ui.auth.LoginScreen
import com.neutrino.shared.android.ui.keys.RecoveryKitScreen
import com.neutrino.shared.android.ui.keys.qrBitmap
import com.neutrino.shared.core.keys.TvPairing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A TV can crop the edges of the picture: everything stays 5% in. */
private val SafeArea = Modifier.padding(horizontal = 48.dp, vertical = 27.dp)

// ── Setting up ──────────────────────────────────────────────────────────────────────────────────

@Composable
fun SetupScreen(graph: TvGraph, keepAwake: (Boolean) -> Unit) {
    var password by rememberSaveable { mutableStateOf(false) }
    if (password) {
        BackHandler { password = false }
        // No registering on a TV: an account starts on a phone or the web.
        LoginScreen(onRegister = { password = false })
        return
    }
    LifecycleStartEffect(Unit) {
        graph.setup.show()
        onStopOrDispose { graph.setup.hide() }
    }
    DisposableEffect(Unit) {
        keepAwake(true)
        onDispose { keepAwake(false) }
    }
    when (val state = graph.setup.state.collectAsState().value) {
        is TvSetup.State.Showing -> CodeScreen(state.code) { password = true }
        TvSetup.State.Starting -> Message("Getting ready…", null, busy = true)
        TvSetup.State.NoNetwork -> Message("Connect this TV to your Wi-Fi", "Setup needs this TV and your phone on the same network.")
        TvSetup.State.SigningIn -> Message("Setting up…", null, busy = true)
        is TvSetup.State.Confirm -> ConfirmScreen(state.pending, onConfirm = { graph.setup.confirm(state.pending) }, onCancel = { graph.setup.cancel(state.pending) })
        is TvSetup.State.Failed -> Message("This TV wasn’t set up", state.message) {
            FocusedButton("Try again") { graph.setup.show() }
        }
    }
}

@Composable
private fun CodeScreen(code: String, onPassword: () -> Unit) {
    Row(Modifier.fillMaxSize().then(SafeArea), horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Title("Set up with your iPhone")
            Body("1.  Connect your phone to the same Wi-Fi as this TV.")
            Body("2.  Open Neutrino Photos, then Settings › Add a TV.")
            Body("3.  Scan this code.")
            Body("Your encryption key goes straight from your phone to this TV. It never passes through our servers.", dim = true)
            Button(onClick = onPassword, Modifier.padding(top = 16.dp)) { androidx.tv.material3.Text("Use a password instead") }
        }
        val qr = remember(code) { qrBitmap(code, 900).asImageBitmap() }
        Image(qr, "Setup code", Modifier.size(360.dp))
    }
}

@Composable
private fun ConfirmScreen(pending: TvPairing.Pending, onConfirm: () -> Unit, onCancel: () -> Unit) {
    BackHandler(onBack = onCancel)
    Message("Is this your account?", pending.email ?: pending.userId) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            FocusedButton("Yes, finish setup", onClick = onConfirm)
            Button(onClick = onCancel) { androidx.tv.material3.Text("No, cancel") }
        }
    }
}

/** After a password sign-in: this TV has a session and no key. */
@Composable
fun KeyScreen(graph: TvGraph) {
    BackHandler { graph.scope.launch { graph.removeThisTv() } }
    RecoveryKitScreen(onDone = { graph.account.keyringChanged() })
}

// ── Signed in ───────────────────────────────────────────────────────────────────────────────────

/** Where the library will be: the account, and its newest photo as proof the key opens it. */
@Composable
fun ReadyScreen(graph: TvGraph) {
    val items by graph.library.items.collectAsState()
    val error by graph.library.error.collectAsState()
    val unreachable by graph.library.unreachable.collectAsState()
    val loading by graph.library.isLoading.collectAsState()
    var photo by remember { mutableStateOf<Bitmap?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    var indexed by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    val newest = remember(items) { items.filter { it.kind == MediaItem.Kind.PHOTO }.maxByOrNull { it.timelineDate } }

    LaunchedEffect(Unit) {
        launch { graph.library.load() }
        graph.content.refreshPreviewIndex()
        indexed = true
    }
    LaunchedEffect(newest?.fileId, indexed) {
        val item = newest ?: return@LaunchedEffect
        // Until the previews are known, `viewable` would fetch the whole original.
        if (!indexed && graph.content.cachedPreview(item) == null && graph.content.cachedOriginal(item) == null) return@LaunchedEffect
        try {
            photo = withContext(Dispatchers.IO) {
                val start = SystemClock.elapsedRealtime()
                val file = graph.content.viewable(item)
                val opened = SystemClock.elapsedRealtime()
                decode(file).also {
                    Log.i(TvGraph.LOG_TAG, "opened ${file.length() / 1024} KB in ${opened - start} ms, decoded in ${SystemClock.elapsedRealtime() - opened} ms")
                }
            }
            failure = null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.message
        }
    }

    if (asking) {
        BackHandler { asking = false }
        Message("Remove this TV?", "It will be signed out, and your key and photos erased from it. To use it again you’ll need to scan its code.") {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                FocusedButton("Keep") { asking = false }
                Button(onClick = {
                    if (!removing) {
                        removing = true
                        graph.scope.launch { graph.removeThisTv() }
                    }
                }) { androidx.tv.material3.Text(if (removing) "Removing…" else "Remove") }
            }
        }
        return
    }
    Row(Modifier.fillMaxSize().then(SafeArea), horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Title("This TV is set up")
            Body(graph.account.auth.email.orEmpty())
            Body(
                when {
                    unreachable -> "Can’t reach the server. Showing what this TV has."
                    error != null -> error!!
                    items.isEmpty() -> if (loading) "Loading your library…" else "Your library is empty."
                    items.size == 1 -> "1 photo or video"
                    else -> "${items.size} photos and videos"
                },
                dim = true,
            )
            failure?.let { Body(it) }
            FocusedButton("Remove this TV") { asking = true }
        }
        Box(Modifier.weight(1.4f).fillMaxSize(), contentAlignment = Alignment.Center) {
            photo?.let { Image(it.asImageBitmap(), newest?.displayName, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                ?: if (newest != null && failure == null) CircularProgressIndicator() else Unit
        }
    }
}

/** Never larger than the 1080p a TV draws apps at: a 48 MP original at full size is 190 MB. */
private fun decode(file: File): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
    val long = maxOf(info.size.width, info.size.height)
    if (long > MAX_EDGE) decoder.setTargetSize(maxOf(1, info.size.width * MAX_EDGE / long), maxOf(1, info.size.height * MAX_EDGE / long))
}

private const val MAX_EDGE = 1920

// ── Pieces ──────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun Title(text: String) = Text(text, fontSize = 36.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)

@Composable
private fun Body(text: String, dim: Boolean = false) =
    Text(text, fontSize = 20.sp, lineHeight = 28.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (dim) 0.7f else 1f))

@Composable
private fun Message(title: String, detail: String?, busy: Boolean = false, actions: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxSize().then(SafeArea), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        if (busy) CircularProgressIndicator()
        Title(title)
        detail?.let { Text(it, Modifier.fillMaxWidth(0.7f), fontSize = 22.sp, lineHeight = 30.sp, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onBackground) }
        actions()
    }
}

/** The button the remote's OK presses without moving first. */
@Composable
private fun FocusedButton(label: String, onClick: () -> Unit) {
    val focus = remember { FocusRequester() }
    Button(onClick = onClick, Modifier.focusRequester(focus)) { androidx.tv.material3.Text(label) }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}
