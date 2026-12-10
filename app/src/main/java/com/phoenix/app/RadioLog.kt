package com.phoenix.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * Учёт собственных запросов приложения и почасовые строки журнала RADIO: и BATT: (шаг 40, п. 10). Все счётчики — в одном месте:
 * места, которые ходят в сеть, вызывают [add]; раз в час [tick] (из цикла проверки связи) пишет итог и обнуляет счётчик.
 * Строк в час — не больше двух (RADIO, BATT); SCREEN: пишется при каждом выключении и включении экрана отдельно.
 */
object RadioLog {
    private val counter = RadioCounter()
    @Volatile private var app: Context? = null
    @Volatile private var lastTickAt = 0L
    @Volatile private var lastUid = -1L

    fun init(context: Context) { app = context.applicationContext; RadioHook.sink = { k, b, r -> add(k, b, r) } }

    private fun mobileNow(): Boolean = try { app?.let { NetInfo.kind(it) == NetInfo.Kind.MOBILE } ?: false } catch (_: Throwable) { false }

    /** Свой запрос (или несколько): [bytes] — сколько байт пришло и ушло, если известно. */
    fun add(kind: RadioCounter.Kind, bytes: Long = 0L, requests: Int = 1) {
        try { counter.add(kind, mobileNow(), bytes, requests) } catch (_: Throwable) { }
    }

    private fun uidBytes(): Long {
        val uid = android.os.Process.myUid()
        val rx = android.net.TrafficStats.getUidRxBytes(uid); val tx = android.net.TrafficStats.getUidTxBytes(uid)
        return if (rx < 0 || tx < 0) -1L else rx + tx
    }

    /** Заряд, зарядка и температура из ACTION_BATTERY_CHANGED (разрешений не нужно). */
    fun battery(context: Context): Triple<Int, Boolean, Int> = try {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val l = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val sc = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val st = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        Triple(if (l < 0 || sc <= 0) -1 else l * 100 / sc, st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL, i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0)
    } catch (_: Throwable) { Triple(-1, false, 0) }

    /** Вызывается из цикла проверки связи: копит время экрана и зарядки, раз в час пишет RADIO: и BATT:. */
    fun tick(context: Context, storage: Storage, screenOn: Boolean) {
        val now = System.currentTimeMillis()
        val (pct, charging, temp) = battery(context)
        val dt = if (lastTickAt == 0L) 0L else now - lastTickAt
        lastTickAt = now
        counter.addTime(screenOn, charging, dt)
        if (!counter.due(now)) return
        val s = counter.takeAndReset(now)
        val total = uidBytes()
        val tunnelMb = if (total >= 0 && lastUid >= 0) (total - lastUid).coerceAtLeast(0L) / 1048576.0 else null
        if (total >= 0) lastUid = total
        storage.log("RADIO: " + RadioCounter.line(s, tunnelMb, null))
        if (pct >= 0) storage.log("BATT: " + RadioCounter.battLine(pct, charging, temp))
    }

    /** Строка SCREEN: на выключении и включении экрана. */
    fun screen(context: Context, storage: Storage, on: Boolean) {
        val (pct, charging, _) = battery(context)
        val net = try { when (NetInfo.kind(context)) { NetInfo.Kind.MOBILE -> "мобильная"; NetInfo.Kind.WIFI -> "Wi-Fi"; else -> "нет сети" } } catch (_: Throwable) { "?" }
        storage.log("SCREEN: экран ${if (on) "включён" else "выключен"}, заряд ${if (pct >= 0) "$pct %" else "?"}${if (charging) " (заряжается)" else ""}, сеть $net")
    }
}
