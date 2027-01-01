package com.example.mtkbromprobe;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.hardware.usb.*;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import java.util.*;

public class MainActivity extends Activity {
    private static final String ACTION_USB_PERMISSION = "com.example.mtkbromprobe.USB_PERMISSION";
    private static final int MTK_VID = 0x0E8D;
    private static final int MTK_PID = 0x2000;
    private static final long POLL_MS = 100L;

    private UsbManager manager;
    private TextView logView, statusView;
    private Button watchButton, scanButton, shareButton;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean watching = false;
    private String currentKey = "";
    private String permissionRequestedKey = "";
    private final StringBuilder log = new StringBuilder();

    private final Runnable pollTask = new Runnable() {
        @Override public void run() {
            if (!watching) return;
            scanDevices();
            handler.postDelayed(this, POLL_MS);
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (ACTION_USB_PERMISSION.equals(intent.getAction())) {
                UsbDevice d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                note("USB permission " + (granted ? "GRANTED" : "DENIED"));
                if (granted && d != null && isMtk(d)) inspectDevice(d);
            }
        }
    };

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        manager = (UsbManager)getSystemService(USB_SERVICE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(16, 16, 16, 16);
        root.setBackgroundColor(0xFF101820);

        TextView title = new TextView(this);
        title.setText("MTK Preloader Watch");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(22);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setText("Ожидание USB");
        statusView.setTextColor(0xFF80CBC4);
        statusView.setTextSize(15);
        root.addView(statusView);

        watchButton = new Button(this);
        watchButton.setText("Включить Auto Watch");
        root.addView(watchButton);

        scanButton = new Button(this);
        scanButton.setText("Проверить сейчас");
        root.addView(scanButton);

        shareButton = new Button(this);
        shareButton.setText("Поделиться журналом");
        root.addView(shareButton);

        ScrollView scroll = new ScrollView(this);
        logView = new TextView(this);
        logView.setTextColor(0xFFECEFF1);
        logView.setTextSize(12);
        logView.setTextIsSelectable(true);
        scroll.addView(logView);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        IntentFilter f = new IntentFilter(ACTION_USB_PERMISSION);
        registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);

        watchButton.setOnClickListener(v -> toggleWatch());
        scanButton.setOnClickListener(v -> scanDevices());
        shareButton.setOnClickListener(v -> shareLog());

        note("Diagnostic build. Target: MediaTek VID=0E8D PID=2000.");
        note("Only enumeration, descriptor inspection and interface claim/release.");
        note("No bulk/control payloads, DA upload, memory access, flashing or formatting.");
    }

    private boolean isMtk(UsbDevice d) {
        return d.getVendorId() == MTK_VID && d.getProductId() == MTK_PID;
    }

    private String keyOf(UsbDevice d) {
        return d.getDeviceName() + ":" + d.getVendorId() + ":" + d.getProductId();
    }

    private void toggleWatch() {
        watching = !watching;
        if (watching) {
            currentKey = "";
            permissionRequestedKey = "";
            watchButton.setText("Остановить Auto Watch");
            statusView.setText("Auto Watch активен · опрос 100 мс");
            note("=== AUTO WATCH START ===");
            scanDevices();
            handler.postDelayed(pollTask, POLL_MS);
        } else {
            handler.removeCallbacks(pollTask);
            watchButton.setText("Включить Auto Watch");
            statusView.setText("Auto Watch остановлен");
            note("=== AUTO WATCH STOP ===");
        }
    }

    private void scanDevices() {
        try {
            HashMap<String, UsbDevice> devices = manager.getDeviceList();
            UsbDevice found = null;
            for (UsbDevice d : devices.values()) {
                if (isMtk(d)) { found = d; break; }
            }
            if (found == null) {
                if (!currentKey.isEmpty()) note("Preloader detached / no longer enumerated.");
                currentKey = "";
                permissionRequestedKey = "";
                return;
            }

            String key = keyOf(found);
            if (!key.equals(currentKey)) {
                currentKey = key;
                permissionRequestedKey = "";
                note("NEW MTK DEVICE: " + found.getDeviceName());
                note(String.format(Locale.US, "VID=%04X PID=%04X interfaces=%d",
                        found.getVendorId(), found.getProductId(), found.getInterfaceCount()));
            }

            if (manager.hasPermission(found)) {
                if (!key.equals(permissionRequestedKey)) {
                    permissionRequestedKey = key;
                    inspectDevice(found);
                }
            } else if (!key.equals(permissionRequestedKey)) {
                permissionRequestedKey = key;
                requestPermission(found);
            }
        } catch (Exception e) {
            note("Scan error: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private void requestPermission(UsbDevice d) {
        note("Requesting Android USB permission...");
        Intent intent = new Intent(ACTION_USB_PERMISSION);
        intent.setPackage(getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        manager.requestPermission(d, pi);
    }

    private void inspectDevice(UsbDevice d) {
        long started = android.os.SystemClock.elapsedRealtime();
        note("Opening device...");
        UsbDeviceConnection connection = manager.openDevice(d);
        if (connection == null) {
            note("openDevice() FAILED (device may have disappeared during Preloader window).");
            return;
        }
        note("openDevice() OK");
        UsbInterface target = null;

        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface intf = d.getInterface(i);
            note(String.format(Locale.US,
                    "IF[%d] id=%d class=%d subclass=%d protocol=%d endpoints=%d",
                    i, intf.getId(), intf.getInterfaceClass(), intf.getInterfaceSubclass(),
                    intf.getInterfaceProtocol(), intf.getEndpointCount()));
            for (int j = 0; j < intf.getEndpointCount(); j++) {
                UsbEndpoint ep = intf.getEndpoint(j);
                note(String.format(Locale.US, "  EP number=%d dir=%s type=%d maxPacket=%d",
                        ep.getEndpointNumber(),
                        ep.getDirection() == UsbConstants.USB_DIR_IN ? "IN" : "OUT",
                        ep.getType(), ep.getMaxPacketSize()));
            }
            if (intf.getId() == 1) target = intf;
        }

        if (target == null) {
            note("Interface id=1 not present; no claim attempted.");
        } else {
            boolean claimed = false;
            try {
                claimed = connection.claimInterface(target, true);
                note("claimInterface(id=1): " + (claimed ? "SUCCESS" : "FAILED"));
                if (claimed) {
                    boolean released = connection.releaseInterface(target);
                    note("releaseInterface(id=1): " + (released ? "SUCCESS" : "FAILED"));
                }
            } catch (Exception e) {
                note("Claim/release error: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        connection.close();
        note("Connection closed. Elapsed=" +
                (android.os.SystemClock.elapsedRealtime() - started) + " ms");
        statusView.setText("MTK Preloader обнаружен · диагностическая проверка завершена");
    }

    private void note(String s) {
        String line = String.format(Locale.US, "[%tT.%tL] %s%n",
                new Date(), new Date(), s);
        log.append(line);
        logView.setText(log.toString());
        final int scrollAmount = logView.getLayout() == null ? 0 :
                logView.getLayout().getLineTop(logView.getLineCount()) - logView.getHeight();
        logView.post(() -> logView.scrollTo(0, Math.max(0, scrollAmount)));
    }

    private void shareLog() {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "MTK Preloader diagnostic log");
        send.putExtra(Intent.EXTRA_TEXT, log.toString());
        startActivity(Intent.createChooser(send, "Поделиться журналом"));
    }

    @Override protected void onDestroy() {
        watching = false;
        handler.removeCallbacks(pollTask);
        try { unregisterReceiver(receiver); } catch (Exception ignored) {}
        super.onDestroy();
    }
}
