package com.phoenix.app

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Проверка списка обхода напрямую (приложение всегда мимо собственного VPN). Логика счётчиков — в [DirectWatch]. */
object DirectProbe {
    private fun reachable(url: String): Boolean = reachableOnce(url) || reachableOnce(url) // один таймаут (медленная сеть) не считается отказом

    /** Почему адрес не открылся в последний раз (по адресу), для строки BYPASS: сервер ответил отказом или мы не доверяем его сертификату (Д1). */
    private val failWhy = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Шаг 42, п. 2: сколько из первых [n] российских сайтов открываются напрямую (параллельно, до ~5 с). */
    fun russiaOpen(n: Int): Int {
        val urls = BlockDetector.RUSSIAN.take(n)
        if (urls.isEmpty()) return 0
        val pool = Executors.newFixedThreadPool(urls.size)
        return try {
            urls.map { u -> pool.submit(Callable { reachableOnce(u) }) }.count { f -> try { f.get(8, TimeUnit.SECONDS) } catch (_: Throwable) { false } }
        } finally { pool.shutdownNow() }
    }

    private fun reachableOnce(url: String): Boolean = try {
        RadioLog.add(RadioCounter.Kind.DETECT)
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 4_000
        c.readTimeout = 4_000
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Phoenix)")
        try { c.responseCode in 200..499 } finally { c.disconnect() }
    } catch (e: Exception) {
        failWhy[url] = FetchFailure.classify(e).text + ModeDetector.causeChain(e).let { if (it.isEmpty()) "" else " ($it)" }
        false
    }

    /**
     * Один проход: проверяет сервисы каталога напрямую и учит, что в этой сети открывается без VPN ([DirectLearn]).
     * [onlyDue] — только то, что нужно проверить: неизвестное и недоверенное всегда, доверенное (3 удачи подряд) — раз в 12 часов.
     */
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Результат прохода, когда напрямую не открылось вообще ничего: сети нет или она ещё устаивается, выводов нет — стоит повторить позже. */
    const val NO_NETWORK = -1

    fun run(context: Context, storage: Storage, onlyDue: Boolean = false): Int {
        // перепроверка и смена сети могут позвать проход одновременно: второй не должен затереть итог первого
        if (!running.compareAndSet(false, true)) {
            storage.log("BYPASS: проверка уже выполняется — второй запуск пропускаю")
            return 0
        }
        try { return runOnce(context, storage, onlyDue) } finally { running.set(false) }
    }

    private fun runOnce(context: Context, storage: Storage, onlyDue: Boolean): Int {
        if (NetInfo.kind(context) == NetInfo.Kind.NONE) return 0
        val net = NetInfo.label(context)
        val bypass = BypassStore(storage.base, storage.mode, net)
        val now = System.currentTimeMillis()
        val old = DirectLearn.load(bypass.learnFile)
        // цели, пущенные «мимо VPN» при подборе (возможно, в другой сети): та же проверка и то же обучение по сетям, что у каталога
        val targetEntries = try {
            TargetStore(storage.targetsFile).load().filter { it.isDirect && it.checkUrl.isNotBlank() }
                .map { DirectEntry(DirectLearn.targetKey(it.id), it.checkUrl, russian = false) }
        } catch (_: Throwable) { emptyList() }
        val all = DirectCatalog.ENTRIES.filter { if (it.russian) bypass.presetEnabled else bypass.openEnabled } + targetEntries
        if (all.isEmpty()) return 0
        val entries = if (onlyDue) all.filter { DirectLearn.due(DirectLearn.entry(old, net, it.id), now) } else all
        if (entries.isEmpty()) {
            storage.log("BYPASS: в сети $net все ${all.size} сервисов уже проверены и доверенные — проверки не нужны (проактивно раз в 12 часов)")
            return 0
        }
        failWhy.clear()
        val pool = Executors.newFixedThreadPool(6)
        val ok = try {
            pool.invokeAll(entries.map { e -> Callable { e.id to reachable(e.url) } }, 30, TimeUnit.SECONDS)
                .mapNotNull { f -> try { if (f.isCancelled) null else f.get() } catch (_: Exception) { null } }.toMap()
        } finally {
            pool.shutdownNow()
        }
        // нет вообще ничего (нет сети) — не делаем выводов
        if (ok.values.none { it }) {
            // проверяемые сейчас — в основном заблокированные; сеть есть, если открылся хотя бы один доверенный сервис
            val controls = DirectControl.pick(
                all.map { it.id }, entries.map { it.id }.toSet(),
                all.filter { DirectLearn.trusted(DirectLearn.entry(old, net, it.id), now) }.map { it.id }.toSet(),
            )
            val controlOk = controls.isNotEmpty() && all.filter { it.id in controls }.any { reachable(it.url) }
            if (DirectControl.noNetwork(false, controls.isNotEmpty(), controlOk)) {
                storage.log("BYPASS: напрямую не открылось ничего (${ok.size} адресов${if (controls.isNotEmpty()) ", и контрольные ${controls.joinToString()}" else ""}) — похоже, сети нет, список обхода не меняю")
                return NO_NETWORK
            }
            storage.log("BYPASS: проверяемые (${ok.size}) напрямую не открылись, но контрольный адрес открылся — сеть есть, они действительно закрыты")
        }
        // закрытое напрямую подтверждаем второй проверкой в этом же проходе: иначе вывод «через VPN» появлялся только со следующего прохода
        // (при смене сети на мобильную DeepSeek, Qwen и Steam часами шли напрямую и не открывались)
        // сеть сменилась за время первого прохода — результат чужой сети: не записываем ни его, ни повторную проверку
        NetInfo.label(context).let { nowNet -> if (BypassGuard.drop(net, nowNet)) { storage.log(BypassGuard.line(net, nowNet)); return 0 } }
        val failed = entries.filter { ok[it.id] == false && !DirectLearn.blocked(DirectLearn.entry(old, net, it.id)) }
        val again = HashMap<String, Boolean>()
        if (failed.isNotEmpty()) {
            try { Thread.sleep(4_000) } catch (_: InterruptedException) { }
            val pool2 = Executors.newFixedThreadPool(6)
            try {
                pool2.invokeAll(failed.map { e -> Callable { e.id to reachable(e.url) } }, 25, TimeUnit.SECONDS)
                    .mapNotNull { f -> try { if (f.isCancelled) null else f.get() } catch (_: Exception) { null } }.forEach { again[it.first] = it.second }
            } finally {
                pool2.shutdownNow()
            }
        }
        // и между проходами (повторная проверка идёт через 4 с)
        NetInfo.label(context).let { nowNet -> if (BypassGuard.drop(net, nowNet)) { storage.log(BypassGuard.line(net, nowNet)); return 0 } }
        var next: Map<String, LearnEntry> = old
        var changes = 0
        for (e in entries) {
            val res = ok[e.id] ?: continue
            val before = DirectLearn.entry(next, net, e.id)
            next = DirectLearn.record(next, net, e.id, res, now)
            // повторная проверка тоже не открылась — второй отказ подряд (сервис закрыт); открылась — первый отказ был случайным
            if (!res && again.containsKey(e.id)) next = DirectLearn.record(next, net, e.id, again[e.id] == true, now)
            val after = DirectLearn.entry(next, net, e.id)
            if (DirectLearn.blocked(before) != DirectLearn.blocked(after)) {
                changes++
                storage.log(
                    if (DirectLearn.blocked(after)) "BYPASS: «${e.id}» (${e.url}) в сети $net напрямую не открывается ${after!!.failRun} раза подряд — пускаю через VPN"
                    else "BYPASS: «${e.id}» (${e.url}) в сети $net открывается напрямую — пускаю в обход",
                )
            } else if (res && !DirectLearn.trusted(before, now) && DirectLearn.trusted(after, now)) {
                storage.log("BYPASS: «${e.id}» в сети $net открылся напрямую ${after!!.okRun} раза подряд — доверяю без проверок, перепроверю проактивно раз в 12 часов")
            } else if (!res && DirectLearn.trusted(before, now)) {
                storage.log("BYPASS: «${e.id}» в сети $net перестал открываться напрямую — доверие снято, проверяю чаще")
            }
        }
        DirectLearn.save(bypass.learnFile, next)
        val blocked = DirectLearn.blockedIds(next, net)
        // российские записи каталога, не открывшиеся напрямую, с причиной: банк с домашней сети закрыт быть не может, значит дело в нас (Д1)
        val ruWhy = entries.filter { it.russian && ok[it.id] == false }.joinToString(", ") { it.id + " — " + (failWhy[it.url] ?: "не успели") }
        val trusted = all.count { DirectLearn.trusted(DirectLearn.entry(next, net, it.id), now) }
        storage.log(
            "BYPASS: сеть $net, проверено напрямую ${ok.size} из ${all.size}, открылось ${ok.values.count { it }}, доверенных $trusted, через VPN сейчас: " +
                (if (blocked.isEmpty()) "нет" else blocked.joinToString()) + (if (changes > 0) " (применяю к работающему VPN)" else "") +
                (if (ruWhy.isNotEmpty()) "; российские не открылись напрямую: $ruWhy" else "") + SwitchTiming.netShiftNote(net, NetInfo.label(context)),
        )
        if (changes > 0) {
            PhoenixVpnService.applyBypass(context)
            // изменилось и «мимо VPN» у целей: маршруты целей строятся заново (список обхода приложений от этого не меняется)
            if (entries.any { it.id.startsWith(DirectLearn.TARGET_PREFIX) }) PlanBus.notifyChanged()
        }
        return changes
    }
}
