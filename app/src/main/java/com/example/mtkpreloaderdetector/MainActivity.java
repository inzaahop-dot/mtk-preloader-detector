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

    private final Runnable scanner = new Runnable() {
        @Override public void run() {
            scanUsb();
            handler.postDelayed(this, 150);
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (ACTION_USB_PERMISSION.equals(intent.getAction())) {
                UsbDevice device = getUsbDevice(intent);
                boolean granted = intent.getBooleanExtra(
                        UsbManager.EXTRA_PERMISSION_GRANTED, false);
                if (device != null) {
                    log("Разрешение " + (granted ? "ПОЛУЧЕНО" : "НЕ ПОЛУЧЕНО")
                            + " для " + describe(device));
                    status.setText(granted
                            ? "USB-разрешение получено. Ничего не отправляется устройству."
                            : "USB-разрешение не получено или устройство исчезло.");
                }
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
        status.setText("Ожидание USB-устройства. Подключите телефон через OTG.");
        log("Сканирование USB начато. Ищем VID 0E8D / PID 2000.");
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(28, 28, 28, 28);

        TextView title = new TextView(this);
        title.setText("MTK Preloader Detector");
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(16);
        status.setPadding(0, 24, 0, 24);
        root.addView(status);

        TextView note = new TextView(this);
        note.setText("Только обнаружение USB и запрос системного разрешения. "
                + "Приложение не читает и не записывает разделы телефона.");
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
        handler.removeCallbacks(scanner);
        handler.post(scanner);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(scanner);
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(scanner);
        if (receiverRegistered) {
            unregisterReceiver(receiver);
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
                    status.setText("Найден MediaTek Preloader! Запрашиваю разрешение…");
                    requestUsbPermission(device);
                }
            }
        }

        if (!foundMtk && devices.isEmpty()) {
            status.setText("Ожидание TECNO в Preloader… USB-устройств не видно.");
            requested.clear();
        } else if (!foundMtk) {
            status.setText("USB есть, но VID 0E8D / PID 2000 пока не обнаружен.");
            requested.clear();
        }
    }

    private void requestUsbPermission(UsbDevice device) {
        Intent intent = new Intent(ACTION_USB_PERMISSION);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        PendingIntent pendingIntent = PendingIntent.getBroadcast(
                this, 1001, intent, flags);
        try {
            usbManager.requestPermission(device, pendingIntent);
            log("Системный запрос USB-разрешения отправлен.");
        } catch (Exception e) {
            log("Ошибка запроса разрешения: " + e.getClass().getSimpleName()
                    + ": " + e.getMessage());
            status.setText("Не удалось запросить USB-разрешение.");
        }
    }

    private String describe(UsbDevice d) {
        return d.getDeviceName()
                + " | VID=0x" + String.format(Locale.US, "%04X", d.getVendorId())
                + " PID=0x" + String.format(Locale.US, "%04X", d.getProductId());
    }

    private void log(String message) {
        String time = new SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
                .format(new Date());
        logView.append("[" + time + "] " + message + "\n");
    }
}
