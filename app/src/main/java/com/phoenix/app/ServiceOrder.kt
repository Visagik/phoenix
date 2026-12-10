package com.phoenix.app

// Порядок очереди и быстрые отборы перед сменой сервера: appAwareOrder, rememberGood, quickAlive, prefilterPicks, recordHist. Соседние части (вынесено из ServiceFailover.kt без изменения поведения): ServiceFailover.kt — сама смена и поиск, ServiceSmart.kt — умная смена и «Не работает», ServiceSwitch.kt — ручные переключения и смена режима.

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Учитывает, что открыто сейчас (приложение или сайт в браузере; если открыт сам Phoenix или рабочий стол — то, чем пользовались последние 20 минут):
 * серверы этой цели первыми, затем серверы других недавних приложений, затем остальные; где сервис не открывался — после них,
 * а серверы с выходом в закрытой для сервиса стране (по замеру) — в самом конце.
 */
internal fun PhoenixVpnService.appAwareOrder(list: List<Candidate>, force: Boolean = false): List<Candidate> {
    appFit = null
    if (!force && !settings.appAwareFailover) return list
    val targets = activeTargets()
    val ctx = diagCtx ?: try { AppContext.now(this, targets) } catch (_: Throwable) { null } ?: return list
    // без своей цели (находка Фейбла №2, тот же случай, что и в diagGoogle) приложение Gemini/NotebookLM иначе
    // вообще не участвует в этой упорядочке — DIAG мог бы отметить сервер запретным, но veto.active() здесь
    // никогда не сработает без адреса, по которому его искать
    val checkUrl = ctx.checkUrl ?: GoogleDiag.fallbackCheckUrl(ctx.pkg, ctx.site)
    if (checkUrl == null && ctx.others.isEmpty()) return list
    val primary = ctx.target?.realServers.orEmpty().map { ConfigIdentity.key(it) }.toSet()
    val others = ctx.others.flatMap { it.realServers }.map { ConfigIdentity.key(it) }.toSet()
    val svc = checkUrl?.let { ServiceMatch.serviceFor(it, storage.checkSelection().selected()) }
    val checks = CheckStore(storage.checksFile).load()
    val exits = ExitStore(storage.exitFile).load()
    val url = checkUrl.orEmpty()
    // страны выхода, из которых сервис уже ответил «не поддерживается в регионе» (запомнены на сутки): сервер «на Кипре с выходом NL» тоже в конец
    val learned = learnedRegions()
    val nowMs = System.currentTimeMillis()
    val blocked = { cc: String? -> checkUrl != null && (AppFit.exitBlocked(url, svc, cc) || RegionMemory.blocked(learned, url, cc, nowMs)) }
    // сервер уже отмечен (вручную или DIAG) как закрытый именно для этого сайта — не предлагать его снова первым,
    // иначе пометка в ServiceVeto ничего не меняет в живом выборе (находили, но не чинили)
    val veto = ServiceVeto(storage.vetoFile)
    val vetoed = { c: Candidate -> checkUrl != null && veto.active(c.link, url) }
    val byService = ServiceMatch.order(list, checks, svc)
    // ступень считается один раз на сервер (находка 04.12: тысячи серверов × несколько вызовов × чтение файла veto = 40 с «порядка»)
    val tierOf = java.util.IdentityHashMap<Candidate, Int>(byService.size * 2)
    val byServiceTiers = AppFit.tiers(byService, primary, others, { exits[CheckStore.keyOf(it.link)]?.cc }, blocked, vetoed)
    byService.forEachIndexed { i, c -> tierOf[c] = byServiceTiers[i] }
    val tier = { c: Candidate -> tierOf[c] ?: AppFit.tier(c, primary, others, exits[CheckStore.keyOf(c.link)]?.cc, blocked, vetoed).also { tierOf[c] = it } }
    val arranged = AppFit.arrangeByTier(byService, byServiceTiers)
    // «Auto» подписки: страна выхода плавает, для сервисов с проверкой региона (Gemini, ChatGPT…) такой сервер в самый конец (в журнале 07.11 смена закончилась на «Auto → Оптимальная»)
    val out = if (checkUrl != null && GeoGate.applies(checkUrl)) {
        val (auto, fixed) = arranged.partition { ServerKind.isFloatingExit(LinkParser.parse(it.link)?.title?.let { t -> urlDecode(t) }.orEmpty()) }
        // серверы белых списков (в чёрных они обычно в самом конце очереди) подмешиваем: после каждых двух своих один белый
        val (white, own) = fixed.partition { it.foreign || it.mismatch }
        if (storage.mode == Mode.BLACKLIST && white.isNotEmpty()) {
            storage.log("FAILOVER: для ${ctx.logLabel} закрыты многие обычные серверы — подмешиваю серверы белых списков (${white.size}) через каждые два своих")
            QueueMix.mix(own, white, 2) + auto
        } else fixed + auto
    } else arranged
    appFit = out.filter { c ->
        val t = tier(c)
        t <= 1 || (t == 2 && svc != null && ServiceMatch.groupOf(c, checks, svc) <= 1) // без проверяемого сервиса «подходящими» не считаем все непроверенные серверы (было 1521 из 1677)
    }.map { it.identity }.toSet()
    val demoted = out.count { tier(it) in 3..4 }
    val vetoedCount = out.count { tier(it) == 5 }
    storage.log(
        "FAILOVER: открыто ${ctx.logLabel} — серверов цели ${primary.size}, других недавних приложений ${others.size}" +
            (if (svc != null) ", затем где открывается ${svc.id}" else "") +
            (if (demoted > 0) ", $demoted с закрытой для сервиса страной выхода — в самый конец" else "") +
            (if (vetoedCount > 0) ", $vetoedCount уже отмечены закрытыми именно для этого сайта — в самый конец" else "")
    )
    return out
}

/** Запоминает, что этот сервер работал в текущей сети и режиме: при следующей смене режима он пробуется первым. */
internal fun PhoenixVpnService.rememberGood(link: String) {
    try { LastGoodStore.of(java.io.File(storage.base, "lastgood.tsv")).remember(NetInfo.label(this), storage.mode.name, link, System.currentTimeMillis()) } catch (_: Throwable) { }
}

/**
 * Быстрые варианты проверяются сразу все, отдельными экземплярами ядра, не трогая туннель. Раньше они шли по одному с перезапуском
 * ядра на каждом (журнал 06.11: 34, 102, 171 и 51 с, всего 6 минут без результата).
 * @return варианты, ответившие на проверку, либо null, если предпроверка не удалась (тогда работает прежний перебор)
 */
/**
 * Быстрая проба сервера временным ядром (без перезапуска основного): TCP, затем один замер до gstatic. Блокирующая.
 * [fast] — без повтора по запасному адресу после таймаута: брошенная проба (предпроверка режима отменяет остальные, а замер в ядре Go прервать нельзя)
 * иначе дорабатывала бы двойной таймаут и держала место в лимите срочных проб.
 */
internal fun PhoenixVpnService.quickAlive(link: String, fast: Boolean = true): Boolean {
    val parsed = LinkParser.parse(link)
    var hosts: Map<String, String> = emptyMap()
    if (parsed?.host != null && parsed.port != null) {
        val ip = if (parsed.protocol == "hysteria2") ServerHosts.resolveOnly(parsed.host) else ServerHosts.reach(parsed.host, parsed.port, PhoenixVpnService.SEARCH_TCP_TIMEOUT_MS)
        if (ip == null) return false
        hosts = ServerHosts.hostsFor(parsed.host, ip)
    }
    val cfg = try { XrayConfig.probeConfig(link, hosts) } catch (_: UnsupportedLinkException) { return false }
    val ms = ProbeShare.measure(cfg, CheckServices.BASELINE_URL) { XrayCore.measureDelay(this@quickAlive, cfg, CheckServices.BASELINE_URL, urgent = true, fast = fast) }
    return ms >= 0
}

internal suspend fun PhoenixVpnService.prefilterPicks(picks: List<Pick>): List<Pick>? {
    if (picks.isEmpty()) return emptyList()
    return try {
        // отвечают по-разному: ждём первого рабочего и короткую паузу для остальных, не всех до конца (журнал 20.11: 34 с ожидания, потом всё равно разрыв)
        val found = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        val firstFound = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gate = Semaphore(PhoenixVpnService.MODE_PREFILTER_PARALLEL)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val jobs = picks.map { p ->
                scope.launch {
                    gate.withPermit {
                        if (quickAlive(p.link)) { found[p.link] = true; firstFound.complete(Unit) }
                    }
                }
            }
            scope.launch { jobs.forEach { it.join() }; firstFound.complete(Unit) }
            kotlinx.coroutines.withTimeoutOrNull(PhoenixVpnService.MODE_PREFILTER_MAX_MS) { firstFound.await() }
            if (found.isNotEmpty()) delay(PhoenixVpnService.MODE_PREFILTER_GRACE_MS)
        } finally {
            scope.cancel() // остальные пробы не ждём
        }
        picks.filter { found.containsKey(it.link) }
    } catch (e: Throwable) {
        storage.log("MODE: предпроверка быстрых вариантов не удалась (${e.message}) — иду по одному")
        null
    }
}

/** Опыт приложения: конфиг [link] в текущей сети сработал или нет (и с какой скоростью). Ничего не проверяет сам. */
internal fun PhoenixVpnService.recordHist(link: String, ok: Boolean, mbps: Double = -1.0) {
    try {
        storage.history().record(ConfigIdentity.key(link), NetInfo.label(this), ok, mbps)
        ArmStore.of(java.io.File(storage.base, "bandit.tsv")).record(NetInfo.label(this), storage.mode.name, link, ok, System.currentTimeMillis())
    } catch (_: Throwable) {
    }
}
