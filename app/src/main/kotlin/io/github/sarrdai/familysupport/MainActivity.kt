package io.github.sarrdai.familysupport

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.core.net.toUri
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.BarcodeFormat
import io.github.sarrdai.familysupport.core.SessionTicket
import io.github.sarrdai.familysupport.host.ApprovalActivity
import io.github.sarrdai.familysupport.host.HostController
import io.github.sarrdai.familysupport.host.HostService
import io.github.sarrdai.familysupport.host.HostState
import io.github.sarrdai.familysupport.host.RemoteControlService
import io.github.sarrdai.familysupport.supporter.SupporterActivity
import io.github.sarrdai.familysupport.supporter.SupporterController
import java.util.Date

/** Start screen: offers the own QR code and link, or opens somebody else's. */
class MainActivity : Activity() {
    private lateinit var hint: TextView
    private lateinit var qr: ImageView
    private lateinit var validity: TextView
    private lateinit var state: TextView
    private lateinit var stopButton: View
    private lateinit var controlPanel: View
    private var shownToken: String? = null
    private var sendLinkAfterConsent = false
    private val onChanged: () -> Unit = ::render

    private val link: String get() = HostController.ticket.toLink(BuildConfig.JOIN_PAGE_URL)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        sendLinkAfterConsent = savedInstanceState?.getBoolean(KEY_SEND_LINK) == true
        hint = findViewById(R.id.hint)
        qr = findViewById(R.id.qr)
        validity = findViewById(R.id.validity)
        state = findViewById(R.id.state)
        stopButton = findViewById(R.id.stop_sharing)
        controlPanel = findViewById(R.id.control_panel)

        onClick(R.id.send_link, ::sendLink)
        onClick(R.id.stop_sharing, HostController::stopSharing)
        onClick(R.id.new_link, HostController::renewTicket)
        onClick(R.id.control_setup, ::showControlSetup)
        onClick(R.id.scan_code, ::scanCode)
        onClick(R.id.paste_link, ::pasteLink)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_SEND_LINK, sendLinkAfterConsent)
    }

    override fun onStart() {
        super.onStart()
        // The launcher icon should lead back to a minimized session.
        if (SupporterController.isActive) {
            startActivity(Intent(this, SupporterActivity::class.java))
            return
        }
        isVisible = true
        HostController.listeners += onChanged
        HostController.goOnline()
        render()
    }

    override fun onStop() {
        isVisible = false
        HostController.listeners -= onChanged
        // The system's consent dialog may cover us completely; the waiting supporter must not be dropped then.
        if (!consentOpen) HostController.goOfflineUnlessSharing()
        super.onStop()
    }

    private fun onClick(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action() }

    private fun render() {
        if (shownToken != HostController.ticket.token) {
            shownToken = HostController.ticket.token
            qr.setImageDrawable(qrCode(link))
        }
        val current = HostController.state
        validity.text = if (current == HostState.Connected) getString(R.string.valid_during_session)
        else getString(R.string.valid_until, DateFormat.getTimeFormat(this).format(Date(HostController.expiresAt)))
        state.setText(
            when (current) {
                HostState.Offline -> R.string.state_offline
                HostState.Ready -> R.string.state_ready
                HostState.ApprovalNeeded -> R.string.state_approval
                HostState.ConsentNeeded -> R.string.state_consent
                HostState.Waiting -> R.string.state_waiting
                HostState.Connecting -> R.string.state_connecting
                HostState.Connected -> R.string.state_connected
            },
        )
        state.compoundDrawableTintList = ColorStateList.valueOf(
            getColor(
                when (current) {
                    HostState.Ready, HostState.Connected -> R.color.success
                    HostState.Offline -> R.color.on_surface_variant
                    else -> R.color.primary
                },
            ),
        )
        // Inviting somebody makes no sense during a session. A new link would even end it, and the supporter could
        // lock themselves out with a stray tap.
        hint.setText(if (current == HostState.Connected) R.string.host_hint_connected else R.string.host_hint)
        val inviting = if (current == HostState.Connected) View.GONE else View.VISIBLE
        qr.visibility = inviting
        findViewById<View>(R.id.send_link).visibility = inviting
        findViewById<View>(R.id.new_link).visibility = inviting
        stopButton.visibility = if (HostController.isSharing) View.VISIBLE else View.GONE
        controlPanel.visibility = if (RemoteControlService.instance == null) View.VISIBLE else View.GONE
        if (current == HostState.ApprovalNeeded && !ApprovalActivity.isShown) startActivity(ApprovalActivity.intent(this))
        if (current == HostState.ConsentNeeded) requestCaptureConsent()
    }

    private fun qrCode(text: String): BitmapDrawable {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
        val pixels = IntArray(matrix.width * matrix.height) {
            if (matrix[it % matrix.width, it / matrix.width]) Color.BLACK else Color.WHITE
        }
        val bitmap = createBitmap(matrix.width, matrix.height, Bitmap.Config.RGB_565)
        bitmap.setPixels(pixels, 0, matrix.width, 0, 0, matrix.width, matrix.height)
        // One pixel per module, enlarged without blurring.
        return bitmap.toDrawable(resources).apply { isFilterBitmap = false }
    }

    private fun requestCaptureConsent() {
        if (consentOpen) return
        consentOpen = true
        val manager = getSystemService(MediaProjectionManager::class.java)
        // Preselects the entire screen; sharing a single app would be useless for support.
        val request = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else
            manager.createScreenCaptureIntent()
        @Suppress("DEPRECATION") // The replacement would pull in the AndroidX activity library.
        startActivityForResult(request, REQUEST_CAPTURE)
    }

    @Deprecated("The replacement would pull in the AndroidX activity library")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_CAPTURE) return
        consentOpen = false
        val sendLink = sendLinkAfterConsent
        sendLinkAfterConsent = false
        if (resultCode != RESULT_OK || data == null) {
            HostController.declineConsent()
            Toast.makeText(this, R.string.consent_denied, Toast.LENGTH_LONG).show()
            return
        }
        HostService.start(this, data)
        if (sendLink) showShareSheet()
    }

    /** Asks for capture consent first, because the supporter usually connects while another app is in front. */
    private fun sendLink() {
        if (HostController.isSharing) {
            showShareSheet()
        } else {
            sendLinkAfterConsent = true
            requestCaptureConsent()
        }
    }

    private fun showShareSheet() {
        HostController.extendTicket()
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, getString(R.string.link_message, link))
        startActivity(
            Intent.createChooser(send, getString(R.string.send_link))
                // Sharing our own link with ourselves makes no sense.
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, LinkActivity::class.java))),
        )
    }

    private fun showControlSetup() {
        AlertDialog.Builder(this)
            .setTitle(R.string.control_setup)
            .setMessage(R.string.control_setup_text)
            .setPositiveButton(R.string.open_settings) { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .setNeutralButton(R.string.app_info) { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Uses the scanner of Google Play services, which needs no camera permission. */
    private fun scanCode() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { LinkActivity.openSession(this, it.rawValue) }
            .addOnFailureListener {
                Toast.makeText(this, getString(R.string.scan_failed, it.localizedMessage), Toast.LENGTH_LONG).show()
            }
    }

    private fun pasteLink() {
        val copied = getSystemService(ClipboardManager::class.java).primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (SessionTicket.parse(copied) != null) {
            LinkActivity.openSession(this, copied)
            return
        }
        val content = layoutInflater.inflate(R.layout.dialog_link, null)
        val input = content.findViewById<EditText>(R.id.input)
        AlertDialog.Builder(this)
            .setTitle(R.string.paste_link)
            .setView(content)
            .setPositiveButton(R.string.connect) { _, _ -> LinkActivity.openSession(this, input.text.toString()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    companion object {
        private const val REQUEST_CAPTURE = 1
        private const val KEY_SEND_LINK = "send_link"

        // Static, because the activity may be recreated while the system dialog is open.
        private var consentOpen = false

        var isVisible = false
            private set
    }
}
