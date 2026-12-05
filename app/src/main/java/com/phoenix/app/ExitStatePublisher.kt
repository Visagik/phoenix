package com.phoenix.app

import android.app.ActivityManager
import android.app.Application
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Кладёт в `ActivityManager.setProcessStateSummary` короткое описание состояния процесса ([ExitState]); система вернёт его в записи
 * ApplicationExitInfo, если процесс убьют. Вызывается только при изменении строки: смена фазы VPN (из StateFlow, без таймера)
 * и начало и конец тяжёлых операций ([OpTracker]). Android 11+; ниже — ничего не делает.
 */
object ExitStatePublisher {
    @Volatile private var last = ""
    /** Последний известный режим: читается из файла один раз, дальше его сообщает служба при каждом вызове (без чтения файла на каждом шаге). */
    @Volatile private var lastMode: Mode? = null

    fun start(app: Application) {
        if (Build.VERSION.SDK_INT < 30) return
        OpTracker.onChange = { update(app) }
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try { VpnState.status.map { it.phase }.distinctUntilChanged().collect { update(app) } } catch (_: Throwable) { }
        }
    }

    fun update(ctx: android.content.Context, mode: Mode? = null) {
        val app = ctx.applicationContext
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val st = VpnState.status.value
            val bytes = ExitState.encode(
                vpn = AppSettings(app).vpnWanted, phase = st.phase.name, op = OpTracker.current(),
                net = NetInfo.kind(app).name.lowercase(), mode = if ((mode ?: lastMode ?: Mode.read(app.filesDir)).also { lastMode = it } == Mode.WHITELIST) "W" else "B", phone = PhoneState.flags(app),
            )
            val s = String(bytes, Charsets.US_ASCII)
            if (s == last) return
            last = s
            app.getSystemService(ActivityManager::class.java)?.setProcessStateSummary(bytes)
        } catch (_: Throwable) { }
    }
}
