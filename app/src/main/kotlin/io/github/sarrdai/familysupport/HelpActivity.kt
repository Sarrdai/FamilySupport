package io.github.sarrdai.familysupport

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.Toast
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import io.github.sarrdai.familysupport.core.SessionTicket

/** Start screen for helping others: opens the link of another device. The own device cannot be reached meanwhile. */
class HelpActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_help)
        findViewById<View>(R.id.scan_code).setOnClickListener { scanCode() }
        findViewById<View>(R.id.paste_link).setOnClickListener { pasteLink() }
        findViewById<View>(R.id.back_to_host).setOnClickListener { finish() }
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
}
