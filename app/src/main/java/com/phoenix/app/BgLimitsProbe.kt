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

    /** Запомнить состояние при записи `ENV` (чтобы потом писать только изменения). */
    fun remember(s: BgLimits.State) { last = s }

    /** Сравнить с прошлым и записать по строке на изменение: `ENV: группа ожидания frequent → rare`. */
    fun check(ctx: Context, storage: Storage, alwaysOn: Int = -1) {
        try {
            val now = read(ctx, alwaysOn)
            val old = last
            BgLimits.changes(old, now).forEach { storage.log("ENV: $it") }
            last = if (old == null) now else BgLimits.State(
                if (now.bucket >= 0) now.bucket else old.bucket, if (now.restricted >= 0) now.restricted else old.restricted,
                if (now.ignoringBattery >= 0) now.ignoringBattery else old.ignoringBattery, if (now.alwaysOn >= 0) now.alwaysOn else old.alwaysOn,
            )
        } catch (_: Throwable) { }
    }
}
