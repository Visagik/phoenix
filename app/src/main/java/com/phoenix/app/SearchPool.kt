package com.phoenix.app

// Откуда брать серверы для поиска и смены (вынесено из Recheck.kt: общий файл, без WorkManager и уведомлений; метка сети — через NetHooks.label).

import android.content.Context

/**
 * Откуда брать серверы, когда нужно найти рабочий. Берутся ВСЕ конфиги режима: пометка «когда-то не отвечал» не выбрасывает
 * конфиг (он мог не отвечать в другой сети), а лишь ставит его в очередь позже. В режиме чёрных списков дальше идут конфиги
 * белых списков: серверы белых списков работают и в обычной сети.
 */
object SearchPool {
    fun build(context: Context, storage: Storage, withForeign: Boolean = storage.mode == Mode.BLACKLIST && !LiteProfile.ON, timing: QueueTiming? = null): List<Candidate> {
        val own = poolOf(context, storage, storage.mode, timing?.part(QueueTiming.label(true, storage.mode)))
        if (!withForeign) return own
        val seen = own.map { it.identity }.toHashSet()
        val extra = Mode.entries.filter { it != storage.mode }
            .flatMap { poolOf(context, Storage(context, it), null, timing?.part(QueueTiming.label(false, it))).map { c -> c.copy(foreign = true) } }
            .filter { seen.add(it.identity) }
        return own + extra
    }

    /** Сначала свои конфиги режима, потом чужие — отдельными списками, чтобы результаты сохранялись в данные своего режима. */
    fun groups(context: Context, storage: Storage, withForeign: Boolean = storage.mode == Mode.BLACKLIST && !LiteProfile.ON): List<Pair<Storage, List<Candidate>>> {
        val out = ArrayList<Pair<Storage, List<Candidate>>>()
        out += storage to poolOf(context, storage, storage.mode)
        if (withForeign) for (m in Mode.entries) if (m != storage.mode) {
            val st = Storage(context, m)
            out += st to poolOf(context, st, null)
        }
        return out
    }

    /** Шаг 42: группы поиска для белых списков. Карантин не исключает (только суточный после трёх неудач уводит в группу 3). */
    private fun withWhiteGroups(storage: Storage, pool: List<Candidate>, rows: List<ConfigRow>, hist: (String) -> HistStat?, now: Long): List<Candidate> {
        val proven: Set<String> = try { if (storage.provenFile.exists()) storage.provenFile.readLines().filter { it.isNotBlank() }.toSet() else emptySet() } catch (_: Throwable) { emptySet() }
        val owners: Map<String, String> = try { if (storage.carrySourcesFile.exists()) CarryOver.decodeOwners(storage.carrySourcesFile.readText()) else emptyMap() } catch (_: Throwable) { emptyMap() }
        val nameOf = rows.associate { it.raw to it.displayName }
        return pool.map { c ->
            val h = hist(c.identity)
            val key = CheckStore.keyOf(c.link)
            val ru = WhiteOrder.russianHost(c.host) || c.cc.equals("RU", true) || nameOf[c.link]?.let { ListHint.russian(it) } == true || WhiteOrder.russianSource(owners[key])
            val worked = h != null && WhiteOrder.workedRecently(h.ok, h.reliability, h.lastAt, now)
            c.copy(whiteGroup = WhiteOrder.group(worked, key in proven, ru, Quarantine.isLong(c.identity, now)))
        }
    }

    private fun poolOf(context: Context, storage: Storage, mode: Mode?, timing: QueueTiming.Part? = null): List<Candidate> {
        var t = System.currentTimeMillis()
        fun lap(): Long { val n = System.currentTimeMillis(); val d = n - t; t = n; return d }
        val rows = ConfigRepository.load(storage)
        timing?.configsMs = lap()
        val checks = CheckStore(storage.checksFile).load()
        timing?.checksMs = lap()
        // метка сети та же, что давал NetInfo.label(context): NetHooks.label ставит PhoenixApp (на десктопе — своя)
        val hist = storage.history().view(NetHooks.label())
        timing?.historyMs = lap()
        // скорость — только свежая и только в этой сети (SpeedBook): чужая или старая выбор не определяет
        val out = Ranking.rank(SpeedBook.overlay(Ranking.candidates(rows, checks, history = hist, mode = mode, includeDead = true, priority = storage.priorityView(), svcIds = storage.selectedServiceIds()), SpeedBook.viewFile(storage.speedNetFile, NetHooks.label())))
        timing?.rankMs = lap()
        timing?.size = out.size
        // «Медленно» пометило сервер в этой сети на несколько часов: автоматический подбор на него не возвращается
        // (если кроме помеченных ничего нет, оставляем всё как есть: лучше медленный, чем никакого)
        val now = System.currentTimeMillis()
        val net = NetHooks.label()
        val keep = out.filter { !SlowMarks.isMarked(it.identity, net, now) }
        val pool = if (keep.isEmpty()) out else keep
        return if (mode == Mode.WHITELIST) withWhiteGroups(storage, pool, rows, hist, now) else pool
    }
}
