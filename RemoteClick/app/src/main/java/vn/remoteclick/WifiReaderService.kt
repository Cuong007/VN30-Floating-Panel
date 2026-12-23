package vn.remoteclick

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class WifiReaderService : Service() {
    companion object {
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val ACTION_STOP = "vn.remoteclick.WIFI_STOP"
        const val ACTION_WIFI_STATUS = "vn.remoteclick.WIFI_STATUS"
        private const val CHANNEL = "remote_wifi"
        private const val NOTIFICATION_ID = 42
        private const val DEFAULT_HOST = "192.168.100.194"
        private const val DEFAULT_PORT = 3333
        private const val IP_CHECK_INTERVAL_MS = 5000L
        private const val PING_TIMEOUT_MS = 1800L
    }

    private val running = AtomicBoolean(false)
    @Volatile private var activeSocket: Socket? = null
    private var worker: Thread? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Remote Wi-Fi", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION_ID, Notification.Builder(this, CHANNEL)
            .setContentTitle("Remote Click đang chạy")
            .setContentText("Đang duy trì kết nối ESP8266 qua Wi-Fi")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true).build())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            running.set(false)
            try { activeSocket?.close() } catch (_: Exception) {}
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        // START_STICKY may restart this service with a null Intent. Recover the
        // last explicitly saved endpoint so Android can restore the Wi-Fi reader.
        val prefs = getSharedPreferences("remote_link", MODE_PRIVATE)
        val host = (intent?.getStringExtra(EXTRA_HOST) ?: prefs.getString("host", DEFAULT_HOST))
            ?.trim().orEmpty()
        val port = intent?.getIntExtra(EXTRA_PORT, prefs.getInt("port", DEFAULT_PORT))
            ?: prefs.getInt("port", DEFAULT_PORT)
        if (host.isBlank() || port !in 1..65535) {
            broadcastStatus("IP hoặc cổng Wi-Fi không hợp lệ.", false)
            stopSelf()
            return START_NOT_STICKY
        }

        if (running.compareAndSet(false, true)) {
            worker = Thread { readTcp(host, port) }.also {
                it.name = "RemoteWifiReader"
                it.start()
            }
        }
        return START_STICKY
    }

    private fun broadcastStatus(message: String, connected: Boolean) {
        sendBroadcast(Intent(ACTION_WIFI_STATUS).setPackage(packageName)
            .putExtra("message", message).putExtra("connected", connected))
    }


    // Check ESP8266 presence using ICMP with a strict timeout.
    private fun isHostReachable(host: String): Boolean {
        val process = try {
            ProcessBuilder("ping", "-c", "1", "-W", "1", host)
                .redirectErrorStream(true)
                .start()
        } catch (error: Exception) {
            Log.e("RemoteClick", "Cannot start system ping", error)
            return false
        }

        return try {
            if (!process.waitFor(PING_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                false
            } else {
                process.exitValue() == 0
            }
        } catch (error: Exception) {
            process.destroyForcibly()
            Log.w("RemoteClick", "Ping check failed", error)
            false
        }
    }

    private fun readTcp(host: String, port: Int) {
        try {
            while (running.get() && !Thread.currentThread().isInterrupted) {
                var connected = false
                try {
                    Socket().use { socket ->
                        activeSocket = socket
                        socket.tcpNoDelay = true
                        socket.keepAlive = true
                        socket.connect(InetSocketAddress(host, port), 5000)
                        connected = true
                        Log.i("RemoteClick", "Wi-Fi TCP connected to $host:$port")
                        broadcastStatus("Wi-Fi đã kết nối $host:$port. Đang chờ remote.", true)
                        socket.soTimeout = 1000
                        var lastIpCheck = System.currentTimeMillis()
                        BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII)).use { reader ->
                            while (running.get() && !Thread.currentThread().isInterrupted) {
                                try {
                                    val line = reader.readLine() ?: break
                                    val value = line.trim()
                                    Log.i("RemoteClick", "Wi-Fi TCP RX: [$value]")
                                    if (value.matches(Regex("(PRESS|REPEAT|RELEASE)\\d+"))) {
                                        sendBroadcast(Intent(RemoteAccessibilityService.ACTION_SERIAL)
                                            .setPackage(packageName).putExtra("line", value).putExtra("source", "Wi-Fi"))
                                    } else if (value.isNotEmpty()) {
                                        Log.w("RemoteClick", "Ignored invalid Wi-Fi line: [$value]")
                                    }
                                } catch (_: SocketTimeoutException) {
                                    val now = System.currentTimeMillis()
                                    if (now - lastIpCheck >= IP_CHECK_INTERVAL_MS) {
                                        lastIpCheck = now
                                        val reachable = isHostReachable(host)
                                        Log.i("RemoteClick", "ESP8266 IP check " + host + ": " + if (reachable) "REACHABLE" else "UNREACHABLE")
                                        if (!reachable) {
                                            broadcastStatus("Không tìm thấy ESP8266 tại " + host + ". Đang kết nối lại...", false)
                                            break
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (error: Exception) {
                    if (running.get()) {
                        Log.w("RemoteClick", "Wi-Fi link lost; reconnecting", error)
                        broadcastStatus("Mất kết nối Wi-Fi: ${error.message}. Đang tự kết nối lại...", false)
                    }
                } finally {
                    activeSocket = null
                    if (running.get() && connected) {
                        broadcastStatus("ESP8266 đã ngắt kết nối. Đang tự kết nối lại...", false)
                    }
                }
                if (running.get()) {
                    broadcastStatus("Đang thử kết nối ESP8266 tại $host:$port...", false)
                    try { Thread.sleep(1500) } catch (_: InterruptedException) { break }
                }
            }
        } finally {
            activeSocket = null
            running.set(false)
            broadcastStatus("Đã dừng nhận Wi-Fi.", false)
            stopSelf()
        }
    }

    override fun onDestroy() {
        running.set(false)
        try { activeSocket?.close() } catch (_: Exception) {}
        worker?.interrupt()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
