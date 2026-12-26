package io.github.sarrdai.familysupport.host

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import io.github.sarrdai.familysupport.App
import io.github.sarrdai.familysupport.BuildConfig
import io.github.sarrdai.familysupport.MainActivity
import io.github.sarrdai.familysupport.MainThread
import io.github.sarrdai.familysupport.Notifications
import io.github.sarrdai.familysupport.Preferences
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
import io.github.sarrdai.familysupport.rtc.RtcPeer
import io.github.sarrdai.familysupport.rtc.ScreenCapture

enum class HostState { Offline, Ready, ApprovalNeeded, ConsentNeeded, Waiting, Connecting, Connected }

/**
 * The side that shares its screen. Lives independently of the activity: while the activity is visible it only
 * listens for supporters; once screen capture was granted, [HostService] keeps it running in the background.
 */
object HostController {
    private const val HOUSEKEEPING_MS = 5_000L
    private const val NEGOTIATION_TIMEOUT_MS = 25_000L
    private const val INTERRUPTION_TIMEOUT_MS = 12_000L

    /** Waiting supporters repeat their request every few seconds; a silent one has left. */
    private const val REQUEST_TIMEOUT_MS = 15_000L

    /** Somebody with the link could otherwise ask again and again until the codes agree by chance. */
    private const val MAX_REQUESTS = 10

    /** Supporter's address together with the id of its connection attempt. */
    private data class Caller(val source: String, val connection: String)

    /** A supporter who has to be let in by the user; recognized by [commitment], which only it can sign for. */
    private class Request(var caller: Caller, val commitment: String, ticket: SessionTicket) {
        val exchange = KeyExchange(ticket, PeerRole.Host)

        /** Available once the supporter has revealed its key. */
        var session: SecureSession? = null
        var approved = false
        var lastSeen = SystemClock.elapsedRealtime()
    }

    private val tickets = TicketStore(Preferences)
    private var signaling: SignalingClient? = null
    private var signalingOnline = false
    private var stopHousekeeping: (() -> Unit)? = null
    private var capture: ScreenCapture? = null
    private var peer: RtcPeer? = null
    private var caller: Caller? = null
    private var request: Request? = null

    /** The supporter the user has let in; may reconnect without asking again until sharing ends. */
    private var admitted: Request? = null
    private var requestCount = 0
    private val sentToCaller = mutableListOf<SignalMessage>()
    private var cpuLock: PowerManager.WakeLock? = null
    private val wifiBoost = WifiBoost()
    private var screenLock: PowerManager.WakeLock? = null

    val listeners = mutableSetOf<() -> Unit>()

    var ticket: SessionTicket = tickets.getOrCreate()
        private set
    val expiresAt: Long get() = tickets.expiresAt
    val isSharing: Boolean get() = capture != null

    val state: HostState
        get() = when {
            approvalCode != null -> HostState.ApprovalNeeded
            request?.approved == true -> HostState.ConsentNeeded
            peer?.isConnected == true -> HostState.Connected
            peer != null -> HostState.Connecting
            !signalingOnline -> HostState.Offline
            isSharing -> HostState.Waiting
            else -> HostState.Ready
        }

    /** Code to compare while [state] is [HostState.ApprovalNeeded]. */
    val approvalCode: String? get() = request?.takeUnless { it.approved }?.session?.code

    fun isOwnTicket(other: SessionTicket) = other.token == tickets.currentToken

    fun goOnline() {
        if (signaling != null) return
        ticket = tickets.getOrCreate()
        signaling = SignalingClient(BuildConfig.SIGNALING_URL, ticket, PeerRole.Host, SignalingEvents())
        stopHousekeeping = MainThread.every(HOUSEKEEPING_MS, ::housekeeping)
        notifyChanged()
    }

    /** Called when the activity disappears; a running share stays online. */
    fun goOfflineUnlessSharing() {
        if (!isSharing) goOffline()
    }

    private fun goOffline() {
        closePeer(notify = true)
        request = null
        admitted = null
        stopHousekeeping?.invoke()
        stopHousekeeping = null
        signaling?.close()
        signaling = null
        signalingOnline = false
        notifyChanged()
    }

    /** Invalidates the current link and QR code immediately and issues new ones. */
    fun renewTicket() {
        goOffline()
        tickets.renew()
        requestCount = 0
        goOnline()
    }

    /** Restarts the validity period, e.g. because the link is being sent right now. */
    fun extendTicket() {
        tickets.extend()
        notifyChanged()
    }

    /** The user has compared the code and lets the supporter in. */
    fun approve() {
        val accepted = request?.takeIf { !it.approved && it.session != null } ?: return
        accepted.approved = true
        admitted = accepted
        requestCount = 0
        if (isSharing) {
            request = null
            connect(accepted.caller)
        } else {
            answerRequest(accepted)
            notifyChanged() // The activity now asks for the capture consent.
        }
    }

    /** Turns the supporter away. Somebody unexpected has the link, so it must not be of use any longer. */
    fun reject() {
        rejectRequest()
        renewTicket()
    }

    fun declineConsent() {
        // A supporter who is still waiting to be let in is not affected.
        if (request?.approved == true) rejectRequest()
        notifyChanged()
    }

    private fun rejectRequest() {
        request?.caller?.let { signaling?.send(it.source, SignalMessage(SignalKind.Bye, it.connection)) }
        request = null
        admitted = null
    }

    /** Called by [HostService] once it runs in the foreground, as Android requires for capturing. */
    fun startSharing(projectionGrant: Intent) {
        goOnline()
        closePeer(notify = true)
        capture?.stop()
        capture = null
        capture = ScreenCapture(projectionGrant, ::stopSharing)
        if (cpuLock == null) cpuLock = acquireLock(PowerManager.PARTIAL_WAKE_LOCK)
        tickets.extend()
        request?.takeIf { it.approved }?.let {
            request = null
            connect(it.caller)
        }
        notifyChanged()
    }

    /** Ends the capture. The link stays valid for the grace period, but is of use only if sharing is started again. */
    fun stopSharing() {
        val running = capture ?: return
        closePeer(notify = true)
        admitted = null
        capture = null
        running.stop()
        cpuLock?.release()
        cpuLock = null
        App.context.stopService(Intent(App.context, HostService::class.java))
        if (!MainActivity.isVisible) goOffline()
        notifyChanged()
    }

    /** Tells the supporter whether input can be executed. */
    fun sendStatus() {
        peer?.send(ControlMessage.Status(RemoteControlService.instance != null))
        notifyChanged()
    }

    private fun notifyChanged() {
        if (approvalCode == null) Notifications.cancelApproval()
        listeners.toList().forEach { it() }
    }

    private class SignalingEvents : SignalingClient.Listener {
        // Events of a client that was closed in the meantime are dropped.
        private fun dispatch(action: () -> Unit) {
            val client = signaling
            MainThread.post { if (client != null && client === signaling) action() }
        }

        override fun onOnlineChanged(online: Boolean) = dispatch {
            signalingOnline = online
            notifyChanged()
        }

        override fun onMessage(source: String, message: SignalMessage) = dispatch {
            onSignal(Caller(source, message.connection), message)
        }

        override fun onPeerUnavailable() {}
    }

    private fun onSignal(from: Caller, message: SignalMessage) {
        when (message.kind) {
            SignalKind.Join -> onJoin(from, message.commitment)
            SignalKind.Reveal -> request?.takeIf { it.caller == from }?.let { onReveal(it, message.key.orEmpty()) }
            SignalKind.Bye -> when (from) {
                caller -> closePeer(notify = false)
                request?.caller -> {
                    request = null
                    notifyChanged()
                }
            }
            SignalKind.Answer, SignalKind.Ice -> if (from == caller && admitted?.session?.verify(message) == true) peer?.onRemoteSignal(message)
            else -> {}
        }
    }

    private fun onJoin(from: Caller, commitment: String?) {
        if (!tickets.isValid) return
        when {
            // Versions before 0.1.5 cannot prove who they are.
            commitment == null -> signaling?.send(from.source, SignalMessage(SignalKind.Bye, from.connection))
            // The supporter did not hear from us, probably because messages were lost.
            peer != null && from == caller -> sentToCaller.forEach { signaling?.send(from.source, it) }
            // An interrupted connection is probably the same supporter whose app was restarted.
            peer?.interruptedForMs == 0L && from.source != caller?.source ->
                signaling?.send(from.source, SignalMessage(SignalKind.Busy, from.connection))
            isSharing && commitment == admitted?.commitment -> connect(from)
            else -> onRequest(from, commitment)
        }
    }

    private fun onRequest(from: Caller, commitment: String) {
        val current = request
        if (current != null && current.commitment != commitment) {
            signaling?.send(from.source, SignalMessage(SignalKind.Busy, from.connection))
            return
        }
        if (current == null && ++requestCount > MAX_REQUESTS) {
            renewTicket()
            return
        }
        val pending = current ?: Request(from, commitment, ticket).also { request = it }
        pending.caller = from
        pending.lastSeen = SystemClock.elapsedRealtime()
        answerRequest(pending)
    }

    private fun onReveal(pending: Request, key: String) {
        if (pending.session != null || KeyExchange.commitmentOf(key) != pending.commitment) return
        val session = pending.exchange.agree(key) ?: return
        pending.session = session
        notifyChanged()
        if (!MainActivity.isVisible) ApprovalActivity.openFromBackground(session.code)
    }

    private fun answerRequest(pending: Request) = signaling?.send(
        pending.caller.source,
        if (pending.approved) SignalMessage(SignalKind.Accepted, pending.caller.connection)
        else SignalMessage(SignalKind.Pending, pending.caller.connection, key = pending.exchange.publicKey),
    )

    private fun connect(newCaller: Caller) {
        val video = capture?.track ?: return
        val session = admitted?.session ?: return
        closePeer(notify = false)
        caller = newCaller
        sentToCaller.clear()
        peer = RtcPeer(newCaller.connection, PeerEvents(newCaller, session)).also { it.offer(video) }
        notifyChanged()
    }

    private class PeerEvents(private val target: Caller, private val session: SecureSession) : RtcPeer.Listener {
        override fun onSignal(message: SignalMessage) {
            val signed = session.sign(message)
            sentToCaller += signed
            signaling?.send(target.source, signed)
        }

        override fun onConnected() {
            // Keeps the display on for the session and wakes it if the supporter dials in later.
            @Suppress("DEPRECATION") // The window flag alternative works only while our own activity is in front.
            screenLock = acquireLock(PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP)
            wifiBoost.start(inForeground = false)
            Notifications.alertConnected(App.context)
            sendStatus()
        }

        override fun onFailed() = closePeer(notify = false)

        override fun onControl(message: ControlMessage) {
            if (message == ControlMessage.Bye) closePeer(notify = false)
            else RemoteControlService.instance?.execute(message)
        }
    }

    private fun closePeer(notify: Boolean) {
        val closing = peer ?: return
        peer = null
        if (notify) {
            // Directly as well, or the supporter may notice the closed connection first and dial in again.
            closing.send(ControlMessage.Bye)
            caller?.let { signaling?.send(it.source, SignalMessage(SignalKind.Bye, it.connection)) }
        }
        caller = null
        if (closing.isConnected) tickets.extend()
        closing.close()
        screenLock?.release()
        screenLock = null
        wifiBoost.stop()
        RemoteControlService.instance?.cancelPending()
        notifyChanged()
    }

    private fun housekeeping() {
        peer?.let {
            if (it.negotiatingForMs > NEGOTIATION_TIMEOUT_MS || it.interruptedForMs > INTERRUPTION_TIMEOUT_MS)
                closePeer(notify = false)
        }
        request?.let {
            val left = SystemClock.elapsedRealtime() - it.lastSeen > REQUEST_TIMEOUT_MS
            // Asking for a newcomer is pointless once an interrupted session has recovered.
            if (left || peer?.interruptedForMs == 0L) {
                request = null
                notifyChanged()
            }
        }
        if (peer?.isConnected == true) {
            tickets.extend()
        } else if (!tickets.isValid) {
            // Drop the expired identity first so that nobody can still reach us through the old link.
            goOffline()
            tickets.revoke()
            requestCount = 0
            stopSharing()
            if (MainActivity.isVisible) goOnline()
        }
    }

    @Suppress("WakelockTimeout") // Bounded by the session, which housekeeping ends once the ticket expires.
    private fun acquireLock(flags: Int): PowerManager.WakeLock =
        (App.context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(flags, "FamilySupport:host").apply { acquire() }
}
