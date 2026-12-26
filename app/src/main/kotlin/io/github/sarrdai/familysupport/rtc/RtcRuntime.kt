package io.github.sarrdai.familysupport.rtc

import io.github.sarrdai.familysupport.App
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.HardwareVideoEncoderFactory
import org.webrtc.PeerConnectionFactory

/** Process-wide WebRTC factory and GL context, created on first use. Uses hardware codecs where available. */
object RtcRuntime {
    /**
     * Tuned for a quick reaction instead of smooth playback:
     * - The receiver shows every picture at once instead of buffering against jitter.
     * - Pictures leave faster than the average bit rate. WebRTC otherwise spreads those of a screen over up to 3 seconds.
     */
    private const val LOW_LATENCY =
        "WebRTC-ForceSendPlayoutDelay/min_ms:0,max_ms:0/WebRTC-ProbingScreenshareBwe/2.5,500,80,40,-60,3/"

    private val egl: EglBase by lazy { EglBase.create() }

    val glContext: EglBase.Context get() = egl.eglBaseContext

    /** H.264 is the format phones most reliably compress in hardware, which is faster than WebRTC's default in software. */
    val hasHardwareH264: Boolean by lazy {
        HardwareVideoEncoderFactory(glContext, true, true).supportedCodecs.any { it.name == "H264" }
    }

    @Suppress("DEPRECATION") // The replacement is not available in Java yet.
    val factory: PeerConnectionFactory by lazy {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(App.context).setFieldTrials(LOW_LATENCY).createInitializationOptions(),
        )
        PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(glContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(glContext))
            .createPeerConnectionFactory()
    }
}
