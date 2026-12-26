package io.github.sarrdai.familysupport

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build

/** Keeps WiFi from dozing between packets, which would delay them by up to a tenth of a second. */
class WifiBoost {
    private var lock: WifiManager.WifiLock? = null

    /** @param inForeground whether our app will be on the screen; the most effective mode works only then */
    fun start(inForeground: Boolean) {
        if (lock != null) return
        @Suppress("DEPRECATION") // Without a replacement for apps in the background.
        val mode = if (inForeground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        val wifi = App.context.getSystemService(Context.WIFI_SERVICE) as WifiManager
        lock = wifi.createWifiLock(mode, "FamilySupport").apply { acquire() }
    }

    fun stop() {
        lock?.release()
        lock = null
    }
}
