package com.phoenix.app

// Ручные переключения и смена режима: switchTo, switchToModeServer, switchModeInsteadOfServer, applyModeIfChanged. Соседние части (вынесено из ServiceFailover.kt без изменения поведения): ServiceFailover.kt — сама смена и поиск, ServiceOrder.kt — порядок очереди, ServiceSmart.kt — умная смена и «Не работает».

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * У3: свежий замер уже показывает другой режим, а сменить его ещё не успели (нужно два голоса) — меняем режим, а не ищем сервер.
 * Путь тот же, что у определения режима (ModeDetector.run → Mode.write, затем PlanBus.notifyChanged → applyModeIfChanged →
 * switchToModeServer «MODE: … пробую быстро найти рабочий»); второго пути смены режима нет. @return true — режим сменён, сервер не искать.
 */
internal fun PhoenixVpnService.switchModeInsteadOfServer(tag: String): Boolean {
    if (LiteProfile.ON) return false
    val now = System.currentTimeMillis()
    val held = ModeHold.active(settings.manualModeAt, settings.manualModeNet, now, NetInfo.label(this))
    val target = FailoverGate.modeInsteadOfServer(settings.autoMode, held, storage.mode, ModeDetector.lastType, ModeDetector.lastTypeAt, now) ?: return false
    val type = ModeDetector.lastType ?: return false
    val ago = (now - ModeDetector.lastTypeAt) / 1000
    storage.log("$tag: замер $ago с назад показал «${BlockDetector.title(type)}», а режим «${storage.mode.title}» — меняю режим, а не сервер")
    // голоса приводим к «подтверждено»: следующий замер того же типа не начнёт счёт заново
    synchronized(ModeDetector.voteLock) { ModeDecider.save(storage.voteFile, Vote(type, ModeDecider.NEED_IN_ROW)) }
    ModeReason.note(ModeReason.MEASURE, System.currentTimeMillis())
    Mode.write(applicationContext.filesDir, target)
    PlanBus.notifyChanged()
    return true
}

/**
 * Ручной выбор сервера из списка: переключаемся на него, проверяем связь (дважды подряд) и при неудаче возвращаем прежний.
 */
internal suspend fun PhoenixVpnService.switchTo(link: String, title: String) = opLock.withLock {
    if (!wantRunning) return@withLock
    val origLink = mainLink
    val origTitle = mainTitle
    if (ConfigIdentity.key(link) == ConfigIdentity.key(origLink)) {
        storage.log("SWITCH: [$title] уже основной — менять нечего")
        return@withLock
    }
    val started = System.currentTimeMillis()
    VpnState.set(VpnStatus(VpnPhase.CONNECTING, mainTitle, note = tr("перехожу на [{}]…", title), link = mainLink))
    val ok = try {
        withContext(Dispatchers.IO) { reloadCore(link) }
        tunnelWorks()
    } catch (e: Throwable) {
        storage.log("SWITCH: [$title] не запустился: ${e.message}")
        false
    }
    recordHist(link, ok)
    if (ok) {
        mainTitle = title
        storage.saveLastConnection(link, title)
        failures = 0
        outage.end()
        failoverBackoffMs = PhoenixVpnService.FAILOVER_BACKOFF_START_MS
        homeLink = null
        switchedPkg = ""
        manualPinLink = link
        setConnected("сервер выбран вручную")
        storage.log("SWITCH: сервер сменён вручную [$origTitle] → [$title] за ${(System.currentTimeMillis() - started) / 1000} с")
        return@withLock
    }
    storage.log("SWITCH: [$title] не даёт связи (причина: ${healthDetail.ifEmpty { "нет ответа" }}) — возвращаю [$origTitle]")
    try {
        withContext(Dispatchers.IO) { reloadCore(origLink) }
        mainTitle = origTitle
    } catch (e: Throwable) {
        storage.log("SWITCH: не удалось вернуть прежний сервер: ${e.message}")
    }
    setConnected("выбранный сервер не отвечает — остаюсь на этом")
}

/**
 * Сменился режим (белые/чёрные списки): сначала как можно быстрее получаем РАБОЧЕЕ соединение — пробуем несколько серверов
 * нового режима (приоритетные ссылки, прошлый сервер, лучшие по рейтингу) и проверяем связь через туннель; если ни один
 * не работает — сразу общий поиск по всем конфигам. Тяжёлые проверки (цели, перепроверка) начинаются только после этого.
 */
internal suspend fun PhoenixVpnService.applyModeIfChanged() {
    val needSearch = opLock.withLock { switchToModeServer() }
    if (needSearch) {
        if (wantRunning) failover(who = "смена режима")
    }
}

/** @return true — быстрые попытки не удались, нужен общий поиск (вызывается уже без блокировки). */
internal suspend fun PhoenixVpnService.switchToModeServer(): Boolean {
    if (!wantRunning || tun == null) return false
    val mode = storage.mode
    if (mode == connectedMode) return false
    val from = connectedMode
    connectedMode = mode
    manualPinLink = null
    modeSwitchedAt = System.currentTimeMillis()
    slow.reset()
    val started = System.currentTimeMillis()
    openOutage()
    val allPicks = withContext(Dispatchers.IO) { QuickConnect.picksFor(this@switchToModeServer, PhoenixVpnService.MODE_QUICK_TRIES) }
    var picks = allPicks
    if (picks.isEmpty()) {
        storage.log("MODE: режим «${mode.title}» (был «${from.title}»), серверов для него нет — оставил текущий")
        return false
    }
    storage.log("MODE: режим «${from.title}» → «${mode.title}» (причина: ${ModeReason.describe(System.currentTimeMillis())}), пробую быстро найти рабочий из ${picks.size}: " + picks.joinToString { "[${it.title}]" })
    // сначала параллельная предпроверка (без перезапуска туннеля), потом по одному — только те, кто ответил
    val mainKey = ConfigIdentity.key(mainLink)
    val pre = prefilterPicks(picks.filter { ConfigIdentity.key(it.link) != mainKey })
    if (pre != null) {
        val okKeys = pre.map { ConfigIdentity.key(it.link) }.toSet()
        picks = picks.filter { val k = ConfigIdentity.key(it.link); k == mainKey || k in okKeys }
        storage.log("MODE: предпроверка параллельно за ${(System.currentTimeMillis() - started) / 1000} с — ответили ${pre.size} из ${allPicks.count { ConfigIdentity.key(it.link) != mainKey }}" + (if (picks.isEmpty()) ", переходить некуда — иду к полному поиску" else ""))
    }
    for ((i, pick) in picks.withIndex()) {
        if (!wantRunning) return false
        val tryStart = System.currentTimeMillis()
        foreignNote = if (pick.foreign != null) "в режиме «${mode.title}» своих серверов нет — сервер из режима «${pick.foreign.title}»" else ""
        val same = ConfigIdentity.key(pick.link) == ConfigIdentity.key(mainLink)
        val ok = try {
            if (!same) withContext(Dispatchers.IO) { reloadCore(pick.link) }
            tunnelWorks()
        } catch (e: Throwable) {
            storage.log("MODE: [${pick.title}] не запустился: ${e.message}")
            false
        }
        recordHist(pick.link, ok)
        if (!ok) {
            storage.log("MODE: [${pick.title}] не даёт связи (попытка ${i + 1} из ${picks.size}, ${(System.currentTimeMillis() - tryStart) / 1000} с)")
            continue
        }
        mainTitle = pick.title
        homeLink = null
        switchedPkg = ""
        failures = 0
        if (pick.foreign == null) storage.saveLastConnection(pick.link, pick.title)
        setConnected(foreignNote.ifBlank { if (same) "режим «${mode.title}»: прежний сервер подходит" else "режим «${mode.title}»: взял сервер этого режима" })
        modeSwitchedAt = System.currentTimeMillis()
        storage.log("VPN: режим «${mode.title}», работает [${pick.title}] (попытка ${i + 1}, ${(System.currentTimeMillis() - started) / 1000} с)")
        rememberGood(pick.link)
        closeOutage(DowntimeStats.MODE)
        // связь есть — теперь можно тратить силы на остальное: цели и перепроверка нового режима (цели чуть позже: сейчас возможна пересборка обхода)
        TargetsWorker.enqueue(this, PhoenixVpnService.TARGETS_AFTER_REBUILD_SEC)
        Recheck.enqueueIfDue(this, mode)
        return false
    }
    storage.log("MODE: из ${picks.size} быстрых вариантов ни один не работает — ищу среди всех конфигов режима «${mode.title}»")
    return true
}
