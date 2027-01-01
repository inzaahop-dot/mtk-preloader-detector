package com.example.mtkpreloaderdetector

import android.app.Activity
import android.content.Context
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var usbManager: UsbManager
    private lateinit var logView: TextView
    private val handler = Handler(Looper.getMainLooper())

    private var activeKey: String? = null
    private var connectedAt = 0L
    private var lastSeenAt = 0L
    private var totalConnections = 0
    private var totalConnectedMs = 0L
    private var longestConnectionMs = 0L
    private var running = false

    private val pollIntervalMs = 100L
    private val targetVid = 0x0E8D
    private val targetPid = 0x2000

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        buildUi()
        appendLog("MTK Preloader Detector 1.4 готов.")
        appendLog("Наблюдение за VID=0E8D PID=2000 с интервалом 100 мс.")
        appendLog("Только проверка списка USB-устройств: без открытия устройства, разрешений и передачи данных.")
        startMonitoring()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 20, 20, 20)
        }
        val title = TextView(this).apply {
            text = "MTK Preloader Detector 1.4"
            textSize = 21f
        }
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val start = Button(this).apply {
            text = "Старт"
            setOnClickListener { startMonitoring() }
        }
        val stop = Button(this).apply {
            text = "Стоп"
            setOnClickListener { stopMonitoring() }
        }
        val clear = Button(this).apply {
            text = "Очистить"
            setOnClickListener { logView.text = "" }
        }
        controls.addView(start, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(stop, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(clear, LinearLayout.LayoutParams(0, -2, 1f))
        logView = TextView(this).apply {
            textSize = 14f
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(logView) }
        root.addView(title)
        root.addView(controls)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            pollUsb()
            handler.postDelayed(this, pollIntervalMs)
        }
    }

    private fun startMonitoring() {
        if (running) return
        running = true
        appendLog("Мониторинг запущен.")
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
    }

    private fun stopMonitoring() {
        if (!running) return
        running = false
        handler.removeCallbacks(pollRunnable)
        finishActiveConnection("Мониторинг остановлен пользователем.")
        appendSummary()
    }

    private fun pollUsb() {
        val now = SystemClock.elapsedRealtime()
        val device = try {
            usbManager.deviceList.values.firstOrNull {
                it.vendorId == targetVid && it.productId == targetPid
            }
        } catch (e: Exception) {
            appendLog("Ошибка чтения USB-списка: \${e.javaClass.simpleName}: \${e.message}")
            return
        }

        if (device == null) {
            if (activeKey != null) {
                val duration = (lastSeenAt - connectedAt).coerceAtLeast(0L)
                totalConnectedMs += duration
                if (duration > longestConnectionMs) longestConnectionMs = duration
                appendLog("PRELOADER исчез. Последнее наблюдение: \${formatMs(duration)}.")
                activeKey = null
                connectedAt = 0L
                lastSeenAt = 0L
                appendSummary()
            }
            return
        }

        val key = "\${device.deviceName}:\${device.vendorId}:\${device.productId}"
        if (activeKey == null || activeKey != key) {
            if (activeKey != null) finishActiveConnection("USB path изменился.")
            activeKey = key
            connectedAt = now
            lastSeenAt = now
            totalConnections++
            appendLog("PRELOADER ОБНАРУЖЕН (#$totalConnections).")
            appendLog("Path=\${device.deviceName}, VID=%04X PID=%04X".format(device.vendorId, device.productId))
        } else {
            lastSeenAt = now
        }
    }

    private fun finishActiveConnection(reason: String) {
        val key = activeKey ?: return
        val duration = (lastSeenAt - connectedAt).coerceAtLeast(0L)
        totalConnectedMs += duration
        if (duration > longestConnectionMs) longestConnectionMs = duration
        appendLog("$reason Последний path=$key; длительность наблюдения=\${formatMs(duration)}.")
        activeKey = null
        connectedAt = 0L
        lastSeenAt = 0L
    }

    private fun appendSummary() {
        appendLog("Сводка: подключений=$totalConnections, суммарно=\${formatMs(totalConnectedMs)}, максимум=\${formatMs(longestConnectionMs)}.")
    }

    private fun formatMs(ms: Long): String = String.format(Locale.US, "%.2f с", ms / 1000.0)

    private fun appendLog(message: String) {
        val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        logView.append("[$stamp] $message\n")
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
