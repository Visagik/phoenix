package com.phoenix.app

import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.PowerManager

/** Чтение ограничений фона дешёвыми вызовами (без прав, без таймеров) и запись изменений в журнал. Вызывается из уже идущих событий. */
object BgLimitsProbe {
    @Volatile private var last: BgLimits.State? = null

    /** [alwaysOn] — только из службы (`VpnService.isAlwaysOn`); иначе −1 и поле не сравнивается. */
    fun read(ctx: Context, alwaysOn: Int = -1): BgLimits.State {
        var bucket = -1; var restricted = -1; var ignoring = -1
        if (Build.VERSION.SDK_INT >= 28) {
            try { bucket = ctx.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket ?: -1 } catch (_: Throwable) { }
            try { restricted = if (ctx.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true) 1 else 0 } catch (_: Throwable) { }
        }
        try { ignoring = if (ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true) 1 else 0 } catch (_: Throwable) { }
        return BgLimits.State(bucket, restricted, ignoring, alwaysOn)
    }

    /** Шаг 43, п. 1: исключение было и пропало — одно уведомление в сутки (нажатие открывает запрос исключения). */
    private fun batteryExemptionCheck(ctx: Context, storage: Storage, now: BgLimits.State) {
        val st = AppSettings(ctx)
        val ever = BatteryNotice.everHad(st.batteryExemptEver, now.ignoringBattery)
        if (ever != st.batteryExemptEver) st.batteryExemptEver = ever
        val t = System.currentTimeMillis()
        if (!BatteryNotice.shouldNotify(ever, now.ignoringBattery, st.batteryNoticeAt, t)) return
        st.batteryNoticeAt = t
        storage.log("ENV: исключение из оптимизации батареи пропало (Android вернул ограничение) — показываю уведомление")
        try {
            NotifChannels.ensure(ctx, "phoenix_battery", tr("Phoenix: батарея"), android.app.NotificationManager.IMPORTANCE_DEFAULT)
            val open = android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(android.net.Uri.parse("package:${ctx.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = android.app.PendingIntent.getActivity(ctx, 4715, open, android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
            val n = androidx.core.app.NotificationCompat.Builder(ctx, "phoenix_battery")
                .setSmallIcon(R.drawable.ic_stat_search)
                .setContentTitle("Phoenix")
                .setContentText(tr("Android снова ограничивает Phoenix в фоне — связь может пропадать. Нажмите, чтобы снять ограничение"))
                .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(tr("Android снова ограничивает Phoenix в фоне — связь может пропадать. Нажмите, чтобы снять ограничение")))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            ctx.getSystemService(android.app.NotificationManager::class.java)?.notify(4715, n)
        } catch (_: Throwable) { }
    }

    /** Запомнить состояние при записи `ENV` (чтобы потом писать только изменения). */
    fun remember(s: BgLimits.State) { last = s }

    /** Сравнить с прошлым и записать по строке на изменение: `ENV: группа ожидания frequent → rare`. */
    fun check(ctx: Context, storage: Storage, alwaysOn: Int = -1) {
        try {
            val now = read(ctx, alwaysOn)
            val old = last
            BgLimits.changes(old, now).forEach { storage.log("ENV: $it") }
            batteryExemptionCheck(ctx, storage, now)
            last = if (old == null) now else BgLimits.State(
                if (now.bucket >= 0) now.bucket else old.bucket, if (now.restricted >= 0) now.restricted else old.restricted,
                if (now.ignoringBattery >= 0) now.ignoringBattery else old.ignoringBattery, if (now.alwaysOn >= 0) now.alwaysOn else old.alwaysOn,
            )
        } catch (_: Throwable) { }
    }
}
