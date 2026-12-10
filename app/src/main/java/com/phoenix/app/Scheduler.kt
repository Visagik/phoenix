package com.phoenix.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Запуск сбора. Три независимых «страховки», потому что Android/MIUI может отложить любую из них:
 *  1) точный будильник на выбранное время (AlarmManager, работает и в Doze) -> срочная задача WorkManager;
 *  2) периодическая задача WorkManager (запасная);
 *  3) догон: при старте процесса / после загрузки телефона, если сегодняшнего файла нет, а время уже прошло.
 * Дубли безопасны: воркер пропускает запуск, если сегодняшний файл уже есть.
 */
object Scheduler {
    const val NIGHTLY = "phoenix_nightly"
    private const val RUN = "phoenix_run"
    const val KEY_TRIGGER = "trigger"

    private fun constraints(onlyCharging: Boolean, wifiOnly: Boolean = false) = Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(onlyCharging)
        .build()

    /** Всё запланировать и догнать пропущенное. Вызывается при каждом старте процесса. */
    fun ensureScheduled(context: Context) {
        scheduleNightly(context, replace = false)
        AlarmScheduler.arm(context)
        // обновления проверяются и в Lite (с 3.9.69 в одном выпуске с full); цели в Lite отключены, оставшиеся задачи снимаем
        if (LiteProfile.ON) TargetsWorker.cancelAll(context) else TargetsWorker.schedulePeriodic(context)
        UpdateChecker.schedule(context)
        catchUpIfNeeded(context, trigger = "catch-up")
    }

    /** Применить новое время / ограничения немедленно. */
    fun reschedule(context: Context) {
        scheduleNightly(context, replace = true)
        AlarmScheduler.arm(context)
    }

    /** Запасная периодическая задача. */
    fun scheduleNightly(context: Context, replace: Boolean) {
        val s = AppSettings(context)
        val interval = s.scheduleKind == ScheduleKind.INTERVAL
        val delayMs = if (interval) {
            val now = System.currentTimeMillis()
            (Schedule.nextIntervalAt(s.lastSuccessAt, now, s.intervalHours) - now).coerceAtLeast(0L)
        } else {
            Duration.between(LocalDateTime.now(), Schedule.nextRun(LocalDateTime.now(), s.runHour, s.runMinute)).toMillis()
        }
        val periodHours = if (interval) s.intervalHours.toLong() else 24L

        val request = PeriodicWorkRequestBuilder<PhoenixWorker>(periodHours, TimeUnit.HOURS)
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(constraints(s.onlyCharging, s.wifiOnly))
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
            .build()

        val policy = if (replace) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(NIGHTLY, policy, request)
    }

    /** Если сегодняшнего сбора нет, а время давно прошло — запустить сейчас (при первой возможности). */
    fun catchUpIfNeeded(context: Context, trigger: String) {
        val s = AppSettings(context)
        // первый запуск: пока человек проходит обучение, сбор сам не начинается (на последней карточке сбор запускает кнопка «Собрать»)
        if (s.onboardingSeen == 0 && !Mode.entries.any { try { Storage(context, it).latestEnriched() != null } catch (_: Throwable) { false } }) return
        val need = if (s.scheduleKind == ScheduleKind.INTERVAL) {
            Schedule.intervalCatchUp(s.lastSuccessAt, s.lastAttemptAt, System.currentTimeMillis(), s.intervalHours)
        } else {
            Schedule.catchUpNeeded(
                now = LocalDateTime.now(),
                hour = s.runHour,
                minute = s.runMinute,
                doneToday = Storage.allDoneToday(context),
                lastAttemptMillis = s.lastAttemptAt,
                nowMillis = System.currentTimeMillis(),
            )
        }
        if (need) enqueue(context, trigger)
    }

    /** Разовый запуск. Срочная задача — не откладывается Doze, как обычная. */
    fun enqueue(context: Context, trigger: String) {
        val s = AppSettings(context)
        val manual = trigger == "manual"
        val delaySec = ColdStart.catchUpDelaySec(trigger, s.lastSuccessAt)
        val nowMs = System.currentTimeMillis()
        if (WifiOnlyPolicy.relaxed(s.wifiOnly, manual, s.lastSuccessAt, nowMs)) {
            try { Storage(context).log("Сбор: Wi-Fi не было больше ${WifiOnlyPolicy.STALE_DAYS} суток → собираю в любой сети") } catch (_: Throwable) { }
        }
        val builder = OneTimeWorkRequestBuilder<PhoenixWorker>()
            .setConstraints(constraints(onlyCharging = s.onlyCharging && !manual, wifiOnly = WifiOnlyPolicy.effective(s.wifiOnly, manual, s.lastSuccessAt, nowMs)))
            .setInputData(workDataOf(KEY_TRIGGER to trigger))
        // срочная задача не может быть отложенной: при первом запуске выбираем отсрочку, чтобы дать экрану прогрузиться
        val request = if (delaySec > 0) builder.setInitialDelay(delaySec, TimeUnit.SECONDS).build()
        else builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build()
        // «Собрать сейчас» не должно молча теряться из-за того, что в очереди уже висит отложенная автоматическая задача
        // (например, отсрочка первого запуска или «только на зарядке») — ручной запрос подменяет её собой.
        val policy = if (manual) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        WorkManager.getInstance(context).enqueueUniqueWork(RUN, policy, request)
    }

    /** «Собрать сейчас» из интерфейса. */
    fun runNow(context: Context) = enqueue(context, "manual")

    /** Внеочередной сбор белых: в режиме белых не осталось рабочих серверов (шаг 38, п. 7). */
    const val WHITE_EMPTY = "white-empty"

    /**
     * Первая карточка обучения показана (шаг 38, п. 1): отмечаем время для метрики ONBOARD и запускаем сбор в фоне, не дожидаясь карточки «Первые серверы».
     * Проверка серверов идёт сразу после скачивания (перепроверка текущего режима, затем второго); разрешение VPN для неё не нужно.
     */
    fun startFirstRun(context: Context) {
        val s = AppSettings(context)
        if (s.onboardStartedAt != 0L) return
        s.onboardStartedAt = System.currentTimeMillis()
        if (RunState.running.value || RecheckState.running.value) return
        try { Storage(context).log("ONBOARD: первая карточка — запускаю сбор в фоне") } catch (_: Throwable) { }
        enqueue(context, "manual")
    }
}

/** Будильник на выбранное время. */
object AlarmScheduler {
    private const val REQUEST_CODE = 1

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, AlarmReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    /**
     * Ставит (или переставляет) будильник: на выбранное время дня или, в режиме «раз в несколько часов», на срок после
     * последнего удачного сбора. [fromNow] — сбор только что запущен и ещё не завершён: считаем срок от текущего момента.
     */
    /** Повторный будильник через [delayMs]: после пропуска без сети или неудачного сбора (иначе следующий срок — через полный интервал). */
    fun armRetry(context: Context, delayMs: Long) {
        val s = AppSettings(context)
        val millis = System.currentTimeMillis() + delayMs
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = pendingIntent(context)
        try {
            if (canScheduleExact(context)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
        }
        s.alarmAt = millis
    }

    fun arm(context: Context, fromNow: Boolean = false) {
        val s = AppSettings(context)
        val millis = if (s.scheduleKind == ScheduleKind.INTERVAL) {
            val now = System.currentTimeMillis()
            Schedule.nextIntervalAt(if (fromNow) now else s.lastSuccessAt, now, s.intervalHours)
        } else {
            Schedule.nextRun(LocalDateTime.now(), s.runHour, s.runMinute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = pendingIntent(context)

        var exact = canScheduleExact(context)
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
        } catch (_: SecurityException) {
            // разрешение на точные будильники отозвали между проверкой и вызовом
            exact = false
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, millis, pi)
        }
        s.alarmAt = millis
        s.alarmExact = exact
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Scheduler.enqueue(context, "alarm")
        AlarmScheduler.arm(context, fromNow = true) // следующий срок; после удачного сбора будильник уточнится
    }
}

/** После перезагрузки телефона и обновления приложения будильники сбрасываются — ставим заново и догоняем. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Scheduler.scheduleNightly(context, replace = false)
        AlarmScheduler.arm(context)
        Scheduler.catchUpIfNeeded(context, trigger = "boot")
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            // выбор сервера для автоподключения идёт в отдельном потоке и может не успеть до того, как система
            // понизит приоритет процесса сразу после выхода из onReceive — просим систему подождать до его конца.
            val pending = goAsync()
            PhoenixVpnService.autoStart(context, "загрузка телефона") { pending.finish() }
        }
    }
}

class PhoenixWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val trigger = inputData.getString(Scheduler.KEY_TRIGGER) ?: "worker"
        val ctx = applicationContext
        val settings = AppSettings(ctx)
        val manual = trigger == "manual"
        val forced = manual || trigger == Scheduler.WHITE_EMPTY // внеочередной сбор белых идёт мимо «сегодня уже собрано»
        if (!manual && NetInfo.kind(ctx) == NetInfo.Kind.NONE) {
            // без сети сбор всё равно закончится «ни один источник не ответил» и потратит попытку (в логе — пачки таких сборов)
            Storage(ctx).log("SKIP: нет сети — сбор отложен [$trigger]")
            if (Schedule.needsRetry(settings.scheduleKind == ScheduleKind.INTERVAL, settings.lastSuccessAt, System.currentTimeMillis(), settings.intervalHours, Storage.allDoneToday(ctx))) {
                // будильник уже переставлен на полный интервал вперёд — без этого сбор ждал бы следующего срока или запуска приложения
                AlarmScheduler.armRetry(ctx, Schedule.retryDelayMs(noNetwork = true))
                Storage(ctx).log("SCHED: сети нет — следующая попытка через ${Schedule.NO_NETWORK_RETRY_MS / 60_000} мин или сразу при появлении сети")
            }
            return if (runAttemptCount >= 4) Result.success() else Result.retry()
        }
        GeoIp.source = { ctx.assets.open("geoip4.bin") }

        val interval = settings.scheduleKind == ScheduleKind.INTERVAL
        // Будильник, периодическая задача и догон могут сработать подряд — один сбор на срок.
        if (!forced) {
            if (interval && !Schedule.intervalDue(settings.lastSuccessAt, System.currentTimeMillis(), settings.intervalHours)) {
                Storage(ctx).log("SKIP: срок ещё не вышел (раз в ${settings.intervalHours} ч) [$trigger]")
                return Result.success()
            }
            if (!interval && Storage.allDoneToday(ctx)) {
                Storage(ctx).log("SKIP: сегодняшние файлы уже есть [$trigger]")
                return Result.success()
            }
        }

        // Шаг 38: источники скачиваются для обоих режимов, текущий первым (ручной и ночной сбор). Режим на первом запуске неизвестен:
        // сначала быстрое определение (прямой замер, ≤ 25 с), и пока оно не дало ответа, качаются оба режима — порядок решает только то, какой первым.
        RunState.fetched.value = 0
        RunState.failure.value = ""
        try { kotlinx.coroutines.withTimeoutOrNull(25_000L) { ModeFirst.ensure(ctx) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Throwable) { }
        val enabled = Storage.enabledModes(ctx)
        val wanted = CollectPlan.modes(Storage(ctx).mode, LiteProfile.ON)
        val modes = when {
            trigger == Scheduler.WHITE_EMPTY -> listOf(Mode.WHITELIST) // «в белых нет рабочих серверов»: внеочередной сбор белых
            manual -> wanted
            interval -> wanted
            else -> wanted.filter { !Storage(ctx, it).hasEnrichedToday() }
        }

        settings.recordAttempt(trigger)
        val summaries = ArrayList<String>()
        var allOk = true
        var anySkipped = false
        for (m in modes) {
            // режим, собранный недавно (повтор после неудачи другого режима; ручной сбор одного режима), не качаем заново: иначе ручной сбор
            // не сдвигал срок, и будильник через минуты повторял оба режима (журнал 19.11 11:28 → 11:37, находка №8)
            val recentMs = if (interval && runAttemptCount == 0) settings.intervalHours * 3_600_000L * 3 / 4 else 30 * 60_000L
            val age = Storage(ctx, m).latestClean()?.let { System.currentTimeMillis() - it.lastModified() }
            if (!forced && age != null && age in 0 until recentMs) {
                Storage(ctx).log("SCHED: режим «${m.title}» собран ${age / 60_000} мин назад — пропускаю")
                continue
            }
            val outcome = Collector(ctx, mode = m).run(trigger)
            allOk = allOk && outcome.ok
            anySkipped = anySkipped || outcome.skipped
            summaries += if (modes.size > 1) "${m.title}: ${outcome.summary}" else outcome.summary
        }
        settings.recordResult(summaries.joinToString("; "))
        if (!allOk) RunState.failure.value = OnboardCollect.reason(summaries.firstOrNull { it.isNotBlank() }.orEmpty().ifBlank { "не удалось" })
        AutoBackup.runIfDue(ctx)
        // Сбор не запускался, потому что уже шёл другой (другая уникальная задача заняла тот же замок): это не успех и
        // не неудача этой задачи — тот, другой прогон сам обновит срок, будильник и перепроверку, когда закончит.
        if (anySkipped) return Result.success()
        if (!allOk) {
            AlarmScheduler.armRetry(ctx, Schedule.retryDelayMs(noNetwork = false))
            Storage(ctx).log("SCHED: сбор не удался — повторю через ${Schedule.INTERVAL_RETRY_MS / 60_000} мин")
        }
        if (allOk && modes.containsAll(enabled)) {
            settings.lastSuccessAt = System.currentTimeMillis()
            AlarmScheduler.arm(ctx) // следующий срок считается от этого сбора
        }

        // Свежие данные — повод перепроверить серверы целей (если они есть).
        // Сначала полная перепроверка конфигов (она же проверяет сервисы, список обхода и ставит приоритеты, а в конце сама запускает
        // перепроверку целей); если перепроверка не стартовала (выключена или была недавно) — только цели.
        if (allOk) {
            // кнопка «Собрать» — ручной запуск: перепроверка серверов не ждёт зарядки и не отступает из-за скачков сети, иначе сразу шёл поиск целей по старым серверам
            // Н4: ручное действие сильнее настройки «Сам перепроверять» и паузы между перепроверками — не идёт только если перепроверка уже выполняется
            val started = when (RecheckGate.afterCollect(manual, RecheckState.running.value, settings.autoRecheck)) {
                RecheckGate.After.MANUAL_RECHECK -> {
                    val m = Storage(ctx).mode
                    Recheck.enqueue(ctx, m, withForeign = false, reason = Recheck.MANUAL) // режимы не смешиваются (RecheckScope); второй режим проверит сама перепроверка следом
                    true
                }
                RecheckGate.After.AUTO_IF_DUE -> Recheck.enqueueIfDue(ctx, Storage(ctx).mode)
                RecheckGate.After.TARGETS_ONLY -> false
            }
            if (!started) {
                if (manual && !LiteProfile.ON) Storage(ctx).log("SCHED: перепроверка уже идёт — ищу только серверы для целей")
                if (!LiteProfile.ON) { if (manual) TargetsWorker.enqueue(ctx) else TargetsWorker.enqueueAfterRefresh(ctx) }
            }
        }
        return if (allOk || runAttemptCount >= 2) Result.success() else Result.retry()
    }

    /** Нужно для срочных задач на Android 10–11 (на 12+ не показывается). */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        NotifChannels.ensure(applicationContext, CHANNEL_ID, tr("Phoenix: сбор источников"), NotificationManager.IMPORTANCE_LOW)
        val notification = androidx.core.app.NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Phoenix")
            .setContentText("Collecting configs…")
            .setOngoing(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        private const val CHANNEL_ID = "phoenix_run"
        private const val NOTIFICATION_ID = 4711
    }
}
