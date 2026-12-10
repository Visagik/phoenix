package com.phoenix.app

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Принудительная перепроверка всех конфигов: TCP-отсев, потом настоящая задержка через ядро; итоги идут в проверки и опыт. */
object Recheck {
    /** Подпись ручного запуска: единственное место, где она записана; ручной ли запуск, решает [isManual], а не сравнение текста по месту. */
    const val MANUAL = "вручную"

    fun isManual(reason: String): Boolean = reason == MANUAL

    const val BUDGET_MS = 25 * 60_000L

    /** Без службы переднего плана система обрывает работу через 10 минут: идём частями по 8 и ставим продолжение. */
    const val NO_FOREGROUND_BUDGET_MS = 8 * 60_000L
    const val CONTINUE_REASON = "продолжение"
    const val MAX_CONTINUATIONS = 8
    const val MIN_GAP_MS = 30 * 60_000L
    const val RETRY_DELAY_SEC = 120L

    /** Бюджет лёгкой проверки второго режима (запас белых): не дольше 8 минут. */
    const val SECOND_MODE_BUDGET_MS = 8 * 60_000L

    /** [light] — только отсев «живой»: без проверки сервисов, списка обхода, целей и перелома (проверка второго режима, запас белых). */
    suspend fun runAll(context: Context, mode: Mode, budgetMs: Long = BUDGET_MS, withForeign: Boolean = false, reason: String = MANUAL, light: Boolean = false): String {
        val opN = OpTracker.begin(OpTracker.RECHECK)
        RecheckState.outcome = null
        try { return runAllInner(context, mode, budgetMs, withForeign, reason, opN, light) } finally { OpTracker.end(opN) }
    }

    private suspend fun runAllInner(context: Context, mode: Mode, budgetMs: Long, withForeign: Boolean, reason: String, opN: Int, light: Boolean): String {
        val rTag = OpTracker.tag("RECHECK", opN)
        if (!XrayCore.available) return "ядро недоступно"
        if (!RecheckState.running.compareAndSet(false, true)) return "перепроверка уже идёт"
        val started = System.currentTimeMillis()
        val cpuStart = android.os.Process.getElapsedCpuTime()
        RecheckState.roundOpen = false
        val storage = Storage(context, mode)
        if (NetInfo.kind(context) == NetInfo.Kind.NONE || FailoverGate.offlineRecently(ModeDetector.offlineAt, started)) {
            // без сети все конфиги «не отвечают», и перепроверка испортила бы приоритеты (в логе: живых 0 из 677)
            storage.log("$rTag: пропущена ($reason) — у телефона нет интернета")
            RecheckState.running.value = false; RecheckState.detail.value = null
            return "нет сети"
        }
        val netBefore = NetInfo.label(context)
        try {
            AppSettings(context).lastRecheckAt = started
            val groups0 = SearchPool.groups(context, storage, withForeign)
                .map { (st, list) -> st to list.filter { XrayConfig.supports(it.link) } }
            // режимы не смешиваются (шаг 38, п. 3): конфиги другого режима в перепроверку не идут; конфиг из источников обоих лежит в обеих папках и проверяется как свой
            val scoped = RecheckScope.apply(mode, groups0.map { (st, l) -> st.mode to l })
            val allGroups = groups0.filter { (st, _) -> st.mode == mode }
            val skippedForeign = if (scoped.skippedForeign > 0) scoped.skippedForeign else foreignPoolSize(context, mode)
            val quarantineSkipped = allGroups.sumOf { (_, l) -> l.count { RecheckSkip.quarantined(it) } }
            // круг перепроверки (Н1): уже проверенные в этом круге (та же сеть, не старше 6 часов) пропускаем — следующий запуск идёт дальше, а не с верха списка
            val roundFileOf = { s: Storage -> java.io.File(s.checksFile.parentFile, RecheckRound.FILE_NAME) }
            val resumes = HashMap<Mode, RecheckRound.Round>()
            // шаг 40, п. 9: мобильная сеть + экран выключен + не заряжается — автоматическая перепроверка берёт не больше 50 лучших по рейтингу
            val screenOnNow = try { context.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false } catch (_: Throwable) { true }
            val econCap = MobileEconomy.recheckCap(reason == MANUAL, NetInfo.kind(context) == NetInfo.Kind.MOBILE, screenOnNow, PowerInfo.charging(context))
            fun poolsInner(useResume: Boolean, econ: (List<Candidate>) -> List<Candidate>) = allGroups.map { (st, l) ->
                val ok = l.filterNot { RecheckSkip.quarantined(it) }
                val prev = if (useResume) RecheckRound.load(roundFileOf(st)).takeIf { RecheckRound.resumable(it, netBefore, started) } else null
                if (prev != null) resumes[st.mode] = prev else resumes.remove(st.mode)
                val restRaw = if (prev != null) RecheckRound.remaining(ok, prev.keys) { CheckStore.keyOf(it.link) } else ok
                // источники с долей живых ниже 3 % несколько проверок подряд уходят в конец очереди (шаг 38, п. 8)
                val rest = LowShare.reorder(restRaw, lowIdsOf(st)) { CheckStore.keyOf(it.link) }
                val cut = econ(LiteProfile.capRecheck(rest)) // Lite: только лучшие по рейтингу (список уже отсортирован)
                if (LiteProfile.ON && cut.size < rest.size) storage.log("LITE: в перепроверку взял ${cut.size} лучших из ${rest.size}")
                st to cut
            }
            fun pools(useResume: Boolean): List<Pair<Storage, List<Candidate>>> {
                var capLeft = econCap
                return poolsInner(useResume) { l ->
                    if (capLeft >= l.size) { capLeft -= l.size; l } else { val c = l.take(capLeft.coerceAtLeast(0)); capLeft = 0; storage.log("$rTag: мобильная сеть, экран выключен — беру ${c.size} лучших из ${l.size} (полная перепроверка на Wi-Fi или зарядке)"); c }
                }
            }
            var notQuarantined = pools(true)
            if (resumes.isNotEmpty() && notQuarantined.sumOf { it.second.size } == 0) {
                // прежний круг уже пройден целиком: начинаем новый
                allGroups.forEach { (st, _) -> try { roundFileOf(st).delete() } catch (_: Throwable) { } }
                notQuarantined = pools(false)
            }
            // крупные источники (>500 конфигов) — «скамейка запасных»: проверяются, только если основной части не хватило живых
            // источники с высоким приоритетом (вручную или по авто-оценке) на скамейку не уходят, даже если крупные
            fun highSources(st: Storage): Set<String> = try {
                AutoPriority.effective(SourcePriorities(st.sourcePriorityFile).load(), SourcePriorities(st.sourceAutoPriorityFile).load())
                    .filterValues { it >= SourcePriority.HIGH }.keys
            } catch (_: Exception) { emptySet() }
            val benchGroups = ArrayList<Pair<Storage, List<Candidate>>>()
            val groups = notQuarantined.map { (st, l) ->
                val benchIds = try {
                    if (st.sourceMembersFile.exists()) SourceBench.benchIds(SourceStats.decode(st.sourceMembersFile.readText()), UserSources(st.userSourcesFile).load().toSet(), highSources(st)) else emptySet()
                } catch (_: Exception) { emptySet() }
                val (main, bench) = SourceBench.split(l, benchIds) { CheckStore.keyOf(it.link) }
                if (bench.isNotEmpty()) benchGroups += st to bench
                st to main
            }
            val benchCount = benchGroups.sumOf { it.second.size }
            var totalCount = groups.sumOf { it.second.size }
            if (totalCount == 0) {
                RecheckState.progress.value = "Нет конфигов для проверки"
                RecheckState.outcome = RecheckOutcome(mode, 0, 0, interrupted = false)
                return "нет конфигов"
            }
            for ((m, r) in resumes) Storage(context, m).log(RecheckRound.resumeLine(m, r) { java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.US).format(java.util.Date(it)) })
            storage.log("$rTag: " + RecheckScope.line(mode, totalCount, skippedForeign))
            storage.log(
                "$rTag: старт ($reason), режим ${mode.title}, конфигов $totalCount" +
                    groups.joinToString("") { (st, l) -> ", ${if (st.mode == mode) "свои" else "из режима «${st.mode.title}»"} ${l.size}" } +
                    (if (withForeign) "" else " (только этот режим)") + (if (benchCount > 0) "; запасных из крупных источников $benchCount (проверю, если основных не хватит)" else "") +
                    (if (quarantineSkipped > 0) "; пропущено $quarantineSkipped: недавно мёртвые и в этой сети подряд не работали" else "")
            )
            val reachCache = ConcurrentHashMap<String, String>()
            val done = AtomicInteger()
            val probedJudged = AtomicInteger() // только запуски ядра (ms ≥ 0 и −1): по ним судит RunGuard.hopeless
            val alive = AtomicInteger()
            val tcpDead = AtomicInteger()
            val skippedLive = AtomicInteger()
            var lastDetailAt = 0L
            val guard = RunGuard(Storage(context).mode, NetInfo.label(context)) // режим приложения на старте: перепроверка второго режима не должна считаться устаревшей
            var abortNote = ""
            var userStopped = false
            var budgetCut = false // время вышло, не все дошли до конца: круг остаётся в файле, следующий запуск продолжит
            val trackers = HashMap<Mode, RecheckRound.Tracker>()
            // «перелом» (шаг 38, п. 6): находки живых почти кончились, а живых уже достаточно — общую проверку на время останавливаем (RecheckBreak)
            val breakReq = java.util.concurrent.atomic.AtomicBoolean(false)
            val breaksDone = AtomicInteger(if (light) RecheckBreak.MAX_PER_ROUND else 0)
            val markChecked = AtomicInteger()
            val markAlive = AtomicInteger()
            val doneKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
            var checked = 0
            val queue = ArrayDeque(groups)
            var benchAdded = benchGroups.isEmpty()
            while (true) {
                if (queue.isEmpty()) {
                    if (!benchAdded) {
                        benchAdded = true
                        val tg = try { TargetStore(storage.targetsFile).load() } catch (_: Exception) { emptyList() }
                        val why = SourceBench.reason(alive.get(), SourceBench.activeCount(tg), SourceBench.shortOf(tg))
                        if (why != null) {
                            queue.addAll(benchGroups)
                            totalCount += benchCount
                            storage.log("$rTag: достаю запасных из крупных источников ($benchCount): $why")
                        } else storage.log("$rTag: запасных из крупных источников не трогаю — основных хватило (живых ${alive.get()})")
                    }
                    if (queue.isEmpty()) break
                }
                val (st, list) = queue.removeFirst()
                val left = budgetMs - (System.currentTimeMillis() - started)
                if (left <= 0) budgetCut = true
                if (left <= 0 || list.isEmpty()) continue
                val sink = SearchSink(st, context)
                val tracker = trackers.getOrPut(st.mode) {
                    val prev = resumes[st.mode]
                    RecheckRound.Tracker(roundFileOf(st), prev?.startedAt ?: started, netBefore, prev?.keys.orEmpty())
                }
                sink.onFlushed = { items -> tracker.add(items.map { CheckStore.keyOf(it.first.link) }); tracker.save() }
                val speed = AppSettings(context).recheckSpeed
                val probeBase = LiteProfile.probeCap(RecheckSpeed.probes(speed, CheckLimits.searchParallel(context)))
                val gov = GovernedLimits.get(st)
                val govNet = NetInfo.label(context)
                gov.begin(govNet)
                // ручной запуск и «Быстрая» — выбор человека: уровень, накопленный из-за сбоев сети, урезает их слабее
                val lvlCap = when { speed == RecheckSpeed.FAST -> 0; Recheck.isManual(reason) -> 1; else -> ParallelGovernor.MAX_LEVEL }
                val detailTcp = minOf(LiteProfile.tcpCap(RecheckSpeed.tcpCap(speed)), ParallelGovernor.capFor(gov.tcp(govNet, lvlCap), NetInfo.kind(context) == NetInfo.Kind.MOBILE))
                val detailProbe = gov.probe(govNet, ColdStart.recheckParallel(probeBase, AppSettings(context).lastSuccessAt), lvlCap)
                MemInfo.log(context, "перепроверка: старт, конфигов ${list.size}")
                val search = ServerSearch(
                    reach = { h, p ->
                        val key = "$h:$p"
                        val cached = reachCache[key]
                        if (cached != null) cached.ifEmpty { null }
                        else (ServerHosts.reach(h, p, RecheckSpeed.reachMs(speed))).also { reachCache[key] = it ?: "" }
                    },
                    probe = { cfg, url -> ProbeShare.measure(cfg, url) { XrayCore.measureDelay(context, cfg, url, fast = mode == Mode.BLACKLIST) } },
                    tcpParallel = minOf(LiteProfile.tcpCap(RecheckSpeed.tcpCap(speed)), ParallelGovernor.capFor(gov.tcp(govNet, lvlCap), NetInfo.kind(context) == NetInfo.Kind.MOBILE)),
                    probeParallel = gov.probe(govNet, ColdStart.recheckParallel(probeBase, AppSettings(context).lastSuccessAt), lvlCap),
                    maxCandidates = 20_000,
                    onePerHost = false,
                    loadSample = GatewayProbe.sampler(context),
                    shouldStop = { StopRequest.requestedSince(started) || breakReq.get() || guard.stale(Storage(context).mode, NetInfo.label(context)) || RunGuard.hopeless(probedJudged.get(), alive.get()) },
                    offlineSuspect = ServerSearch.offlineLimit(NetInfo.kind(context) == NetInfo.Kind.MOBILE),
                    hostStrikes = RecheckSkip.HOST_STRIKES,
                )
                ProbeStats.begin() // этап 0: пять строк диагностики проб в конце прохода
                try {
                search.find(list, want = Int.MAX_VALUE, budgetMs = left) { c, ms ->
                    sink.add(c, ms)
                    doneKeys.add(CheckStore.keyOf(c.link))
                    if (ms >= 0) alive.incrementAndGet()
                    if (ms == ServerSearch.TCP_FAIL) tcpDead.incrementAndGet()
                    if (ms == ServerSearch.HOST_SKIPPED) skippedLive.incrementAndGet()
                    if (ms >= 0 || ms == -1L) probedJudged.incrementAndGet()
                    val n = done.incrementAndGet()
                    if (n - markChecked.get() >= RecheckBreak.WINDOW) {
                        if (RecheckBreak.decide(n, alive.get(), markChecked.get(), markAlive.get(), breaksDone.get())) breakReq.set(true)
                        else { markChecked.set(n); markAlive.set(alive.get()) } // окно скользит по кругу
                    }
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastDetailAt >= 700 || n == totalCount) {
                        lastDetailAt = nowMs
                        val a = alive.get()
                        val td = tcpDead.get()
                        val sk = skippedLive.get()
                        RecheckState.detail.value = RecheckDetail(
                            total = totalCount, done = n, alive = a, tcpFailed = td, probeFailed = (n - a - td - sk).coerceAtLeast(0), skipped = sk,
                            quarantined = quarantineSkipped, elapsedMs = nowMs - started, speed = speed, tcpParallel = detailTcp, probeParallel = detailProbe,
                            level = gov.level(govNet), foreign = st.mode != mode,
                        )
                    }
                    if (n % 25 == 0) {
                        val eta = ActivityText.etaSeconds(n, totalCount, System.currentTimeMillis() - started)
                        RecheckState.progress.value = tr("Перепроверка: {} из {} ({}%), живых {}", n, totalCount, ActivityText.percent(n, totalCount), alive.get()) +
                            (when {
                                eta < 0 -> ""
                                eta < 60 -> " · " + tr("осталось ~{} с", eta)
                                eta < 3600 -> " · " + tr("осталось ~{} мин", (eta + 30) / 60)
                                else -> " · " + tr("осталось ~{} ч {} мин", eta / 3600, (eta % 3600) / 60)
                            })
                    }
                    if (sink.pending >= 150) sink.flush()
                }
                } finally {
                    // и при отмене (система остановила работу) последние результаты не теряются: запись синхронная
                    sink.flush()
                    ProbeStats.end()
                }
                if (!search.finished && !search.aborted && !search.suspectedOffline) budgetCut = true
                val offlineNow = search.suspectedOffline
                MemInfo.log(context, "перепроверка: конец")
                st.log("$rTag: итог по этапам — хостов проверено по TCP ${search.triedTcp} (не открылись ${search.tcpFailed}), запусков ядра ${search.probed}, ответов без запуска (ProbeShare) ${ProbeShare.saved}, пропущено по адресу ${search.hostSkipped}")
                st.log("$rTag: время по этапам — TCP в среднем ${if (search.triedTcp > 0) search.tcpMsTotal / search.triedTcp else 0} мс на хост, проба через ядро в среднем ${if (search.probed > 0) search.probeMsTotal / search.probed else 0} мс (живые ${if (search.probeOkCount > 0) search.probeOkMsTotal / search.probeOkCount else 0} мс ×${search.probeOkCount}, мёртвые ${if (search.probed > search.probeOkCount) (search.probeMsTotal - search.probeOkMsTotal) / (search.probed - search.probeOkCount) else 0} мс ×${(search.probed - search.probeOkCount).coerceAtLeast(0)}), притормаживал из-за нагрузки роутера ${search.throttled} раз, параллельно TCP ${ParallelGovernor.capFor(gov.tcp(govNet, lvlCap), NetInfo.kind(context) == NetInfo.Kind.MOBILE)}, проб ${gov.probe(govNet, probeBase, lvlCap)}, скорость ${speed}, уровень сети ${gov.level(govNet)}")
                ProbeStats.lines(detailProbe, govNet).forEach { st.log("$rTag: $it") }
                val offlineVerdict = OfflineVerdict.decide(offlineNow, ModeDetector.lastRuOkAt, ModeDetector.lastRuNet, govNet, System.currentTimeMillis())
                if (offlineVerdict == OfflineVerdict.Kind.FOREIGN_BLOCKED) {
                    // российские открывались в этой сети: интернет есть, закрыты зарубежные адреса — не «нет сети» и не снижаем число проверок
                    st.log("$rTag: " + OfflineVerdict.text(search.offlineFailN, ModeDetector.lastRuOkAt, System.currentTimeMillis()))
                } else if (offlineNow) {
                    // серверы подряд не открыли TCP — вероятнее всего, нет интернета у телефона, а не умерли серверы: ограничение не снимаем, а ужесточаем
                    if (gov.outage(govNet, System.currentTimeMillis(), startedAt = search.firstFailAt.takeIf { it > 0 } ?: -1L)) st.log("$rTag: сеть $govNet потеряла интернет во время перепроверки — в следующий раз параллельных проверок будет меньше")
                    ModeDetector.offlineAt = System.currentTimeMillis()
                } else gov.finish(govNet, System.currentTimeMillis())
                gov.save()
                if (search.throttled > 0) st.log("$rTag: роутер отвечал медленно — притормаживал проверки ${search.throttled} раз(а)")
                checked += sink.count
                if (breakReq.get() && !offlineNow && !StopRequest.requestedSince(started)) {
                    breakReq.set(false)
                    breaksDone.incrementAndGet()
                    val rest = list.filter { CheckStore.keyOf(it.link) !in doneKeys }
                    st.log("$rTag: перелом — живых ${alive.get()}, в последних ${RecheckBreak.WINDOW} проверенных меньше 1 на ${RecheckBreak.PER_ALIVE}; проверяю цели на найденных живых, потом продолжу (осталось ${rest.size})")
                    try {
                        val firstRun = AppSettings(context).onboardStartedAt > 0L
                        val wait = RecheckBreak.waitMs(firstRun)
                        if (wait > 0L) { RecheckState.progress.value = tr("Первый запуск: даю выбрать цели…"); kotlinx.coroutines.delay(wait) }
                        RecheckState.progress.value = tr("Проверяю цели на найденных живых…")
                        val t = TargetsRunner.run(context, withSpeed = false) // по очереди: общая проверка в это время стоит
                        st.log("$rTag: перелом — цели проверены: ${t.take(120)}")
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        st.log("$rTag: перелом — цели не проверены: ${e.javaClass.simpleName}")
                    }
                    if (rest.isNotEmpty()) queue.addFirst(st to rest)
                    continue
                }
                if (offlineNow) {
                    abortNote = if (offlineVerdict == OfflineVerdict.Kind.FOREIGN_BLOCKED) "дальше искать бессмысленно: зарубежные адреса закрыты, интернет есть" else "похоже, у телефона нет интернета"
                    st.log("$rTag: прервана — серверы подряд не открыли TCP, ${abortNote}")
                    break
                }
                if (search.aborted && StopRequest.requestedSince(started)) {
                    userStopped = true
                    st.log("$rTag: остановлена вами — проверено ${sink.count} серверов, результаты сохранены")
                    break
                }
                if (search.aborted) {
                    abortNote = RunGuard.abortReason(guard.stale(Storage(context).mode, NetInfo.label(context)), probedJudged.get(), alive.get())
                    // «ни один не ответил» — серверы мертвы или замер сам прямой канал? Проверяем прямым замером: если и он ничего не открыл,
                    // виноват канал (журнал 22.11: 207 из 207 за 25 с сразу после сбора), и перепроверку повторим через две минуты
                    if (RunGuard.hopeless(probedJudged.get(), alive.get()) && !guard.stale(Storage(context).mode, NetInfo.label(context))) {
                        val counts = ModeDetector.measureConfirmed(context)
                        if (BlockDetector.classify(counts) == BlockType.OFFLINE) {
                            abortNote = "прямой канал замер (замер напрямую тоже ничего не открыл) — повторю через 2 мин"
                            ModeDetector.offlineAt = System.currentTimeMillis()
                            if (reason != "повтор") enqueueRetry(context, mode)
                        }
                    }
                    st.log("$rTag: прервана — $abortNote")
                    break
                }
            }
            // прервана — результаты следующих этапов были бы ложными (журнал 05.11 11:01: после «прервана» — «SVC: … рабочих 0», «BYPASS: напрямую не открылось ничего»)
            val interrupted = abortNote.isNotEmpty()
            RadioLog.add(RadioCounter.Kind.RECHECK, requests = done.get())
            if (!interrupted && !budgetCut && !userStopped) try { updateLowShare(context, storage) } catch (_: Throwable) { }
            // круг дошёл до конца (или вы его остановили) — файл круга не нужен; иначе остаётся, и следующий запуск продолжит
            RecheckState.roundOpen = budgetCut && !interrupted && !userStopped
            if ((!interrupted && !budgetCut) || userStopped) allGroups.forEach { (st, _) -> try { roundFileOf(st).delete() } catch (_: Throwable) { } }
            else if (budgetCut && !interrupted) trackers.values.firstOrNull()?.let { storage.log("$rTag: круг не закончен (проверено ${it.count} в этом круге), следующий запуск продолжит с этого места") }
            if (interrupted) storage.log("$rTag: сервисы, список обхода и приоритеты не трогаю — перепроверка прервана")
            try {
                if (!interrupted && !userStopped && !budgetCut && budgetMs - (System.currentTimeMillis() - started) > 0) {
                    RecheckState.progress.value = "Проверяю сервисы у рабочих конфигов…"
                    if (!light) AutoServices.run(context, storage)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                storage.log("SVC: ошибка автопроверки сервисов: ${e.message}")
            }
            try {
                if (!interrupted && !light && !StopRequest.requestedSince(started)) DirectProbe.run(context, storage, onlyDue = true)
            } catch (e: Exception) {
                storage.log("BYPASS: ошибка проверки списка обхода: ${e.message}")
            }
            try {
                if (interrupted) {
                    // приоритеты по прерванному итогу не меняем
                } else if (RecheckGuard.suspicious(alive.get(), if (userStopped) checked.coerceAtLeast(1) else totalCount) || RecheckGuard.networkChanged(netBefore, NetInfo.label(context))) {
                    storage.log("PRIO: приоритеты не меняю — итог перепроверки ненадёжен (живых ${alive.get()} из $totalCount, сеть было $netBefore, стало ${NetInfo.label(context)})")
                } else AutoPriority.update(storage)
            } catch (e: Exception) {
                storage.log("PRIO: ошибка авто-приоритетов: ${e.message}")
            }
            val seconds = (System.currentTimeMillis() - started) / 1000
            val stoppedByUser = userStopped || StopRequest.requestedSince(started)
            val summary = "проверено $checked из $totalCount, живых ${alive.get()}, за $seconds с" + (if (abortNote.isNotEmpty()) " (прервана: $abortNote)" else "") + (if (stoppedByUser) " (остановлена вами, результаты сохранены)" else "")
            RecheckState.outcome = RecheckOutcome(mode, checked, alive.get(), interrupted || stoppedByUser)
            BgLimitsProbe.check(context, storage)
            DayStats.onRecheck()
            storage.log("$rTag: $summary" + CpuUsage.suffix(android.os.Process.getElapsedCpuTime() - cpuStart, System.currentTimeMillis() - started))
            LocalSocks.statsLine()?.let { storage.log(it) }
            RecheckState.progress.value = "Перепроверка завершена: $summary"
            PlanBus.notifyChanged()
            try {
                // после прерывания по отсутствию интернета цели не перепроверяем (повторится при появлении сети); после смены сети или режима — можно
                if (!light && !stoppedByUser && (!interrupted || guard.stale(Storage(context).mode, NetInfo.label(context)))) TargetsWorker.enqueueAfterRefresh(context) // свежие проверки — повод обновить серверы целей
            } catch (_: Exception) {
            }
            return summary
        } finally {
            RecheckState.running.value = false; RecheckState.detail.value = null
        }
    }

    /**
     * После круга своего режима (шаг 38, пп. 2 и 7): ручной запуск и раз в сутки при чёрных проверяют ещё и второй режим — лёгким отсевом «живой»,
     * с тем же лимитом мобильного трафика; в белых, если живых нет вовсе, — одно уведомление (не чаще раза в час) и внеочередной сбор белых.
     */
    suspend fun afterRound(context: Context, mode: Mode, reason: String) {
        val settings = AppSettings(context)
        val now = System.currentTimeMillis()
        try {
            if (mode == Mode.WHITELIST) { warnWhiteEmpty(context, mode); return }
            if (LiteProfile.ON || reason.contains("второй режим")) return
            val due = WhiteReserve.due(mode, LiteProfile.ON, settings.whiteReserveAt, now)
            if (!isManual(reason) && !due) return
            val other = Mode.entries.first { it != mode }
            if (Storage(context, other).latestClean() == null) return
            if (BackgroundBudgetGate.exhausted(context)) { Storage(context, mode).log("RECHECK: второй режим (${other.title}) пропущен — суточный лимит мобильного трафика"); return }
            if (NetInfo.kind(context) == NetInfo.Kind.NONE) return
            if (other == Mode.WHITELIST) settings.whiteReserveAt = now
            Storage(context, mode).log("RECHECK: теперь лёгкая проверка второго режима — ${other.title}")
            runAll(context, other, budgetMs = SECOND_MODE_BUDGET_MS, withForeign = false, reason = "$reason, второй режим", light = true)
            if (other == Mode.WHITELIST) warnWhiteEmpty(context, other) // запас белых: если живых нет вовсе — одно уведомление и внеочередной сбор
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            logCaught(context, "перепроверка: второй режим", e)
        }
    }

    /** По явным числам итога (`RecheckState.outcome`), а не по тексту: круг дошёл до конца и живых 0 → уведомление (не чаще раза в час) и сбор белых. */
    private fun warnWhiteEmpty(context: Context, mode: Mode) {
        val settings = AppSettings(context)
        val now = System.currentTimeMillis()
        val outcome = RecheckState.outcome ?: return
        if (outcome.mode != mode || !WhiteEmpty.shouldWarn(outcome, settings.whiteWarnAt, now)) return
        settings.whiteWarnAt = now
        Storage(context, mode).log("WHITE: в белых нет рабочих серверов (проверено ${outcome.checked}, живых 0) — обновляю список (внеочередной сбор белых)")
        notifyWhiteEmpty(context)
        Scheduler.enqueue(context, Scheduler.WHITE_EMPTY)
    }

    private fun notifyWhiteEmpty(context: Context) {
        try {
            NotifChannels.ensure(context, "phoenix_white", tr("Phoenix: белые списки"), NotificationManager.IMPORTANCE_LOW)
            val n = androidx.core.app.NotificationCompat.Builder(context, "phoenix_white")
                .setSmallIcon(R.drawable.ic_stat_search)
                .setContentTitle("Phoenix")
                .setContentText(tr("В белых нет рабочих серверов, обновляю список"))
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java)?.notify(4714, n)
        } catch (_: Throwable) { }
    }

    /** Сколько конфигов в пуле другого режима (для строки журнала «белых M пропущено»): строки последнего чистого файла, без ранжирования. */
    private fun foreignPoolSize(context: Context, mode: Mode): Int = try {
        Mode.entries.filter { it != mode }.sumOf { m -> Storage(context, m).latestClean()?.readLines()?.count { it.contains("://") && !it.startsWith("#") } ?: 0 }
    } catch (_: Throwable) { 0 }

    /** Ключи конфигов, которые есть только в источниках с низкой долей живых (серии из [LowShare]). */
    private fun lowIdsOf(st: Storage): Set<String> = try {
        if (!st.lowShareFile.exists() || !st.sourceMembersFile.exists()) emptySet()
        else LowShare.lowIds(SourceStats.decode(st.sourceMembersFile.readText()), LowShare.flagged(LowShare.decode(st.lowShareFile.readText())))
    } catch (_: Throwable) { emptySet() }

    /** Раз в сутки по итогам полного круга обновляем серии «мало живых»: доля = живых / проверено по каждому источнику. */
    private fun updateLowShare(context: Context, st: Storage) {
        val today = java.time.LocalDate.now().toString()
        val settings = AppSettings(context)
        if (settings.lowShareDay == today || !st.sourceMembersFile.exists()) return
        val members = SourceStats.decode(st.sourceMembersFile.readText())
        val checks = CheckStore(st.checksFile).load()
        val stats = members.mapValues { (_, ids) ->
            val known = ids.mapNotNull { checks[it] }
            known.count { !it.dead } to known.size
        }
        val prev = if (st.lowShareFile.exists()) LowShare.decode(st.lowShareFile.readText()) else emptyMap()
        val next = LowShare.update(prev, stats)
        st.lowShareFile.writeTextAtomic(LowShare.encode(next))
        settings.lowShareDay = today
        val flagged = LowShare.flagged(next)
        if (flagged.isNotEmpty()) st.log("SOURCES: мало живых (< ${LowShare.PERCENT.toInt()} % ${LowShare.STREAK} проверки подряд), ушли в конец очереди: ${SourceStats.shortNames(flagged.toList()).values.joinToString()}")
    }

    /** Только приложения (сервисы) у уже рабочих конфигов: без TCP-отсева и без полной перепроверки всех конфигов. */
    suspend fun runServices(context: Context, mode: Mode, reason: String = MANUAL): String {
        val opN = OpTracker.begin(OpTracker.SERVICES)
        try { return runServicesInner(context, mode, reason) } finally { OpTracker.end(opN) }
    }

    private suspend fun runServicesInner(context: Context, mode: Mode, reason: String): String {
        if (!XrayCore.available) return "ядро недоступно"
        if (!RecheckState.running.compareAndSet(false, true)) return "перепроверка уже идёт"
        val storage = Storage(context, mode)
        val startedSvc = System.currentTimeMillis()
        try {
            if (NetInfo.kind(context) == NetInfo.Kind.NONE || FailoverGate.offlineRecently(ModeDetector.offlineAt, System.currentTimeMillis())) {
                storage.log("SVC: перепроверка приложений пропущена ($reason) — у телефона нет интернета")
                return "нет сети"
            }
            RecheckState.progress.value = "Проверяю приложения у рабочих конфигов…"
            storage.log("SVC: перепроверка только приложений ($reason)")
            val n = AutoServices.run(context, storage, limit = 60, all = true)
            val text = if (n == 0) "Нет рабочих конфигов для проверки приложений (сначала «Перепроверить всё»)" else "Приложения проверены у $n конфигов"
            RecheckState.progress.value = text
            PlanBus.notifyChanged()
            try {
                if (!StopRequest.requestedSince(startedSvc)) TargetsWorker.enqueue(context)
            } catch (_: Exception) {
            }
            return text
        } finally {
            RecheckState.running.value = false; RecheckState.detail.value = null
        }
    }

    fun enqueueServices(context: Context, mode: Mode) {
        val request = OneTimeWorkRequestBuilder<RecheckWorker>()
            .setConstraints(constraints())
            .setInputData(workDataOf(RecheckWorker.KEY_MODE to mode.name, RecheckWorker.KEY_ONLY_SERVICES to true))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        RecheckState.progress.value = "Проверка приложений запущена…"
        WorkManager.getInstance(context).enqueueUniqueWork("phoenix_recheck", ExistingWorkPolicy.KEEP, request)
    }

    /** «Только Wi-Fi» — требование, которое проверяет сама перепроверка при старте. Раньше это было ограничение WorkManager
     *  (UNMETERED/CONNECTED), и когда включался VPN, сеть по ограничению «менялась», работа останавливалась и начиналась заново
     *  (журнал 22.11: подключение во время перепроверки сбрасывало её без единой строки в журнале). */
    private fun wifiOnly(context: Context, manual: Boolean): Boolean {
        val st = AppSettings(context)
        return WifiOnlyPolicy.effective(st.wifiOnly, manual, st.lastSuccessAt, System.currentTimeMillis())
    }

    // Шаг 37 (BATTERY_AUDIT №3): раньше NOT_REQUIRED — без сети задача стартовала и сразу заканчивалась (строка 48 ниже).
    // OfflineVerdict работает внутри уже идущей проверки по её замерам и сам запуск без сети не требует, поэтому CONNECTED безопасен.
    private fun constraints(): Constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Запустить в фоне (переживает закрытие экрана). Повторный запуск, пока идёт прежний, ничего не делает. */
    fun enqueue(context: Context, mode: Mode, withForeign: Boolean = false, reason: String = MANUAL) {
        val request = OneTimeWorkRequestBuilder<RecheckWorker>()
            .setConstraints(constraints())
            .setInputData(workDataOf(RecheckWorker.KEY_MODE to mode.name, RecheckWorker.KEY_FOREIGN to withForeign, RecheckWorker.KEY_REASON to reason, RecheckWorker.KEY_WIFI_ONLY to wifiOnly(context, Recheck.isManual(reason))))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        RecheckState.progress.value = "Перепроверка запущена…"
        WorkManager.getInstance(context).enqueueUniqueWork("phoenix_recheck", ExistingWorkPolicy.KEEP, request)
    }

    /** Продолжение круга после части без службы переднего плана: [part] — номер части (не больше [MAX_CONTINUATIONS]). */
    fun enqueueContinuation(context: Context, mode: Mode, withForeign: Boolean, part: Int) {
        if (part > MAX_CONTINUATIONS) return
        val request = OneTimeWorkRequestBuilder<RecheckWorker>()
            .setConstraints(constraints())
            .setInitialDelay(15, java.util.concurrent.TimeUnit.SECONDS)
            .setInputData(workDataOf(RecheckWorker.KEY_MODE to mode.name, RecheckWorker.KEY_FOREIGN to withForeign, RecheckWorker.KEY_REASON to "$CONTINUE_REASON $part", RecheckWorker.KEY_WIFI_ONLY to wifiOnly(context, false)))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("phoenix_recheck_cont", ExistingWorkPolicy.REPLACE, request)
    }

    /** Повтор прерванной перепроверки через [RETRY_DELAY_SEC] секунд (один раз: у повтора причина «повтор»). */
    fun enqueueRetry(context: Context, mode: Mode) {
        val request = OneTimeWorkRequestBuilder<RecheckWorker>()
            .setConstraints(constraints())
            .setInitialDelay(RETRY_DELAY_SEC, java.util.concurrent.TimeUnit.SECONDS)
            .setInputData(workDataOf(RecheckWorker.KEY_MODE to mode.name, RecheckWorker.KEY_FOREIGN to false, RecheckWorker.KEY_REASON to "повтор", RecheckWorker.KEY_WIFI_ONLY to wifiOnly(context, false)))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("phoenix_recheck_retry", ExistingWorkPolicy.REPLACE, request)
    }

    /** Сам запускать, когда запасной не нашёлся: не чаще раза в [MIN_GAP_MS] и только если это не отключено в настройках. */
    fun enqueueIfDue(context: Context, mode: Mode, reason: String = "авто", urgent: Boolean = false): Boolean {
        val settings = AppSettings(context)
        if (!settings.autoRecheck || RecheckState.running.value) return false
        if (!urgent && NetFlap.busy(System.currentTimeMillis())) return false // сеть меняется часто — подождать
        // тяжёлое делаем на зарядке; срочное (запасной не нашёлся) — сразу
        if (!urgent && !PowerInfo.heavyAllowed(context, settings.lastRecheckAt)) return false
        if (System.currentTimeMillis() - settings.lastRecheckAt < MIN_GAP_MS) return false
        enqueue(context, mode, withForeign = mode == Mode.BLACKLIST && !LiteProfile.ON, reason = reason) // авто: в чёрных списках — и конфиги белых (как раньше)
        return true
    }
}

class RecheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        var mode = Mode.entries.firstOrNull { it.name == inputData.getString(KEY_MODE) } ?: Storage(applicationContext).mode
        // автоматическая перепроверка не тратит больше суточного лимита по мобильной сети; ручная и поиск сервера при обрыве не ограничиваются
        val autoRun = !inputData.getBoolean(KEY_ONLY_SERVICES, false) && !Recheck.isManual(inputData.getString(KEY_REASON) ?: Recheck.MANUAL)
        if (autoRun && BackgroundBudgetGate.exhausted(applicationContext)) return Result.success()
        // условия запуска (раньше — ограничения WorkManager): нет сети или нужен Wi-Fi, а сейчас мобильная — подождать и повторить
        val kind = NetInfo.kind(applicationContext)
        if (kind == NetInfo.Kind.NONE || (inputData.getBoolean(KEY_WIFI_ONLY, false) && kind == NetInfo.Kind.MOBILE)) return Result.retry()
        // перепроверка (и ручная тоже) не идёт в режиме «по умолчанию»: сначала определяем тип блокировок в этой сети
        if (ModeFirst.ensure(applicationContext)) mode = Storage(applicationContext).mode
        try {
            if (inputData.getBoolean(KEY_ONLY_SERVICES, false)) {
                Recheck.runServices(applicationContext, mode)
                return Result.success()
            }
            // Н1: служба переднего плана снимает лимит фоновой задачи (10 минут): раньше система обрывала перепроверку на 10-й минуте
            val reason = inputData.getString(KEY_REASON) ?: Recheck.MANUAL
            val fg = try {
                setForeground(getForegroundInfo())
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: IllegalStateException) { // на Android 12+ из фона: ForegroundServiceStartNotAllowedException (API 31) — это IllegalStateException
                Storage(applicationContext).log("RECHECK: без службы переднего плана (${e.javaClass.simpleName}) — иду частями по ${Recheck.NO_FOREGROUND_BUDGET_MS / 60_000} мин")
                false
            } catch (e: SecurityException) {
                Storage(applicationContext).log("RECHECK: без службы переднего плана (${e.javaClass.simpleName}) — иду частями по ${Recheck.NO_FOREGROUND_BUDGET_MS / 60_000} мин")
                false
            }
            val withForeign = inputData.getBoolean(KEY_FOREIGN, false)
            Recheck.runAll(applicationContext, mode, budgetMs = if (fg) Recheck.BUDGET_MS else Recheck.NO_FOREGROUND_BUDGET_MS, withForeign = withForeign, reason = reason)
            val roundOpen = RecheckState.roundOpen // дальше идёт проверка второго режима и перезапишет отметку
            if (!roundOpen) Recheck.afterRound(applicationContext, mode, reason)
            if (!fg && roundOpen) {
                val part = (reason.removePrefix(Recheck.CONTINUE_REASON).trim().toIntOrNull() ?: 0) + 1
                Recheck.enqueueContinuation(applicationContext, mode, withForeign, part)
            }
            return Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            // систему или WorkManager остановили работу: без этой строки перепроверка пропадала бесследно
            val why = if (android.os.Build.VERSION.SDK_INT >= 31) "причина ${stopReason}" else "причина неизвестна"
            try { Storage(applicationContext).log("RECHECK: работа остановлена системой ($why) — сеть ${NetInfo.label(applicationContext)}") } catch (_: Throwable) {}
            throw e
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        NotifChannels.ensure(applicationContext, CHANNEL_ID, tr("Phoenix: перепроверка"), NotificationManager.IMPORTANCE_LOW)
        val notification = androidx.core.app.NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Phoenix")
            .setContentText(tr("Перепроверяю конфиги…"))
            .setOngoing(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val KEY_MODE = "mode"
        const val KEY_ONLY_SERVICES = "only_services"
        const val KEY_FOREIGN = "foreign"
        const val KEY_REASON = "reason"
        const val KEY_WIFI_ONLY = "wifi_only"
        private const val CHANNEL_ID = "phoenix_recheck"
        // другое число, чем у уведомления VPN (4712): иначе на Android 10-11 срочная задача перепроверки
        // подменяет уведомление VPN своим, и кнопки «Отключить»/«Сменить сервер» пропадают до смены статуса
        private const val NOTIFICATION_ID = 4713
    }
}
