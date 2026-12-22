package vn.remoteclick

import android.app.Activity
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.*
import com.hoho.android.usbserial.driver.UsbSerialProber

class MainActivity : Activity() {
    private lateinit var usbManager: UsbManager
    private lateinit var status: TextView
    private lateinit var rows: LinearLayout
    private val rowViews = mutableListOf<KeyRow>()
    private val permissionAction by lazy { "$"+"packageName.USB_PERMISSION" }

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != permissionAction) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, android.hardware.usb.UsbDevice::class.java)
            if (granted && device != null) {
                startUsb(device.deviceId)
                status.text = "Đã cấp quyền USB. Đang kết nối..."
            } else status.text = "Chưa được cấp quyền USB."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(USB_SERVICE) as UsbManager
        buildUi()
        registerReceiver(permissionReceiver, IntentFilter(permissionAction), RECEIVER_NOT_EXPORTED)
        refreshStatus()
    }

    override fun onDestroy() {
        try { unregisterReceiver(permissionReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun buildUi() {
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 14, 16, 14) }
        outer.addView(TextView(this).apply { text = "REMOTE CLICK"; textSize = 23f; setTextColor(0xff12345a.toInt()) })
        status = TextView(this).apply { textSize = 14f; setPadding(0, 8, 0, 8) }
        outer.addView(status)
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(makeButton("Kết nối USB") { connectUsb() }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(makeButton("Ngắt USB") {
            stopService(Intent(this, UsbReaderService::class.java)); status.text = "Đã yêu cầu ngắt USB."
        }, LinearLayout.LayoutParams(0, -2, 1f))
        outer.addView(buttons)
        outer.addView(makeButton("Mở cài đặt Trợ năng") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        outer.addView(makeButton("Lưu cấu hình 31 nút") {
            saveRows(); Toast.makeText(this, "Đã lưu cấu hình", Toast.LENGTH_SHORT).show()
        })
        outer.addView(makeButton("DỪNG CLICK") {
            sendBroadcast(Intent(RemoteAccessibilityService.ACTION_STOP).setPackage(packageName))
        })
        outer.addView(TextView(this).apply {
            text = "Nhập tọa độ pixel X/Y. Chế độ Giữ: click ngay một lần, sau ngưỡng giữ sẽ click lặp. Bật dịch vụ Trợ năng trước khi sử dụng."
            textSize = 12f; setPadding(0, 10, 0, 10)
        })
        outer.addView(TextView(this).apply { text = "Nút remote       X       Y       Chế độ       Lặp (ms)       Giữ (ms)"; textSize = 12f })
        val scroll = ScrollView(this)
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(rows)
        outer.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(outer)
        loadRows()
    }

    private fun makeButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label; setOnClickListener { action() }
    }

    private fun connectUsb() {
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        if (drivers.isEmpty()) { status.text = "Không tìm thấy USB-Serial. Kiểm tra OTG/CP2102 và cáp."; return }
        val device = drivers[0].device
        if (usbManager.hasPermission(device)) startUsb(device.deviceId) else {
            val pi = PendingIntent.getBroadcast(this, 0, Intent(permissionAction).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            usbManager.requestPermission(device, pi)
            status.text = "Đang chờ Android cấp quyền USB..."
        }
    }

    private fun startUsb(deviceId: Int) {
        val intent = Intent(this, UsbReaderService::class.java).putExtra(UsbReaderService.EXTRA_DEVICE_ID, deviceId)
        try { startForegroundService(intent); status.text = "Đã gửi yêu cầu kết nối USB (9600 baud)." }
        catch (e: Exception) { status.text = "Không thể khởi động USB: " + e.message }
    }

    private fun refreshStatus() { status.text = "USB: nhấn Kết nối USB. Trợ năng: kiểm tra trong Cài đặt." }

    private data class KeyRow(val enabled: CheckBox, val x: EditText, val y: EditText,
        val mode: Spinner, val interval: EditText, val hold: EditText)

    private fun loadRows() {
        val prefs = getSharedPreferences(RemoteAccessibilityService.PREFS, MODE_PRIVATE)
        for (n in 0..30) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 3, 0, 3) }
            val enabled = CheckBox(this).apply { text = "key$n"; isChecked = prefs.getBoolean("k${n}_on", false); textSize = 12f; minWidth = 84 }
            val x = numberField(prefs.getInt("k${n}_x", 500).toString())
            val y = numberField(prefs.getInt("k${n}_y", 500).toString())
            val mode = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Một lần", "Giữ"))
                setSelection(if (prefs.getBoolean("k${n}_continuous", false)) 1 else 0)
            }
            val interval = numberField(prefs.getInt("k${n}_interval", 120).toString())
            val hold = numberField(prefs.getInt("k${n}_hold", 400).toString())
            line.addView(enabled); line.addView(x, weightedParams(0.65f)); line.addView(y, weightedParams(0.65f))
            line.addView(mode, weightedParams(1.05f)); line.addView(interval, weightedParams(0.8f)); line.addView(hold, weightedParams(0.8f))
            rows.addView(line); rowViews.add(KeyRow(enabled, x, y, mode, interval, hold))
        }
    }

    private fun numberField(value: String) = EditText(this).apply {
        setText(value); inputType = android.text.InputType.TYPE_CLASS_NUMBER; textSize = 12f; setSingleLine(true); setPadding(3, 2, 3, 2)
    }
    private fun weightedParams(weight: Float) = LinearLayout.LayoutParams(0, 48, weight)

    private fun saveRows() {
        val editor = getSharedPreferences(RemoteAccessibilityService.PREFS, MODE_PRIVATE).edit()
        rowViews.forEachIndexed { n, row ->
            editor.putBoolean("k${n}_on", row.enabled.isChecked)
            editor.putInt("k${n}_x", row.x.text.toString().toIntOrNull() ?: 500)
            editor.putInt("k${n}_y", row.y.text.toString().toIntOrNull() ?: 500)
            editor.putBoolean("k${n}_continuous", row.mode.selectedItemPosition == 1)
            editor.putInt("k${n}_interval", (row.interval.text.toString().toIntOrNull() ?: 120).coerceIn(80, 3000))
            editor.putInt("k${n}_hold", (row.hold.text.toString().toIntOrNull() ?: 400).coerceIn(150, 5000))
        }
        editor.apply()
    }
}
