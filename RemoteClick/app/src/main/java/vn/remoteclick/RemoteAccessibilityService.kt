package vn.remoteclick

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.*
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView

class RemoteAccessibilityService : AccessibilityService() {
    companion object {
        const val PREFS = "remote_click_settings"
        const val ACTION_SERIAL = "vn.remoteclick.SERIAL"
        const val ACTION_STOP = "vn.remoteclick.STOP"
        const val ACTION_REFRESH_DOTS = "vn.remoteclick.REFRESH_DOTS"
        const val ACTION_DOT_VISIBLE = "vn.remoteclick.DOT_VISIBLE"
        const val ACTION_DOT_LOCK = "vn.remoteclick.DOT_LOCK"
        const val ACTION_DOT_SIZE = "vn.remoteclick.DOT_SIZE"
        const val EXTRA_VALUE = "value"
    }
    private data class Marker(val view: TextView, val params: WindowManager.LayoutParams)
    private val markers = mutableMapOf<Int, Marker>()
    private val active = mutableMapOf<Int, Runnable?>()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var visible = true
    private var locked = false
    private var dotSizeDp = 48
    private var screenW = 1
    private var screenH = 1

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_SERIAL -> parse(intent.getStringExtra("line") ?: "")
                ACTION_STOP -> stopAll()
                ACTION_REFRESH_DOTS -> refreshMarkers()
                ACTION_DOT_VISIBLE -> { visible = intent.getBooleanExtra(EXTRA_VALUE, true); refreshMarkers() }
                ACTION_DOT_LOCK -> { locked = intent.getBooleanExtra(EXTRA_VALUE, false); updateMarkerFlags() }
                ACTION_DOT_SIZE -> { dotSizeDp = intent.getIntExtra(EXTRA_VALUE, 48).coerceIn(24, 96); refreshMarkers() }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        registerReceiver(receiver, IntentFilter().apply {
            addAction(ACTION_SERIAL); addAction(ACTION_STOP); addAction(ACTION_REFRESH_DOTS)
            addAction(ACTION_DOT_VISIBLE); addAction(ACTION_DOT_LOCK); addAction(ACTION_DOT_SIZE)
        }, RECEIVER_NOT_EXPORTED)
        refreshMarkers()
    }

    private fun refreshMarkers() {
        if (!::wm.isInitialized) return
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val enabled = (0..30).filter { prefs.getBoolean("k${it}_on", false) }
        (markers.keys - enabled.toSet()).forEach { removeMarker(it) }
        if (!visible) { markers.keys.toList().forEach { removeMarker(it) }; return }
        screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        enabled.forEach { key ->
            val existing = markers[key]
            if (existing == null) addMarker(key) else {
                existing.view.text = (key + 1).toString()
                existing.params.width = dp(dotSizeDp); existing.params.height = dp(dotSizeDp)
                try { wm.updateViewLayout(existing.view, existing.params) } catch (_: Exception) {}
                applyMarkerFlags(existing)
            }
        }
    }

    private fun addMarker(key: Int) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val size = dp(dotSizeDp)
        val defaultX = (screenW * (0.25f + (key % 5) * 0.1f)).toInt()
        val defaultY = (screenH * (0.25f + (key / 5) * 0.07f)).toInt()
        val storedX = prefs.getInt("k${key}_x", -1)
        val storedY = prefs.getInt("k${key}_y", -1)
        // 500/500 was the legacy manual-coordinate default; fan these markers out on first upgrade.
        val legacyDefault = storedX == 500 && storedY == 500
        val x = (if (storedX < 0 || legacyDefault) defaultX else storedX).coerceIn(0, screenW - 1)
        val y = (if (storedY < 0 || legacyDefault) defaultY else storedY).coerceIn(0, screenH - 1)
        if (storedX < 0 || legacyDefault) prefs.edit().putInt("k${key}_x", x).putInt("k${key}_y", y).apply()
        val view = TextView(this).apply {
            text = (key + 1).toString(); textSize = 12f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); elevation = dp(8).toFloat()
            background = markerBackground()
            setOnTouchListener { _, e -> handleDrag(key, e) }
        }
        val params = WindowManager.LayoutParams(size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = (x - size / 2).coerceAtLeast(0); this.y = (y - size / 2).coerceAtLeast(0)
        }
        try { wm.addView(view, params); val marker = Marker(view, params); markers[key] = marker; applyMarkerFlags(marker) }
        catch (_: Exception) {}
    }

    private fun markerBackground() = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(if (locked) 0xffd97706.toInt() else 0xff087f8c.toInt())
        setStroke(dp(2), Color.WHITE)
    }

    private fun applyMarkerFlags(marker: Marker) {
        marker.params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            (if (locked) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0)
        marker.view.alpha = if (locked) 0.78f else 1f
        marker.view.background = markerBackground()
        try { wm.updateViewLayout(marker.view, marker.params) } catch (_: Exception) {}
    }

    private fun updateMarkerFlags() { markers.values.forEach { applyMarkerFlags(it) } }

    private fun handleDrag(key: Int, event: MotionEvent): Boolean {
        val marker = markers[key] ?: return false
        val p = marker.params
        when (event.action) {
            MotionEvent.ACTION_DOWN -> { marker.view.tag = floatArrayOf(event.rawX, event.rawY, p.x.toFloat(), p.y.toFloat()); return true }
            MotionEvent.ACTION_MOVE -> {
                if (!locked) {
                    val a = marker.view.tag as? FloatArray ?: return true
                    p.x = (a[2] + event.rawX - a[0]).toInt().coerceIn(0, screenW - p.width)
                    p.y = (a[3] + event.rawY - a[1]).toInt().coerceIn(0, screenH - p.height)
                    try { wm.updateViewLayout(marker.view, p) } catch (_: Exception) {}
                }; return true
            }
            MotionEvent.ACTION_UP -> {
                if (!locked) getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putInt("k${key}_x", p.x + p.width / 2).putInt("k${key}_y", p.y + p.height / 2).apply()
                return true
            }
        }
        return true
    }

    private fun removeMarker(key: Int) {
        markers.remove(key)?.let { try { wm.removeView(it.view) } catch (_: Exception) {} }
    }

    private fun parse(line: String) {
        val m = Regex("^(PRESS|REPEAT|RELEASE)(\\d+)$").matchEntire(line) ?: return
        // The ESP8266 firmware numbers physical remote buttons from 1 to 31,
        // while the app stores keys internally as 0 to 30.
        // Accept PRESS0 as a legacy alias for the first key as well.
        val wireKey = m.groupValues[2].toIntOrNull() ?: return
        val key = when (wireKey) {
            in 1..31 -> wireKey - 1
            0 -> 0
            else -> return
        }
        when (m.groupValues[1]) { "PRESS" -> onPress(key); "RELEASE" -> onRelease(key) }
    }

    private fun onPress(key: Int) {
        onRelease(key)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!prefs.getBoolean("k${key}_on", false)) return
        screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val x = prefs.getInt("k${key}_x", screenW / 2).coerceIn(0, screenW - 1)
        val y = prefs.getInt("k${key}_y", screenH / 2).coerceIn(0, screenH - 1)
        tap(x, y, key)
        if (prefs.getBoolean("k${key}_continuous", false)) {
            val repeat = object : Runnable {
                override fun run() {
                    if (!active.containsKey(key)) return
                    tap(x, y, key)
                    handler.postDelayed(this, prefs.getInt("k${key}_interval", 120).coerceIn(80, 3000).toLong())
                }
            }
            active[key] = repeat
            handler.postDelayed(repeat, prefs.getInt("k${key}_hold", 400).coerceIn(150, 5000).toLong())
        } else active[key] = null
    }

    private fun tap(x: Int, y: Int, key: Int) {
        val marker = markers[key]
        marker?.let {
            it.view.animate().cancel(); it.view.alpha = 1f
            it.view.animate().scaleX(1.4f).scaleY(1.4f).alpha(0.35f).setDuration(130)
                .withEndAction { it.view.animate().scaleX(1f).scaleY(1f).alpha(if (locked) 0.78f else 1f).setDuration(130).start() }.start()
            // Make the marker transparent to touch while the injected tap is dispatched.
            it.params.flags = it.params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            try { wm.updateViewLayout(it.view, it.params) } catch (_: Exception) {}
        }
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 100)).build()
        // Wait briefly for WindowManager to apply NOT_TOUCHABLE to the marker before injecting the tap.
        handler.postDelayed({
            val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { restoreMarkerTouch(key) }
                override fun onCancelled(gestureDescription: GestureDescription?) { restoreMarkerTouch(key) }
            }, handler)
            if (!accepted) {
                handler.postDelayed({
                    val retry = dispatchGesture(gesture, object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) { restoreMarkerTouch(key) }
                        override fun onCancelled(gestureDescription: GestureDescription?) { restoreMarkerTouch(key) }
                    }, handler)
                    if (!retry) restoreMarkerTouch(key)
                }, 100)
            }
        }, 50)
    }

    private fun restoreMarkerTouch(key: Int) {
        val marker = markers[key] ?: return
        handler.postDelayed({ if (markers[key] === marker) applyMarkerFlags(marker) }, 180)
    }

    private fun onRelease(key: Int) { active.remove(key)?.let { it?.let(handler::removeCallbacks) } }
    private fun stopAll() { active.values.forEach { it?.let(handler::removeCallbacks) }; active.clear() }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt().coerceAtLeast(1)

    override fun onDestroy() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        stopAll(); markers.keys.toList().forEach { removeMarker(it) }; super.onDestroy()
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { stopAll() }
}
