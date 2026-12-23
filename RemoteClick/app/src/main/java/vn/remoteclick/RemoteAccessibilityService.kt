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
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView

class RemoteAccessibilityService : AccessibilityService() {
    companion object {
        const val PREFS = "remote_click_settings"
        const val ACTION_SERIAL = "vn.remoteclick.SERIAL"
        const val ACTION_STOP = "vn.remoteclick.STOP"
        const val ACTION_SELECT_KEY = "vn.remoteclick.SELECT_KEY"
        const val ACTION_DOT_VISIBLE = "vn.remoteclick.DOT_VISIBLE"
        const val ACTION_DOT_LOCK = "vn.remoteclick.DOT_LOCK"
        const val ACTION_DOT_POSITION = "vn.remoteclick.DOT_POSITION"
        const val EXTRA_KEY = "key"
        const val EXTRA_VALUE = "value"
        const val EXTRA_X = "x"
        const val EXTRA_Y = "y"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val active = mutableMapOf<Int, Runnable?>()
    private lateinit var windowManager: WindowManager
    private var dotView: TextView? = null
    private var dotParams: WindowManager.LayoutParams? = null
    private var selectedKey = 0
    private var dotVisible = true
    private var dotLocked = false
    private var screenW = 1
    private var screenH = 1
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var startWindowX = 0
    private var startWindowY = 0
    private var moved = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_SERIAL -> parse(intent.getStringExtra("line") ?: "")
                ACTION_STOP -> stopAll()
                ACTION_SELECT_KEY -> {
                    selectedKey = intent.getIntExtra(EXTRA_KEY, 0).coerceIn(0, 30)
                    showOrUpdateDot()
                }
                ACTION_DOT_VISIBLE -> {
                    dotVisible = intent.getBooleanExtra(EXTRA_VALUE, true)
                    showOrUpdateDot()
                }
                ACTION_DOT_LOCK -> {
                    dotLocked = intent.getBooleanExtra(EXTRA_VALUE, false)
                    updateDotAppearance()
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        registerReceiver(receiver, IntentFilter().apply {
            addAction(ACTION_SERIAL); addAction(ACTION_STOP); addAction(ACTION_SELECT_KEY)
            addAction(ACTION_DOT_VISIBLE); addAction(ACTION_DOT_LOCK)
        }, RECEIVER_NOT_EXPORTED)
        updateScreenBounds()
        showOrUpdateDot()
    }

    private fun updateScreenBounds() {
        val metrics = resources.displayMetrics
        screenW = metrics.widthPixels.coerceAtLeast(1)
        screenH = metrics.heightPixels.coerceAtLeast(1)
    }

    private fun showOrUpdateDot() {
        if (!dotVisible) {
            removeDot()
            return
        }
        updateScreenBounds()
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val x = prefs.getInt("k${selectedKey}_x", screenW / 2).coerceIn(0, screenW - 1)
        val y = prefs.getInt("k${selectedKey}_y", screenH / 2).coerceIn(0, screenH - 1)
        if (dotView == null) {
            val size = (48 * resources.displayMetrics.density).toInt()
            val view = TextView(this).apply {
                text = (selectedKey + 1).toString()
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xff087f8c.toInt())
                    setStroke((2 * resources.displayMetrics.density).toInt().coerceAtLeast(1), Color.WHITE)
                }
                elevation = 12f
                setOnTouchListener { _, event -> handleDotTouch(event) }
            }
            val params = WindowManager.LayoutParams(
                size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.START; this.x = x - size / 2; this.y = y - size / 2 }
            try {
                windowManager.addView(view, params)
                dotView = view
                dotParams = params
            } catch (_: Exception) { dotView = null; dotParams = null }
        } else {
            dotView?.text = (selectedKey + 1).toString()
            dotParams?.let {
                val size = it.width
                it.x = x - size / 2
                it.y = y - size / 2
                try { windowManager.updateViewLayout(dotView, it) } catch (_: Exception) {}
            }
        }
        updateDotAppearance()
    }

    private fun handleDotTouch(event: MotionEvent): Boolean {
        val params = dotParams ?: return false
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                moved = false
                dragStartX = event.rawX; dragStartY = event.rawY
                startWindowX = params.x; startWindowY = params.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dotLocked) {
                    val dx = (event.rawX - dragStartX).toInt()
                    val dy = (event.rawY - dragStartY).toInt()
                    if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > 4) moved = true
                    params.x = (startWindowX + dx).coerceIn(0, screenW - params.width)
                    params.y = (startWindowY + dy).coerceIn(0, screenH - params.height)
                    try { windowManager.updateViewLayout(dotView, params) } catch (_: Exception) {}
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (moved && !dotLocked) {
                    val x = (params.x + params.width / 2).coerceIn(0, screenW - 1)
                    val y = (params.y + params.height / 2).coerceIn(0, screenH - 1)
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putInt("k${selectedKey}_x", x).putInt("k${selectedKey}_y", y).apply()
                    sendBroadcast(Intent(ACTION_DOT_POSITION).setPackage(packageName)
                        .putExtra(EXTRA_KEY, selectedKey).putExtra(EXTRA_X, x).putExtra(EXTRA_Y, y))
                }
                return true
            }
        }
        return true
    }

    private fun updateDotAppearance() {
        dotView?.alpha = if (dotLocked) 0.72f else 1f
        dotView?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (dotLocked) 0xffd97706.toInt() else 0xff087f8c.toInt())
            setStroke((2 * resources.displayMetrics.density).toInt().coerceAtLeast(1), Color.WHITE)
        }
    }

    private fun removeDot() {
        dotView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        dotView = null; dotParams = null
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
        if (dotVisible && key == selectedKey) flashDot()
        if (prefs.getBoolean("k${key}_continuous", false)) {
            val hold = prefs.getInt("k${key}_hold", 400).coerceIn(150, 5000)
            lateinit var repeat: Runnable
            repeat = object : Runnable {
                override fun run() {
                    if (!active.containsKey(key)) return
                    val interval = prefs.getInt("k${key}_interval", 120).coerceIn(80, 3000)
                    tap(x, y)
                    if (dotVisible && key == selectedKey) flashDot()
                    handler.postDelayed(this, interval.toLong())
                }
            }
            active[key] = repeat
            handler.postDelayed(repeat, hold.toLong())
        } else active[key] = null
    }

    private fun flashDot() {
        val view = dotView ?: return
        view.animate().cancel()
        view.alpha = 1f
        view.scaleX = 1.35f; view.scaleY = 1.35f
        view.animate().alpha(0.35f).scaleX(1f).scaleY(1f).setDuration(180).withEndAction {
            view.alpha = if (dotLocked) 0.72f else 1f
        }.start()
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

    override fun onDestroy() {
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        stopAll(); removeDot(); super.onDestroy()
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { stopAll() }
}
