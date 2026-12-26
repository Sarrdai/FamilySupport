package io.github.sarrdai.familysupport.rtc

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import io.github.sarrdai.familysupport.App
import io.github.sarrdai.familysupport.MainThread
import io.github.sarrdai.familysupport.core.CaptureSize
import io.github.sarrdai.familysupport.realDisplaySize
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoTrack

/**
 * Captures the whole display into a video track and follows rotation.
 *
 * @param projectionGrant result of the system's screen capture dialog; usable only once
 * @param onRevoked called on the main thread when the system or the user ends the capture
 */
class ScreenCapture(projectionGrant: Intent, onRevoked: () -> Unit) {
    private val displays = App.context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val source = RtcRuntime.factory.createVideoSource(true)
    private val texture = SurfaceTextureHelper.create("ScreenCapture", RtcRuntime.glContext)
    private var size = currentSize()
    private var stopped = false

    private val capturer = ScreenCapturerAndroid(projectionGrant, object : MediaProjection.Callback() {
        override fun onStop() = MainThread.post { if (!stopped) onRevoked() }
    })

    private val rotationListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            val newSize = currentSize()
            if (newSize == size) return
            size = newSize
            capturer.changeCaptureFormat(size.width, size.height, FRAMES_PER_SECOND)
        }
    }

    val track: VideoTrack
    private val stopRefreshing: () -> Unit

    init {
        capturer.initialize(texture, App.context, source.capturerObserver)
        capturer.startCapture(size.width, size.height, FRAMES_PER_SECOND)
        track = RtcRuntime.factory.createVideoTrack("screen", source)
        displays.registerDisplayListener(rotationListener, null)
        // Android delivers frames only when the screen changes. Repeating the last one lets a supporter who joins
        // or loses packets while the screen is static see it nevertheless.
        stopRefreshing = MainThread.every(REFRESH_MS, texture::forceFrame)
    }

    fun stop() {
        if (stopped) return
        stopped = true
        stopRefreshing()
        displays.unregisterDisplayListener(rotationListener)
        capturer.stopCapture()
        capturer.dispose()
        track.dispose()
        source.dispose()
        texture.dispose()
    }

    private fun currentSize() = realDisplaySize().let { CaptureSize.fit(it.x, it.y) }

    private companion object {
        const val FRAMES_PER_SECOND = 60
        const val REFRESH_MS = 500L
    }
}
