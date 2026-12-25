package io.github.sarrdai.familysupport.core

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONException
import org.json.JSONObject

/**
 * Speaks the PeerJS server protocol, so the public PeerJS cloud or any self-hosted "peer" server works.
 * It only introduces the two devices to each other and reconnects on its own until closed.
 *
 * All state is confined to one background thread, on which the [listener] is called as well.
 */
class SignalingClient(serverUrl: String, ticket: SessionTicket, role: PeerRole, private val listener: Listener) {
    interface Listener {
        fun onOnlineChanged(online: Boolean)
        fun onMessage(source: String, message: SignalMessage)

        /** The addressed peer is not registered at the server. */
        fun onPeerUnavailable()
    }

    private val peerId = if (role == PeerRole.Host) ticket.hostPeerId else "fs-" + randomHex(16)
    private val cipher = SignalCipher(ticket, role)

    // The server hands an id back after a connection loss only to a client presenting the same token.
    private val request = Request.Builder().url(
        serverUrl + "peerjs?key=peerjs&id=$peerId&version=1.5.5&token=" +
            if (role == PeerRole.Host) ticket.hostClientToken else randomHex(16),
    ).build()

    private val thread = Executors.newSingleThreadScheduledExecutor { Thread(it, "signaling").apply { isDaemon = true } }
    private val outbox = ArrayDeque<String>()
    private var socket: WebSocket? = null
    private var online = false
    private var closed = false
    private var retryDelayMs = MIN_RETRY_MS
    private var openTimeout: ScheduledFuture<*>? = null

    init {
        thread.execute(::connect)
        thread.scheduleWithFixedDelay({ if (online) socket?.send(HEARTBEAT) }, HEARTBEAT_MS, HEARTBEAT_MS, TimeUnit.MILLISECONDS)
    }

    fun send(destination: String, message: SignalMessage) = thread.execute {
        val envelope = JSONObject().put("type", "OFFER").put("dst", destination)
            .put("payload", JSONObject().put("c", cipher.encrypt(message))).toString()
        if (online) {
            socket?.send(envelope)
        } else {
            if (outbox.size >= MAX_OUTBOX) outbox.removeFirst()
            outbox += envelope
        }
    }

    /** Messages that were already sent, such as a goodbye, are still delivered. */
    fun close() {
        thread.execute {
            closed = true
            if (online) socket?.close(1000, null) else socket?.cancel()
        }
        thread.shutdown()
    }

    private fun connect() {
        if (!closed) socket = http.newWebSocket(request, SocketListener())
    }

    private fun goOnline() {
        openTimeout?.cancel(false)
        if (online) return
        online = true
        retryDelayMs = MIN_RETRY_MS
        listener.onOnlineChanged(true)
        outbox.forEach { socket?.send(it) }
        outbox.clear()
    }

    private fun onLost() {
        openTimeout?.cancel(false)
        socket = null
        if (closed) return
        if (online) listener.onOnlineChanged(false)
        online = false
        thread.schedule(::connect, retryDelayMs, TimeUnit.MILLISECONDS)
        retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_RETRY_MS)
    }

    private fun onText(text: String) {
        val envelope = try {
            JSONObject(text)
        } catch (_: JSONException) {
            return
        }
        when (envelope.optString("type")) {
            "OPEN" -> goOnline()
            "EXPIRE" -> listener.onPeerUnavailable()
            "ID-TAKEN", "ERROR" -> socket?.cancel()
            "OFFER" -> envelope.optJSONObject("payload")?.optString("c")?.let(cipher::decrypt)
                ?.let { listener.onMessage(envelope.optString("src"), it) }
        }
    }

    private inner class SocketListener : WebSocketListener() {
        // Normally the server confirms with OPEN. It stays silent, however, when a client reclaims its id
        // before the server noticed that the previous connection was lost.
        override fun onOpen(webSocket: WebSocket, response: Response) = post(webSocket) {
            openTimeout = thread.schedule(::goOnline, OPEN_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }

        override fun onMessage(webSocket: WebSocket, text: String) = post(webSocket) { onText(text) }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            post(webSocket, ::onLost)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = post(webSocket, ::onLost)

        private fun post(source: WebSocket, action: () -> Unit) {
            if (!thread.isShutdown) runCatching { thread.execute { if (source === socket && !closed) action() } }
        }
    }

    private companion object {
        const val HEARTBEAT = """{"type":"HEARTBEAT"}"""
        const val HEARTBEAT_MS = 5_000L
        const val OPEN_TIMEOUT_MS = 2_000L
        const val MIN_RETRY_MS = 1_000L
        const val MAX_RETRY_MS = 10_000L
        const val MAX_OUTBOX = 256

        // The ping detects connections that died silently, e.g. after switching from WiFi to mobile data.
        val http: OkHttpClient by lazy {
            OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).pingInterval(15, TimeUnit.SECONDS).build()
        }
    }
}
