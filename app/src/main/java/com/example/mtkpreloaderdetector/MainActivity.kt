package com.example.mtkpreloaderdetector

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var usbManager: UsbManager
    private lateinit var output: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var lastDeviceKey: String? = null
    private var receiverRegistered = false
    private val actionUsbPermission = "com.inzaahop.mtkpreloaderdetector.USB_PERMISSION"

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != actionUsbPermission) return
            val device = getUsbDevice(intent) ?: run {
                log("Ответ USB-разрешения получен, но устройство уже отключилось.")
                return
            }
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (granted) {
                log("USB-разрешение ПОЛУЧЕНО.")
                inspectDevice(device)
            } else {
                log("USB-разрешение ОТКЛОНЕНО.")
            }
        }
    }

    private fun getUsbDevice(intent: Intent): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        buildUi()
        val filter = IntentFilter(actionUsbPermission)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(permissionReceiver, filter)
        }
        receiverRegistered = true
        log("Готово. Подключи выключенный TECNO через OTG.")
        log("Приложение только обнаруживает USB и читает дескрипторы. Передачи данных не выполняются.")
        handler.post(scanRunnable)
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }
        val title = TextView(this).apply {
            text = "MTK Preloader Detector 1.2"
            textSize = 21f
        }
        output = TextView(this).apply {
            textSize = 14f
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(output) }
        val rescan = Button(this).apply {
            text = "Проверить USB сейчас"
            setOnClickListener { scanOnce() }
        }
        root.addView(title)
        root.addView(rescan)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private val scanRunnable = object : Runnable {
        override fun run() {
            scanOnce()
            handler.postDelayed(this, 350)
        }
    }

    private fun scanOnce() {
        val devices = usbManager.deviceList.values
        val target = devices.firstOrNull { it.vendorId == 0x0E8D && it.productId == 0x2000 }
        if (target == null) {
            lastDeviceKey = null
            return
        }
        val key = "${target.deviceName}:${target.vendorId}:${target.productId}"
        if (key == lastDeviceKey) return
        lastDeviceKey = key
        log("Найден MTK Preloader!")
        log("USB path: ${target.deviceName}")
        log("VID: %04X  PID: %04X".format(target.vendorId, target.productId))
        if (usbManager.hasPermission(target)) {
            log("Разрешение уже есть.")
            inspectDevice(target)
        } else {
            log("Запрашиваю USB-разрешение…")
            val intent = Intent(actionUsbPermission).setPackage(packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val permissionIntent = PendingIntent.getBroadcast(this, 0, intent, flags)
            usbManager.requestPermission(target, permissionIntent)
        }
    }

    private fun inspectDevice(device: UsbDevice) {
        try {
            val connection = usbManager.openDevice(device)
            if (connection == null) {
                log("openDevice(): НЕ УДАЛОСЬ открыть устройство (null).")
                log("Возможно, Preloader отключился до открытия.")
                return
            }
            connection.use {
                log("openDevice(): УСПЕШНО.")
                log("USB interfaces: ${device.interfaceCount}")
                for (i in 0 until device.interfaceCount) {
                    val intf = device.getInterface(i)
                    log("Интерфейс $i: class=${intf.interfaceClass}, subclass=${intf.interfaceSubclass}, protocol=${intf.interfaceProtocol}")
                    log("  endpoints: ${intf.endpointCount}")
                    for (e in 0 until intf.endpointCount) {
                        val ep = intf.getEndpoint(e)
                        val direction = if (ep.direction == 0x80) "IN" else "OUT"
                        val type = when (ep.type) {
                            0 -> "control"
                            1 -> "isochronous"
                            2 -> "bulk"
                            3 -> "interrupt"
                            else -> "unknown"
                        }
                        log("  EP ${ep.endpointNumber}: $direction, $type, maxPacket=${ep.maxPacketSize}")
                    }
                }
                log("Готово: только чтение USB-дескрипторов. Команды устройству НЕ отправлялись.")
            }
            log("USB-соединение закрыто.")
        } catch (e: Exception) {
            log("Ошибка при чтении дескрипторов: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun log(message: String) {
        val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        output.append("[$time] $message\n")
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (receiverRegistered) unregisterReceiver(permissionReceiver)
        super.onDestroy()
    }
}
