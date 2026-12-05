package com.phoenix.app

import android.content.Context
import android.os.PowerManager

/** Состояние телефона из дешёвых вызовов (без подписок и таймеров): экран, doze, энергосбережение, батарея. */
object PhoneState {
    /** s — экран выключен, d — doze, p — энергосбережение; пусто — обычный случай. */
    fun flags(context: Context): String = try {
        val pm = context.getSystemService(PowerManager::class.java) ?: return ""
        buildString {
            if (!pm.isInteractive) append('s')
            if (pm.isDeviceIdleMode) append('d')
            if (pm.isPowerSaveMode) append('p')
        }
    } catch (_: Throwable) { "" }

    /** Хвост для строки журнала: ` · экран выкл., doze, энергосбережение, батарея 23 %, не заряжается`. Обычный случай (экран вкл., без doze и экономии) — пусто, если батарея в порядке. */
    fun tail(context: Context): String {
        val parts = ArrayList<String>()
        ExitState.phoneText(flags(context))?.let { parts += it }
        val pct = PowerInfo.percent(context)
        val charging = PowerInfo.charging(context)
        if (parts.isNotEmpty() || pct <= 20) parts += "батарея $pct %" + if (charging) ", заряжается" else ", не заряжается"
        return if (parts.isEmpty()) "" else " · " + parts.joinToString(", ")
    }
}
