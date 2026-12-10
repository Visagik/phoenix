package com.phoenix.app

// Смена сервера: перебор по бюджету (failover, failoverLocked) и поиск рабочих (searchFor). Соседние части (вынесено без изменения поведения): ServiceOrder.kt — порядок очереди и быстрые отборы, ServiceSmart.kt — умная смена и «Не работает», ServiceSwitch.kt — ручные переключения и смена режима.

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Туннель не работает: ищем рабочий сервер среди ВСЕХ конфигов режима (а не среди нескольких лучших).
 * Поиск идёт, не трогая работающее ядро: сначала быстро TCP, потом настоящая задержка через отдельные экземпляры ядра,
 * параллельно (как в v2rayNG, но конвейером и с остановкой на первом найденном). Затем переключаемся на лучший найденный.
 *
 * [verifyUrl] — сайт/сервис с проверкой региона, который только что был закрыт на прежнем сервере (DIAG): кандидат проверяется
 * и на него, прежде чем смена засчитывается, иначе «подключился» и «сервис открылся» — разные вещи, а следующий DIAG
 * узнает о повторном провале только через 2 минуты новым прогоном. */
internal suspend fun PhoenixVpnService.failover(
    forced: Boolean = false, smart: Boolean = false, verifyUrl: String? = null, serverFailed: Boolean = false,
    who: String = "", requestedAt: Long = System.currentTimeMillis(), // requestedAt вычисляется при вызове, до ожидания замка
) = opLock.withLock {
    // сторож (шаг 8): если смена держит замок дольше общего времени и минуты, один раз пишем, на каком этапе она стоит; ничего не прерывает
    val watchdog = startSwitchWatchdog(forced)
    try {
        failoverLocked(forced, smart, verifyUrl, serverFailed, who, requestedAt)
    } finally {
        watchdog.cancel()
    }
}

/** Тело [failover] под замком `opLock`. */
private suspend fun PhoenixVpnService.failoverLocked(
    forced: Boolean, smart: Boolean, verifyUrl: String?, serverFailed: Boolean, who: String, requestedAt: Long,
) {
    if (!wantRunning) return
    val opN = OpTracker.begin(OpTracker.SWITCH)
    try { failoverBody(forced, smart, verifyUrl, serverFailed, who, requestedAt, opN) } finally { OpTracker.end(opN) }
}

private suspend fun PhoenixVpnService.failoverBody(
    forced: Boolean, smart: Boolean, verifyUrl: String?, serverFailed: Boolean, who: String, requestedAt: Long, opN: Int,
) {
    BgLimitsProbe.check(this, storage, alwaysOnFlag())
    val logTag = OpTracker.tag(if (forced) "SWITCH" else "FAILOVER", opN)
    // этап смены в журнал и в сторож: по следующему журналу видно, где именно висит смена
    fun stage(name: String) {
        switchStage = name
        storage.log("$logTag: этап: $name")
    }
    storage.log("$logTag: " + SwitchTiming.startText(who, System.currentTimeMillis() - requestedAt) + PhoneState.tail(this))
    if (forced && switchModeInsteadOfServer("SWITCH")) return
    if (!forced && FailoverGate.modeOutOfSync(storage.mode, connectedMode)) {
        // режим сменился, пока ждали очередь: серверы этого режима подберёт смена режима (иначе два перебора подряд перезапускают ядро по кругу)
        storage.log("FAILOVER: режим уже сменился на «${storage.mode.title}» — перебор отменён, сервер подберёт смена режима")
        failures = 0
        return
    }
    val switchReason = if (smart) "умная смена: $smartVerdictText" else SwitchReason.describe(healthDetail, forced)
    if (!forced) stat(UsageStats.FAILURES)
    if (forced) manualPinLink = null
    if (!forced) openOutage()
    val origLink = mainLink
    // сервер, с которого уходим (по сбою или по просьбе), в ближайшие минуты не выбираем снова (в логе: Italy → UK → Italy за 30 секунд)
    // по сбою — провал (страйк; повтор за тот же эпизод не считается); по просьбе при рабочем сервере — без страйка, просто не первым
    if (!forced || serverFailed) Quarantine.add(ConfigIdentity.key(origLink), networkAlive = networkUsable())
    else Quarantine.skip(ConfigIdentity.key(origLink))
    val origTitle = mainTitle
    val currentId = ConfigIdentity.key(origLink)
    val currentHost = ConfigIdentity.host(origLink)
    val started = System.currentTimeMillis()
    val cpuStart = android.os.Process.getElapsedCpuTime()
    val sleepBase = android.os.SystemClock.elapsedRealtime() - android.os.SystemClock.uptimeMillis() // накопленный сон телефона к началу смены
    val totalBudget = FailoverBudget.totalMs(forced, NetInfo.kind(this) == NetInfo.Kind.MOBILE)
    fun stageMs(want: Long) = FailoverBudget.stageMs(System.currentTimeMillis(), started, totalBudget, want)
    // моменты начала этапов подготовки (для разбивки времени в строке «подготовка»; логика не меняется)
    val prepMarks = ArrayList<Long>(5)
    fun markPrep() { prepMarks += System.currentTimeMillis() - started }
    stage("загрузка конфигов"); markPrep()
    val rows = ConfigRepository.load(storage)
    // все конфиги режима (мёртвые отметки только понижают очередь), а в чёрных списках — ещё и конфиги белых
    stage("сбор очереди"); markPrep()
    val queueTiming = QueueTiming()
    val queueT0 = System.currentTimeMillis()
    val ordered0 = SearchPool.build(this, storage, timing = queueTiming)
        .filter { XrayConfig.supports(it.link) && it.identity != currentId && (it.host.isEmpty() || it.host != currentHost) }
    queueTiming.text(System.currentTimeMillis() - queueT0)?.let { storage.log("$logTag: $it") }
    if (ordered0.isEmpty()) {
        if (forced) {
            setConnected("других серверов нет")
            storage.log("SWITCH: других конфигов нет — остаюсь на [$origTitle]")
        } else {
            nextFailoverAt = System.currentTimeMillis() + failoverBackoffMs
            VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("нет связи, запасных конфигов нет"), link = mainLink, sub = VpnSub.BROKEN))
            storage.log("VPN: запасных конфигов нет")
        }
        return
    }
    val foreignCount = ordered0.count { it.mismatch }
    stage("порядок под приложение"); markPrep()
    val aware = appAwareOrder(ordered0, force = smart)
    // без открытого приложения: лучшие конфиги не должны быть все одного типа (если оператор режет этот тип, поиск впустую уходит на похожие)
    markPrep()
    if (appFit == null) stage("разнообразие очереди")
    val orderedBase = if (appFit == null) ProtocolQuota.diversify(aware) else aware
    // шаг 42: в белых — сначала работавшие в белых здесь за сутки (с карантином в конце группы), потом российские, потом остальное; узкий поиск — только группа 1
    val white = storage.mode == Mode.WHITELIST
    val narrowRun = white && !forced && narrowNext
    narrowNext = false
    val whiteOrdered = if (white) WhiteOrder.order(orderedBase, { it.whiteGroup }) { it.quarantined } else orderedBase
    val narrowList = if (narrowRun) WhiteOrder.narrow(whiteOrdered) { it.whiteGroup } else emptyList()
    val ordered = if (narrowRun && narrowList.isNotEmpty()) narrowList else whiteOrdered
    if (white) storage.log("WHITE: порядок поиска — группа 1 (работали в белых): ${whiteOrdered.count { it.whiteGroup == WhiteOrder.G_WORKED }}, группа 2 (российские): ${whiteOrdered.count { it.whiteGroup == WhiteOrder.G_RUSSIAN }}, группа 3: ${whiteOrdered.count { it.whiteGroup == WhiteOrder.G_REST }}" +
        (if (narrowRun) "; узкий поиск — ${ordered.size} из группы 1" else "") + ", в карантине в группе 1: ${whiteOrdered.count { it.whiteGroup == WhiteOrder.G_WORKED && it.quarantined }}")
    storage.log(
        (if (forced) "SWITCH: принудительная смена, текущий [$origTitle], ищу другой среди ${ordered.size}" else "FAILOVER: [$origTitle] не работает, ищу среди ${ordered.size}") +
            " (не для этого режима $foreignCount, неподходящих для общего VPN ${ordered.count { it.unfit }}), сеть ${NetInfo.label(this)}, режим ${storage.mode.title}"
    )
    // «оценка порядка»: обе тени (обучение и рейтинг-сумма) идут одним этапом, конец этапа — prepMs
    stage("оценка порядка"); markPrep()
    // теневой режим обучения: единая оценка считается рядом с рейтингом и ничего не меняет — только расхождения в журнал
    try {
        val arms = ArmStore.of(java.io.File(storage.base, "bandit.tsv"))
        val netLabel = NetInfo.label(this)
        val v = Shadow.compare(ordered) { arms.arm(netLabel, storage.mode.name, it.link) }
        if (!v.agrees && v.shadowTop != null && v.actualTop != null) {
            storage.log("SHADOW: по рейтингу первый [${v.actualTop.identity.take(40)} · ${ProtocolLearning.kindOf(v.actualTop.link)}], по оценке обучения [${v.shadowTop.identity.take(40)} · ${ProtocolLearning.kindOf(v.shadowTop.link)}]; рейтинговый первый по оценке на месте ${v.actualRankInShadow} (выбор не менялся)")
        }
    } catch (e: Throwable) {
        logCaught(this, "тень обучения", e)
    }
    // тень рейтинга-суммы (шаг 6 разбора): считается рядом с действующим порядком, ничего не выбирает; пишем только расхождения
    try {
        val sv = RankScore.compare(ordered)
        if (!sv.agrees && sv.scoreTop != null && sv.actualTop != null) {
            storage.log("SCORE: по порядку первый [${sv.actualTop.identity.take(40)}: ${RankScore.describe(sv.actualTop).take(120)}], по сумме доводов [${sv.scoreTop.identity.take(40)}: ${RankScore.describe(sv.scoreTop).take(120)}]; первый по порядку у суммы на месте ${sv.actualRankInScore} (оценка ничего не меняет)")
        }
    } catch (e: Throwable) {
        logCaught(this, "тень рейтинга-суммы", e)
    }
    val prepMs = System.currentTimeMillis() - started
    val searchStartedAt = System.currentTimeMillis()
    SwitchTiming.prepText(prepMs, ordered.size, prepMarks, PauseVerdict.sleepMs(android.os.SystemClock.elapsedRealtime() - android.os.SystemClock.uptimeMillis(), sleepBase))?.let { storage.log("$logTag: $it") }
    VpnState.set(VpnStatus(VpnPhase.CONNECTING, mainTitle, note = if (forced) tr("меняю сервер…") else tr("ищу рабочий сервер среди {}…", ordered.size), link = mainLink, sub = VpnSub.SEARCHING))
    val sink = SearchSink(storage, this)
    val gnet = NetInfo.label(this)
    val spareLink = SpareServer.take(gnet, System.currentTimeMillis(), currentId, storage.mode.name)
    val fit = appFit
    val spareCand = spareLink?.let { l -> ordered.firstOrNull { it.link == l } }
    // запасной, найденный заранее, подбирался без учёта приложения: берём его, только если он подходит открытому сейчас приложению
    if (spareCand != null && fit != null && spareCand.identity !in fit) storage.log("FAILOVER: запасной найденный заранее не подходит открытому приложению — ищу под него")
    // «Auto» — выбор самой подписки, страна выхода у него плавает: для сервисов с проверкой региона (Gemini, NotebookLM) запасным не берём
    // (в журнале: после «Notebook закрыт» запасным шёл Auto и сразу же оказывался таким же закрытым)
    val spareIsAutoForGeo = spareCand != null && verifyUrl != null && GeoGate.applies(verifyUrl) &&
        ServerKind.isFloatingExit(LinkParser.parse(spareCand.link)?.title?.let { t -> urlDecode(t) }.orEmpty())
    if (spareIsAutoForGeo) storage.log("FAILOVER: запасной найденный заранее — «Auto», для сервиса с проверкой региона не годится — ищу заново")
    val spareFound = spareCand?.takeIf { !spareIsAutoForGeo && (fit == null || it.identity in fit) }?.let { listOf(Found(it, 0L)) }.orEmpty()
    // Кандидат отвечает (tunnelWorks), но сайт/сервис с проверкой региона на нём всё равно закрыт — пробуем следующего,
    // не засчитывая смену: иначе каждая автосмена «попадает» в сервер, который тут же оказывается таким же нерабочим.
    suspend fun stillBlocked(url: String): Boolean = try {
        val port = LocalProxy.port
        val auth = LocalProxy.auth
        if (port <= 0 || auth == null) false else LocalSocks.get(port, auth, url, connectTimeoutMs = 8_000, readTimeoutMs = 8_000, follow = true, maxRedirects = 8, userAgent = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36").use { r ->
            RegionBlock.closed(r, r.head(65_536))
        }
    } catch (_: Throwable) {
        false // проверить не удалось — не блокируем смену на этом одном основании
    }
    suspend fun tryFound(list: List<Found>): Boolean {
    for (f in list) {
        if (!wantRunning) return true
        stage("проба кандидата [${rows.firstOrNull { it.raw == f.cand.link }?.displayName ?: f.cand.identity}]")
        var ok = try {
            withContext(Dispatchers.IO) { reloadCore(f.cand.link) }
            tunnelWorks() // дважды подряд: один удачный ответ бывает случайным (в логе серверы гасли через 3–6 секунд после выбора)
        } catch (e: Throwable) {
            storage.log("VPN: запасной не запустился: ${e.message}")
            false
        }
        // туннель поднялся, но нужный сервис здесь всё равно закрыт — это не «сервер плохой», а именно отдельная причина,
        // так что не трогаем общую историю/карантин сервера (он подходит другим приложениям) и просто идём к следующему
        var blockedForService = false
        val vUrl = verifyUrl
        if (ok && vUrl != null && withContext(Dispatchers.IO) { stillBlocked(vUrl) }) {
            blockedForService = true
            storage.log((if (forced) "SWITCH" else "FAILOVER") + ": [${rows.firstOrNull { it.raw == f.cand.link }?.displayName ?: f.cand.identity}] отвечает, но сервис, из-за которого искали, здесь тоже закрыт — пробую следующего")
            markServiceClosed(f.cand.link, vUrl, TargetStore(storage.targetsFile).load())
            rememberRegionExit(f.cand.link, vUrl, viaTunnel = true)
            ok = false
        }
        if (!blockedForService) {
            if (!forced) recordHist(f.cand.link, ok)
            if (ok) Quarantine.forgive(f.cand.identity)
            if (!ok) Quarantine.add(f.cand.identity, networkAlive = networkUsable()) // ответил поиску, но через туннель связи нет: не возвращаемся к нему сразу
            if (!ok) storage.log((if (forced) "SWITCH" else "FAILOVER") + ": [${rows.firstOrNull { it.raw == f.cand.link }?.displayName ?: f.cand.identity}] ответил поиску (${msText(f.ms)}), но через туннель связи нет" +
                (if (healthDetail.isNotEmpty()) " (причина: $healthDetail)" else ""))
        }
        if (ok) {
            statTick()
            stat(UsageStats.SWITCHES)
            if (smart) stat(UsageStats.SWITCH_SMART)
            if (appFit != null) stat(UsageStats.SWITCH_APP)
            mainTitle = rows.firstOrNull { it.raw == f.cand.link }?.displayName ?: mainTitle
            storage.saveLastConnection(f.cand.link, mainTitle)
            rememberGood(f.cand.link)
            closeOutage(DowntimeStats.FAILOVER)
            failures = 0
            outage.end()
            failoverBackoffMs = PhoenixVpnService.FAILOVER_BACKOFF_START_MS
            if (!forced) {
                val nowSw = System.currentTimeMillis()
                autoSwitchTimes.removeAll { nowSw - it > SwitchStorm.WINDOW_MS }
                autoSwitchTimes.add(nowSw)
                val hold = SwitchStorm.holdMs(autoSwitchTimes, nowSw)
                if (hold > 0L) {
                    nextFailoverAt = nowSw + hold
                    storage.log("FAILOVER: за 10 минут уже ${autoSwitchTimes.size} автосмен — следующую не раньше чем через ${hold / 1000} с, чтобы не рвать связь пачками")
                }
            }
            homeLink = null // прежний основной сервер не работает — возвращаться на него не нужно
            switchedPkg = ""
            setConnected(SwitchReason.note(if (forced) "сервер сменён" else "нашёл рабочий сервер за ${(System.currentTimeMillis() - started) / 1000} с", switchReason))
            session.onSwitch(serverFailed); DayStats.onSwitch()
            searchEmpty = false; narrowNext = false; deadWaitUntil = 0L; recheckAfterSearch = false
            if (white) storage.log("WHITE: " + WhiteOrder.line((System.currentTimeMillis() - started) / 1000, f.cand.whiteGroup, sink.count))
            if (forced) storage.log("SWITCH: сервер сменён [$origTitle] → [$mainTitle] за ${(System.currentTimeMillis() - started) / 1000} с (${SwitchTiming.text(prepMs, System.currentTimeMillis() - searchStartedAt)})" + CpuUsage.suffix(android.os.Process.getElapsedCpuTime() - cpuStart, System.currentTimeMillis() - started))
            storage.log("VPN: выход нового сервера: " + (ExitStore(storage.exitFile).load()[CheckStore.keyOf(f.cand.link)]?.cc?.let { "$it (проверено)" } ?: "не проверен (страна по названию: ${f.cand.cc.ifEmpty { "?" }})"))
            storage.log("VPN: переключился на запасной [$mainTitle] (${msText(f.ms)}, ${SwitchTiming.text(prepMs, System.currentTimeMillis() - searchStartedAt)}, проверено ${sink.count}; ${sink.statsText()})" + CpuUsage.suffix(android.os.Process.getElapsedCpuTime() - cpuStart, System.currentTimeMillis() - started))
            return true
        }
    }
    return false
    }
    if (spareFound.isNotEmpty()) {
        // сначала быстрая проба временным ядром: мёртвый запасной не должен перезапускать основное ядро (это ещё один обрыв связи)
        stage("запасной (быстрая проверка)")
        val spareAlive = withContext(Dispatchers.IO) { quickAlive(spareFound[0].cand.link) }
        if (spareAlive) {
            storage.log("FAILOVER: пробую запасной сервер, найденный заранее (быстрая проверка прошла)")
            if (tryFound(spareFound)) return
        } else storage.log("FAILOVER: запасной найденный заранее не ответил на быструю проверку — основное ядро не трогаю, ищу дальше")
    }
    // поиск — гонка: побеждает самый быстрый ответивший. Серверы, где открытый сейчас сервис уже открывался, проверяем первым отдельным этапом
    val readyForApp = ReadyFirst.pick(ordered, fit)
    val offlineAtBefore = ModeDetector.offlineAt
    var found: List<Found> = emptyList()
    if (readyForApp.isNotEmpty()) {
        storage.log((if (forced) "SWITCH" else "FAILOVER") + ": под открытое приложение есть ${readyForApp.size} серверов, где сервис уже открывался — проверяю сначала их")
        stage("поиск под приложение")
        found = withContext(Dispatchers.IO) { searchFor(readyForApp, want = 2, budgetMs = stageMs(PhoenixVpnService.FAILOVER_BUDGET_MS / 2).coerceAtLeast(FailoverBudget.MIN_STAGE_MS), sink = sink) }
        if (found.isEmpty()) storage.log((if (forced) "SWITCH" else "FAILOVER") + ": из них никто не отвечает — ищу среди остальных")
    }
    // первый этап закончился на «похоже, нет интернета»: второй этап по тем же серверам даст то же самое, ждать ещё до 2 минут незачем
    val offlineAfterStage = readyForApp.isNotEmpty() && ModeDetector.offlineAt != offlineAtBefore && FailoverGate.offlineRecently(ModeDetector.offlineAt, System.currentTimeMillis())
    if (offlineAfterStage) storage.log((if (forced) "SWITCH" else "FAILOVER") + ": похоже, интернета нет — остальных серверов сейчас не перебираю")
    if (found.isEmpty() && !offlineAfterStage) {
        val ms = stageMs(PhoenixVpnService.FAILOVER_BUDGET_MS)
        if (ms > 0) {
            stage("общий поиск")
            found = withContext(Dispatchers.IO) { searchFor(ordered, want = 2, budgetMs = ms, sink = sink, early = white && !narrowRun) }
            // ранний признак: зарубежное закрыто, российские сайты открываются — общий перебор прекращён, идём по серверам, работавшим в белых (в том числе из карантина), и по российским
            if (found.isEmpty() && lastSearchEarly && wantRunning) {
                val first = ordered.filter { it.whiteGroup == WhiteOrder.G_WORKED }.take(WhiteOrder.NARROW_MAX) + ordered.filter { it.whiteGroup == WhiteOrder.G_RUSSIAN }.take(60)
                if (first.isNotEmpty()) {
                    Quarantine.releaseAll()
                    stage("поиск среди работавших в белых")
                    storage.log("FAILOVER: белые списки — проверяю ${first.size} серверов: работавшие в белых (в т. ч. из карантина) и российские")
                    found = withContext(Dispatchers.IO) { searchFor(first, want = 2, budgetMs = stageMs(PhoenixVpnService.FAILOVER_BUDGET_MS / 2).coerceAtLeast(FailoverBudget.MIN_STAGE_MS), sink = sink) }
                    sink.flush()
                }
            }
        }
        else storage.log((if (forced) "SWITCH" else "FAILOVER") + ": общее время смены (${totalBudget / 1000} с) вышло — остальных серверов не перебираю")
    }
    sink.flush()
    energy("search", sink.count)
    // никто из остальных не отвечает: серверы из карантина получают второй шанс первыми
    val parked = ordered.filter { it.quarantined }
    if (found.isEmpty() && parked.isNotEmpty() && !narrowRun && !lastSearchEarly && wantRunning && stageMs(PhoenixVpnService.FAILOVER_BUDGET_MS / 3) > 0) {
        Quarantine.releaseAll()
        storage.log("FAILOVER: остальные не отвечают — снимаю карантин и проверяю первыми ${parked.size} серверов из него")
        stage("поиск среди серверов из карантина")
        found = withContext(Dispatchers.IO) { searchFor(parked, want = 2, budgetMs = stageMs(PhoenixVpnService.FAILOVER_BUDGET_MS / 3), sink = sink) }
        sink.flush()
    }
    found.drop(1).firstOrNull { fit == null || it.cand.identity in fit }?.let { SpareServer.remember(it.cand.link, it.cand.identity, gnet, System.currentTimeMillis(), storage.mode.name) }
    if (tryFound(found)) return
    // Кандидаты ответили поиску, но через туннель связи не дали (они уже в карантине): пока не вышло общее время смены, ищем дальше
    // среди остальных, до трёх кругов в сумме (журнал 29.11 18:52: один такой кандидат — и «не найден» при нетронутом бюджете).
    val tried = HashSet<String>()
    spareFound.forEach { tried += it.cand.identity }
    found.forEach { tried += it.cand.identity }
    var round = 2
    while (wantRunning && found.isNotEmpty()) {
        val leftMs = totalBudget - (System.currentTimeMillis() - started)
        if (!FailoverGate.retrySearch(round, leftMs)) break
        val rest = ordered.filter { it.identity !in tried }
        if (rest.isEmpty()) break
        storage.log("$logTag: кандидаты не дали связи — ищу дальше (круг $round из ${FailoverGate.MAX_SEARCH_ROUNDS}, осталось ${leftMs / 1000} с)")
        val countBefore = sink.count
        stage("повторный поиск (круг $round)")
        found = withContext(Dispatchers.IO) { searchFor(rest, want = 2, budgetMs = stageMs(PhoenixVpnService.FAILOVER_BUDGET_MS), sink = sink) }
        sink.flush()
        energy("search", sink.count - countBefore)
        found.forEach { tried += it.cand.identity }
        if (tryFound(found)) return
        round++
    }
    // VPN выключают прямо сейчас: поиск оборвался сам (searchFor выходит на первой проверке), это не «сервер не найден»
    if (FailoverGate.abortedByDisconnect(wantRunning)) {
        storage.log("$logTag: смена прервана — VPN выключают")
        return
    }
    // Ничего не нашлось: вероятно, нет интернета вообще. Возвращаем прежний сервер и повторим позже (с растущей паузой).
    // mainLink сам по себе не докажет, что возврат не нужен: если кандидат бросил исключение, reloadCore успел
    // остановить ядро и не дошёл до строки, меняющей mainLink, — ядра тогда нет, хотя mainLink не изменился.
    if (wantRunning && (mainLink != origLink || controller?.isRunning != true)) {
        stage("возврат прежнего сервера")
        try {
            withContext(Dispatchers.IO) { reloadCore(origLink) }
            mainTitle = origTitle
        } catch (e: Throwable) {
            storage.log("VPN: не удалось вернуть прежний сервер: ${e.message}")
        }
    }
    failures = 0
    stat(UsageStats.NO_SERVER)
    if (forced) {
        setConnected("другой сервер не найден — остаюсь на этом")
        storage.log("SWITCH: другой рабочий сервер не найден (проверено ${sink.count} из ${ordered.size} за ${(System.currentTimeMillis() - started) / 1000} с; ${sink.statsText()}) — остаюсь на [$mainTitle]")
        return
    }
    // шаг 42, п. 3: в белых после раннего падения сервера следующий поиск — узкий и через 60–90 с; полный — не чаще прежнего
    val plan = NarrowPlan.afterEmpty(white, lastFellEarly, narrowRun, failoverBackoffMs)
    nextFailoverAt = System.currentTimeMillis() + plan.delayMs
    narrowNext = plan.nextNarrow
    searchEmpty = true
    deadWaitUntil = 0L
    if (plan.nextNarrow) storage.log("FAILOVER: сервер упал вскоре после выбора, а поиск ничего не нашёл — следующий поиск узкий (серверы, работавшие в белых), через ${plan.delayMs / 1000} с")
    if (plan.growBackoff) failoverBackoffMs = (failoverBackoffMs * 2).coerceAtMost(PhoenixVpnService.FAILOVER_BACKOFF_MAX_MS)
    VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("нет связи — повторю позже"), link = mainLink, sub = VpnSub.BROKEN))
    storage.log("VPN: рабочий сервер не найден (проверено ${sink.count} из ${ordered.size} за ${(System.currentTimeMillis() - started) / 1000} с; ${sink.statsText()})")
    if (FailoverGate.offlineRecently(ModeDetector.offlineAt, System.currentTimeMillis())) storage.log("VPN: похоже, интернета нет совсем (отметка «нет сети» поставлена ${(System.currentTimeMillis() - ModeDetector.offlineAt) / 1000} с назад) — полную перепроверку не запускаю, повторю позже")
    else if (OfflineVerdict.skipFullRecheck(lastSearchVerdict)) storage.log("VPN: полную перепроверку не запускаю — российские сайты открываются, закрыты зарубежные адреса, она упёрлась бы в то же")
    else {
        // шаг 42, п. 4: на мобильной сети при выключенном экране перепроверка после неудачного поиска не нужна — отметим и запустим на Wi-Fi или при включении экрана
        val screenOn = getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
        if (!SearchRecheck.runNow(NetInfo.kind(this) == NetInfo.Kind.MOBILE, screenOn)) {
            recheckAfterSearch = true
            storage.log("VPN: полную перепроверку не запускаю — мобильная сеть, экран выключен; запущу на Wi-Fi или когда включится экран")
        } else if (Recheck.enqueueIfDue(this, storage.mode, urgent = true)) storage.log("VPN: запустил полную перепроверку всех конфигов")
    }
}

/** Поиск рабочих серверов отдельными экземплярами ядра; результаты копятся в [sink] и сохраняются для следующих разов. */
internal suspend fun PhoenixVpnService.searchFor(ordered: List<Candidate>, want: Int, budgetMs: Long, sink: SearchSink, early: Boolean = false): List<Found> {
    val gov = GovernedLimits.get(storage)
    val net = NetInfo.label(this)
    lastSearchVerdict = OfflineVerdict.Kind.NOT_SUSPECTED // вердикт относится только к поиску, который идёт сейчас
    if (gov.level(net) > 0) storage.log("SEARCH: сеть $net не любит много параллельных проверок — иду осторожнее (уровень ${gov.level(net)}, TCP ${gov.tcp(net)})")
    gov.begin(net)
    MemInfo.currentPssMb().let { pss -> if (MemGuard.scale(16, pss) < 16) storage.log("MEM: процесс занимает $pss МБ — параллельных проверок меньше (${MemGuard.scale(16, pss)} вместо 16), чтобы систему не пришлось убивать его по памяти") }
    val search = ServerSearch(
        reach = { h, p -> ServerHosts.reach(h, p, PhoenixVpnService.SEARCH_TCP_TIMEOUT_MS) },
        probe = { cfg, url -> ProbeShare.measure(cfg, url) { XrayCore.measureDelay(this, cfg, url, urgent = true) } },
        tcpParallel = ParallelGovernor.capFor(gov.tcp(net), NetInfo.kind(this) == NetInfo.Kind.MOBILE),
        probeParallel = gov.probe(net, CheckLimits.searchParallel(this)),
        maxCandidates = 3_000,
        loadSample = GatewayProbe.sampler(this),
        // «Отключить» или отзыв VPN не должны ждать конца поиска (до 2 минут) — он обрывается на первой же проверке.
        shouldStop = { !wantRunning },
        offlineSuspect = ServerSearch.offlineLimit(NetInfo.kind(this) == NetInfo.Kind.MOBILE),
        // шаг 42, п. 2: только в белых списках; чёрные не меняются
        earlyProbe = if (early) ({ DirectProbe.russiaOpen(EarlySign.RU_SITES) }) else null,
    )
    lastSearchEarly = false
    val searchT0 = System.currentTimeMillis()
    return search.find(ordered, want, budgetMs) { c, ms -> sink.add(c, ms) }.also {
        if (search.throttled > 0) storage.log("SEARCH: роутер отвечал медленно — притормаживал проверки ${search.throttled} раз(а), чтобы не перегружать сеть")
        if (!search.suspectedOffline && gov.finish(net, System.currentTimeMillis())) storage.log("SEARCH: сеть $net выдержала несколько проверок — снимаю ограничение на один уровень")
        gov.save()
        if (search.earlyForeignBlocked) {
            lastSearchEarly = true
            storage.log("SEARCH: " + EarlySign.line(search.earlyFailN, search.earlyRuOpen, EarlySign.RU_SITES))
        }
        val offlineVerdict = OfflineVerdict.decide(search.suspectedOffline, ModeDetector.lastRuOkAt, ModeDetector.lastRuNet, net, System.currentTimeMillis())
        lastSearchVerdict = offlineVerdict
        if (offlineVerdict == OfflineVerdict.Kind.FOREIGN_BLOCKED) {
            // интернет есть, закрыты зарубежные адреса: не ставим «нет сети» и не снижаем число проверок (поиск при этом всё равно останавливается)
            storage.log("SEARCH: " + OfflineVerdict.text(search.offlineFailN, ModeDetector.lastRuOkAt, System.currentTimeMillis()))
        } else if (offlineVerdict == OfflineVerdict.Kind.OFFLINE) {
            // поиск при обрыве начался из-за сбоя связи: сбой был раньше него, и виноватым в обрыве он быть не может (передаём время первой неудачи)
            if (gov.outage(net, System.currentTimeMillis(), outage.since.takeIf { it > 0L } ?: -1L)) storage.log("SEARCH: сеть $net потеряла интернет во время проверок — в следующий раз параллельных проверок будет меньше")
            gov.save()
            ModeDetector.offlineAt = System.currentTimeMillis()
            storage.log("SEARCH: " + SwitchTiming.offlineText(search.offlineLimitUsed, NetInfo.kind(this) == NetInfo.Kind.MOBILE, search.offlineHosts, search.offlineFailN, search.triedTcp, (System.currentTimeMillis() - searchT0) / 1000))
        }
    }
}
