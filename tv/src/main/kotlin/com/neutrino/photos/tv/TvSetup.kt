package com.neutrino.photos.tv

import com.neutrino.photos.core.api.PhotosApi
import com.neutrino.shared.android.NeutrinoAccount
import com.neutrino.shared.core.keys.TvPairing
import com.neutrino.shared.core.keys.TvPairingListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The code on screen, the reply, and the wait for OK. The listener runs only while the code is
 * showing ([show] to [hide]); the exchange itself is [TvPairing].
 */
class TvSetup(private val account: NeutrinoAccount<PhotosApi>, private val scope: CoroutineScope) {

    sealed interface State {
        /** Before the first look at the network: saying there is none would be a guess. */
        data object Starting : State
        data object NoNetwork : State
        /** The JSON the QR code carries. */
        data class Showing(val code: String) : State
        data object SigningIn : State
        data class Confirm(val pending: TvPairing.Pending) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Starting)
    val state: StateFlow<State> = _state

    private var listener: TvPairingListener? = null
    private var ticker: Job? = null

    /** What the phone asks about, and the start of this TV's name in the device list. */
    val tvName: String get() = account.settings.deviceName.removeSuffix(" - ${account.config.displayName}")

    /** Starts, or restarts after a failure. Leaves an exchange already under way alone. */
    fun show() {
        if (_state.value is State.SigningIn || _state.value is State.Confirm) return
        hide()
        ticker = scope.launch {
            var addresses = emptyList<String>()
            var age = 0L
            while (true) {
                val now = TvPairingListener.privateAddresses().take(MAX_ADDRESSES)
                if (now.isEmpty()) {
                    closeListener()
                    _state.value = State.NoNetwork
                } else if (listener == null || now != addresses || age >= CODE_MILLIS) {
                    val l = listener ?: TvPairingListener { opened -> scope.launch { signIn(opened) } }.also { listener = it }
                    _state.value = State.Showing(TvPairing.encode(l.offer(account.config.oauthClientId, tvName, now)))
                    age = 0
                }
                addresses = now
                delay(TICK_MILLIS)
                age += TICK_MILLIS
            }
        }
    }

    fun hide() {
        ticker?.cancel()
        ticker = null
        closeListener()
    }

    private fun closeListener() {
        listener?.close()
        listener = null
    }

    private suspend fun signIn(opened: TvPairing.Opened) {
        hide()
        _state.value = State.SigningIn
        _state.value = attempt { State.Confirm(TvPairing.signIn(opened, account.config, account.http) { account.settings.deviceName }) }
    }

    fun confirm(pending: TvPairing.Pending) {
        if (_state.value !is State.Confirm) return
        _state.value = State.SigningIn
        scope.launch {
            _state.value = attempt {
                pending.confirm(account.auth, account.keys)
                account.setServerUrl(pending.serverUrl)
                account.keyringChanged()
                account.onSignedIn()
                State.Starting
            }
        }
    }

    fun cancel(pending: TvPairing.Pending) {
        if (_state.value !is State.Confirm) return
        _state.value = State.SigningIn
        scope.launch {
            pending.cancel()
            _state.value = State.Starting
            show()
        }
    }

    private suspend fun attempt(block: suspend () -> State): State = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        State.Failed(e.message ?: "Something went wrong. Try again.")
    }

    private companion object {
        const val TICK_MILLIS = 3_000L
        /** Under the 5 minutes the server gives an authorization code, so a stale code is never on screen. */
        const val CODE_MILLIS = 4 * 60 * 1000L
        /** As many as the phone accepts. */
        const val MAX_ADDRESSES = 8
    }
}
