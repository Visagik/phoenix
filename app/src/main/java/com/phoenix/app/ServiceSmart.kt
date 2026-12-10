package com.phoenix.app

// Умная смена и «Не работает»: smartSwitch, fixCurrent, vetoCurrent, oracleClosed, markServiceClosed, openAppLabel. Соседние части (вынесено из ServiceFailover.kt без изменения поведения): ServiceFailover.kt — сама смена и поиск, ServiceOrder.kt — порядок очереди, ServiceSwitch.kt — ручные переключения и смена режима.

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Название открытого сейчас приложения из целей (или пусто) — для умной смены. */
internal fun PhoenixVpnService.openAppLabel(): String {
    val ctx = try { AppContext.now(this, activeTargets()) } catch (_: Throwable) { null } ?: return ""
    return ctx.label
}

/**
 * «Умная смена»: не ждёт отказа по таймеру, а сама разбирается. Принудительно проверяет сеть напрямую и туннель, и если
 * проблема в сервере (или вы просите лучший) — подбирает сервер под открытое сейчас приложение. Если нет сети или у сети
 * нет интернета, сервер не меняет и говорит об этом.
 */
internal suspend fun PhoenixVpnService.smartSwitch(
    who: String = "умная смена (кнопка)",
    // готовый замер (нет сети, у сети нет интернета, туннель работает) от вызывающего: второй замер подряд мог показать другое
    // (журнал 30.11 18:38: «Не работает» — «туннель не в порядке», через секунду «умная смена» — «туннель отвечает»)
    known: Triple<Boolean, Boolean, Boolean>? = null,
) {
    if (switchModeInsteadOfServer("SMART")) return
    val app = openAppLabel()
    val net = NetInfo.label(this)
    storage.log("SMART: умная смена, открыто: ${app.ifBlank { "неизвестно" }}, сеть $net, режим ${storage.mode.title}")
    VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("проверяю сеть и туннель…"), link = mainLink, sub = VpnSub.SEARCHING))
    val (none, offline, works) = known ?: quickNetState()
    val v = SmartVerdict.decide(none, offline, works, app)
    storage.log("SMART: вывод: ${v.text}")
    if (!v.switchServer) {
        VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("умная смена: {}", v.text), link = mainLink, sub = SmartVerdict.sub(v.kind)))
        showForeground(mainTitle.ifBlank { "Phoenix" }, tr("Умная смена: {}", v.text))
        return
    }
    smartVerdictText = v.text
    // Gemini/NotebookLM: страна выхода решает всё, а прежняя «умная смена» этого не учитывала (журнал 14.11, 18:55): текущий сервер
    // [🤖 AI] открывал NotebookLM, но смена всё равно ушла на Польшу, где он закрыт, потому что новый сервер под этот сервис не проверялся
    val targets = activeTargets()
    val ctx = try { AppContext.now(this, targets) } catch (_: Throwable) { null }
    var verifyUrl: String? = null
    var pinCtx: AppContext.Now? = null
    if (ctx != null && GoogleDiag.relevant(ctx.pkg, ctx.site)) {
        val oracle = GoogleDiag.urls.firstOrNull { it.first == GoogleDiag.oracleKey(GoogleDiag.labelFor(ctx.pkg, ctx.site)) }?.second
        val closed = if (oracle != null) withContext(Dispatchers.IO) { oracleClosed(oracle) } else null
        if (closed == false) {
            storage.log("SMART: ${ctx.logLabel} на этом сервере открывается — менять сервер не нужно")
            VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("умная смена: {} здесь открывается, сервер оставлен", ctx.label), link = mainLink))
            showForeground(mainTitle.ifBlank { "Phoenix" }, tr("{} здесь открывается — сервер оставлен", ctx.label))
            return
        }
        verifyUrl = oracle
        pinCtx = ctx
        if (closed == true) {
            val checkUrl = ctx.checkUrl ?: GoogleDiag.fallbackCheckUrl(ctx.pkg, ctx.site)
            if (checkUrl != null) {
                markServiceClosed(mainLink, checkUrl, targets)
                rememberRegionExit(mainLink, checkUrl)
                storage.log("SMART: ${ctx.logLabel} закрыт на [$mainTitle] — исключаю сервер на 3 дня для этого сервиса")
            }
        }
    }
    diagCtx = pinCtx
    try { failover(forced = true, smart = true, verifyUrl = verifyUrl, serverFailed = v.kind == SmartVerdict.Kind.SERVER_DEAD, who = who) } finally { diagCtx = null }
}

/**
 * Шаг 39, п. 5: сервис ответил «не поддерживается в регионе» — запоминаем на сутки страну ВЫХОДА сервера (не страну самого сервера:
 * сервер на Кипре с выходом NL закрыт так же, как нидерландский). Страна берётся из `ExitStore` (замер уже есть: DIAG и проверка сервисов его пишут).
 */
internal suspend fun PhoenixVpnService.rememberRegionExit(link: String, url: String, viaTunnel: Boolean = false) {
    try {
        // нет замера — если туннель сейчас идёт через этот сервер, узнаём страну выхода по Cloudflare (как DIAG)
        var cc = ExitStore(storage.exitFile).load()[CheckStore.keyOf(link)]?.cc
        if (cc == null && viaTunnel) cc = withContext(Dispatchers.IO) {
            val port = LocalProxy.port
            val auth = LocalProxy.auth
            if (port <= 0 || auth == null) null else try {
                LocalSocks.get(port, auth, "https://www.cloudflare.com/cdn-cgi/trace", connectTimeoutMs = 6_000, readTimeoutMs = 6_000).use { r -> GeoGate.parseLoc(r.head(2048)) }
            } catch (_: Throwable) { null }
        }?.also { ExitStore(storage.exitFile).put(CheckStore.keyOf(link), it, java.time.LocalDate.now().toString()) }
        if (cc == null) { storage.log("REGION: страна выхода сервера не известна — закрытый регион не запомнен"); return }
        val now = System.currentTimeMillis()
        val old = if (storage.regionFile.exists()) RegionMemory.decode(storage.regionFile.readText()) else emptyMap()
        storage.regionFile.writeTextAtomic(RegionMemory.encode(RegionMemory.add(old, url, cc, now)))
        storage.log("REGION: ${RegionMemory.site(url)} не поддерживается из страны выхода $cc — серверы с таким выходом пропускаю на сутки")
    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { logCaught(this, "запись закрытого региона", e) }
}

/** Страны выхода, закрытые для сайта (память на сутки) — для упорядочения серверов при смене. */
internal fun PhoenixVpnService.learnedRegions(): Map<String, Long> = try {
    if (storage.regionFile.exists()) RegionMemory.prune(RegionMemory.decode(storage.regionFile.readText()), System.currentTimeMillis()) else emptyMap()
} catch (_: Throwable) { emptyMap() }

/** Открывается ли страница сервиса через туннель: true — закрыта по региону, false — открыта, null — проверить не удалось. */
internal fun PhoenixVpnService.oracleClosed(url: String): Boolean? {
    val port = LocalProxy.port
    val auth = LocalProxy.auth ?: return null
    if (port <= 0) return null
    return try {
        LocalSocks.get(port, auth, url, connectTimeoutMs = 8_000, readTimeoutMs = 8_000, follow = true, maxRedirects = 8,
            userAgent = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36").use { r -> RegionBlock.closed(r, r.head(65_536)) }
    } catch (_: Throwable) {
        null
    }
}

/**
 * Общая часть ручной кнопки «не открывается» и автоматического DIAG: сервер исключается для сайта на 3 дня (`ServiceVeto`),
 * выбранному сервису у этого сервера в `CheckStore` ставится «не открылся» (чтобы и фоновые проверки это видели),
 * и сервер убирается из списка серверов цели (если был там). Раньше это делала только ручная кнопка — у автоматического
 * DIAG была только пометка в ServiceVeto, которую живой выбор следующего сервера (appAwareOrder) тогда ещё не читал.
 */
internal fun PhoenixVpnService.markServiceClosed(link: String, url: String, targets: List<Target>) {
    ServiceVeto(storage.vetoFile).add(link, url)
    val key = CheckStore.keyOf(link)
    val services = storage.checkSelection().selected()
    val svc = ServiceMatch.serviceFor(url, services)
    val store = CheckStore(storage.checksFile)
    // что говорила автопроверка до вашего нажатия: «TG:ok» на сервере и решение «закрыт» не противоречат друг другу, но причину надо видеть
    if (svc != null) try {
        val prev = store.load()[key]?.services?.get(svc.id)
        storage.log("VETO: решение по вашей кнопке; автопроверка на этом сервере для ${svc.short} была: ${VetoWhy.prevText(prev)} — теперь «закрыт» на 3 дня")
    } catch (e: Throwable) { logCaught(this, "запись «автопроверка говорила»", e) }
    if (svc != null) store.modify(recordOdds = false) { cur ->
        cur[key]?.let { old -> mapOf(key to old.copy(services = old.services + (svc.id to CheckServices.FAILED))) } ?: emptyMap()
    }
    // цель того же сайта не должна держать этот сервер среди своих; чужие цели не трогаем, список берём свежий из файла, а не переданный снимок
    val id = ConfigIdentity.key(link)
    val fresh = TargetStore(storage.targetsFile).load()
    val hit = TargetSite.affected(fresh, link, url)
    for (t in hit) {
        TargetStore(storage.targetsFile).updateServers(t.id, t.servers.filter { it == Target.DIRECT || ConfigIdentity.key(it) != id }, t.verifiedAt)
    }
    if (hit.isNotEmpty()) storage.log("VETO: сервер убран у целей этого сайта: ${hit.joinToString { it.label }}")
}

/**
 * Одна кнопка «Не работает» вместо двух («Умная смена» и «Не открывается»). Сначала разбирается, где поломка: нет сети, нет интернета
 * или туннель не отвечает — это дело «умной смены» (сервис не помечается закрытым, иначе сервер зря выпал бы на 3 дня).
 * Если туннель жив и понятно, какой сервис открыт, значит не работает именно он — помечаем его на этом сервере и берём другой.
 * Если сервис определить не удалось — «умная смена» подбирает сервер под открытое приложение.
 */
internal suspend fun PhoenixVpnService.fixCurrent() {
    VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("разбираюсь, что не работает…"), link = mainLink, sub = VpnSub.SEARCHING))
    val (none, offline, works) = quickNetState()
    val ctx = if (works) { try { AppContext.now(this, activeTargets()) } catch (_: Throwable) { null } } else null
    if (works && ctx?.checkUrl != null) {
        storage.log("FIX: туннель жив, открыт ${ctx.logLabel} — считаю, что не работает сервис; проверяю только его, другие сервисы не трогаю")
        vetoCurrent()
    } else {
        storage.log("FIX: сеть/туннель ${if (works) "в порядке, сервис не определён" else "не в порядке"} — умная смена")
        smartSwitch("кнопка «Не работает»", known = Triple(none, offline, works))
    }
}

/**
 * Кнопка «Сервис не открывается на этом сервере»: запоминает, что на текущем сервере открытый сейчас сайт или приложение не работает
 * (приложение само этого не поняло — страница «не поддерживается в вашей стране» приходит с кодом 200), и подбирает другой сервер.
 */
internal suspend fun PhoenixVpnService.vetoCurrent() {
    val targets = activeTargets()
    val ctx = try { AppContext.now(this, targets) } catch (_: Throwable) { null }
    val url = ctx?.checkUrl
    if (ctx == null || url == null) {
        storage.log("VETO: не знаю, какой сервис открыт (нужен доступ к статистике использования или служба «сайт в браузере») — сервер не помечаю")
        VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("не знаю, какой сервис открыт — откройте его и нажмите снова"), link = mainLink))
        return
    }
    // у открытого приложения свой маршрут (вариант А): его трафик идёт через сервер цели, а не через основной. Помечать и менять основной
    // бессмысленно (журнал: «Notebook идёт своим маршрутом», а кнопка «Не работает» меняла основной сервер раз за разом) — закрытым
    // для сайта помечается сервер маршрута, цель берёт следующий из своего списка, а при пустом списке запускается подбор
    val tgt = ctx.target
    val routeLink = tgt?.servers?.firstOrNull()?.takeIf { l -> l != Target.DIRECT && activeRoutes.any { it.link == l } }
    if (tgt != null && routeLink != null) {
        val name = LinkParser.parse(routeLink)?.title?.let { urlDecode(it) }.orEmpty().ifBlank { "сервер" }
        storage.log("VETO: ${ctx.logLabel} идёт своим маршрутом через [$name] — помечаю закрытым для сайта его, основной сервер не трогаю")
        markServiceClosed(routeLink, url, targets)
        stat(UsageStats.VETOES)
        VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("меняю сервер для «{}»…", tgt.label), link = mainLink, sub = VpnSub.SEARCHING))
        val left = TargetStore(storage.targetsFile).load().firstOrNull { it.id == tgt.id }?.realServers.orEmpty()
        if (left.isEmpty()) {
            storage.log("VETO: у «${tgt.label}» больше нет серверов — запускаю подбор")
            TargetsWorker.enqueue(this)
        } else {
            applyPlanIfChanged()
        }
        PlanBus.notifyChanged()
        VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("для «{}» выбран другой сервер, откройте его заново", tgt.label), link = mainLink))
        return
    }
    val link = mainLink
    // что на самом деле показывает сайт через этот сервер — в журнал: по нему можно подобрать признаки страницы-заглушки
    withContext(Dispatchers.IO) {
        val port = LocalProxy.port
        val auth = LocalProxy.auth
        if (port > 0 && auth != null) {
            try {
                LocalSocks.get(port, auth, url, connectTimeoutMs = 4_000, readTimeoutMs = 4_000, follow = true, userAgent = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36").use { r ->
                    val head = r.head(65_536)
                    storage.log("PAGE: $url → код ${r.code}, переходов ${r.hops.size - 1}: ${r.hops.joinToString(" → ")}, адрес после переходов ${r.finalUrl}, узнан как заглушка региона: ${RegionBlock.blocked(r.finalUrl, head)}, антибот Google в цепочке: ${RegionBlock.abuseChain(r.hops)}; текст: ${PageSnippet.of(head)}")
                }
            } catch (e: Throwable) {
                storage.log("PAGE: $url не открылся для разбора: ${e.message}")
            }
        }
    }
    markServiceClosed(link, url, targets)
    storage.log("VETO: вы отметили, что ${ctx.logLabel} не открывается на [$mainTitle] — сервер на 3 дня исключён для этого сайта")
    stat(UsageStats.VETOES)
    smartVerdictText = "вы отметили, что ${ctx.label} здесь не открывается"
    failover(forced = true, smart = true, who = "кнопка «Не работает» (сервис не открывается)")
}
