package com.vn30.vialotg;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.*;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.*;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {
    private static final String ACTION_USB_PERMISSION = "com.vn30.vialotg.USB_PERMISSION";
    private static final int VID = 0xFEED, PID = 0x6130, REPORT_SIZE = 32;
    private UsbManager usbManager;
    private TextView status, details;
    private Button connectButton;
    private UsbDeviceConnection connection;
    private UsbInterface rawInterface;
    private UsbEndpoint epIn, epOut;

    private final BroadcastReceiver permissionReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (ACTION_USB_PERMISSION.equals(intent.getAction())) {
                UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                if (granted && device != null) connectDevice(device);
                else setStatus("Chưa được cấp quyền USB. Hãy cho phép hộp thoại Android.");
            }
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        usbManager = (UsbManager)getSystemService(Context.USB_SERVICE);
        buildUi();
        registerReceiver(permissionReceiver, new IntentFilter(ACTION_USB_PERMISSION));
        setStatus("Sẵn sàng. Cắm RP2040-Zero qua USB OTG rồi nhấn KẾT NỐI.");
        showDevices();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 28, 24, 24);
        root.setBackgroundColor(0xFFF4F6FA);
        TextView title = new TextView(this);
        title.setText("Vial OTG – RP2040-Zero");
        title.setTextSize(24); title.setTextColor(0xFF14213D);
        root.addView(title);
        TextView subtitle = new TextView(this);
        subtitle.setText("Ứng dụng thử nghiệm USB Raw HID cho firmware 6×13");
        subtitle.setTextSize(14); subtitle.setPadding(0,8,0,20);
        root.addView(subtitle);
        connectButton = new Button(this);
        connectButton.setText("KẾT NỐI RP2040-ZERO");
        connectButton.setOnClickListener(v -> requestDevice());
        root.addView(connectButton);
        status = new TextView(this);
        status.setTextSize(17); status.setTextColor(0xFF174A2B);
        status.setPadding(0,20,0,12);
        root.addView(status);
        details = new TextView(this);
        details.setTextSize(14); details.setTextColor(0xFF202833);
        details.setTextIsSelectable(true);
        root.addView(details);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    private void setStatus(String text) { runOnUiThread(() -> status.setText(text)); }

    private void showDevices() {
        StringBuilder b = new StringBuilder("USB đang nhìn thấy:\n");
        for (UsbDevice d : usbManager.getDeviceList().values()) {
            b.append(String.format(Locale.US, "%04X:%04X  %s\n", d.getVendorId(), d.getProductId(), d.getProductName()));
        }
        details.setText(b.toString());
    }

    private void requestDevice() {
        Map<String, UsbDevice> devices = usbManager.getDeviceList();
        UsbDevice found = null;
        for (UsbDevice d : devices.values()) {
            if (d.getVendorId() == VID && d.getProductId() == PID) { found = d; break; }
        }
        if (found == null) {
            showDevices();
            setStatus("Chưa tìm thấy VID/PID FEED:6130. Kiểm tra OTG và cáp USB.");
            return;
        }
        if (usbManager.hasPermission(found)) connectDevice(found);
        else {
            PendingIntent pi = PendingIntent.getBroadcast(this, 0, new Intent(ACTION_USB_PERMISSION), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            usbManager.requestPermission(found, pi);
            setStatus("Đang chờ Android cấp quyền truy cập USB...");
        }
    }

    private void connectDevice(UsbDevice device) {
        try {
            UsbInterface chosen = null;
            UsbEndpoint in = null, out = null;
            for (int i=0; i<device.getInterfaceCount(); i++) {
                UsbInterface intf = device.getInterface(i);
                UsbEndpoint candidateIn = null, candidateOut = null;
                for (int j=0; j<intf.getEndpointCount(); j++) {
                    UsbEndpoint ep = intf.getEndpoint(j);
                    if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_INT) {
                        if (ep.getDirection() == UsbConstants.USB_DIR_IN) candidateIn = ep;
                        if (ep.getDirection() == UsbConstants.USB_DIR_OUT) candidateOut = ep;
                    }
                }
                if (candidateIn != null && candidateOut != null && candidateIn.getMaxPacketSize() >= REPORT_SIZE && candidateOut.getMaxPacketSize() >= REPORT_SIZE) {
                    chosen = intf; in = candidateIn; out = candidateOut; break;
                }
            }
            if (chosen == null) throw new Exception("Không tìm thấy Raw HID interface 32-byte IN/OUT.");
            UsbDeviceConnection conn = usbManager.openDevice(device);
            if (conn == null) throw new Exception("Android không mở được thiết bị USB.");
            if (!conn.claimInterface(chosen, true)) { conn.close(); throw new Exception("Không chiếm được Raw HID interface."); }
            connection = conn; rawInterface = chosen; epIn = in; epOut = out;
            setStatus("Đã mở Raw HID. Đang hỏi Vial protocol...");
            new Thread(() -> runHandshake(device)).start();
        } catch (Exception e) {
            setStatus("Lỗi kết nối: " + e.getMessage());
        }
    }

    private void runHandshake(UsbDevice device) {
        try {
            byte[] id = new byte[REPORT_SIZE]; id[0] = (byte)0xFE; id[1] = 0x00;
            byte[] idReply = transact(id);
            if (idReply == null) throw new Exception("Không nhận được phản hồi Get Keyboard ID.");
            int protocol = (idReply[0]&255) | ((idReply[1]&255)<<8) | ((idReply[2]&255)<<16) | ((idReply[3]&255)<<24);
            StringBuilder uid = new StringBuilder();
            for (int i=4; i<12; i++) uid.append(String.format(Locale.US, "%02X", idReply[i]&255));
            byte[] size = new byte[REPORT_SIZE]; size[0]=(byte)0xFE; size[1]=0x01;
            byte[] sizeReply = transact(size);
            if (sizeReply == null) throw new Exception("Đọc được ID nhưng không lấy được kích thước keyboard definition.");
            long defSize = (sizeReply[0]&255L) | ((sizeReply[1]&255L)<<8) | ((sizeReply[2]&255L)<<16) | ((sizeReply[3]&255L)<<24);
            String report = String.format(Locale.US,
                "THIẾT BỊ: %s\nVID/PID: %04X:%04X\nRaw HID interface: %d\nEndpoint OUT: 0x%02X / IN: 0x%02X\nVial protocol: %d\nKeyboard UID: %s\nKeyboard definition: %d bytes\n\nKẾT QUẢ: Giao tiếp Vial Raw HID thành công.",
                device.getProductName(), device.getVendorId(), device.getProductId(), rawInterface.getId(),
                epOut.getAddress(), epIn.getAddress(), protocol, uid.toString(), defSize);
            runOnUiThread(() -> { details.setText(report); status.setText("KẾT NỐI VIAL THÀNH CÔNG"); });
        } catch (Exception e) {
            setStatus("USB đã mở nhưng Vial chưa phản hồi: " + e.getMessage());
        }
    }

    private synchronized byte[] transact(byte[] packet) throws Exception {
        if (connection == null) throw new Exception("USB connection đã đóng.");
        int sent = connection.bulkTransfer(epOut, packet, packet.length, 1200);
        if (sent != REPORT_SIZE) throw new Exception("Gửi Raw HID thất bại, bytes=" + sent);
        byte[] reply = new byte[REPORT_SIZE];
        int received = connection.bulkTransfer(epIn, reply, reply.length, 1500);
        if (received != REPORT_SIZE) throw new Exception("Nhận Raw HID thất bại, bytes=" + received);
        return reply;
    }

    @Override protected void onDestroy() {
        try { unregisterReceiver(permissionReceiver); } catch (Exception ignored) {}
        if (connection != null) { try { if (rawInterface != null) connection.releaseInterface(rawInterface); } catch (Exception ignored) {} connection.close(); }
        super.onDestroy();
    }
}
