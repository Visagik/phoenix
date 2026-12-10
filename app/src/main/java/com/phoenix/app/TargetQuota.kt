package com.phoenix.app

/**
 * Запас серверов на цель (шаг 39, п. 1): держим 5–10 свежих рабочих, а не проверяем «всё на каждом круге».
 * Свежий — проверен не более 24 часов назад (шаг 40: раньше считалось «сегодняшняя дата», и после полуночи запас обнулялся).
 * Все пороги — здесь, в одном месте.
 */
object TargetQuota {
    /** Ниже стольких свежих рабочих цель проверяется, пока не наберётся [SATURATED]. */
    const val MIN_FRESH = 5

    /** От стольких свежих рабочих цель насыщена: на новых живых её не проверяют. */
    const val SATURATED = 10

    /** Новая цель: проверка на столько-то лучших живых по рейтингу (не на всех). */
    const val NEW_MIN = 30
    const val NEW_MAX = 50

    enum class Action {
        /** Насыщена (≥ [SATURATED]): пропуск. */
        SKIP,
        /** Запас в диапазоне [MIN_FRESH]..[SATURATED]−1: достаточно, пока не опустится ниже [MIN_FRESH]. */
        ENOUGH,
        /** Мало: проверяем кандидатов, пока не наберётся [SATURATED]. */
        CHECK,
        /** Новая цель: проверка лучших [NEW_MIN]–[NEW_MAX] живых. */
        CHECK_NEW,
        /** Нет живых кандидатов: проверять некого. */
        NO_ALIVE,
    }

    data class Plan<T>(val action: Action, val fresh: Int, val toCheck: List<T>)

    /** Цель только что отмечена: серверов ещё нет и ни разу не проверялась. */
    fun isNew(target: Target): Boolean = target.servers.isEmpty() && target.verifiedAt.isBlank()

    /** Какие серверы проверять для цели. [fresh] — сколько у неё свежих рабочих, [aliveRanked] — живые по рейтингу (лучшие первыми). */
    fun <T> plan(target: Target, fresh: Int, aliveRanked: List<T>): Plan<T> = when {
        fresh >= SATURATED -> Plan(Action.SKIP, fresh, emptyList())
        aliveRanked.isEmpty() -> Plan(Action.NO_ALIVE, fresh, emptyList())
        isNew(target) -> Plan(Action.CHECK_NEW, fresh, aliveRanked.take(NEW_MAX))
        fresh >= MIN_FRESH -> Plan(Action.ENOUGH, fresh, emptyList())
        else -> Plan(Action.CHECK, fresh, aliveRanked)
    }

    /** Строка журнала. */
    fun line(label: String, plan: Plan<*>): String = when (plan.action) {
        Action.SKIP -> "TARGET: $label — насыщена (${plan.fresh}), пропуск"
        Action.ENOUGH -> "TARGET: $label — запас ${plan.fresh}, достаточно, пропуск"
        Action.NO_ALIVE -> "TARGET: $label — запас ${plan.fresh}, живых для проверки нет"
        Action.CHECK, Action.CHECK_NEW -> "TARGET: $label — запас ${plan.fresh}, проверяю ${plan.toCheck.size}" + if (plan.action == Action.CHECK_NEW) " (новая цель)" else ""
    }

    /** Сервер свежий и рабочий для цели: проверен не старше суток ([Freshness]), живой и (если у цели есть свой сервис) сервис открылся. */
    fun freshOk(result: CheckResult?, serviceId: String?, nowMs: Long): Boolean {
        if (result == null || result.dead || !Freshness.isFresh(result, nowMs)) return false
        return serviceId == null || CheckServices.opened(result.services[serviceId])
    }
}

/**
 * Витринные сервисы (шаг 39, п. 2) и значки в строке сервера (п. 4).
 * Сервисы в приложении строятся из целей (`TargetServices.from`): колонка = цель. Витринными для обычных серверов (не нужных ни одной цели)
 * берутся первые [SHOWCASE] сервисов по порядку целей.
 */
object ServiceShowcase {
    const val SHOWCASE = 2

    fun pick(services: List<CheckService>): List<CheckService> = services.take(SHOWCASE)

    /**
     * Какие значки показать в строке сервера. Значки только сервисов целей; если среди целей есть «Весь VPN» ([Policy.SWITCH]) —
     * ещё и все проверенные на этом сервере сервисы ([known] — справочник сервисов по идентификатору).
     */
    fun shown(selected: List<CheckService>, targets: List<Target>, check: CheckResult?, known: List<CheckService>): List<CheckService> {
        if (targets.isEmpty()) return selected
        val own = selected.filter { s -> targets.any { it.id == s.id || (it.checkUrl.isNotBlank() && it.checkUrl == s.url) } }
        if (targets.none { it.policy == Policy.SWITCH } || check == null) return own
        val extra = check.services.keys.filter { id -> own.none { it.id == id } }.mapNotNull { id -> known.firstOrNull { it.id == id } }
        return own + extra
    }
}

/** Страны выхода, из которых сервис ответил «не поддерживается в регионе» (шаг 39, п. 5): запоминаются на сутки по сайту. */
object RegionMemory {
    const val TTL_MS = 24 * 60 * 60_000L

    /** Ключ сайта: хост адреса без «www.». */
    fun site(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':').lowercase().removePrefix("www.")

    /** «сайт|страна» → время записи, мс. */
    fun add(map: Map<String, Long>, url: String, exitCc: String, nowMs: Long): Map<String, Long> {
        if (exitCc.length != 2) return prune(map, nowMs)
        return prune(map, nowMs) + ("${site(url)}|${exitCc.uppercase()}" to nowMs)
    }

    fun blocked(map: Map<String, Long>, url: String, exitCc: String?, nowMs: Long): Boolean {
        if (exitCc.isNullOrEmpty()) return false
        val at = map["${site(url)}|${exitCc.uppercase()}"] ?: return false
        return nowMs - at in 0..TTL_MS
    }

    fun prune(map: Map<String, Long>, nowMs: Long): Map<String, Long> = map.filterValues { nowMs - it in 0..TTL_MS }

    fun encode(map: Map<String, Long>): String = map.entries.joinToString("\n") { "${it.key}\t${it.value}" } + "\n"

    fun decode(text: String): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for (line in text.lines()) {
            val p = line.split('\t')
            if (p.size >= 2 && p[0].contains('|')) p[1].toLongOrNull()?.let { out[p[0]] = it }
        }
        return out
    }
}

/** «Память» процесса для журнала: PSS 0 — «н/д», а не ноль (на новых Android вызов бывает ограничен по частоте). */
object MemText {
    fun pss(totalPssKb: Long): String = if (totalPssKb <= 0L) "PSS н/д" else "всего PSS ${totalPssKb / 1024} МБ"
}

/** Итог перепроверки в явном виде: предупреждение «в белых нет рабочих серверов» решается по числам, а не по тексту итога. */
data class RecheckOutcome(val mode: Mode, val checked: Int, val alive: Int, val interrupted: Boolean) {
    /** Круг дошёл до конца (не прерван сетью/режимом/вами) и живых нет. */
    fun finishedEmpty(): Boolean = !interrupted && alive <= 0
}

object WhiteEmpty {
    fun shouldWarn(o: RecheckOutcome, lastWarnAt: Long, nowMs: Long): Boolean = o.finishedEmpty() && WhiteReserve.shouldWarn(o.mode, o.alive, lastWarnAt, nowMs)
}

/** Вторая строка под ходом перепроверки: пока идёт перепроверка и проверено 0, «0 · живых 0» не показываем. */
object RecheckSummary {
    fun text(rechecking: Boolean, checked: Int, line: String): String = if (rechecking && checked <= 0) "" else line
}

/** Свежесть результата проверки по времени, а не по дате (шаг 40, п. 3): запас цели не обнуляется в полночь. */
object Freshness {
    const val TTL_MS = 24 * 60 * 60_000L

    /** Когда проверено: [CheckResult.atMs], а в старых записях только с датой — полдень этой даты по [zone]. */
    fun checkedAt(r: CheckResult, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long {
        if (r.atMs > 0L) return r.atMs
        return try { java.time.LocalDate.parse(r.date).atTime(12, 0).atZone(zone).toInstant().toEpochMilli() } catch (_: Exception) { 0L }
    }

    fun isFresh(r: CheckResult, nowMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Boolean {
        val at = checkedAt(r, zone)
        return at > 0L && nowMs - at in 0..TTL_MS
    }

    /** Какое время записать при сохранении: прежнее, если результаты те же; иначе своё, если задано; иначе [nowMs]. */
    fun stamp(old: CheckResult?, new: CheckResult, nowMs: Long): Long = when {
        old != null && old.atMs > 0L && old.services == new.services && old.date == new.date && !old.dead && !new.dead -> old.atMs
        new.atMs > 0L && new.atMs != old?.atMs -> new.atMs // задано проверкой, а не унаследовано через copy()
        else -> nowMs
    }
}
