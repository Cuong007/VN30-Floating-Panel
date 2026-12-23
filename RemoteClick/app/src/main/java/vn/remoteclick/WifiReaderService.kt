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
import java.util.concurrent.atomic.AtomicBoolean

class WifiReaderService : Service() {
    companion object {
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        private const val CHANNEL = "remote_wifi"
        private const val NOTIFICATION_ID = 42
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
            .setContentText("Đang nhận lệnh IR qua Wi-Fi")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true).build())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val host = intent?.getStringExtra(EXTRA_HOST)?.trim().orEmpty()
        val port = intent?.getIntExtra(EXTRA_PORT, 8266) ?: 8266
        if (host.isBlank() || port !in 1..65535) { stopSelf(); return START_NOT_STICKY }
        if (running.compareAndSet(false, true)) {
            worker = Thread { readTcp(host, port) }.also { it.name = "RemoteWifiReader"; it.start() }
        }
        return START_NOT_STICKY
    }

    private fun readTcp(host: String, port: Int) {
        try {
            while (running.get() && !Thread.currentThread().isInterrupted) {
                try {
                    Socket().use { socket ->
                        activeSocket = socket
                        socket.tcpNoDelay = true
                        socket.keepAlive = true
                        socket.connect(InetSocketAddress(host, port), 5000)
                        socket.soTimeout = 1000
                        BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII)).use { reader ->
                            while (running.get() && !Thread.currentThread().isInterrupted) {
                                try {
                                    val line = reader.readLine() ?: break
                                    val value = line.trim()
                                    if (value.matches(Regex("(PRESS|REPEAT|RELEASE)\\d+"))) {
                                        sendBroadcast(Intent(RemoteAccessibilityService.ACTION_SERIAL)
                                            .setPackage(packageName).putExtra("line", value))
                                    }
                                } catch (_: SocketTimeoutException) {
                                    // Keep the connection responsive to stop requests.
                                }
                            }
                        }
                    }
                } catch (error: Exception) {
                    if (running.get()) Log.w("RemoteClick", "Wi-Fi link lost; reconnecting", error)
                } finally {
                    activeSocket = null
                }
                if (running.get()) try { Thread.sleep(1500) } catch (_: InterruptedException) { break }
            }
        } finally {
            activeSocket = null
            running.set(false)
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
