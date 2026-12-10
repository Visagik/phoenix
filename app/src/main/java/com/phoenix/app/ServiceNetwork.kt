package com.phoenix.app

import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.PowerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import android.os.Build

// Сеть и режим службы (шаг 3 этапа 1 версии 3.9.69: перенос из PhoenixVpn.kt без изменения поведения).

internal fun PhoenixVpnService.registerNetwork() {
    val cm = getSystemService(ConnectivityManager::class.java)
    val request = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()
    val cb = object : ConnectivityManager.NetworkCallback() {
        private var first = true
        override fun onAvailable(network: Network) {
            // первый вызов — обычно уже существующая сеть; но если служба стартовала без сети, это как раз её появление — тогда не пропускаем
            if (first) { first = false; if (NetInfo.place(this@registerNetwork) == lastNetLabel) return }
            scope.launch {
                delay(1_000) // дать сети устояться
                onNetworkChanged()
            }
        }

        // ушла Wi-Fi (или мобильная): телефон перешёл на оставшуюся сеть, onAvailable для неё не вызывается — иначе заметили бы только через 5 минут
        // система предупреждает, что сеть скоро пропадёт: не считаем сбои маршрутов и не начинаем тяжёлое
        override fun onLosing(network: Network, maxMsToLive: Int) {
            disturbedAt = System.currentTimeMillis()
            NetState.shake(disturbedAt)
            ModeDetector.noteWarning(NetInfo.place(this@registerNetwork))
            storage.log("NET: система предупредила, что сеть пропадёт (через ~${maxMsToLive / 1000} с) — жду смены сети")
        }

        override fun onLost(network: Network) {
            scope.launch {
                delay(1_500)
                onNetworkChanged()
            }
        }
    }
    cm.registerNetworkCallback(request, cb)
    netCallback = cb
}

internal fun PhoenixVpnService.registerScreen() {
    val r = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // шаг 40, п. 10: выключение экрана только в журнал (проверку связи оно не запускало и не запускает)
            if (intent?.action == Intent.ACTION_SCREEN_OFF) { try { RadioLog.screen(this@registerScreen, storage, false) } catch (_: Throwable) {}; return }
            try { RadioLog.screen(this@registerScreen, storage, true) } catch (_: Throwable) {}
            try { ActivityStore.get(this@registerScreen).recordActive() } catch (_: Throwable) {}
            scope.launch {
                delay(1_000)
                checkHealthOnce()
            }
        }
    }
    val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
    if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(r, filter)
    screenReceiver = r
    // телефон вышел из глубокого сна: сокеты ядра могли зависнуть — проверяем туннель сразу, а не по таймеру
    val idle = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val pm = getSystemService(PowerManager::class.java)
            if (pm != null && !pm.isDeviceIdleMode) scope.launch { delay(1_500); checkHealthOnce() }
        }
    }
    val idleFilter = IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
    if (Build.VERSION.SDK_INT >= 33) registerReceiver(idle, idleFilter, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(idle, idleFilter)
    idleReceiver = idle
}

/** Проверка серверов шла в режиме, взятом по догадке, а она не подтвердилась: её итоги (карантин) не должны вредить серверам. */
internal fun PhoenixVpnService.annulProvisional(since: Long, why: String) {
    val n = Quarantine.annulSince(since)
    failures = 0
    if (n > 0) storage.log("MODE: $why — итоги проверки серверов по подсказке аннулированы (снят карантин у $n)")
}

/** Лучшие серверы режима по подсказке не работают: довод против догадки, тип блокировок перепроверяем сразу, а не по расписанию. */
internal fun PhoenixVpnService.doubtHint(): Boolean {
    if (!provisional.active || hintDoubtAt >= provisional.since) return false
    hintDoubtAt = System.currentTimeMillis()
    storage.log("MODE: серверы режима «${storage.mode.title}» по подсказке не работают — довод против догадки, перепроверяю тип блокировок сразу")
    detectJob?.cancel()
    detectJob = scope.launch { detectMode(force = true, decisive = true) }
    return true
}

/**
 * Смена сети: определение типа блокировок идёт долго, а серверы нужны сразу. Если в этой сети режим уже подтверждался,
 * берём его сразу и ищем серверы в нём; определение подтвердит или поправит. Взятое по подсказке в прежней сети и не
 * подтверждённое — возвращаем на место.
 */
internal fun PhoenixVpnService.applyModeHint(label: String) {
    if (!settings.autoMode) return
    val provSince = provisional.since
    provisional.revertOnNetChange(label)?.let { back ->
        annulProvisional(provSince, "сеть сменилась")
        if (storage.mode != back) {
            ModeReason.note(ModeReason.RETURN, System.currentTimeMillis())
            Mode.write(applicationContext.filesDir, back)
            storage.log("MODE: сеть сменилась, подсказка не подтвердилась — режим возвращён на «${back.title}»")
            PlanBus.notifyChanged()
        }
    }
    if (NetInfo.kind(this) == NetInfo.Kind.NONE) return
    val cur = storage.mode
    val hints = ModeHint.load(storage.modeHintFile)
    if (ModeHint.usual(hints, label) != null) ModeGate.knownNet = label // сеть знакомая: режим известен по памяти
    val guess = ModeHint.guess(hints, label, cur) ?: return
    provisional.start(cur, label)
    ModeReason.note(ModeReason.HINT, System.currentTimeMillis())
    Mode.write(applicationContext.filesDir, guess)
    storage.log("MODE: в сети $label раньше было «${guess.title}» — беру сразу, пока определение не подтвердит (не подтвердится — вернусь)")
    PlanBus.notifyChanged()
}

/** Сменилась сеть (Wi-Fi ↔ мобильная): проверить туннель и, если нужно, заново определить тип блокировок. */
internal suspend fun PhoenixVpnService.onNetworkChanged() {
    val resumed = !netNone() && resumeAfterNoNetwork()
    val label = NetInfo.place(this) // для Wi-Fi с отпечатком: переход между двумя Wi-Fi тоже смена сети
    val changed = label != lastNetLabel
    if (changed) storage.log("NET: сеть сменилась: ${lastNetLabel.ifEmpty { "?" }} → $label" + netWhyTail(lastNetLabel, label))
    if (changed) ExitStatePublisher.update(this)
    if (changed) BgLimitsProbe.check(this, storage, alwaysOnFlag())
    if (changed) NetEpoch.bump() // факты о прежней сети («нет интернета», тип блокировок) больше не действуют
    // перерыв прежней сети закрываем с причиной «сеть», а не переносим в новую: иначе он приплюсуется к простою уже другой сети (С1)
    if (changed && (outageAt > 0L || outage.active)) { closeOutage(DowntimeStats.NET); outage.end() }
    lastNetLabel = label
    // адреса серверов, найденные в прежней сети, в новой могут быть другими
    if (changed) ServerHosts.clear()
    if (changed && NetInfo.kind(this) != NetInfo.Kind.NONE) {
        // сеть появилась: если плановый сбор был пропущен из-за её отсутствия, запускаем сразу, а не ждём будильника
        try { Scheduler.catchUpIfNeeded(applicationContext, "network") } catch (_: Throwable) {}
    }
    if (changed) {
        disturbedAt = System.currentTimeMillis()
        NetState.shake(disturbedAt)
        routeFails.clear()
        // ручной выбор режима был сделан в прежней сети; вернувшись в сеть с тем же названием, он не должен заглушать определение (в логе — 13 минут без связи)
        if (settings.manualModeAt > 0L) { settings.manualModeAt = 0L; storage.log("MODE: сеть сменилась — ручной выбор режима больше не удерживается, определение снова решает само") }
        applyModeHint(label)
    }
    // тип блокировок определяется сразу и параллельно с проверкой связи (раньше ждал её окончания — до 20 секунд),
    // а прежние голоса относились к другой сети: при смене сети хватает одного уверенного определения
    if (changed && NetInfo.kind(this) != NetInfo.Kind.NONE) {
        // уход в «нет сети» — это не блуждание между сетями, определять по нему нечего, и в счётчик «меняется часто» не включаем
        val nowF = System.currentTimeMillis()
        flap.note(nowF)
        val flapping = flap.flapping(nowF)
        if (flapping) NetFlap.mark(nowF)
        if (flapping) storage.log("NET: сеть меняется часто (${flap.count(nowF)} раз за ${FlapGuard.WINDOW_MS / 60_000} мин) — тип блокировок подтверждаю дольше, одного определения мало")
        // смена сети следом за сменой (wifi → none → mobile — это уже две смены) не должна запускать два
        // параллельных определения: отменяем прежнее и запускаем заново
        detectJob?.cancel()
        detectJob = scope.launch { detectMode(force = true, decisive = !flapping) }
    }
    // новая сеть — что в ней открывается без VPN, неизвестно: проверяем сразу (после устаканивания сети), а не при следующей перепроверке
    if (changed) scope.launch {
        delay(8_000)
        try {
            var changes = withContext(Dispatchers.IO) { DirectProbe.run(this@onNetworkChanged, storage, onlyDue = true) }
            // сразу после смены сети (журнал: белые списки, мобильная) проверка шла, пока сеть устаивалась, и ничего не открылось:
            // повторяем через 20 секунд, а не ждём следующей перепроверки — иначе DeepSeek, Qwen и Steam часами шли напрямую
            var retries = 0
            while (changes == DirectProbe.NO_NETWORK && retries < 3 && wantRunning) {
                retries++
                delay(20_000)
                changes = withContext(Dispatchers.IO) { DirectProbe.run(this@onNetworkChanged, storage, onlyDue = true) }
            }
            // в этой сети часть приложений теперь идёт через VPN (напрямую закрыты): серверы для них подбираем сейчас, а не при следующей перепроверке
            if (changes > 0) { storage.log("TARGETS: список обхода в новой сети изменился — запускаю подбор серверов для целей через ${PhoenixVpnService.TARGETS_AFTER_REBUILD_SEC} с (после пересборки туннеля)"); TargetsWorker.enqueue(applicationContext, PhoenixVpnService.TARGETS_AFTER_REBUILD_SEC) }
        } catch (e: Exception) { storage.log("BYPASS: ошибка проверки в новой сети: ${e.message}") }
    }
    // старые сокеты ядра остались на ушедшей сети и висят 10–15 секунд: если связи нет, пересоздаём их тем же сервером, не меняя сервер
    val genBeforeCheck = coreGen // проверка идёт до 15 с и замок могут занять смена сервера или режима: после неё ядро уже не то (С2)
    if (changed && !netNone() && homeLink == null && controller?.isRunning == true && !healthy()) {
        val ok = opLock.withLock {
            if (!wantRunning) false else if (!NetReload.needed(genBeforeCheck, coreGen, healthy = false)) {
                storage.log("NET: сервер уже сменили, пока проверял — сокеты не трогаю")
                false
            } else try {
                withContext(Dispatchers.IO) { reloadCore(mainLink) }
                true
            } catch (e: Throwable) {
                storage.log("NET: не удалось пересоздать сокеты ядра: ${e.message}")
                false
            }
        }
        if (ok) { storage.log("NET: сеть сменилась, связи не было — пересоздал сокеты ядра тем же сервером [$mainTitle]"); delay(1_500) }
    }
    checkHealthOnce(force = true) // после паузы без сети это и есть одна проверка сразу, дальше обычный ритм
    if (!changed && !resumed) detectMode()
}

/**
 * Определение типа блокировок по тому, что открывается напрямую. Режим меняется после двух одинаковых определений подряд;
 * если первое показало другой тип, второе делается сразу (через 3 секунды), а не при следующем событии — иначе
 * режим «застревал» на чужом и в чёрных списках показывались серверы белых, и наоборот.
 */
internal suspend fun PhoenixVpnService.detectMode(force: Boolean = false, decisive: Boolean = false) {
    val now = System.currentTimeMillis()
    if (!settings.autoMode || (!force && now - lastDetectAt < PhoenixVpnService.DETECT_GAP_MS)) return
    if (netNone()) return // без сети определять нечего: замер по 15 сайтам впустую (BATTERY_AUDIT №1)
    // шаг 40, п. 6: идёт определение или система только что предупредила о потере сети — не начинаем (ручное «сейчас» — [force] — паузу после предупреждения не обходит)
    when (ModeDetector.verdict(this)) {
        DetectGate.Verdict.GO -> {}
        DetectGate.Verdict.ALREADY_RUNNING -> return
        DetectGate.Verdict.WARNED -> { if (!decisive) return }
    }
    lastDetectAt = now
    var outcome = withContext(Dispatchers.IO) { ModeDetector.run(this@detectMode, if (decisive) 1 else ModeDecider.NEED_IN_ROW) }
    if (decisive) {
        // сеть ещё устаивается («нет сети», «не ясно»): повторяем через несколько секунд, а не ждём 5 минут
        var retries = 0
        while (ModeDecider.modeOf(outcome.type) == null && retries < 3 && wantRunning) {
            retries++
            delay(4_000)
            outcome = withContext(Dispatchers.IO) { ModeDetector.run(this@detectMode, 1) }
        }
    }
    val target = ModeDecider.modeOf(outcome.type)
    if (outcome.switchedTo == null && target != null && target != storage.mode) {
        // «белые списки» из чёрных — самый дорогой ложный вывод (сбой Wi-Fi даёт «0 зарубежных»): подтверждаем дольше, настоящие белые списки не пропадают за минуту
        delay(if (target == Mode.WHITELIST && !decisive) PhoenixVpnService.WHITELIST_CONFIRM_MS else 3_000)
        outcome = withContext(Dispatchers.IO) { ModeDetector.run(this@detectMode) }
    }
    // определение дало ясный тип: подсказка либо подтвердилась, либо поправлена самим определением — взятое по ней больше не «временное»
    if (ModeDecider.modeOf(outcome.type) != null && provisional.active) {
        val provSince = provisional.since
        provisional.confirm()
        if (outcome.switchedTo != null) annulProvisional(provSince, "блокировка оказалась другой")
        storage.log("MODE: определение ${if (outcome.switchedTo != null) "поправило подсказку" else "подтвердило подсказку"} — режим «${storage.mode.title}»")
    }
    if (ModeDecider.modeOf(outcome.type) != null) ModeDetector.pace.record(NetInfo.place(this), outcome.type.name) // неясный итог интервал не растит
    if (outcome.switchedTo != null) PlanBus.notifyChanged() // режим сменился — данные теперь из другой папки
}

/** Туннель после смены сервера: связь есть два раза подряд (один удачный ответ может быть случайным). */
internal suspend fun PhoenixVpnService.tunnelWorks(): Boolean {
    delay(900)
    if (!healthy()) return false
    delay(800)
    return healthy()
}

/**
 * (нет сети, сеть без интернета, туннель работает). Сначала быстрая проверка туннеля (до 5–10 с): ответил — значит, сеть есть, и
 * 14-секундный опрос десятка адресов не нужен. Раньше кнопки «Не работает» и «Умная смена» ждали этот опрос всегда.
 */
internal suspend fun PhoenixVpnService.quickNetState(): Triple<Boolean, Boolean, Boolean> {
    val none = NetInfo.kind(this) == NetInfo.Kind.NONE
    if (none) return Triple(true, false, false)
    if (withContext(Dispatchers.IO) { try { healthy() } catch (_: Throwable) { false } }) return Triple(false, false, true)
    val offline = withContext(Dispatchers.IO) { BlockDetector.classify(ModeDetector.measureConfirmed(this@quickNetState)) == BlockType.OFFLINE }
    return Triple(false, offline, false)
}

/** Почему сменилась сеть: режим полёта / Wi-Fi выключен (два дешёвых системных вызова, без прав). */
private fun PhoenixVpnService.netWhyTail(old: String, new: String): String = try {
    val wifi = try { applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)?.isWifiEnabled } catch (_: Throwable) { null }
    val air = try { android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.AIRPLANE_MODE_ON, 0) == 1 } catch (_: Throwable) { null }
    NetWhy.text(old, new, wifi, air)
} catch (_: Throwable) { "" }

// --- Работа без сети (шаг 37, BATTERY_AUDIT №1). Решение «можно ли» — NetGate (чистая функция), здесь только проводка. ---

internal fun PhoenixVpnService.netNone(): Boolean = NetInfo.kind(this) == NetInfo.Kind.NONE

/**
 * Автоматические проверки: true — сети нет, проверку пропустить. При первом входе в паузу одна строка в журнале,
 * счётчик неудач обнуляется (без сети сервер ни при чём), статус «нет сети» (серое уведомление).
 * Если сеть уже есть, а пауза шла, — выходим из неё (см. [resumeAfterNoNetwork]).
 */
internal fun PhoenixVpnService.pauseIfNoNetwork(): Boolean {
    if (NetGate.decide(netNone(), screenOn = true, manual = false, needsScreen = false) == NetGate.Verdict.NO_NETWORK) {
        if (netPause.enter(System.currentTimeMillis())) {
            storage.log("NET: сети нет — проверки на паузе")
            failures = 0
            ModeDetector.pace.reset()
            if (VpnState.status.value.phase == VpnPhase.CONNECTED) {
                VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("нет связи: у телефона нет сети"), link = mainLink, sub = VpnSub.NO_NETWORK))
            }
        }
        return true
    }
    resumeAfterNoNetwork()
    return false
}

/** Сеть вернулась: одна строка в журнале; true — пауза действительно была (тогда сразу нужна одна проверка). */
internal fun PhoenixVpnService.resumeAfterNoNetwork(): Boolean {
    val minutes = netPause.leave(System.currentTimeMillis()) ?: return false
    storage.log("NET: сеть есть — проверки возобновлены (пауза $minutes мин)")
    failures = 0
    return true
}

/**
 * Начало ручного действия («Не работает», «Сменить сервер»): сбрасывает рост интервала определения режима;
 * без сети серверы не перебирает, а показывает «нет сети». true — действие отклонено.
 */
internal fun PhoenixVpnService.refuseManualWithoutNetwork(tag: String): Boolean {
    ModeDetector.pace.reset()
    if (NetGate.decide(netNone(), screenOn = true, manual = true, needsScreen = false) != NetGate.Verdict.NO_NETWORK) return false
    storage.log("$tag: нет сети — серверы не перебираю")
    VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("нет связи: у телефона нет сети"), link = mainLink, sub = VpnSub.NO_NETWORK))
    showForeground(mainTitle.ifBlank { "Phoenix" }, tr("нет связи: у телефона нет сети"))
    return true
}
