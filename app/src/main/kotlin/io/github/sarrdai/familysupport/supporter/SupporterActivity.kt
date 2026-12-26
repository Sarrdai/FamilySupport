package io.github.sarrdai.familysupport.supporter

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.LayoutRes
import androidx.core.net.toUri
import io.github.sarrdai.familysupport.Preferences
import io.github.sarrdai.familysupport.R
import io.github.sarrdai.familysupport.core.ControlMessage
import io.github.sarrdai.familysupport.core.RemoteKey
import io.github.sarrdai.familysupport.core.SessionTicket
import io.github.sarrdai.familysupport.core.TouchForwarder
import io.github.sarrdai.familysupport.rtc.RtcRuntime
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** Shows the remote screen edge to edge and forwards all touches, including navigation swipes. */
class SupporterActivity : Activity() {
    private val touches = TouchForwarder(SupporterController::send)
    private lateinit var container: View
    private lateinit var video: SurfaceViewRenderer
    private lateinit var statusPanel: View
    private lateinit var status: TextView
    private lateinit var notice: View
    private var attachedTrack: VideoTrack? = null
    private var minimizeAfterPermission = false
    private val onChanged: () -> Unit = ::render

    @SuppressLint("ClickableViewAccessibility") // The touch area is a remote screen, not a button.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_supporter)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            window.attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES

        container = findViewById(R.id.container)
        video = findViewById(R.id.video)
        statusPanel = findViewById(R.id.status_panel)
        status = findViewById(R.id.status)
        notice = findViewById(R.id.notice)
        findViewById<View>(R.id.cancel).setOnClickListener { SupporterController.end() }

        RtcRuntime.factory // Loads the native library the renderer depends on.
        video.init(RtcRuntime.glContext, object : RendererCommon.RendererEvents {
            override fun onFirstFrameRendered() {}
            override fun onFrameResolutionChanged(width: Int, height: Int, rotation: Int) =
                runOnUiThread { followOrientation(landscape = if (rotation % 180 == 0) width > height else height > width) }
        })
        video.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        container.setOnTouchListener { _, event -> forwardTouch(event) }

        val bubble = findViewById<View>(R.id.bubble)
        val dragger = BubbleDragger(
            bubble,
            range = { PointF((container.width - bubble.width).toFloat(), (container.height - bubble.height).toFloat()) },
            moveTo = { x, y ->
                bubble.translationX = x
                bubble.translationY = y
            },
            onTap = ::minimize,
            onLongPress = ::showMenu,
        )
        container.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left == oldRight - oldLeft && bottom - top == oldBottom - oldTop) return@addOnLayoutChangeListener
            container.post(dragger::restorePosition)
            // While the bars are hidden Android honors this for the whole edge, so back swipes reach the remote device.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                container.systemGestureExclusionRects = listOf(Rect(0, 0, right - left, bottom - top))
        }

        SupporterController.listeners += onChanged
        if (SupporterController.isActive) Toast.makeText(this, R.string.bubble_hint, Toast.LENGTH_LONG).show()
    }

    override fun onStart() {
        super.onStart()
        updateVisibility(true)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (!minimizeAfterPermission) return
        minimizeAfterPermission = false
        moveTaskToBack(true)
    }

    override fun onStop() {
        updateVisibility(false)
        attach(null)
        touches.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        SupporterController.listeners -= onChanged
        attach(null)
        video.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // Covers the back button as well as back swipes the system did not leave to us.
    @SuppressLint("GestureBackNavigation", "MissingSuperCall")
    @Deprecated("Predictive back is disabled in the manifest because back belongs to the remote device")
    override fun onBackPressed() {
        if (SupporterController.state == SupporterState.Connected) press(RemoteKey.Back) else SupporterController.end()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.run {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsets.Type.systemBars())
            }
        } else {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
    }

    private fun render() {
        if (!SupporterController.isActive) {
            attach(null)
            if (!isFinishing) {
                Toast.makeText(this, if (SupporterController.wasRejected) R.string.sup_rejected else R.string.sup_ended, Toast.LENGTH_LONG).show()
                finish()
            }
            return
        }
        attach(if (isVisible) SupporterController.video else null)
        val state = SupporterController.state
        val connected = state == SupporterState.Connected
        status.setText(state.text)
        findViewById<TextView>(R.id.code).run {
            text = SupporterController.approvalCode
            visibility = if (state == SupporterState.Approval) View.VISIBLE else View.GONE
        }
        statusPanel.visibility = if (connected) View.GONE else View.VISIBLE
        notice.visibility = if (connected && !SupporterController.controlEnabled) View.VISIBLE else View.GONE
    }

    private fun attach(track: VideoTrack?) {
        if (track === attachedTrack) return
        attachedTrack?.removeSink(video)
        attachedTrack = track
        track?.addSink(video)
    }

    /** Lets the picture use the full display. */
    private fun followOrientation(landscape: Boolean) {
        requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }

    private fun forwardTouch(event: MotionEvent): Boolean {
        if (SupporterController.state != SupporterState.Connected || video.width == 0 || video.height == 0) return false
        // Touches in the black borders count as touches on the nearest edge, which makes edge swipes easy to hit.
        fun x(value: Float) = ((value - video.left) / video.width).coerceIn(0f, 1f)
        fun y(value: Float) = ((value - video.top) / video.height).coerceIn(0f, 1f)

        val index = event.actionIndex
        val id = event.getPointerId(index)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // Delivers movements at once instead of collecting them until the next frame.
                container.requestUnbufferedDispatch(event)
                val first = event.actionMasked == MotionEvent.ACTION_DOWN
                touches.down(id, x(event.getX(index)), y(event.getY(index)), event.eventTime, first)
            }
            MotionEvent.ACTION_MOVE -> for (p in 0 until event.pointerCount) {
                val pointer = event.getPointerId(p)
                for (h in 0 until event.historySize)
                    touches.move(pointer, x(event.getHistoricalX(p, h)), y(event.getHistoricalY(p, h)), event.getHistoricalEventTime(h))
                touches.move(pointer, x(event.getX(p)), y(event.getY(p)), event.eventTime)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
                touches.up(id, x(event.getX(index)), y(event.getY(index)), event.eventTime)
            MotionEvent.ACTION_CANCEL -> touches.cancel()
        }
        touches.flush()
        return true
    }

    private fun press(key: RemoteKey) = SupporterController.send(ControlMessage.Key(key))

    private fun minimize() {
        if (Settings.canDrawOverlays(this) || Preferences[OVERLAY_DECLINED] != null) {
            moveTaskToBack(true)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.overlay_title)
            .setMessage(R.string.overlay_text)
            .setPositiveButton(R.string.overlay_allow) { _, _ ->
                minimizeAfterPermission = true
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName".toUri()))
            }
            .setNegativeButton(R.string.overlay_skip) { _, _ ->
                Preferences[OVERLAY_DECLINED] = "1"
                moveTaskToBack(true)
            }
            .show()
    }

    private fun showMenu() {
        val sheet = showSheet(R.layout.sheet_menu)
        fun onClick(id: Int, action: () -> Unit) = sheet.findViewById<View>(id).setOnClickListener {
            sheet.dismiss()
            action()
        }
        onClick(R.id.menu_back) { press(RemoteKey.Back) }
        onClick(R.id.menu_home) { press(RemoteKey.Home) }
        onClick(R.id.menu_recents) { press(RemoteKey.Recents) }
        onClick(R.id.menu_notifications) { press(RemoteKey.Notifications) }
        onClick(R.id.menu_text, ::showTextInput)
        onClick(R.id.menu_disconnect, SupporterController::end)
    }

    private fun showTextInput() {
        val sheet = showSheet(R.layout.sheet_text)
        val input = sheet.findViewById<EditText>(R.id.input)
        sheet.findViewById<View>(R.id.type_insert).setOnClickListener {
            SupporterController.send(ControlMessage.Text(input.text.toString()))
            input.text.clear()
        }
        sheet.findViewById<View>(R.id.type_backspace).setOnClickListener { press(RemoteKey.Backspace) }
        sheet.findViewById<View>(R.id.type_enter).setOnClickListener { press(RemoteKey.Enter) }
        sheet.window?.run {
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            // Keeps the remote text field visible behind the sheet.
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        input.requestFocus()
    }

    private fun showSheet(@LayoutRes layout: Int) = Dialog(this, R.style.SheetTheme).apply {
        setContentView(layout)
        setCanceledOnTouchOutside(true)
        window?.run {
            setGravity(Gravity.BOTTOM)
            val margin = (12 * resources.displayMetrics.density).toInt()
            decorView.setPadding(margin, margin, margin, margin)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
        }
        show()
    }

    companion object {
        private const val OVERLAY_DECLINED = "overlay_declined"

        var isVisible = false
            private set

        /** Set by [SupporterService], which shows the bubble while this activity is hidden. */
        var onVisibilityChanged: (() -> Unit)? = null

        private fun updateVisibility(visible: Boolean) {
            isVisible = visible
            onVisibilityChanged?.invoke()
        }

        fun open(context: Context, ticket: SessionTicket) {
            SupporterController.start(ticket)
            context.startActivity(Intent(context, SupporterActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
