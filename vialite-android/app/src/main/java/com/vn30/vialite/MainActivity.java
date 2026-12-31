package com.vn30.vialite;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.webkit.WebViewAssetLoader;
import org.json.JSONObject;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {
    private static final String TAG = "VialiteOTG";
    private static final String ACTION_USB_PERMISSION = "com.vn30.vialite.USB_PERMISSION";
    private static final int TARGET_VID = 0xFEED;
    private static final int TARGET_PID = 0x6130;
    private static final int REPORT_SIZE = 32;

    private final Object usbLock = new Object();
    private UsbManager usbManager;
    private UsbDeviceConnection connection;
    private UsbInterface rawInterface;
    private UsbEndpoint endpointIn;
    private UsbEndpoint endpointOut;
    private UsbDevice connectedDevice;
    private CountDownLatch permissionLatch;
    private volatile boolean permissionGranted;
    private WebView webView;
    private WebViewAssetLoader assetLoader;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                permissionGranted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                if (permissionLatch != null) permissionLatch.countDown();
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice detached = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (connectedDevice != null && detached != null
                        && connectedDevice.getDeviceId() == detached.getDeviceId()) {
                    closeUsb();
                    runOnUiThread(() -> {
                        if (webView != null) webView.evaluateJavascript(
                            "window.dispatchEvent(new Event('vial-android-disconnect'))", null);
                    });
                }
            }
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbReceiver, filter);

        // WebView blocks ES module scripts from file:// origins on Android. Serve
        // the packaged Vite app through WebViewAssetLoader's local HTTPS origin.
        assetLoader = new WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
            .build();

        webView = new WebView(this);
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setAllowFileAccess(false);
        webView.getSettings().setAllowContentAccess(false);
        webView.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }

            @Override public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                Log.i(TAG, "Vialite page loaded: " + url);
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(android.webkit.ConsoleMessage message) {
                Log.d(TAG, "WebView: " + message.message() + " @ " + message.sourceId() + ":" + message.lineNumber());
                return true;
            }
        });
        webView.addJavascriptInterface(new AndroidVialBridge(), "AndroidVial");
        WebView.setWebContentsDebuggingEnabled(true);
        setContentView(webView);
        webView.loadUrl("https://appassets.androidplatform.net/assets/www/index.html");
    }

    private JSONObject result(boolean ok, String message) {
        JSONObject obj = new JSONObject();
        try {
            obj.put("ok", ok);
            if (message != null) obj.put(ok ? "message" : "error", message);
        } catch (Exception ignored) {}
        return obj;
    }

    private void closeUsb() {
        synchronized (usbLock) {
            if (connection != null) {
                try { if (rawInterface != null) connection.releaseInterface(rawInterface); }
                catch (Exception ignored) {}
                try { connection.close(); } catch (Exception ignored) {}
            }
            connection = null;
            rawInterface = null;
            endpointIn = null;
            endpointOut = null;
            connectedDevice = null;
        }
    }

    private class AndroidVialBridge {
        @JavascriptInterface
        public String connect() {
            try {
                synchronized (usbLock) {
                    if (connection != null && connectedDevice != null) {
                        JSONObject ok = result(true, null);
                        JSONObject device = new JSONObject();
                        device.put("productName", safeProductName(connectedDevice));
                        device.put("vendorId", connectedDevice.getVendorId());
                        device.put("productId", connectedDevice.getProductId());
                        ok.put("device", device);
                        return ok.toString();
                    }
                }

                UsbDevice target = null;
                for (UsbDevice device : usbManager.getDeviceList().values()) {
                    if (device.getVendorId() == TARGET_VID && device.getProductId() == TARGET_PID) {
                        target = device;
                        break;
                    }
                }
                if (target == null) {
                    return result(false, "Không tìm thấy RP2040-Zero (VID/PID FEED:6130). Kiểm tra cáp OTG.").toString();
                }

                if (!usbManager.hasPermission(target)) {
                    permissionGranted = false;
                    permissionLatch = new CountDownLatch(1);
                    UsbDevice requested = target;
                    runOnUiThread(() -> {
                        Intent intent = new Intent(ACTION_USB_PERMISSION);
                        PendingIntent pending = PendingIntent.getBroadcast(
                            MainActivity.this, 0, intent,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                        usbManager.requestPermission(requested, pending);
                    });
                    if (!permissionLatch.await(25, TimeUnit.SECONDS) || !permissionGranted) {
                        return result(false, "Chưa được cấp quyền USB hoặc đã hết thời gian chờ.").toString();
                    }
                }

                UsbInterface chosen = null;
                UsbEndpoint in = null;
                UsbEndpoint out = null;
                for (int i = 0; i < target.getInterfaceCount(); i++) {
                    UsbInterface candidate = target.getInterface(i);
                    UsbEndpoint candidateIn = null;
                    UsbEndpoint candidateOut = null;
                    for (int j = 0; j < candidate.getEndpointCount(); j++) {
                        UsbEndpoint ep = candidate.getEndpoint(j);
                        if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_INT) {
                            if (ep.getDirection() == UsbConstants.USB_DIR_IN) candidateIn = ep;
                            if (ep.getDirection() == UsbConstants.USB_DIR_OUT) candidateOut = ep;
                        }
                    }
                    if (candidateIn != null && candidateOut != null
                            && candidateIn.getMaxPacketSize() >= REPORT_SIZE
                            && candidateOut.getMaxPacketSize() >= REPORT_SIZE) {
                        chosen = candidate;
                        in = candidateIn;
                        out = candidateOut;
                        break;
                    }
                }
                if (chosen == null) {
                    return result(false, "Không tìm thấy Raw HID interface có endpoint IN/OUT 32 byte.").toString();
                }

                UsbDeviceConnection opened = usbManager.openDevice(target);
                if (opened == null) return result(false, "Android không mở được thiết bị USB.").toString();
                if (!opened.claimInterface(chosen, true)) {
                    opened.close();
                    return result(false, "Không chiếm được Raw HID interface.").toString();
                }
                synchronized (usbLock) {
                    connection = opened;
                    rawInterface = chosen;
                    endpointIn = in;
                    endpointOut = out;
                    connectedDevice = target;
                }

                JSONObject response = result(true, null);
                JSONObject device = new JSONObject();
                device.put("productName", safeProductName(target));
                device.put("vendorId", target.getVendorId());
                device.put("productId", target.getProductId());
                response.put("device", device);
                return response.toString();
            } catch (Exception e) {
                return result(false, "USB connect: " + e.getMessage()).toString();
            } finally {
                permissionLatch = null;
            }
        }

        @JavascriptInterface
        public String transact(String packetBase64, int timeoutMs) {
            synchronized (usbLock) {
                try {
                    if (connection == null || endpointIn == null || endpointOut == null) {
                        return result(false, "USB connection chưa mở.").toString();
                    }
                    byte[] packet = Base64.getDecoder().decode(packetBase64);
                    if (packet.length != REPORT_SIZE) {
                        return result(false, "Raw HID packet phải dài 32 byte.").toString();
                    }
                    int timeout = Math.max(100, Math.min(timeoutMs, 5000));
                    int sent = connection.bulkTransfer(endpointOut, packet, packet.length, timeout);
                    if (sent != REPORT_SIZE) {
                        return result(false, "Gửi Raw HID thất bại, bytes=" + sent).toString();
                    }
                    byte[] reply = new byte[REPORT_SIZE];
                    int received = connection.bulkTransfer(endpointIn, reply, reply.length, timeout);
                    if (received != REPORT_SIZE) {
                        return result(false, "Nhận Raw HID thất bại, bytes=" + received).toString();
                    }
                    JSONObject response = result(true, null);
                    response.put("data", Base64.getEncoder().encodeToString(reply));
                    return response.toString();
                } catch (Exception e) {
                    return result(false, "Raw HID: " + e.getMessage()).toString();
                }
            }
        }

        @JavascriptInterface
        public String close() {
            closeUsb();
            return result(true, null).toString();
        }
    }

    private String safeProductName(UsbDevice device) {
        try {
            String name = device.getProductName();
            return name == null ? "RP2040-Zero" : name;
        } catch (SecurityException ignored) {
            return "RP2040-Zero";
        }
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        closeUsb();
        try { unregisterReceiver(usbReceiver); } catch (Exception ignored) {}
        if (webView != null) {
            webView.removeJavascriptInterface("AndroidVial");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
