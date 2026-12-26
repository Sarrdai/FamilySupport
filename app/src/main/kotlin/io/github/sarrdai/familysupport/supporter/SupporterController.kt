package io.github.sarrdai.familysupport.supporter

import android.content.Intent
import android.os.SystemClock
import androidx.annotation.StringRes
import io.github.sarrdai.familysupport.App
import io.github.sarrdai.familysupport.BuildConfig
import io.github.sarrdai.familysupport.MainThread
import io.github.sarrdai.familysupport.R
import io.github.sarrdai.familysupport.core.ControlMessage
import io.github.sarrdai.familysupport.core.PeerRole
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

    private var signaling: SignalingClient? = null
    private var ticket: SessionTicket? = null
    private var stopTimer: (() -> Unit)? = null
    private var peer: RtcPeer? = null
    private var connection = ""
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
    var approvalCode: String? = null
        private set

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
        connection = randomHex(8)
        lastConnected = SystemClock.elapsedRealtime()
        wasConnected = false
        controlEnabled = false
        approvalCode = null
        wasRejected = false
        signaling = SignalingClient(BuildConfig.SIGNALING_URL, newTicket, PeerRole.Supporter, SignalingEvents())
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

    private fun join() = signal(SignalMessage(SignalKind.Join, connection))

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
            SignalKind.Pending -> if (current == null) {
                approvalCode = message.code
                state = if (message.code != null) SupporterState.Approval else SupporterState.Pending
            }
            SignalKind.Busy -> if (current == null) state = SupporterState.Busy
            SignalKind.Offer -> if (current == null) {
                // Keep showing the reason while retrying.
                if (state != SupporterState.NoRoute && state != SupporterState.Reconnecting) state = SupporterState.Joining
                peer = RtcPeer(connection, PeerEvents()).also { it.onRemoteSignal(message) }
            }
            SignalKind.Ice -> current?.onRemoteSignal(message)
            SignalKind.Bye -> {
                wasRejected = !wasConnected
                end()
            }
            else -> {}
        }
    }

    private class PeerEvents : RtcPeer.Listener {
        override fun onSignal(message: SignalMessage) = signal(message)

        override fun onVideo(track: VideoTrack) {
            video = track
        }

        override fun onConnected() {
            wasConnected = true
            state = SupporterState.Connected
        }

        override fun onFailed() = retry()

        override fun onControl(message: ControlMessage) {
            if (message !is ControlMessage.Status) return
            controlEnabled = message.controlEnabled
            notifyChanged()
        }
    }

    private fun closePeer() {
        val closing = peer ?: return
        peer = null
        video = null
        closing.close()
    }
}
