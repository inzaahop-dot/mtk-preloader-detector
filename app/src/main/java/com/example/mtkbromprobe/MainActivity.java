package com.example.mtkbromprobe;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.hardware.usb.*;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.*;
import java.util.*;

public class MainActivity extends Activity {
    private static final String ACTION_USB_PERMISSION = "com.example.mtkbromprobe.USB_PERMISSION";
    private static final int MTK_VID = 0x0E8D;
    private static final int MTK_PID = 0x2000;
    private static final long POLL_MS = 100L;

    private UsbManager manager;
    private TextView logView, statusView, statsView;
    private Button watchButton, scanButton, shareButton;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean watching = false;
    private String currentKey = "";
    private String permissionRequestedKey = "";
    private long sessionStartedAt = 0L;
    private int detectedSessions = 0;
    private int openedConnections = 0;
    private int successfulClaims = 0;
    private int successfulReleases = 0;
    private int openFailures = 0;
    private int claimFailures = 0;
    private int permissionDenials = 0;
    private long totalLifetimeMs = 0L;
    private long shortestLifetimeMs = Long.MAX_VALUE;
    private long longestLifetimeMs = 0L;
    private long completedSessions = 0L;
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
                if (granted && d != null && isMtk(d)) {
                    inspectDevice(d);
                } else if (!granted) {
                    permissionDenials++;
                    updateStats();
                }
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

        statsView = new TextView(this);
        statsView.setTextColor(0xFFCFD8DC);
        statsView.setTextSize(13);
        statsView.setPadding(0, 8, 0, 8);
        root.addView(statsView);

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

        IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
        registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);

        watchButton.setOnClickListener(v -> toggleWatch());
        scanButton.setOnClickListener(v -> scanDevices());
        shareButton.setOnClickListener(v -> shareLog());

        note("Diagnostic build. Target: MediaTek VID=0E8D PID=2000.");
        note("Only enumeration, descriptor inspection and interface claim/release.");
        note("No bulk/control payloads, DA upload, memory access, flashing or formatting.");
        updateStats();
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
            finishCurrentSession("Auto Watch stopped");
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
                if (!currentKey.isEmpty()) finishCurrentSession("Preloader detached / no longer enumerated");
                return;
            }

            String key = keyOf(found);
            if (!key.equals(currentKey)) {
                if (!currentKey.isEmpty()) finishCurrentSession("USB device changed");
                currentKey = key;
                permissionRequestedKey = "";
                sessionStartedAt = android.os.SystemClock.elapsedRealtime();
                detectedSessions++;
                note("NEW MTK DEVICE: " + found.getDeviceName());
                note(String.format(Locale.US, "VID=%04X PID=%04X interfaces=%d",
                        found.getVendorId(), found.getProductId(), found.getInterfaceCount()));
                note(String.format(Locale.US,
                        "DEVICE descriptor: USB=%s device=%s class=%d subclass=%d protocol=%d",
                        found.getVersion(), found.getDeviceId() >= 0 ? "id-" + found.getDeviceId() : "unknown",
                        found.getDeviceClass(), found.getDeviceSubclass(), found.getDeviceProtocol()));
                try {
                    String manufacturer = found.getManufacturerName();
                    String product = found.getProductName();
                    note("USB strings: manufacturer=" + (manufacturer == null ? "(not provided)" : manufacturer)
                            + " product=" + (product == null ? "(not provided)" : product));
                } catch (SecurityException e) {
                    note("USB strings unavailable: permission/OS restriction");
                }
                updateStats();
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

    private void finishCurrentSession(String reason) {
        if (currentKey.isEmpty() || sessionStartedAt == 0L) return;
        long lifetime = Math.max(0L,
                android.os.SystemClock.elapsedRealtime() - sessionStartedAt);
        totalLifetimeMs += lifetime;
        shortestLifetimeMs = Math.min(shortestLifetimeMs, lifetime);
        longestLifetimeMs = Math.max(longestLifetimeMs, lifetime);
        completedSessions++;
        note(reason + ". Observed Preloader lifetime=" + lifetime + " ms");
        currentKey = "";
        permissionRequestedKey = "";
        sessionStartedAt = 0L;
        updateStats();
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
            openFailures++;
            note("openDevice() FAILED (device may have disappeared during Preloader window).");
            updateStats();
            return;
        }
        openedConnections++;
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
                note(String.format(Locale.US,
                        "  EP address=0x%02X number=%d dir=%s type=%d attributes=0x%02X maxPacket=%d",
                        ep.getAddress(), ep.getEndpointNumber(),
                        ep.getDirection() == UsbConstants.USB_DIR_IN ? "IN" : "OUT",
                        ep.getType(), ep.getAttributes(), ep.getMaxPacketSize()));
            }
            if (intf.getId() == 1) target = intf;
        }

        if (target == null) {
            claimFailures++;
            note("Interface id=1 not present; no claim attempted.");
        } else {
            boolean claimed = false;
            try {
                claimed = connection.claimInterface(target, true);
                note("claimInterface(id=1): " + (claimed ? "SUCCESS" : "FAILED"));
                if (claimed) {
                    successfulClaims++;
                    boolean released = connection.releaseInterface(target);
                    note("releaseInterface(id=1): " + (released ? "SUCCESS" : "FAILED"));
                    if (released) successfulReleases++;
                } else {
                    claimFailures++;
                }
            } catch (Exception e) {
                claimFailures++;
                note("Claim/release error: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        connection.close();
        note("Connection closed. Elapsed=" +
                (android.os.SystemClock.elapsedRealtime() - started) + " ms");
        statusView.setText("MTK Preloader обнаружен · диагностическая проверка завершена");
        updateStats();
    }

    private void updateStats() {
        long average = completedSessions == 0 ? 0 : totalLifetimeMs / completedSessions;
        String shortest = shortestLifetimeMs == Long.MAX_VALUE ? "—" : shortestLifetimeMs + " ms";
        statsView.setText(
                "Обнаружений: " + detectedSessions +
                " · Открытий: " + openedConnections +
                " · Claim OK: " + successfulClaims +
                " · Release OK: " + successfulReleases + "\n" +
                "Open fail: " + openFailures +
                " · Claim fail: " + claimFailures +
                " · Permission denied: " + permissionDenials + "\n" +
                "Сессии завершены: " + completedSessions +
                " · Время Preloader: ср. " + average + " ms" +
                " / мин. " + shortest +
                " / макс. " + longestLifetimeMs + " ms");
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
        String summary = "\n=== SESSION STATISTICS ===\n" +
                "Detected: " + detectedSessions + "\n" +
                "Opened: " + openedConnections + "\n" +
                "Claim success: " + successfulClaims + "\n" +
                "Release success: " + successfulReleases + "\n" +
                "Open failures: " + openFailures + "\n" +
                "Claim failures: " + claimFailures + "\n" +
                "Permission denials: " + permissionDenials + "\n" +
                "Completed sessions: " + completedSessions + "\n" +
                "Average observed lifetime: " +
                (completedSessions == 0 ? 0 : totalLifetimeMs / completedSessions) + " ms\n" +
                "Shortest observed lifetime: " +
                (shortestLifetimeMs == Long.MAX_VALUE ? "—" : shortestLifetimeMs + " ms") + "\n" +
                "Longest observed lifetime: " + longestLifetimeMs + " ms\n";
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, "MTK Preloader diagnostic log");
        send.putExtra(Intent.EXTRA_TEXT, log.toString() + summary);
        startActivity(Intent.createChooser(send, "Поделиться журналом"));
    }

    @Override protected void onDestroy() {
        watching = false;
        handler.removeCallbacks(pollTask);
        finishCurrentSession("Activity closed");
        try { unregisterReceiver(receiver); } catch (Exception ignored) {}
        super.onDestroy();
    }
}
