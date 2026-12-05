package com.phoenix.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build

// Уведомление службы (шаг 4б этапа 1 версии 3.9.69: перенос из PhoenixVpn.kt без изменения поведения).

internal fun PhoenixVpnService.stopForegroundCompat() {
    // stopForeground(Int) — с API 24; на Android 6 NoSuchMethodError (это Error, catch (Exception) его не ловит)
    if (Build.VERSION.SDK_INT >= 24) stopForeground(android.app.Service.STOP_FOREGROUND_REMOVE)
    else @Suppress("DEPRECATION") stopForeground(true)
}

internal fun PhoenixVpnService.showForeground(title: String, text: String, tone: NotifyTone? = null) {
    lastNotifTitle = title
    lastNotifText = text
    val st = VpnState.status.value
    val t = tone ?: NotifyTone.of(st.phase == VpnPhase.CONNECTED, st.phase == VpnPhase.CONNECTING, text.let { if (st.note.isNotEmpty()) st.note else it }, st.sub)
    lastTone = t
    NotifChannels.ensure(this, PhoenixVpnService.CHANNEL_ID, tr("Phoenix: VPN и статус"), NotificationManager.IMPORTANCE_LOW)

    val open = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val stop = PendingIntent.getService(
        this, 1, Intent(this, PhoenixVpnService::class.java).setAction(PhoenixVpnService.ACTION_STOP).putExtra(PhoenixVpnService.EXTRA_FROM, DisconnectFrom.NOTIFICATION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    // «Сменить сервер» открывает приложение со списком серверов (выбор или «автоматически»)
    val switchIntent = PendingIntent.getActivity(
        this, 2, Intent(this, MainActivity::class.java).putExtra(SwitchRequest.EXTRA_SHOW, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val pinned = VpnState.pinned.value
    val smartIntent = PendingIntent.getService(
        this, 8, Intent(this, PhoenixVpnService::class.java).setAction(PhoenixVpnService.ACTION_FIX),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val unpinIntent = PendingIntent.getService(
        this, 6, Intent(this, PhoenixVpnService::class.java).setAction(PhoenixVpnService.ACTION_UNPIN),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    val notification = androidx.core.app.NotificationCompat.Builder(this, PhoenixVpnService.CHANNEL_ID)
        .setSmallIcon(when (t) { NotifyTone.GREEN -> R.drawable.ic_stat_ok; NotifyTone.YELLOW -> R.drawable.ic_stat_search; NotifyTone.RED -> R.drawable.ic_stat_error })
        .setContentTitle("Phoenix VPN · $title")
        .setContentText(text)
        .setColor(t.argb)
        .setColorized(true)
        .setContentIntent(open)
        .addAction(if (pinned) androidx.core.app.NotificationCompat.Action.Builder(0, tr("Открепить"), unpinIntent).build() else androidx.core.app.NotificationCompat.Action.Builder(0, tr("Сменить сервер"), switchIntent).build())
        .addAction(androidx.core.app.NotificationCompat.Action.Builder(0, tr("Не работает"), smartIntent).build())
        .addAction(androidx.core.app.NotificationCompat.Action.Builder(0, tr("Отключить"), stop).build())
        .setOngoing(true)
        .build()

    try {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(PhoenixVpnService.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(PhoenixVpnService.NOTIFICATION_ID, notification)
        }
    } catch (e: Exception) {
        // прошивка не дала сделать службу «передним планом» (запрет фонового запуска на Android 12+, ограничения Vivo/Xiaomi):
        // не роняем приложение — пишем причину; сам VPN-туннель от этого не зависит
        try { Storage(this).log("VPN: система не дала показать уведомление службы: ${e.javaClass.simpleName}: ${e.message}") } catch (_: Throwable) {}
    }
}
