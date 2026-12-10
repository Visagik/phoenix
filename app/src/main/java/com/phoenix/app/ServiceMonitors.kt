package com.phoenix.app

import android.net.ConnectivityManager
import android.os.PowerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Наблюдатели службы (шаг 2 этапа 1 версии 3.9.69: перенос из PhoenixVpn.kt без изменения поведения).
// Порядок запуска и тексты журнала прежние.

// 1) Проверка живости туннеля.
internal fun PhoenixVpnService.launchHealthMonitor(): Job = scope.launch {
    var calm = 0
    val pauseLimiter = PauseVerdict.Limiter()
    val pauseTally = pauseTallyHolder
    while (true) {
        // необработанное исключение внутри тела цикла убивает именно эту корутину насовсем (SupervisorJob
        // только логирует и не перезапускает её) — тогда проверка связи не работает до переподключения,
        // хотя журнал пишет «и продолжаем». Ловим здесь, чтобы один сбой не останавливал цикл навсегда.
        try {
            val pm = getSystemService(PowerManager::class.java)
            val screenOn = pm == null || pm.isInteractive
            val plannedMs = HealthPace.nextDelay(screenOn, if (outage.active) maxOf(failures, 1) else failures, calm, hot = PowerInfo.hot(this@launchHealthMonitor), lowBattery = PowerInfo.lowBattery(this@launchHealthMonitor), mobile = NetInfo.kind(this@launchHealthMonitor) == NetInfo.Kind.MOBILE, noNetwork = netPause.active)
            val e0 = android.os.SystemClock.elapsedRealtime(); val u0 = android.os.SystemClock.uptimeMillis()
            delay(plannedMs)
            try {
                val de = android.os.SystemClock.elapsedRealtime() - e0; val du = android.os.SystemClock.uptimeMillis() - u0
                if (PauseVerdict.lateMs(plannedMs, de) > PauseVerdict.MIN_LATE_MS) {
                    val sleep = PauseVerdict.sleepMs(de, du)
                    val screenEnd = pm == null || pm.isInteractive
                    when (PauseVerdict.action(PauseVerdict.kind(PauseVerdict.lateMs(plannedMs, de), sleep), screenOn, screenEnd)) {
                        PauseVerdict.Action.TALLY -> { pauseTally.add(sleep); DayStats.onSleep(sleep) } // ночной сон — норма: копим, пишем одной строкой позже
                        PauseVerdict.Action.WRITE -> {
                            val skipped = pauseLimiter.take(e0 + de)
                            if (skipped != null) {
                                PauseVerdict.text(plannedMs, de, du, screenEnd, pm?.isDeviceIdleMode == true, pm?.isPowerSaveMode == true, skipped, pauseTally.takeTail())?.let { storage.log("PAUSE: $it") }
                            }
                        }
                        else -> {}
                    }
                }
            } catch (_: Throwable) { }
            try { RadioLog.tick(this@launchHealthMonitor, storage, screenOn) } catch (_: Throwable) {}
            if (SearchRecheck.runDeferred(recheckAfterSearch, NetInfo.kind(this@launchHealthMonitor) == NetInfo.Kind.MOBILE, screenOn)) {
                recheckAfterSearch = false
                if (Recheck.enqueueIfDue(this@launchHealthMonitor, storage.mode, urgent = true)) storage.log("VPN: запустил отложенную полную перепроверку (Wi-Fi или экран включён)")
            }
            ExitStatePublisher.update(this@launchHealthMonitor, storage.mode) // сеть и экран к этому часу могли смениться; в систему уходит только изменившаяся строка
            if (storage.mode != connectedMode) PlanBus.notifyChanged() // режим сменили: перенесём подключение
            if (screenOn) try { ActivityStore.get(this@launchHealthMonitor).recordActive() } catch (_: Throwable) {}
            if (screenOn) withContext(Dispatchers.IO) { recordAppUse() }
            prepareApps()
            if (!screenOn && failures == 0 && !outage.active) {
                // экран выключен — не будим сеть зря; но перед обычным пиком активности проверим туннель заранее (раз в слот)
                val act = ActivityStore.get(this@launchHealthMonitor)
                val slot = act.slotNow()
                if (settings.quietAuto && slot != lastPrewarmSlot && act.peakSoon()) {
                    lastPrewarmSlot = slot
                    storage.log("ACT: скоро обычная активность — проверяю туннель заранее")
                    checkHealthOnce(force = true)
                }
                continue
            }
            checkHealthOnce()
            calm = if (failures == 0 && !outage.active && disturbedAt < System.currentTimeMillis() - 60_000L) calm + 1 else 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            storage.log("ERROR: монитор связи: ${e.javaClass.simpleName}: ${e.message}")
            delay(30_000L)
        }
    }
}

// 1б) Цвет уведомления следует за состоянием: зелёный, жёлтый (ищем сервер), красный (нет связи)
internal fun PhoenixVpnService.launchNotifyToneMonitor(): Job = scope.launch {
    VpnState.status.collect { st ->
        if (!wantRunning || st.phase == VpnPhase.IDLE || st.phase == VpnPhase.ERROR) return@collect
        val tone = NotifyTone.of(st.phase, st.sub)
        val text = st.note.ifBlank { lastNotifText }
        if (lastNotifTitle.isNotEmpty() && NotifyTone.needsRefresh(tone, lastTone, text, lastNotifText)) {
            showForeground(lastNotifTitle, text, tone)
            delay(300) // частые смены заметки склеиваются: система не любит сотни обновлений в секунду
        }
    }
}

// 2) Изменился список целей или их серверы — пересобрать маршруты.
internal fun PhoenixVpnService.launchPlanMonitor(): Job = scope.launch {
    PlanBus.changes.collect {
        switchTargetsCache = null // список целей мог измениться — старое «есть ли цели с вариантом Б» не годится
        delay(2_000)
        applyModeIfChanged()
        applyPlanIfChanged()
    }
}

// 3) Вариант Б: приложение вышло на передний план.
internal fun PhoenixVpnService.launchForegroundAppMonitor(): Job = scope.launch {
    while (true) {
        try {
            // опрос «какое приложение открыто» нужен только если есть цели с вариантом Б — иначе не тратим батарею;
            // кэш вместо чтения targets.tsv на каждом круге (сбрасывается через PlanBus при изменении целей)
            val hasTargets = switchTargetsCache ?: hasSwitchTargets().also { switchTargetsCache = it }
            delay(if (hasTargets) PhoenixVpnService.FOREGROUND_PERIOD_MS else PhoenixVpnService.IDLE_PERIOD_MS)
            watchForeground()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            storage.log("ERROR: опрос переднего плана: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}

// 5) Тип блокировок меняется (дом ↔ дорога, оператор включил белые списки): проверяем раз в 5 минут, пока экраном пользуются.
internal fun PhoenixVpnService.launchModeMonitor(): Job = scope.launch {
    var first = true
    while (true) {
        try {
            // сразу после подключения тип блокировок в этой сети ещё не известен (журнал 22.11: первое определение
            // через 62 с, всё это время режим «по умолчанию» — белый в чёрной сети): определяем сразу, а не через минуту
            if (first) {
                first = false
                if (settings.autoMode && ModeGate.needsDetect(true, ModeGate.knownNet, NetInfo.place(this@launchModeMonitor), false)) {
                    detectMode(force = true, decisive = true)
                    continue
                }
            }
            delay(60_000L)
            val pm = getSystemService(PowerManager::class.java)
            if (pm != null && !pm.isInteractive) continue
            if (System.currentTimeMillis() - lastDetectAt >= ModeDetector.pace.current()) detectMode()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            storage.log("ERROR: определение режима: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}

// 6) Сразу после подключения проверяем связь через 4 секунды, а не через 25: нерабочий сервер видно быстро.
internal fun PhoenixVpnService.launchFirstCheck(): Job = scope.launch {
    delay(4_000)
    checkHealthOnce(force = true)
}

// 7) IPv6 в туннеле, а сервер его не пропускает: часть приложений зависает (Telegram ходит по IPv4 и работает, остальные нет).
internal fun PhoenixVpnService.launchIpv6Check(): Job = scope.launch {
    delay(12_000)
    if (!wantRunning || settings.ipv6Mode != Ipv6Mode.TUNNEL || ipv6Auto != null) return@launch
    val verdict = withContext(Dispatchers.IO) { ipv6Verdict() }
    if (verdict == false) {
        opLock.withLock {
            if (!wantRunning || ipv6Auto != null) return@withLock
            ipv6Auto = Ipv6Mode.BLOCK
            try {
                withContext(Dispatchers.IO) { reloadCore(mainLink) }
                storage.log("VPN: сервер не пропускает IPv6 — закрыл IPv6 в туннеле, приложения идут по IPv4 (до следующего подключения)")
            } catch (e: Throwable) {
                ipv6Auto = null
                storage.log("VPN: не удалось закрыть IPv6: ${e.message}")
            }
        }
    }
}

// 8) Вариант А: цель идёт через свой сервер, а сервер мог отвалиться. Раз в несколько минут проверяем его и, если не работает,
//    ставим следующий из запасных (без этого приложение оставалось бы без связи до ближайшей фоновой перепроверки).
internal fun PhoenixVpnService.launchTargetRoutesMonitor(): Job = scope.launch {
    delay(PhoenixVpnService.ROUTE_WATCH_FIRST_MS)
    while (true) {
        try {
            watchRoutes()
            delay(PhoenixVpnService.ROUTE_WATCH_PERIOD_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            storage.log("ERROR: проверка маршрутов целей: ${e.javaClass.simpleName}: ${e.message}")
            delay(PhoenixVpnService.ROUTE_WATCH_PERIOD_MS)
        }
    }
}

// 4) Скорость: если интернет «есть», но через сервер почти ничего не качается — сменить сервер.
internal fun PhoenixVpnService.launchSpeedMonitor(): Job = scope.launch {
    while (true) {
        try {
            delay(PhoenixVpnService.SPEED_PERIOD_MS)
            watchSpeed()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            storage.log("ERROR: проверка скорости: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}

// 4а) Скорость серверов: пока телефон не нужен (Wi-Fi, зарядка или экран выключен) понемногу домеряем верх рейтинга, чтобы
//     «Медленно», авто-смена и подключение выбирали по известной скорости (SpeedBook). Мобильная сеть — только по нажатию.
internal fun PhoenixVpnService.launchSpeedFillMonitor(): Job = scope.launch {
    delay(2 * 60_000L)
    while (true) {
        try {
            if (wantRunning) withContext(Dispatchers.IO) { SpeedFill.fill(this@launchSpeedFillMonitor, storage); SpeedFill.dailyLog(this@launchSpeedFillMonitor, storage) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            storage.log("ERROR: набор замеров скорости: ${e.javaClass.simpleName}: ${e.message}")
        }
        delay(SpeedBook.FILL_PAUSE_MS)
    }
}

// ---- наблюдение за туннелем ----

internal fun PhoenixVpnService.startMonitors() {
    stopMonitors()
    lastNetLabel = NetInfo.place(this)
    val jobs = ArrayList<Job>()

    jobs += launchHealthMonitor()
    jobs += launchNotifyToneMonitor()
    jobs += launchPlanMonitor()
    jobs += launchForegroundAppMonitor()
    jobs += launchModeMonitor()
    jobs += launchFirstCheck()
    jobs += launchIpv6Check()
    jobs += launchTargetRoutesMonitor()
    jobs += launchSpeedMonitor()
    jobs += launchSpeedFillMonitor()

    monitors = jobs
    registerNetwork()
    registerScreen()
}

internal fun PhoenixVpnService.stopMonitors() {
    monitors.forEach { it.cancel() }
    monitors = emptyList()
    netCallback?.let {
        try {
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it)
        } catch (_: Exception) {
        }
    }
    netCallback = null
    screenReceiver?.let {
        try {
            unregisterReceiver(it)
        } catch (_: Exception) {
        }
    }
    screenReceiver = null
    idleReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
    idleReceiver = null
}
