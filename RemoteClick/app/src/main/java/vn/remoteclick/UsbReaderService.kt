package vn.remoteclick

import android.app.*
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.IBinder
import android.util.Log
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.util.concurrent.atomic.AtomicBoolean

class UsbReaderService : Service() {
    companion object {
        const val EXTRA_DEVICE_ID = "device_id"
        private const val CHANNEL = "remote_usb"
        private const val NOTIFICATION_ID = 41
    }
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Remote USB", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION_ID, Notification.Builder(this, CHANNEL)
            .setContentTitle("Remote Click đang chạy").setContentText("Đang lắng nghe remote qua USB")
            .setSmallIcon(android.R.drawable.ic_dialog_info).setOngoing(true).build())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val deviceId = intent?.getIntExtra(EXTRA_DEVICE_ID, -1) ?: -1
        if (deviceId < 0) { stopSelf(); return START_NOT_STICKY }
        if (running.compareAndSet(false, true)) {
            worker = Thread { readSerial(deviceId) }.also { it.name = "RemoteUsbReader"; it.start() }
        }
        return START_NOT_STICKY
    }

    private fun readSerial(deviceId: Int) {
        var connection: android.hardware.usb.UsbDeviceConnection? = null
        var port: UsbSerialPort? = null
        try {
            val manager = getSystemService(USB_SERVICE) as UsbManager
            val driver = UsbSerialProber.getDefaultProber().findAllDrivers(manager)
                .firstOrNull { it.device.deviceId == deviceId } ?: error("Không tìm thấy USB driver")
            connection = manager.openDevice(driver.device) ?: error("Không mở được USB; hãy cấp quyền lại")
            port = driver.ports[0]
            port.open(connection); port.setParameters(9600, 8, 1, 0); port.setDTR(true); port.setRTS(true)
            val buffer = ByteArray(256)
            val line = StringBuilder()
            while (running.get() && !Thread.currentThread().isInterrupted) {
                val count = port.read(buffer, 250)
                for (index in 0 until count) {
                    val char = buffer[index].toInt().toChar()
                    if (char == '\n' || char == '\r') {
                        val value = line.toString().trim(); line.setLength(0)
                        if (value.matches(Regex("(PRESS|REPEAT|RELEASE)\\d+"))) {
                            sendBroadcast(Intent(RemoteAccessibilityService.ACTION_SERIAL).setPackage(packageName).putExtra("line", value))
                        }
                    } else if (line.length < 40) line.append(char)
                }
            }
        } catch (error: Exception) {
            if (running.get()) {
                Log.e("RemoteClick", "USB reader error", error)
                sendBroadcast(Intent(RemoteAccessibilityService.ACTION_SERIAL).setPackage(packageName)
                    .putExtra("line", ""))
            }
        } finally {
            try { port?.close() } catch (_: Exception) {}
            try { connection?.close() } catch (_: Exception) {}
            running.set(false); stopSelf()
        }
    }

    override fun onDestroy() { running.set(false); worker?.interrupt(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
