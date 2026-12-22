package vn.remoteclick

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.*
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

class RemoteAccessibilityService : AccessibilityService() {
    companion object {
        const val PREFS = "remote_click_settings"
        const val ACTION_SERIAL = "vn.remoteclick.SERIAL"
        const val ACTION_STOP = "vn.remoteclick.STOP"
    }
    private val handler = Handler(Looper.getMainLooper())
    private val active = mutableMapOf<Int, Runnable?>()
    private var screenW = 1
    private var screenH = 1

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_SERIAL -> parse(intent.getStringExtra("line") ?: "")
                ACTION_STOP -> stopAll()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        registerReceiver(receiver, IntentFilter().apply { addAction(ACTION_SERIAL); addAction(ACTION_STOP) }, RECEIVER_NOT_EXPORTED)
        updateScreenBounds()
    }

    private fun updateScreenBounds() {
        val metrics = resources.displayMetrics
        screenW = metrics.widthPixels.coerceAtLeast(1)
        screenH = metrics.heightPixels.coerceAtLeast(1)
    }

    override fun onDestroy() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        stopAll(); super.onDestroy()
    }

    private fun parse(line: String) {
        val match = Regex("^(PRESS|REPEAT|RELEASE)(\\d+)$").matchEntire(line) ?: return
        val kind = match.groupValues[1]
        val key = match.groupValues[2].toIntOrNull() ?: return
        if (key !in 0..30) return
        when (kind) {
            "PRESS" -> onPress(key)
            "REPEAT" -> Unit
            "RELEASE" -> onRelease(key)
        }
    }

    private fun onPress(key: Int) {
        onRelease(key)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!prefs.getBoolean("k${key}_on", false)) return
        updateScreenBounds()
        val x = prefs.getInt("k${key}_x", 500).coerceIn(0, screenW - 1)
        val y = prefs.getInt("k${key}_y", 500).coerceIn(0, screenH - 1)
        tap(x, y)
        if (prefs.getBoolean("k${key}_continuous", false)) {
            val hold = prefs.getInt("k${key}_hold", 400).coerceIn(150, 5000)
            lateinit var repeat: Runnable
            repeat = object : Runnable {
                override fun run() {
                    if (!active.containsKey(key)) return
                    val interval = prefs.getInt("k${key}_interval", 120).coerceIn(80, 3000)
                    tap(x, y); handler.postDelayed(this, interval.toLong())
                }
            }
            active[key] = repeat
            handler.postDelayed(repeat, hold.toLong())
        } else active[key] = null
    }

    private fun onRelease(key: Int) { active.remove(key)?.let { it?.let(handler::removeCallbacks) } }

    private fun tap(x: Int, y: Int) {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 45)).build()
        dispatchGesture(gesture, null, null)
    }

    private fun stopAll() {
        active.values.forEach { it?.let(handler::removeCallbacks) }
        active.clear()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { stopAll() }
}
