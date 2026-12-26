package io.github.sarrdai.familysupport.supporter

import android.content.Intent
import android.os.SystemClock
import androidx.annotation.StringRes
import io.github.sarrdai.familysupport.App
import io.github.sarrdai.familysupport.BuildConfig
import io.github.sarrdai.familysupport.MainThread
import io.github.sarrdai.familysupport.R
import io.github.sarrdai.familysupport.WifiBoost
import io.github.sarrdai.familysupport.core.ControlMessage
import io.github.sarrdai.familysupport.core.KeyExchange
import io.github.sarrdai.familysupport.core.PeerRole
import io.github.sarrdai.familysupport.core.SecureSession
import io.github.sarrdai.familysupport.core.SessionTicket
import io.github.sarrdai.familysupport.core.SignalKind
import io.github.sarrdai.familysupport.core.SignalMessage
import io.github.sarrdai.familysupport.core.SignalingClient
import io.github.sarrdai.familysupport.core.TicketStore
import io.github.sarrdai.familysupport.core.randomHex
import io.github.sarrdai.familysupport.rtc.RtcPeer
import org.webrtc.VideoTrack

enum class SupporterState(@param:StringRes val text: Int) {
    Signaling(R.string.sup_signaling),
    Joining(R.string.sup_joining),
    Unavailable(R.string.sup_unavailable),
    Approval(R.string.sup_approval),
    Pending(R.string.sup_pending),
    Outdated(R.string.sup_outdated),
    Busy(R.string.sup_busy),
    NoRoute(R.string.sup_no_route),
    Reconnecting(R.string.sup_reconnecting),
    Connected(R.string.sup_connected),
    Ended(R.string.sup_ended),
}

/** The helping side. Survives minimizing the activity and reconnects on its own until ended. */
object SupporterController {
    private const val TICK_MS = 3_000L
    private const val NEGOTIATION_TIMEOUT_MS = 20_000L
    private const val INTERRUPTION_TIMEOUT_MS = 6_000L

    /** Somebody in between could otherwise start over until the codes agree by chance. */
    private const val MAX_EXCHANGES = 5

    private var signaling: SignalingClient? = null
    private var ticket: SessionTicket? = null
    private var stopTimer: (() -> Unit)? = null
    private var peer: RtcPeer? = null
    private var connection = ""
    private var exchange: KeyExchange? = null
    private var exchangeCount = 0

    /** Key of the other device; settled with the first answer to [exchange]. */
    private var hostKey: String? = null
    private var session: SecureSession? = null
    private val wifiBoost = WifiBoost()
    private var lastConnected = 0L
    private var wasConnected = false

    val listeners = mutableSetOf<() -> Unit>()

    var state = SupporterState.Ended
        private set(value) {
            field = value
            notifyChanged()
        }

    val isActive: Boolean get() = signaling != null

    var controlEnabled = false
        private set

    /** Code to compare with the other device while it has to let us in. */
    val approvalCode: String? get() = session?.code

    /** Whether the last session ended before the other device let us in. */
    var wasRejected = false
        private set

    /** Remote screen; listeners are told about its removal before the track becomes unusable. */
    var video: VideoTrack? = null
        private set(value) {
            field = value
            notifyChanged()
        }

    fun start(newTicket: SessionTicket) {
        if (isActive && ticket?.token == newTicket.token) return
        end()
        ticket = newTicket
        exchangeCount = 0
        startExchange(newTicket)
        lastConnected = SystemClock.elapsedRealtime()
        wasConnected = false
        controlEnabled = false
        wasRejected = false
        signaling = SignalingClient(BuildConfig.SIGNALING_URL, newTicket, PeerRole.Supporter, SignalingEvents())
        wifiBoost.start(inForeground = true)
        stopTimer = MainThread.every(TICK_MS, ::tick)
        App.context.startForegroundService(Intent(App.context, SupporterService::class.java))
        state = SupporterState.Signaling
    }

    fun end() {
        if (!isActive) return
        send(ControlMessage.Bye)
        signal(SignalMessage(SignalKind.Bye, connection))
        closePeer()
        stopTimer?.invoke()
        wifiBoost.stop()
        signaling?.close()
        signaling = null
        App.context.stopService(Intent(App.context, SupporterService::class.java))
        state = SupporterState.Ended
    }

    fun send(message: ControlMessage) {
        peer?.send(message)
    }

    private fun notifyChanged() = listeners.toList().forEach { it() }

    private fun signal(message: SignalMessage) {
        ticket?.let { signaling?.send(it.hostPeerId, message) }
    }

    private fun startExchange(ticket: SessionTicket) {
        connection = randomHex(8)
        exchange = KeyExchange(ticket, PeerRole.Supporter)
        exchangeCount++
        hostKey = null
        session = null
    }

    private fun join() = signal(SignalMessage(SignalKind.Join, connection, commitment = exchange?.commitment))

    private fun tick() {
        val peer = peer
        when {
            peer != null && peer.isConnected && peer.interruptedForMs == 0L -> lastConnected = SystemClock.elapsedRealtime()
            // By now the link has expired.
            SystemClock.elapsedRealtime() - lastConnected > TicketStore.GRACE_PERIOD_MS -> end()
            peer == null -> if (state != SupporterState.Signaling) join()
            peer.negotiatingForMs > NEGOTIATION_TIMEOUT_MS -> retry()
            peer.interruptedForMs > INTERRUPTION_TIMEOUT_MS -> retry()
        }
    }

    private fun retry() {
        closePeer()
        connection = randomHex(8)
        state = if (wasConnected) SupporterState.Reconnecting else SupporterState.NoRoute
        join()
    }

    private class SignalingEvents : SignalingClient.Listener {
        // Events of a client that was closed in the meantime are dropped.
        private fun dispatch(action: () -> Unit) {
            val client = signaling
            MainThread.post { if (client != null && client === signaling) action() }
        }

        override fun onOnlineChanged(online: Boolean) = dispatch {
            if (peer != null) return@dispatch
            state = if (online) SupporterState.Joining else SupporterState.Signaling
            if (online) join()
        }

        override fun onPeerUnavailable() = dispatch { if (peer == null) state = SupporterState.Unavailable }

        override fun onMessage(source: String, message: SignalMessage) = dispatch {
            if (source == ticket?.hostPeerId && message.connection == connection) onSignal(message)
        }
    }

    private fun onSignal(message: SignalMessage) {
        val current = peer
        when (message.kind) {
            SignalKind.Pending -> if (current == null) onHostKey(message.key)
            SignalKind.Accepted -> if (current == null && session != null) state = SupporterState.Pending
            SignalKind.Busy -> if (current == null) state = SupporterState.Busy
            SignalKind.Offer -> if (current == null && isGenuine(message)) {
                // Keep showing the reason while retrying.
                if (state != SupporterState.NoRoute && state != SupporterState.Reconnecting) state = SupporterState.Joining
                peer = RtcPeer(connection, PeerEvents()).also { it.onRemoteSignal(message) }
            }
            SignalKind.Ice -> if (isGenuine(message)) current?.onRemoteSignal(message)
            SignalKind.Bye -> {
                wasRejected = !wasConnected
                end()
            }
            else -> {}
        }
    }

    private fun onHostKey(key: String?) {
        if (key == null) {
            state = SupporterState.Outdated
            return
        }
        if (hostKey == null) {
            session = exchange?.agree(key) ?: return
            hostKey = key
        } else if (key != hostKey) {
            // The other app was restarted. Our key is known by now, so it must not be used again.
            if (exchangeCount >= MAX_EXCHANGES) {
                end()
            } else {
                signal(SignalMessage(SignalKind.Bye, connection)) // Withdraws the request made with the old key.
                ticket?.let(::startExchange)
                join()
            }
            return
        }
        signal(SignalMessage(SignalKind.Reveal, connection, key = exchange?.publicKey))
        state = SupporterState.Approval
    }

    private fun isGenuine(message: SignalMessage): Boolean {
        // Versions before 0.1.4 connect without asking.
        if (session == null) state = SupporterState.Outdated
        return session?.verify(message) == true
    }

    private class PeerEvents : RtcPeer.Listener {
        override fun onSignal(message: SignalMessage) {
            session?.let { signal(it.sign(message)) }
        }

        override fun onVideo(track: VideoTrack) {
            video = track
        }

        override fun onConnected() {
            wasConnected = true
            state = SupporterState.Connected
        }

        override fun onFailed() = retry()

        override fun onControl(message: ControlMessage) {
            when (message) {
                is ControlMessage.Status -> {
                    controlEnabled = message.controlEnabled
                    notifyChanged()
                }
                ControlMessage.Bye -> end()
                else -> {}
            }
        }
    }

    private fun closePeer() {
        val closing = peer ?: return
        peer = null
        video = null
        closing.close()
    }
}
