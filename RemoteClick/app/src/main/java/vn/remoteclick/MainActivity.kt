package vn.remoteclick

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbManager
import android.net.wifi.WifiManager
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CompletionService
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import android.os.Bundle
import java.io.BufferedReader
import java.io.InputStreamReader
import android.provider.Settings
import android.view.Gravity
import android.widget.*
import com.hoho.android.usbserial.driver.UsbSerialProber
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var usbManager: UsbManager
    private lateinit var status: TextView
    private lateinit var rows: LinearLayout
    private val rowViews = mutableListOf<KeyRow>()
    private val permissionAction by lazy { "${packageName}.USB_PERMISSION" }
    private var dotsVisible = true
    private var dotsLocked = false
    private var dotSize = 48
    private var pendingExportJson: String? = null
    private var isApplyingProfile = false
    private val discoveryRunning = AtomicBoolean(false)
    private lateinit var wifiHost: EditText
    private lateinit var wifiPort: EditText

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != permissionAction) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, android.hardware.usb.UsbDevice::class.java)
            if (granted && device != null) { startUsb(device.deviceId); status.text = "Đã cấp quyền USB. Đang kết nối..." }
            else status.text = "Chưa được cấp quyền USB."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(USB_SERVICE) as UsbManager
        buildUi()
        registerReceiver(permissionReceiver, IntentFilter(permissionAction), RECEIVER_NOT_EXPORTED)
        registerReceiver(serialStatusReceiver, IntentFilter(RemoteAccessibilityService.ACTION_SERIAL), RECEIVER_NOT_EXPORTED)
        registerReceiver(wifiStatusReceiver, IntentFilter(WifiReaderService.ACTION_WIFI_STATUS), RECEIVER_NOT_EXPORTED)
        refreshStatus()
        autoConnectWifiIfEnabled()
    }

    private val wifiStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            status.text = intent.getStringExtra("message") ?: "Trạng thái Wi-Fi đã thay đổi."
        }
    }

    private val serialStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val line = intent.getStringExtra("line") ?: return
            val match = Regex("^(PRESS|REPEAT|RELEASE)(\\d+)$").matchEntire(line) ?: return
            val wireKey = match.groupValues[2].toIntOrNull() ?: return
            val displayKey = wireKey.takeIf { it in 0..30 } ?: return
            val source = intent.getStringExtra("source") ?: "USB"
            status.text = "$source nhận $line → key$displayKey. Nếu chưa click, kiểm tra key đã bật và Trợ năng đang hoạt động."
        }
    }

    override fun onDestroy() {
        try { unregisterReceiver(permissionReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(serialStatusReceiver) } catch (_: Exception) {}
        try { unregisterReceiver(wifiStatusReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun buildUi() {
        val outer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(14, 10, 14, 10) }
        outer.addView(TextView(this).apply { text = "REMOTE CLICK"; textSize = 23f; setTextColor(0xff12345a.toInt()) })
        status = TextView(this).apply { textSize = 13f; setPadding(0, 5, 0, 5) }; outer.addView(status)
        val usb = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        usb.addView(makeButton("KẾT NỐI USB") { connectUsb() }, LinearLayout.LayoutParams(0, -2, 1f))
        usb.addView(makeButton("NGẮT USB") { stopService(Intent(this, UsbReaderService::class.java)); status.text = "Đã yêu cầu ngắt USB." }, LinearLayout.LayoutParams(0, -2, 1f))
        outer.addView(usb)
        outer.addView(TextView(this).apply { text = "KẾT NỐI WI-FI ESP8266"; textSize = 16f; setPadding(0, 12, 0, 4) })
        val wifiAddress = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        wifiHost = EditText(this).apply {
            hint = "IP ESP8266 (ví dụ 192.168.1.50)"; setSingleLine(true); textSize = 13f
            setText(getSharedPreferences("remote_link", MODE_PRIVATE).getString("host", "192.168.100.194"))
        }
        wifiPort = EditText(this).apply {
            hint = "Cổng"; setSingleLine(true); textSize = 13f; inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(getSharedPreferences("remote_link", MODE_PRIVATE).getInt("port", 3333).toString())
        }
        wifiAddress.addView(wifiHost, LinearLayout.LayoutParams(0, -2, 3f))
        wifiAddress.addView(wifiPort, LinearLayout.LayoutParams(0, -2, 1f))
        outer.addView(wifiAddress)
        val wifiButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        wifiButtons.addView(makeButton("KẾT NỐI WI-FI") { connectWifi() }, LinearLayout.LayoutParams(0, -2, 1f))
        wifiButtons.addView(makeButton("NGẮT WI-FI") {
            getSharedPreferences("remote_link", MODE_PRIVATE).edit().putBoolean("auto_connect", false).apply()
            stopService(Intent(this, WifiReaderService::class.java))
            status.text = "Đã ngắt Wi-Fi. Tự kết nối khi mở app đã tắt."
        }, LinearLayout.LayoutParams(0, -2, 1f))
        outer.addView(wifiButtons)
        outer.addView(makeButton("TÌM ESP8266 TRÊN WI-FI" ) { discoverEsp8266(connectWhenFound = true) })
        outer.addView(makeButton("MỞ CÀI ĐẶT TRỢ NĂNG") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        val global = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        global.addView(makeButton("KHÓA TẤT CẢ") { dotsLocked = true; broadcast(RemoteAccessibilityService.ACTION_DOT_LOCK, true) }, LinearLayout.LayoutParams(0, -2, 1f))
        global.addView(makeButton("MỞ KHÓA TẤT CẢ") { dotsLocked = false; broadcast(RemoteAccessibilityService.ACTION_DOT_LOCK, false) }, LinearLayout.LayoutParams(0, -2, 1f))
        outer.addView(global)
        val visibility = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        visibility.addView(makeButton("ẨN TẤT CẢ CHẤM") { dotsVisible = false; broadcast(RemoteAccessibilityService.ACTION_DOT_VISIBLE, false) }, LinearLayout.LayoutParams(0, -2, 1f))
        visibility.addView(makeButton("HIỆN TẤT CẢ CHẤM") { dotsVisible = true; broadcast(RemoteAccessibilityService.ACTION_DOT_VISIBLE, true) }, LinearLayout.LayoutParams(0, -2, 1f))
        outer.addView(visibility)
        outer.addView(TextView(this).apply { text = "Kích thước chấm: $dotSize dp"; textSize = 13f })
        val sizeBar = SeekBar(this).apply {
            max = 72; progress = dotSize - 24
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    dotSize = progress + 24
                    sendBroadcast(Intent(RemoteAccessibilityService.ACTION_DOT_SIZE).setPackage(packageName).putExtra(RemoteAccessibilityService.EXTRA_VALUE, dotSize))
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }; outer.addView(sizeBar)
        val profiles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        profiles.addView(makeButton("LƯU PROFILE") { saveProfileDialog() }, LinearLayout.LayoutParams(0, -2, 1f))
        profiles.addView(makeButton("TẢI PROFILE") { loadProfileDialog() }, LinearLayout.LayoutParams(0, -2, 1f))
        outer.addView(profiles)
        val fileProfiles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fileProfiles.addView(makeButton("XUẤT PROFILE RA FILE") { exportProfileDialog() }, LinearLayout.LayoutParams(0, -2, 1f))
        fileProfiles.addView(makeButton("NHẬP PROFILE TỪ FILE") { importProfileFile() }, LinearLayout.LayoutParams(0, -2, 1f))
        outer.addView(fileProfiles)
        outer.addView(makeButton("LƯU CẤU HÌNH 31 NÚT") { saveRows(); refreshDots(); Toast.makeText(this, "Đã lưu cấu hình", Toast.LENGTH_SHORT).show() })
        outer.addView(makeButton("DỪNG CLICK") { sendBroadcast(Intent(RemoteAccessibilityService.ACTION_STOP).setPackage(packageName)) })
        outer.addView(TextView(this).apply {
            text = "Bật key để tạo chấm. Kéo chấm đến vị trí click, sau đó khóa để tránh di chuyển nhầm. Chấm nhấp nháy khi nhận lệnh click."
            textSize = 12f; setPadding(0, 6, 0, 6)
        })
        // Put the entire screen inside one ScrollView so connection controls,
        // profile actions, global controls and all 31 key rows are reachable.
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        outer.addView(rows)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(outer, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        setContentView(scroll)
        loadRows()
    }

    private data class KeyRow(val enabled: CheckBox, val mode: Spinner, val interval: EditText, val hold: EditText, val multi: Button)
    private fun makeButton(label: String, action: () -> Unit) = Button(this).apply { text = label; setOnClickListener { action() } }
    private fun broadcast(action: String, value: Boolean) {
        sendBroadcast(Intent(action).setPackage(packageName).putExtra(RemoteAccessibilityService.EXTRA_VALUE, value))
    }
    private fun refreshDots() { sendBroadcast(Intent(RemoteAccessibilityService.ACTION_REFRESH_DOTS).setPackage(packageName)) }

    private fun connectWifi() {
        val host = wifiHost.text.toString().trim()
        val port = wifiPort.text.toString().toIntOrNull()?.takeIf { it in 1..65535 }
        if (host.isBlank() || port == null) { status.text = "IP hoặc cổng Wi-Fi không hợp lệ."; return }
        getSharedPreferences("remote_link", MODE_PRIVATE).edit()
            .putString("host", host).putInt("port", port).putBoolean("auto_connect", true).apply()
        stopService(Intent(this, UsbReaderService::class.java))
        startWifiService(host, port)
    }

    private fun autoConnectWifiIfEnabled() {
        val prefs = getSharedPreferences("remote_link", MODE_PRIVATE)
        if (!prefs.getBoolean("auto_connect", false)) return
        val host = prefs.getString("host", "192.168.100.194")?.trim().orEmpty()
        val port = prefs.getInt("port", 3333)
        if (host.isBlank() || port !in 1..65535) return
        wifiHost.setText(host)
        wifiPort.setText(port.toString())
        status.text = "Đang kiểm tra ESP8266 tại $host:$port..."
        // Search the current LAN on launch. This also recovers automatically
        // when the router assigns the ESP8266 a different DHCP address.
        discoverEsp8266(connectWhenFound = true)
    }

    // LAN discovery checks the ESP8266 TCP listener and displays its current DHCP IP.
    private fun discoverEsp8266(connectWhenFound: Boolean) {
        if (!discoveryRunning.compareAndSet(false, true)) {
            status.text = "Đang tìm ESP8266, vui lòng chờ..."
            return
        }
        status.text = "Đang quét mạng Wi-Fi để tìm ESP8266 (cổng 3333)..."
        Thread({
            var found: String? = null
            var errorMessage: String? = null
            try {
                val wifi = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
                val dhcp = wifi.dhcpInfo
                val localIp = dhcp.ipAddress
                val mask = if (dhcp.netmask != 0) dhcp.netmask else 0x00FFFFFF
                if (localIp == 0) throw IllegalStateException("Tablet chưa kết nối Wi-Fi.")
                fun littleEndianToNetwork(value: Int): Long {
                    val b0 = value and 0xff
                    val b1 = (value ushr 8) and 0xff
                    val b2 = (value ushr 16) and 0xff
                    val b3 = (value ushr 24) and 0xff
                    return ((b0.toLong() shl 24) or (b1.toLong() shl 16) or
                        (b2.toLong() shl 8) or b3.toLong()) and 0xffffffffL
                }
                val ip = littleEndianToNetwork(localIp)
                val netmask = littleEndianToNetwork(mask)
                val network = ip and netmask
                val broadcast = network or (netmask xor 0xffffffffL)
                val hostCount = broadcast - network - 1
                if (hostCount <= 0 || hostCount > 1022) {
                    throw IllegalStateException("Mạng Wi-Fi có dải địa chỉ không phù hợp để quét tự động.")
                }
                val pool = Executors.newFixedThreadPool(32)
                try {
                    val completion: CompletionService<String> = ExecutorCompletionService(pool)
                    var submitted = 0
                    var completed = 0
                    var address = network + 1
                    while (address < broadcast) {
                        if (address != ip) {
                            val target = "%d.%d.%d.%d".format(
                                (address ushr 24) and 255, (address ushr 16) and 255,
                                (address ushr 8) and 255, address and 255
                            )
                            completion.submit(java.util.concurrent.Callable {
                                try {
                                    Socket().use { socket ->
                                        socket.connect(InetSocketAddress(target, 3333), 350)
                                    }
                                    target
                                } catch (_: Exception) { "" }
                            })
                            submitted++
                        }
                        address++
                    }
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
                    while (completed < submitted && System.nanoTime() < deadline && found == null) {
                        val remaining = deadline - System.nanoTime()
                        val task = completion.poll(remaining, TimeUnit.NANOSECONDS) ?: break
                        completed++
                        val candidate = try { task.get() } catch (_: Exception) { "" }
                        if (candidate.isNotBlank()) found = candidate
                    }
                } finally {
                    pool.shutdownNow()
                }
                if (found == null) errorMessage = "Không tìm thấy thiết bị mở cổng 3333. Hãy kiểm tra ESP8266 và tablet cùng mạng Wi-Fi."
            } catch (e: Exception) {
                errorMessage = e.message ?: "Không thể quét mạng Wi-Fi."
            } finally {
                discoveryRunning.set(false)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (found != null) {
                    val host = found!!
                    wifiHost.setText(host)
                    val port = wifiPort.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: 3333
                    wifiPort.setText(port.toString())
                    status.text = "Đã tìm thấy ESP8266: $host:$port"
                    getSharedPreferences("remote_link", MODE_PRIVATE).edit()
                        .putString("host", host).putInt("port", port).putBoolean("auto_connect", true).apply()
                    if (connectWhenFound) {
                        stopService(Intent(this, UsbReaderService::class.java))
                        startWifiService(host, port)
                    }
                } else {
                    status.text = errorMessage ?: "Không tìm thấy ESP8266."
                }
            }
        }, "RemoteClickDiscovery").start()
    }

    private fun startWifiService(host: String, port: Int) {
        try {
            startForegroundService(Intent(this, WifiReaderService::class.java)
                .putExtra(WifiReaderService.EXTRA_HOST, host)
                .putExtra(WifiReaderService.EXTRA_PORT, port))
            status.text = "Đang kết nối ESP8266 tại $host:$port ..."
        } catch (e: Exception) {
            status.text = "Không thể khởi động Wi-Fi: ${e.message}"
        }
    }

    private fun connectUsb() {
        getSharedPreferences("remote_link", MODE_PRIVATE).edit().putBoolean("auto_connect", false).apply()
        stopService(Intent(this, WifiReaderService::class.java))
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        if (drivers.isEmpty()) { status.text = "Không tìm thấy USB-Serial. Kiểm tra OTG/CP2102 và cáp."; return }
        val device = drivers[0].device
        if (usbManager.hasPermission(device)) startUsb(device.deviceId) else {
            val pi = PendingIntent.getBroadcast(this, 0, Intent(permissionAction).setPackage(packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            usbManager.requestPermission(device, pi); status.text = "Đang chờ Android cấp quyền USB..."
        }
    }
    private fun startUsb(id: Int) {
        try { startForegroundService(Intent(this, UsbReaderService::class.java).putExtra(UsbReaderService.EXTRA_DEVICE_ID, id)); status.text = "Đã gửi yêu cầu kết nối USB (9600 baud)." }
        catch (e: Exception) { status.text = "Không thể khởi động USB: ${e.message}" }
    }
    private fun refreshStatus() { status.text = "Chọn USB hoặc Wi-Fi để nhận lệnh IR. Trợ năng: kiểm tra trong Cài đặt." }

    private fun loadRows() {
        val prefs = getSharedPreferences(RemoteAccessibilityService.PREFS, MODE_PRIVATE)
        for (n in 0..30) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 2, 0, 2) }
            val enabled = CheckBox(this).apply {
                text = "key$n"; isChecked = prefs.getBoolean("k${n}_on", false); textSize = 12f; minWidth = 100
                setOnCheckedChangeListener { _, _ -> if (!isApplyingProfile) { saveRows(); refreshDots() } }
            }
            val mode = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Một lần", "Giữ", "Nhiều lần"))
                setSelection(when { prefs.getInt("k${n}_multi_count", 1) > 1 -> 2; prefs.getBoolean("k${n}_continuous", false) -> 1; else -> 0 })
            }
            val interval = numberField(prefs.getInt("k${n}_interval", 120).toString())
            val hold = numberField(prefs.getInt("k${n}_hold", 400).toString())
            val multi = makeButton("${prefs.getInt("k${n}_multi_count", 1)}×") { configureMultiClick(n) }
            line.addView(enabled); line.addView(mode, LinearLayout.LayoutParams(0, 48, 1.1f))
            line.addView(interval, LinearLayout.LayoutParams(0, 48, 0.8f)); line.addView(hold, LinearLayout.LayoutParams(0, 48, 0.8f))
            line.addView(multi, LinearLayout.LayoutParams(0, 48, 0.65f))
            rows.addView(line); rowViews.add(KeyRow(enabled, mode, interval, hold, multi))
        }
    }
    private fun configureMultiClick(key: Int) {
        val prefs = getSharedPreferences(RemoteAccessibilityService.PREFS, MODE_PRIVATE)
        val count = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, (2..10).map { "$it lần" })
            setSelection(prefs.getInt("k${key}_multi_count", 2).coerceIn(2, 10) - 2)
        }
        val fields = mutableListOf<EditText>()
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 8, 16, 8) }
        panel.addView(TextView(this).apply { text = "Số vị trí click cho key$key" }); panel.addView(count)
        val delays = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; panel.addView(delays)
        fun rebuild() {
            delays.removeAllViews(); fields.clear()
            repeat(count.selectedItemPosition + 2) { i ->
                delays.addView(TextView(this).apply { text = "$key${(97 + i).toChar()} - độ trễ (ms)" })
                val f = numberField(prefs.getInt("k${key}_multi_delay_$i", if (i == 0) 100 else 500).toString())
                fields.add(f); delays.addView(f)
            }
        }
        count.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) { rebuild() }
        }
        rebuild()
        AlertDialog.Builder(this).setTitle("Click nhiều lần - key$key").setView(panel)
            .setPositiveButton("Lưu") { _, _ ->
                val n = count.selectedItemPosition + 2
                val edit = prefs.edit().putInt("k${key}_multi_count", n).putBoolean("k${key}_continuous", false)
                fields.forEachIndexed { i, f -> edit.putInt("k${key}_multi_delay_$i", (f.text.toString().toIntOrNull() ?: 100).coerceIn(0, 60000)) }
                edit.apply()
                rowViews.getOrNull(key)?.let { it.mode.setSelection(2); it.multi.text = n.toString() + "×" }
                refreshDots()
            }.setNegativeButton("Hủy", null).show()
    }

    private fun numberField(value: String) = EditText(this).apply {
        setText(value); inputType = android.text.InputType.TYPE_CLASS_NUMBER; textSize = 12f; setSingleLine(true); setPadding(3, 2, 3, 2)
    }

    private fun saveRows() {
        val editor = getSharedPreferences(RemoteAccessibilityService.PREFS, MODE_PRIVATE).edit()
        rowViews.forEachIndexed { n, row ->
            editor.putBoolean("k${n}_on", row.enabled.isChecked)
            editor.putBoolean("k${n}_continuous", row.mode.selectedItemPosition == 1)
            if (row.mode.selectedItemPosition != 2) editor.putInt("k${n}_multi_count", 1)
            editor.putInt("k${n}_interval", (row.interval.text.toString().toIntOrNull() ?: 120).coerceIn(80, 3000))
            editor.putInt("k${n}_hold", (row.hold.text.toString().toIntOrNull() ?: 400).coerceIn(150, 5000))
        }
        editor.apply()
    }

    private fun saveProfileDialog() {
        val input = EditText(this).apply { hint = "Tên profile" }
        AlertDialog.Builder(this).setTitle("Lưu profile").setView(input).setPositiveButton("Lưu") { _, _ ->
            val name = input.text.toString().trim()
            if (name.isBlank()) return@setPositiveButton
            saveRows()
            val data = buildProfileJson()
            getSharedPreferences("remote_click_profiles", MODE_PRIVATE).edit().putString("profile_$name", data.toString()).apply()
            Toast.makeText(this, "Đã lưu profile $name", Toast.LENGTH_SHORT).show()
        }.setNegativeButton("Hủy", null).show()
    }

    private fun buildProfileJson(): JSONObject {
        saveRows()
        val prefs = getSharedPreferences(RemoteAccessibilityService.PREFS, MODE_PRIVATE)
        val data = JSONObject()
        for (key in 0..30) {
            for (field in listOf("on", "x", "y", "continuous", "interval", "hold", "multi_count")) {
                val prefKey = "k${key}_${field}"
                when (field) {
                    "on", "continuous" -> data.put(prefKey, prefs.getBoolean(prefKey, false))
                    else -> data.put(prefKey, prefs.getInt(prefKey, when (field) {
                        "interval" -> 120
                        "hold" -> 400
                        "multi_count" -> 1
                        else -> 0
                    }))
                }
            }
            for (index in 0..9) {
                val delayKey = "k${key}_multi_delay_${index}"
                data.put(delayKey, prefs.getInt(delayKey, if (index == 0) 100 else 500))
                if (index > 0) {
                    val suffix = ('a'.code + index).toChar()
                    for (axis in listOf("x", "y")) {
                        val coordKey = "k${key}_${suffix}_${axis}"
                        if (prefs.contains(coordKey)) data.put(coordKey, prefs.getInt(coordKey, 0))
                    }
                }
            }
        }
        data.put("dotSize", dotSize); data.put("dotsVisible", dotsVisible); data.put("dotsLocked", dotsLocked)
        data.put("format", "RemoteClickProfile"); data.put("version", 2)
        return data
    }

    private fun exportProfileDialog() {
        val input = EditText(this).apply { hint = "Tên file profile"; setText("RemoteClick-profile") }
        AlertDialog.Builder(this).setTitle("Xuất profile").setMessage("Chọn tên file, sau đó chọn thư mục lưu trong bộ nhớ.")
            .setView(input).setPositiveButton("Chọn nơi lưu") { _, _ ->
                val name = input.text.toString().trim().ifBlank { "RemoteClick-profile" }
                pendingExportJson = buildProfileJson().toString(2)
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, if (name.endsWith(".json")) name else "$name.json")
                }
                startActivityForResult(intent, 7101)
            }.setNegativeButton("Hủy", null).show()
    }

    private fun importProfileFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain"))
        }
        startActivityForResult(intent, 7102)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) { pendingExportJson = null; return }
        val uri = data?.data ?: return
        try {
            when (requestCode) {
                7101 -> {
                    val json = pendingExportJson ?: return
                    contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) } ?: error("Không mở được file để ghi")
                    Toast.makeText(this, "Đã xuất profile ra file JSON", Toast.LENGTH_LONG).show()
                    pendingExportJson = null
                }
                7102 -> {
                    val json = contentResolver.openInputStream(uri)?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() } ?: error("Không mở được file")
                    applyProfile(JSONObject(json))
                    Toast.makeText(this, "Đã nhập và áp dụng profile", Toast.LENGTH_LONG).show()
                }
            }
        } catch (e: Exception) { Toast.makeText(this, "Lỗi file profile: ${e.message}", Toast.LENGTH_LONG).show() }
    }

    private fun applyProfile(data: JSONObject) {
        val editor = getSharedPreferences(RemoteAccessibilityService.PREFS, MODE_PRIVATE).edit()
        for (key in 0..30) {
            val fields = mutableListOf("on", "x", "y", "continuous", "interval", "hold", "multi_count")
            for (index in 0..9) {
                fields.add("multi_delay_${index}")
                if (index > 0) {
                    val suffix = ('a'.code + index).toChar()
                    fields.add("${suffix}_x")
                    fields.add("${suffix}_y")
                }
            }
            for (field in fields) {
                val prefKey = "k${key}_${field}"
                if (data.has(prefKey)) {
                    if (field == "on" || field == "continuous") editor.putBoolean(prefKey, data.getBoolean(prefKey))
                    else editor.putInt(prefKey, data.getInt(prefKey))
                }
            }
        }
        editor.apply()
        isApplyingProfile = true
        rowViews.forEachIndexed { i, row ->
            val count = data.optInt("k${i}_multi_count", 1).coerceIn(1, 10)
            row.mode.setSelection(when {
                count > 1 -> 2
                data.optBoolean("k${i}_continuous", false) -> 1
                else -> 0
            })
            row.multi.text = "${count}×"
            row.enabled.isChecked = data.optBoolean("k${i}_on", false)
            row.interval.setText(data.optInt("k${i}_interval", 120).toString())
            row.hold.setText(data.optInt("k${i}_hold", 400).toString())
        }
        isApplyingProfile = false
        dotSize = data.optInt("dotSize", dotSize).coerceIn(24, 96)
        dotsVisible = data.optBoolean("dotsVisible", true); dotsLocked = data.optBoolean("dotsLocked", false)
        broadcast(RemoteAccessibilityService.ACTION_DOT_LOCK, dotsLocked)
        broadcast(RemoteAccessibilityService.ACTION_DOT_VISIBLE, dotsVisible)
        sendBroadcast(Intent(RemoteAccessibilityService.ACTION_DOT_SIZE).setPackage(packageName).putExtra(RemoteAccessibilityService.EXTRA_VALUE, dotSize))
        refreshDots()
    }

    private fun loadProfileDialog() {
        val pp = getSharedPreferences("remote_click_profiles", MODE_PRIVATE)
        val names = pp.all.keys.filter { it.startsWith("profile_") }.map { it.removePrefix("profile_") }.sorted()
        if (names.isEmpty()) { Toast.makeText(this, "Chưa có profile", Toast.LENGTH_SHORT).show(); return }
        AlertDialog.Builder(this).setTitle("Tải profile").setItems(names.toTypedArray()) { _, which ->
            try {
                val data = JSONObject(pp.getString("profile_${names[which]}", "{}") ?: "{}")
                applyProfile(data)
                dotSize = data.optInt("dotSize", dotSize).coerceIn(24, 96)
                refreshDots()
                sendBroadcast(Intent(RemoteAccessibilityService.ACTION_DOT_SIZE).setPackage(packageName).putExtra(RemoteAccessibilityService.EXTRA_VALUE, dotSize))
                Toast.makeText(this, "Đã tải profile ${names[which]}", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) { Toast.makeText(this, "Lỗi profile: ${e.message}", Toast.LENGTH_LONG).show() }
        }.setNegativeButton("Hủy", null).show()
    }
}
