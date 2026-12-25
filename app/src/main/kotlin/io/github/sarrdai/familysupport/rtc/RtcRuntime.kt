package io.github.sarrdai.familysupport.rtc

import io.github.sarrdai.familysupport.App
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.PeerConnectionFactory

/** Process-wide WebRTC factory and GL context, created on first use. Uses hardware codecs where available. */
object RtcRuntime {
    private val egl: EglBase by lazy { EglBase.create() }

    val glContext: EglBase.Context get() = egl.eglBaseContext

    val factory: PeerConnectionFactory by lazy {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(App.context).createInitializationOptions(),
        )
        PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(glContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(glContext))
            .createPeerConnectionFactory()
    }
}
