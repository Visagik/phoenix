package com.phoenix.app

// Кнопка «Медленно» (шаг 37, Б2). Решение — SlowVerdict (чистая функция); здесь только сбор данных и переключение.
// Новых тяжёлых замеров нет: берутся скорости, уже накопленные в рейтинге серверов для этой сети.

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal suspend fun PhoenixVpnService.slowNow() {
    val net = NetInfo.label(this)
    val link = NetInfo.linkDownKbps(this)
    val currentId = ConfigIdentity.key(mainLink)
    VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("проверяю, что медленно…"), link = mainLink, sub = VpnSub.SEARCHING))
    val pool = withContext(Dispatchers.IO) { SearchPool.build(this@slowNow, storage, withForeign = false) }
    // уже помеченные как медленные не предлагаем снова; текущий — отдельно, его скорость в этой сети
    val currentMbps = pool.firstOrNull { it.identity == currentId }?.mbps ?: -1.0
    val others = pool.filter { it.identity != currentId && !SlowMarks.isMarked(it.identity, net, System.currentTimeMillis()) }
    var options = others.map { SlowVerdict.Option(it.link, it.identity, it.mbps) }
    // шаг «скорость»: если среди измеренных быстрее нет — меряем следующих неизмеренных небольшими порциями (до MORE_ROUNDS раз)
    // и только потом говорим «быстрее нет». Скорость берётся только свежая и только в этой сети (SpeedBook).
    val t0 = System.currentTimeMillis()
    var measuredNow = 0
    var rounds = 0
    var v = SlowVerdict.decide(link, currentMbps, options, settings.slowMinMbps.toDouble())
    while (v.kind == SlowVerdict.Kind.NO_FASTER && rounds < SpeedBook.MORE_ROUNDS) {
        val known = options.filter { it.mbps >= 0.0 }.map { it.identity }.toSet()
        val batch = SpeedBook.toMeasure(others.filter { XrayConfig.supports(it.link) && it.alive && !it.deadMark }, known.associateWith { 1.0 }, if (rounds == 0 && options.none { it.mbps > 0.0 }) SlowVerdict.MEASURE_COUNT else SpeedBook.MORE_BATCH, setOf(currentId))
        if (batch.isEmpty()) break
        rounds++
        VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = tr("замеряю {} серверов…", batch.size), link = mainLink, sub = VpnSub.SEARCHING))
        val perMs = SlowVerdict.MEASURE_BUDGET_MS / batch.size
        val perBytes = SlowVerdict.MEASURE_BYTES / batch.size
        val got = withContext(Dispatchers.IO) { batch.map { c -> c.identity to SpeedFill.measure(this@slowNow, storage, c, net, perMs, perBytes) } }
        val byId = got.filter { it.second != null }.associate { it.first to it.second!! }
        measuredNow += byId.size
        options = options.map { o -> byId[o.identity]?.let { o.copy(mbps = it) } ?: if (o.identity in got.map { it.first }) o.copy(mbps = 0.0) else o }
        v = SlowVerdict.decide(link, currentMbps, options, settings.slowMinMbps.toDouble())
    }
    if (rounds > 0) storage.log("SLOW: замерено $measuredNow серверов за $rounds порц. за ${System.currentTimeMillis() - t0} мс")
    storage.log("SLOW: кнопка «Медленно», сеть $net, оценка сети $link кбит/с, текущий ${if (currentMbps > 0) "%.1f".format(java.util.Locale.US, currentMbps) + " Мбит/с" else "не мерили"}, измерено серверов ${options.count { it.mbps > 0 }} — ${v.text}")
    when (v.kind) {
        SlowVerdict.Kind.SLOW_NETWORK -> {
            val msg = tr("медленная сеть, сервер ни при чём")
            VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = msg, link = mainLink))
            showForeground(mainTitle.ifBlank { "Phoenix" }, msg)
        }
        SlowVerdict.Kind.NO_FASTER -> {
            val msg = tr("быстрее среди измеренных серверов нет")
            VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = msg, link = mainLink))
            showForeground(mainTitle.ifBlank { "Phoenix" }, msg)
        }
        SlowVerdict.Kind.SWITCH -> switchFaster(v.target ?: return, net)
    }
}

/** Метим текущий «медленным в этой сети» и переходим на уже измеренный быстрый; закрепления нет — дальше сервер меняется сам. */
private suspend fun PhoenixVpnService.switchFaster(t: SlowVerdict.Option, net: String) = opLock.withLock {
    if (!wantRunning) return@withLock
    val origLink = mainLink
    val origTitle = mainTitle
    val rows = ConfigRepository.load(storage)
    val name = rows.firstOrNull { it.raw == t.link }?.displayName ?: t.identity
    SlowMarks.mark(ConfigIdentity.key(origLink), net, System.currentTimeMillis())
    VpnState.set(VpnStatus(VpnPhase.CONNECTING, mainTitle, note = tr("перехожу на [{}]…", name), link = mainLink, sub = VpnSub.SEARCHING))
    val ok = try {
        withContext(Dispatchers.IO) { reloadCore(t.link) }
        tunnelWorks()
    } catch (e: Throwable) {
        logCaught(this, "SLOW: переход на [$name]", e)
        false
    }
    if (ok) {
        mainTitle = name
        storage.saveLastConnection(t.link, name)
        recordHist(origLink, false)
        recordHist(t.link, true, t.mbps)
        setConnected("медленный сервер заменён (было ${origTitle})")
        storage.log("SLOW: сменил [$origTitle] → [$name] (${"%.1f".format(java.util.Locale.US, t.mbps)} Мбит/с), прежний помечен «медленный в этой сети» на ${SlowMarks.TTL_MS / 3_600_000} ч")
        return@withLock
    }
    storage.log("SLOW: [$name] через туннель связи не дал — возвращаю [$origTitle]")
    try {
        withContext(Dispatchers.IO) { reloadCore(origLink) }
        mainTitle = origTitle
    } catch (e: Throwable) {
        logCaught(this, "SLOW: возврат прежнего", e)
    }
    setConnected(foreignNote)
}
