package com.example.mtkpreloaderdetector;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends Activity {
    private static final int MTK_VID = 0x0E8D;
    private static final int PRELOADER_PID = 0x2000;
    private static final String ACTION_USB_PERMISSION =
            "com.example.mtkpreloaderdetector.USB_PERMISSION";

    private UsbManager usbManager;
    private TextView status;
    private TextView logView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<String> requested = new HashSet<>();
    private boolean receiverRegistered = false;
    private boolean scanActive = false;

    private final Runnable scanner = new Runnable() {
        @Override public void run() {
            if (!scanActive || isFinishing() || isDestroyed()) return;
            try {
                scanUsb();
            } catch (RuntimeException e) {
                log("Ошибка сканирования: " + e.getClass().getSimpleName()
                        + ": " + String.valueOf(e.getMessage()));
            }
            handler.postDelayed(this, 350);
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!ACTION_USB_PERMISSION.equals(intent.getAction())) return;
            UsbDevice device = getUsbDevice(intent);
            boolean granted = intent.getBooleanExtra(
                    UsbManager.EXTRA_PERMISSION_GRANTED, false);
            if (device != null) {
                log("Ответ на запрос USB: " + (granted ? "РАЗРЕШЕНО" : "ОТКАЗ/УСТРОЙСТВО УШЛО")
                        + " — " + describe(device));
                status.setText(granted
                        ? "USB-доступ получен. Никаких команд устройству не отправляется."
                        : "USB-доступ не получен или устройство отключилось.");
            } else {
                log("Получен ответ USB-разрешения, но устройство уже недоступно.");
            }
        }
    };

    @SuppressWarnings("deprecation")
    private UsbDevice getUsbDevice(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33) {
            return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        }
        return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
    }

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        buildUi();
        registerPermissionReceiver();
        status.setText("Ожидание USB. Подключите TECNO через OTG.");
        log("Версия 1.1 запущена. Ищем VID 0E8D / PID 2000.");
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(28, 28, 28, 28);

        TextView title = new TextView(this);
        title.setText("MTK Preloader Detector 1.1");
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(16);
        status.setPadding(0, 24, 0, 24);
        root.addView(status);

        TextView note = new TextView(this);
        note.setText("Только обнаружение USB и системный запрос разрешения. "
                + "Нет чтения/записи памяти, прошивки или форматирования.");
        note.setTextSize(14);
        root.addView(note);

        ScrollView scroll = new ScrollView(this);
        logView = new TextView(this);
        logView.setTextSize(13);
        logView.setPadding(0, 24, 0, 0);
        scroll.addView(logView);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private void registerPermissionReceiver() {
        IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
        receiverRegistered = true;
    }

    @Override protected void onResume() {
        super.onResume();
        scanActive = true;
        handler.removeCallbacks(scanner);
        handler.post(scanner);
    }

    @Override protected void onPause() {
        scanActive = false;
        handler.removeCallbacks(scanner);
        super.onPause();
    }

    @Override protected void onDestroy() {
        scanActive = false;
        handler.removeCallbacks(scanner);
        if (receiverRegistered) {
            try { unregisterReceiver(receiver); } catch (IllegalArgumentException ignored) {}
            receiverRegistered = false;
        }
        super.onDestroy();
    }

    private void scanUsb() {
        if (usbManager == null) return;
        HashMap<String, UsbDevice> devices = usbManager.getDeviceList();
        boolean foundMtk = false;

        for (UsbDevice device : devices.values()) {
            if (device.getVendorId() == MTK_VID &&
                    device.getProductId() == PRELOADER_PID) {
                foundMtk = true;
                String key = device.getDeviceName() + ":" +
                        device.getVendorId() + ":" + device.getProductId();

                if (!requested.contains(key)) {
                    requested.add(key);
                    log("НАЙДЕН MTK PRELOADER: " + describe(device));
                    status.setText("Найден MediaTek Preloader. Запрашиваю разрешение…");
                    requestUsbPermission(device);
                }
            }
        }

        if (!foundMtk) {
            requested.clear();
            status.setText(devices.isEmpty()
                    ? "Ожидание TECNO в Preloader… USB-устройств не видно."
                    : "USB-устройства есть, но VID 0E8D / PID 2000 не обнаружен.");
        }
    }

    private void requestUsbPermission(UsbDevice device) {
        Intent intent = new Intent(ACTION_USB_PERMISSION);
        // Explicit package is required for mutable PendingIntents on modern Android.
        intent.setPackage(getPackageName());

        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;

        try {
            PendingIntent pendingIntent = PendingIntent.getBroadcast(
                    this, 1001, intent, flags);
            usbManager.requestPermission(device, pendingIntent);
            log("Системный запрос USB-разрешения отправлен.");
        } catch (Exception e) {
            log("Не удалось запросить разрешение: " + e.getClass().getSimpleName()
                    + ": " + String.valueOf(e.getMessage()));
            status.setText("Не удалось запросить USB-разрешение. Подробности в журнале.");
        }
    }

    private String describe(UsbDevice d) {
        return d.getDeviceName()
                + " | VID=0x" + String.format(Locale.US, "%04X", d.getVendorId())
                + " PID=0x" + String.format(Locale.US, "%04X", d.getProductId());
    }

    private void log(String message) {
        if (logView == null) return;
        String time = new SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
                .format(new Date());
        logView.append("[" + time + "] " + message + "\n");
    }
}
