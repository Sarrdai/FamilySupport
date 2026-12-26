package io.github.sarrdai.familysupport.rtc

import android.os.SystemClock
import io.github.sarrdai.familysupport.MainThread
import io.github.sarrdai.familysupport.core.ControlMessage
import io.github.sarrdai.familysupport.core.MAX_CONTROL_BYTES
import io.github.sarrdai.familysupport.core.SignalKind
import io.github.sarrdai.familysupport.core.SignalMessage
import java.nio.ByteBuffer
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack

/**
 * One direct connection to the other device: a video track plus a reliable data channel.
 * Must be used on the main thread, on which the [listener] is called as well.
 *
 * @param id connection id that marks all signaling messages of this connection
 */
class RtcPeer(val id: String, private val listener: Listener) {
    interface Listener {
        /** The message has to be passed on to the other side through the signaling server. */
        fun onSignal(message: SignalMessage)

        /** Both sides can talk to each other. */
        fun onConnected()
        fun onFailed()
        fun onControl(message: ControlMessage)
        fun onVideo(track: VideoTrack) {}
    }

    private val createdAt = SystemClock.elapsedRealtime()
    private var disconnectedAt: Long? = null
    private var channel: DataChannel? = null
    private val earlyCandidates = mutableListOf<IceCandidate>()
    private var remoteDescriptionSet = false
    private var closed = false

    var isConnected = false
        private set

    /** Still negotiating since this many milliseconds; zero once connected. */
    val negotiatingForMs: Long get() = if (isConnected) 0 else SystemClock.elapsedRealtime() - createdAt

    /** An established connection has been interrupted since this many milliseconds; zero while it works. */
    val interruptedForMs: Long get() = disconnectedAt?.let { SystemClock.elapsedRealtime() - it } ?: 0

    private val connection: PeerConnection = checkNotNull(
        RtcRuntime.factory.createPeerConnection(
            PeerConnection.RTCConfiguration(STUN_SERVERS.map { PeerConnection.IceServer.builder(it).createIceServer() }).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            },
            ConnectionObserver(),
        ),
    )

    fun offer(video: VideoTrack) {
        val transceiver = connection.addTransceiver(video)
        preferHardwareCodec(transceiver)
        transceiver.sender.run {
            parameters = parameters.apply {
                // Limiting the frame rate as well would drop the repeated pictures of a static screen.
                encodings.forEach { it.maxBitrateBps = MAX_BITRATE_BPS }
            }
        }
        // Starting with the default of 300 kbit/s would leave the picture blurred for the first seconds.
        connection.setBitrate(null, START_BITRATE_BPS, MAX_BITRATE_BPS)
        attach(connection.createDataChannel("control", DataChannel.Init()))
        connection.createOffer(Sdp(created = { announce(SignalKind.Offer, it) }), MediaConstraints())
    }

    private fun preferHardwareCodec(transceiver: RtpTransceiver) {
        if (!RtcRuntime.hasHardwareH264) return
        val codecs = RtcRuntime.factory.getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO).codecs
        // The remaining formats stay available in case the other side does not support H.264.
        transceiver.setCodecPreferences(codecs.sortedByDescending { it.name.equals("H264", ignoreCase = true) })
    }

    /** Handles offer, answer and candidates of the other side. */
    fun onRemoteSignal(message: SignalMessage) {
        val sdp = message.sdp ?: return
        when (message.kind) {
            SignalKind.Offer -> setRemote(SessionDescription.Type.OFFER, sdp) {
                connection.createAnswer(Sdp(created = { announce(SignalKind.Answer, it) }), MediaConstraints())
            }
            SignalKind.Answer -> setRemote(SessionDescription.Type.ANSWER, sdp) {}
            SignalKind.Ice -> {
                val candidate = IceCandidate(message.mid, message.mLine, sdp)
                if (remoteDescriptionSet) connection.addIceCandidate(candidate) else earlyCandidates += candidate
            }
            else -> {}
        }
    }

    fun send(message: ControlMessage) {
        val channel = channel ?: return
        if (channel.state() == DataChannel.State.OPEN)
            channel.send(DataChannel.Buffer(ByteBuffer.wrap(message.toJson().toByteArray()), false))
    }

    fun close() {
        if (closed) return
        closed = true
        isConnected = false
        channel?.unregisterObserver()
        channel?.close()
        connection.close()
        channel?.dispose()
        channel = null
        connection.dispose()
    }

    private fun announce(kind: SignalKind, description: SessionDescription) {
        // Announce first: setting the description starts producing candidates, which must arrive later.
        listener.onSignal(SignalMessage(kind, id, description.description))
        connection.setLocalDescription(Sdp(), description)
    }

    private fun setRemote(type: SessionDescription.Type, sdp: String, done: () -> Unit) =
        connection.setRemoteDescription(Sdp(set = {
            remoteDescriptionSet = true
            earlyCandidates.forEach(connection::addIceCandidate)
            earlyCandidates.clear()
            done()
        }), SessionDescription(type, sdp))

    private fun attach(newChannel: DataChannel) {
        channel = newChannel
        newChannel.registerObserver(ChannelObserver(newChannel))
        // A received channel may already have been open before the observer was registered.
        onChannelState(newChannel)
    }

    private fun onChannelState(channel: DataChannel) {
        when (channel.state()) {
            DataChannel.State.OPEN -> if (!isConnected) {
                isConnected = true
                listener.onConnected()
            }
            DataChannel.State.CLOSED -> listener.onFailed()
            else -> {}
        }
    }

    private fun dispatch(action: () -> Unit) = MainThread.post { if (!closed) action() }

    private inner class Sdp(
        private val created: (SessionDescription) -> Unit = {},
        private val set: () -> Unit = {},
    ) : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = dispatch { created(description) }
        override fun onSetSuccess() = dispatch(set)
        override fun onCreateFailure(error: String?) = dispatch(listener::onFailed)
        override fun onSetFailure(error: String?) = dispatch(listener::onFailed)
    }

    private inner class ChannelObserver(private val channel: DataChannel) : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) {}
        override fun onStateChange() = dispatch { onChannelState(channel) }

        override fun onMessage(buffer: DataChannel.Buffer) {
            // The buffer is only valid during this callback.
            val size = buffer.data.remaining()
            if (size > MAX_CONTROL_BYTES) return
            val bytes = ByteArray(size).also(buffer.data::get)
            ControlMessage.parse(bytes.decodeToString())?.let { dispatch { listener.onControl(it) } }
        }
    }

    private inner class ConnectionObserver : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) = dispatch {
            listener.onSignal(SignalMessage(SignalKind.Ice, id, candidate.sdp, candidate.sdpMid, candidate.sdpMLineIndex))
        }

        override fun onDataChannel(channel: DataChannel) = dispatch { attach(channel) }

        override fun onTrack(transceiver: RtpTransceiver) = dispatch {
            (transceiver.receiver.track() as? VideoTrack)?.let(listener::onVideo)
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) = dispatch {
            when (newState) {
                PeerConnection.PeerConnectionState.CONNECTED -> disconnectedAt = null
                PeerConnection.PeerConnectionState.DISCONNECTED -> disconnectedAt = disconnectedAt ?: SystemClock.elapsedRealtime()
                PeerConnection.PeerConnectionState.FAILED -> listener.onFailed()
                else -> {}
            }
        }

        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {}
        override fun onRenegotiationNeeded() {}
        override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}
    }

    private companion object {
        const val START_BITRATE_BPS = 2_000_000
        const val MAX_BITRATE_BPS = 8_000_000

        // STUN only tells a device its public address. There is deliberately no TURN relay, media always flows directly.
        val STUN_SERVERS = listOf("stun:stun.l.google.com:19302", "stun:stun.cloudflare.com:3478")
    }
}
