package io.github.sarrdai.familysupport.host

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import io.github.sarrdai.familysupport.App
import io.github.sarrdai.familysupport.Notifications
import io.github.sarrdai.familysupport.R

/** Asks whether the supporter may come in. Appears above whatever app is in front and closes once this is settled. */
class ApprovalActivity : Activity() {
    private val onChanged: () -> Unit = ::render

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_approval)
        setFinishOnTouchOutside(false)
        findViewById<View>(R.id.accept).run {
            // Other apps must not be able to lure the user into tapping this through a window on top.
            filterTouchesWhenObscured = true
            setOnClickListener { HostController.approve() }
        }
        findViewById<View>(R.id.reject).setOnClickListener {
            HostController.reject()
            Toast.makeText(this, R.string.approval_rejected, Toast.LENGTH_LONG).show()
        }
        HostController.listeners += onChanged
    }

    override fun onStart() {
        super.onStart()
        isShown = true
        Notifications.cancelApproval()
        render()
    }

    override fun onStop() {
        isShown = false
        super.onStop()
    }

    override fun onDestroy() {
        HostController.listeners -= onChanged
        super.onDestroy()
    }

    @SuppressLint("GestureBackNavigation", "MissingSuperCall")
    @Deprecated("The question needs an explicit answer")
    override fun onBackPressed() {}

    private fun render() {
        val code = HostController.approvalCode
        if (code == null) finish() else findViewById<TextView>(R.id.code).text = code
    }

    companion object {
        var isShown = false
            private set

        fun intent(context: Context): Intent = Intent(context, ApprovalActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        /** Android lets us open the question directly only if remote control is set up; the notification always works. */
        fun openFromBackground(code: String) {
            Notifications.askApproval(App.context, code)
            RemoteControlService.instance?.run { startActivity(intent(this)) }
        }
    }
}
