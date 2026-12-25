package io.github.sarrdai.familysupport

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.core.content.edit
import io.github.sarrdai.familysupport.core.KeyValueStore

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        context = this
    }

    companion object {
        @SuppressLint("StaticFieldLeak") // The application lives as long as the process.
        lateinit var context: Context
            private set
    }
}

/** All controllers are confined to the main thread; callbacks from other threads are posted here. */
object MainThread {
    private val handler = Handler(Looper.getMainLooper())

    fun post(action: () -> Unit) {
        handler.post(action)
    }

    /** Runs the action periodically until the returned function is called on the main thread. */
    fun every(intervalMs: Long, action: () -> Unit): () -> Unit {
        var active = true
        val task = object : Runnable {
            override fun run() {
                if (active) action()
                if (active) handler.postDelayed(this, intervalMs)
            }
        }
        handler.postDelayed(task, intervalMs)
        return {
            active = false
            handler.removeCallbacks(task)
        }
    }
}

object Preferences : KeyValueStore {
    private val preferences: SharedPreferences = App.context.getSharedPreferences("familysupport", Context.MODE_PRIVATE)

    override fun get(key: String): String? = preferences.getString(key, null)
    override fun set(key: String, value: String?) = preferences.edit { putString(key, value) }
}

/** Full size of the main display in the current rotation, including system bars. */
fun realDisplaySize(): Point {
    val display = App.context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    @Suppress("DEPRECATION") // Still the only variant that works without a visual context on all supported versions.
    return Point().also(display::getRealSize)
}
