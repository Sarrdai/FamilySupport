package io.github.sarrdai.familysupport

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import io.github.sarrdai.familysupport.core.SessionTicket
import io.github.sarrdai.familysupport.host.HostController
import io.github.sarrdai.familysupport.supporter.SupporterActivity

/** Entry point for tapped links and shared messages; forwards to the supporter screen. */
class LinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openSession(this, if (intent.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT) else intent.dataString)
        finish()
    }

    companion object {
        /** Starts helping if [text] contains the link of another device; otherwise explains what is wrong. */
        fun openSession(context: Context, text: String?) {
            val ticket = SessionTicket.parse(text)
            when {
                ticket == null -> Toast.makeText(context, R.string.invalid_link, Toast.LENGTH_LONG).show()
                HostController.isOwnTicket(ticket) -> Toast.makeText(context, R.string.own_link, Toast.LENGTH_LONG).show()
                else -> SupporterActivity.open(context, ticket)
            }
        }
    }
}
