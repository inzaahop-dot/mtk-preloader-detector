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
import android.view.Gravity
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
    private val actionUsbPermission = "com.example.mtkpreloaderdetector.USB_PERMISSION"

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != actionUsbPermission) return
            val device = getUsbDevice(intent)
            if (device == null) {
                log("Ответ на USB-разрешение получен, но устройство уже исчезло.")
                return
            }
            if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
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
        log("Готово. Подключи TECNO через OTG.")
        log("Режим: только USB-дескрипторы; USB-команды и передачи не выполняются.")
        handler.post(scanRunnable)
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 22, 22, 22)
        }
        val title = TextView(this).apply {
            text = "MTK Preloader Detector 1.3"
            textSize = 21f
        }
        output = TextView(this).apply {
            textSize = 14f
            setTextIsSelectable(true)
        }
        val button = Button(this).apply {
            text = "Проверить USB сейчас"
            setOnClickListener { scanOnce() }
        }
        val scroll = ScrollView(this).apply { addView(output) }
        root.addView(title)
        root.addView(button)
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
        val device = usbManager.deviceList.values.firstOrNull {
            it.vendorId == 0x0E8D && it.productId == 0x2000
        }
        if (device == null) {
            lastDeviceKey = null
            return
        }
        val key = "${device.deviceName}:${device.vendorId}:${device.productId}"
        if (key == lastDeviceKey) return
        lastDeviceKey = key
        log("Найден MTK Preloader.")
        log("USB path: ${device.deviceName}")
        log("VID=%04X PID=%04X".format(device.vendorId, device.productId))
        if (usbManager.hasPermission(device)) {
            log("USB-разрешение уже есть.")
            inspectDevice(device)
        } else {
            log("Запрашиваю USB-разрешение…")
            val intent = Intent(actionUsbPermission).setPackage(packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            usbManager.requestPermission(device, PendingIntent.getBroadcast(this, 0, intent, flags))
        }
    }

    private fun inspectDevice(device: UsbDevice) {
        var connection: android.hardware.usb.UsbDeviceConnection? = null
        try {
            connection = usbManager.openDevice(device)
            if (connection == null) {
                log("openDevice(): NULL — устройство могло отключиться.")
                return
            }
            log("openDevice(): УСПЕШНО.")
            log("Device descriptor fields:")
            log("  deviceClass=${device.deviceClass}, deviceSubclass=${device.deviceSubclass}, deviceProtocol=${device.deviceProtocol}")
            log("  manufacturerName=${safe { device.manufacturerName }}")
            log("  productName=${safe { device.productName }}")
            log("  deviceVersion=${device.version}")
            log("  interfaceCount=${device.interfaceCount}")

            // Android's public getRawDescriptors() returns the raw device descriptor.
            // No controlTransfer(), bulkTransfer(), or endpoint I/O is performed.
            val raw = connection.rawDescriptors
            if (raw != null && raw.isNotEmpty()) {
                log("Raw device descriptor (${raw.size} bytes):")
                log(hexDump(raw))
                if (raw.size >= 18) {
                    val bLength = raw[0].toInt() and 0xff
                    val bDescriptorType = raw[1].toInt() and 0xff
                    val bcdUsb = u16(raw, 2)
                    val bMaxPacket0 = raw[7].toInt() and 0xff
                    log("Parsed: bLength=$bLength, descriptorType=0x%02X, bcdUSB=0x%04X, EP0maxPacket=$bMaxPacket0".format(bDescriptorType, bcdUsb))
                }
            } else {
                log("Raw device descriptor недоступен/пуст.")
            }

            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                log("Interface $i: id=${intf.id}, alt=${intf.alternateSetting}, class=${intf.interfaceClass}, subclass=${intf.interfaceSubclass}, protocol=${intf.interfaceProtocol}, endpoints=${intf.endpointCount}")
                for (e in 0 until intf.endpointCount) {
                    val ep = intf.getEndpoint(e)
                    val dir = if (ep.direction == 0x80) "IN" else "OUT"
                    val type = when (ep.type) {
                        0 -> "control"
                        1 -> "isochronous"
                        2 -> "bulk"
                        3 -> "interrupt"
                        else -> "unknown"
                    }
                    log("  EP${ep.endpointNumber} $dir $type maxPacket=${ep.maxPacketSize} interval=${ep.interval}")
                }
            }
            log("Завершено. Только чтение доступных дескрипторов; никаких USB-передач не было.")
        } catch (e: Exception) {
            log("Ошибка: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            try {
                connection?.close()
                if (connection != null) log("USB-соединение закрыто.")
            } catch (_: Exception) { }
        }
    }

    private fun safe(block: () -> String?): String {
        return try { block() ?: "(не предоставлено)" } catch (_: Exception) { "(недоступно)" }
    }

    private fun u16(b: ByteArray, p: Int): Int =
        (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8)

    private fun hexDump(bytes: ByteArray): String {
        return bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xff) }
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
