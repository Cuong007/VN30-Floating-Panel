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
    // Multi-click sequences outlive the physical remote-button RELEASE event.
    private val multiSequences = mutableSetOf<Int>()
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

    private fun markerLabel(id: Int): String {
        val key = id / 10; val index = id % 10
        return if (getSharedPreferences(PREFS, MODE_PRIVATE).getInt("k${key}_multi_count", 1) > 1) "$key${(97 + index).toChar()}" else key.toString()
    }
    private fun coordKey(id: Int, axis: String): String {
        val key = id / 10; val index = id % 10
        return if (index == 0) "k${key}_$axis" else "k${key}_${(97 + index).toChar()}_$axis"
    }
    private fun refreshMarkers() {
        if (!::wm.isInitialized) return
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val ids = (0..30).filter { prefs.getBoolean("k${it}_on", false) }.flatMap { key ->
            (0 until prefs.getInt("k${key}_multi_count", 1).coerceIn(1, 10)).map { key * 10 + it }
        }
        (markers.keys - ids.toSet()).forEach { removeMarker(it) }
        if (!visible) { markers.keys.toList().forEach { removeMarker(it) }; return }
        screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        ids.forEach { id ->
            val marker = markers[id]
            if (marker == null) addMarker(id) else {
                marker.view.text = markerLabel(id)
                marker.params.width = dp(dotSizeDp); marker.params.height = dp(dotSizeDp)
                try { wm.updateViewLayout(marker.view, marker.params) } catch (_: Exception) {}
                applyMarkerFlags(marker)
            }
        }
    }
    private fun addMarker(id: Int) {
        val key = id / 10; val index = id % 10
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE); val size = dp(dotSizeDp)
        val defaultX = (screenW * (0.25f + (key % 5) * 0.1f + index * 0.018f)).toInt()
        val defaultY = (screenH * (0.25f + (key / 5) * 0.07f + index * 0.018f)).toInt()
        val xKey = coordKey(id, "x"); val yKey = coordKey(id, "y")
        val oldX = prefs.getInt(xKey, -1); val oldY = prefs.getInt(yKey, -1)
        val x = (if (oldX < 0 || (index == 0 && oldX == 500 && oldY == 500)) defaultX else oldX).coerceIn(0, screenW - 1)
        val y = (if (oldY < 0 || (index == 0 && oldX == 500 && oldY == 500)) defaultY else oldY).coerceIn(0, screenH - 1)
        if (oldX < 0 || (index == 0 && oldX == 500 && oldY == 500)) prefs.edit().putInt(xKey, x).putInt(yKey, y).apply()
        val view = TextView(this).apply {
            text = markerLabel(id); textSize = 12f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); elevation = dp(8).toFloat(); background = markerBackground()
            setOnTouchListener { _, e -> handleDrag(id, e) }
        }
        val params = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = (x - size / 2).coerceAtLeast(0); this.y = (y - size / 2).coerceAtLeast(0)
        }
        try { wm.addView(view, params); val marker = Marker(view, params); markers[id] = marker; applyMarkerFlags(marker) } catch (_: Exception) {}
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
                    .putInt(coordKey(key, "x"), p.x + p.width / 2).putInt(coordKey(key, "y"), p.y + p.height / 2).apply()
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
        // Firmware and app use the same zero-based key IDs: 0 through 30.
        val key = m.groupValues[2].toIntOrNull()?.takeIf { it in 0..30 } ?: return
        when (m.groupValues[1]) { "PRESS" -> onPress(key); "RELEASE" -> onRelease(key) }
    }

    private fun onPress(key: Int) {
        // A new PRESS for this key replaces any previous sequence.
        cancelKey(key)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!prefs.getBoolean("k${key}_on", false)) return
        screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        screenH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val count = prefs.getInt("k${key}_multi_count", 1).coerceIn(1, 10)
        if (count > 1) {
            // Mark this key as active before runMultiClick checks containsKey().
            // A null Runnable is intentional: it represents an active sequence
            // while the first delay / gesture is being scheduled.
            active[key] = null
            multiSequences.add(key)
            runMultiClick(key, 0, count)
            return
        }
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

    private fun runMultiClick(key: Int, index: Int, count: Int) {
        if (index >= count || !active.containsKey(key) || !multiSequences.contains(key)) {
            active.remove(key)
            multiSequences.remove(key)
            return
        }
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val delay = prefs.getInt("k${key}_multi_delay_$index", if (index == 0) 100 else 500).coerceIn(0, 60000).toLong()
        val task = Runnable {
            if (!active.containsKey(key)) return@Runnable
            val id = key * 10 + index
            val x = prefs.getInt(coordKey(id, "x"), prefs.getInt("k${key}_x", screenW / 2)).coerceIn(0, screenW - 1)
            val y = prefs.getInt(coordKey(id, "y"), prefs.getInt("k${key}_y", screenH / 2)).coerceIn(0, screenH - 1)
            tap(x, y, id) { if (active.containsKey(key)) runMultiClick(key, index + 1, count) }
        }
        active[key] = task; handler.postDelayed(task, delay)
    }

    private fun tap(x: Int, y: Int, key: Int, onFinished: (() -> Unit)? = null) {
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
                override fun onCompleted(gestureDescription: GestureDescription?) { restoreMarkerTouch(key); onFinished?.invoke() }
                override fun onCancelled(gestureDescription: GestureDescription?) { restoreMarkerTouch(key); onFinished?.invoke() }
            }, handler)
            if (!accepted) {
                handler.postDelayed({
                    val retry = dispatchGesture(gesture, object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) { restoreMarkerTouch(key); onFinished?.invoke() }
                        override fun onCancelled(gestureDescription: GestureDescription?) { restoreMarkerTouch(key); onFinished?.invoke() }
                    }, handler)
                    if (!retry) { restoreMarkerTouch(key); onFinished?.invoke() }
                }, 100)
            }
        }, 50)
    }

    private fun restoreMarkerTouch(key: Int) {
        val marker = markers[key] ?: return
        handler.postDelayed({ if (markers[key] === marker) applyMarkerFlags(marker) }, 180)
    }

    private fun cancelKey(key: Int) {
        active.remove(key)?.let { it?.let(handler::removeCallbacks) }
        multiSequences.remove(key)
    }

    private fun onRelease(key: Int) {
        // One-shot and continuous actions stop on RELEASE; multi-click runs to completion.
        if (multiSequences.contains(key)) return
        cancelKey(key)
    }

    private fun stopAll() {
        active.values.forEach { it?.let(handler::removeCallbacks) }
        active.clear()
        multiSequences.clear()
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt().coerceAtLeast(1)

    override fun onDestroy() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        stopAll(); markers.keys.toList().forEach { removeMarker(it) }; super.onDestroy()
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { stopAll() }
}
