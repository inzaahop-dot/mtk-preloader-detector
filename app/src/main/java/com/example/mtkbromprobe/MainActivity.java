package com.example.mtkbromprobe;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.hardware.usb.*;
import android.os.Bundle;
import android.view.View;
import android.widget.*;
import java.util.*;

public class MainActivity extends Activity {
    private static final String ACTION_USB_PERMISSION = "com.example.mtkbromprobe.USB_PERMISSION";
    private static final int MTK_VID = 0x0E8D;
    private static final int MTK_PID = 0x2000;
    private UsbManager manager;
    private UsbDevice device;
    private UsbDeviceConnection connection;
    private UsbEndpoint epIn, epOut;
    private TextView logView;
    private Button detectButton, connectButton, handshakeButton, closeButton;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (ACTION_USB_PERMISSION.equals(intent.getAction())) {
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                append(granted ? "USB permission: granted" : "USB permission: denied");
                if (granted) openAndDescribe();
            }
        }
    };

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        manager = (UsbManager)getSystemService(USB_SERVICE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(18,18,18,18);
        TextView title = new TextView(this);
        title.setText("MTK BROM Probe — handshake only");
        title.setTextSize(20);
        root.addView(title);
        detectButton = new Button(this); detectButton.setText("1. Найти Preloader");
        connectButton = new Button(this); connectButton.setText("2. Запросить USB-доступ");
        handshakeButton = new Button(this); handshakeButton.setText("3. Выполнить BROM handshake");
        closeButton = new Button(this); closeButton.setText("Закрыть USB");
        root.addView(detectButton); root.addView(connectButton); root.addView(handshakeButton); root.addView(closeButton);
        logView = new TextView(this); logView.setTextSize(13);
        ScrollView scroll = new ScrollView(this); scroll.addView(logView);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        IntentFilter f = new IntentFilter(ACTION_USB_PERMISSION);
        registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);

        detectButton.setOnClickListener(v -> findDevice());
        connectButton.setOnClickListener(v -> requestUsb());
        handshakeButton.setOnClickListener(v -> doHandshake());
        closeButton.setOnClickListener(v -> closeUsb());
        handshakeButton.setEnabled(false);
        append("Приложение не загружает DA и не выполняет чтение/запись памяти.");
        append("Ожидается MediaTek Preloader VID=0E8D PID=2000.");
    }

    private void append(String s) {
        runOnUiThread(() -> logView.append("\n" + s));
    }

    private void findDevice() {
        device = null;
        for (UsbDevice d : manager.getDeviceList().values()) {
            append(String.format(Locale.US, "USB: VID=%04X PID=%04X name=%s interfaces=%d",
                    d.getVendorId(), d.getProductId(), d.getDeviceName(), d.getInterfaceCount()));
            if (d.getVendorId() == MTK_VID && d.getProductId() == MTK_PID) device = d;
        }
        if (device == null) append("Preloader сейчас не обнаружен. Подключи выключенный TECNO через OTG и повтори.");
        else append("Найден MTK Preloader. Нажми запрос USB-доступа.");
    }

    private void requestUsb() {
        if (device == null) { findDevice(); if (device == null) return; }
        if (manager.hasPermission(device)) { append("Разрешение уже есть."); openAndDescribe(); return; }
        Intent intent = new Intent(ACTION_USB_PERMISSION);
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        manager.requestPermission(device, pi);
    }

    private void openAndDescribe() {
        closeUsb();
        connection = manager.openDevice(device);
        if (connection == null) { append("openDevice() FAILED"); return; }
        append("openDevice() OK");
        for (int i=0; i<device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            append(String.format(Locale.US, "Interface[%d]: id=%d class=%d subclass=%d protocol=%d endpoints=%d",
                    i, intf.getId(), intf.getInterfaceClass(), intf.getInterfaceSubclass(),
                    intf.getInterfaceProtocol(), intf.getEndpointCount()));
            for (int j=0; j<intf.getEndpointCount(); j++) {
                UsbEndpoint ep = intf.getEndpoint(j);
                append(String.format(Locale.US, " EP%d dir=%s type=%d maxPacket=%d",
                        ep.getEndpointNumber(), ep.getDirection()==UsbConstants.USB_DIR_IN?"IN":"OUT",
                        ep.getType(), ep.getMaxPacketSize()));
                if (intf.getInterfaceClass()==10 && ep.getType()==UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.getDirection()==UsbConstants.USB_DIR_IN) epIn=ep;
                    if (ep.getDirection()==UsbConstants.USB_DIR_OUT) epOut=ep;
                }
            }
        }
        UsbInterface chosen = null;
        for (int i=0; i<device.getInterfaceCount(); i++) {
            UsbInterface x=device.getInterface(i);
            if (x.getInterfaceClass()==10 && x.getEndpointCount()>=2) chosen=x;
        }
        if (chosen==null || epIn==null || epOut==null) { append("Не найдены bulk IN/OUT на интерфейсе класса 10."); return; }
        if (!connection.claimInterface(chosen, true)) { append("claimInterface() FAILED"); return; }
        append("Интерфейс Data claimed; Bulk IN/OUT готовы.");
        handshakeButton.setEnabled(true);
    }

    private void doHandshake() {
        if (connection==null || epIn==null || epOut==null) { append("Нет USB-соединения."); return; }
        handshakeButton.setEnabled(false);
        new Thread(() -> {
            try {
                byte[] tx = new byte[] {(byte)0xA0,(byte)0x0A,(byte)0x50,(byte)0x05};
                append("TX handshake: A0 0A 50 05 (одним bulk-пакетом)");
                int sent = connection.bulkTransfer(epOut, tx, tx.length, 1000);
                append("Bulk OUT result: " + sent);
                if (sent != 4) { append("Не отправлен полный пакет. Останавливаюсь; повторов/команд не будет."); return; }
                byte[] rx = new byte[64];
                int got = connection.bulkTransfer(epIn, rx, rx.length, 1200);
                append("Bulk IN result: " + got);
                if (got > 0) {
                    StringBuilder hex = new StringBuilder();
                    for (int i=0;i<got;i++) hex.append(String.format(Locale.US,"%02X ",rx[i]&0xFF));
                    append("RX: " + hex.toString().trim());
                    if (got >= 4 && (rx[0]&255)==0x5F && (rx[1]&255)==0xF5 &&
                            (rx[2]&255)==0xAF && (rx[3]&255)==0xFA) {
                        append("HANDSHAKE OK: получен ожидаемый echo-ответ.");
                    } else append("Ответ отличается от ожидаемого. Ничего больше не отправляю.");
                } else append("Нет ответа / timeout. Ничего больше не отправляю.");
            } catch (Exception e) { append("USB error: " + e.getClass().getSimpleName()+": "+e.getMessage()); }
            finally { runOnUiThread(() -> handshakeButton.setEnabled(connection!=null)); }
        }).start();
    }

    private void closeUsb() {
        handshakeButton.setEnabled(false);
        if (connection != null) {
            try { connection.close(); } catch(Exception ignored) {}
            connection=null;
        }
        epIn=null; epOut=null;
        append("USB connection closed.");
    }

    @Override protected void onDestroy() {
        closeUsb();
        try { unregisterReceiver(receiver); } catch(Exception ignored) {}
        super.onDestroy();
    }
}
