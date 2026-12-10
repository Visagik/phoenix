package com.phoenix.app

import android.content.Context

// Выбор конфига для быстрого подключения (шаг 4 этапа 1 версии 3.9.69: перенос из PhoenixVpn.kt без изменения).

/** Выбранный для подключения конфиг; [foreign] — из какого другого режима он взят (у текущего своих конфигов нет). */
data class Pick(val link: String, val title: String, val foreign: Mode? = null)

/** Выбор конфига «по умолчанию» для кнопки в шторке и быстрых подключений: всегда из данных текущего режима. */
object QuickConnect {
    fun pickEx(context: Context): Pick? {
        val storage = Storage(context)
        pickIn(context, storage)?.let { return it }
        // у режима нет своих конфигов (например, у чёрных списков не заданы источники): берём из другого и говорим об этом
        for (m in Mode.entries) {
            if (m == storage.mode) continue
            pickIn(context, Storage(context, m))?.let { return it.copy(foreign = m) }
        }
        return null
    }

    /**
     * Несколько серверов для быстрого подключения по порядку: приоритетные ссылки, прошлый сервер режима, лучшие по рейтингу.
     * Если у режима своих конфигов нет — из другого режима (с пометкой).
     */
    fun picksFor(context: Context, limit: Int = 4): List<Pick> {
        val storage = Storage(context)
        val own = picksIn(context, storage, limit)
        if (own.isNotEmpty()) return own
        for (m in Mode.entries) {
            if (m == storage.mode) continue
            val other = picksIn(context, Storage(context, m), limit)
            if (other.isNotEmpty()) return other.map { it.copy(foreign = m) }
        }
        return emptyList()
    }

    internal fun picksIn(context: Context, storage: Storage, limit: Int): List<Pick> {
        val rows = ConfigRepository.load(storage)
        if (rows.isEmpty()) return emptyList()
        val checks = CheckStore(storage.checksFile).load()
        val ranked = Ranking.rank(
            SpeedBook.overlay(Ranking.candidates(rows, checks, history = storage.historyView(context), mode = storage.mode, priority = storage.priorityView(), svcIds = storage.selectedServiceIds()), speeds(context, storage))
        ).filter { XrayConfig.supports(it.link) }
        val last = pickIn(context, storage)?.link
        val names = rows.associate { it.raw to it.displayName }
        val good = try { LastGoodStore.of(java.io.File(storage.base, "lastgood.tsv")).get(NetInfo.label(context), storage.mode.name, System.currentTimeMillis()) } catch (_: Throwable) { null }
        return QuickOrder.order(ranked, last, limit, good).map { Pick(it, names[it] ?: "Phoenix") }
    }

    /** Свежие скорости серверов в этой сети: при выборе сервера учитываются, когда известны, а не только задержка. */
    private fun speeds(context: Context, storage: Storage): Map<String, Double> = try { SpeedFill.view(storage, NetInfo.label(context)) } catch (_: Throwable) { emptyMap() }

    /** @return пара (ссылка, название) либо null, если подключаться не к чему */
    fun pick(context: Context): Pair<String, String>? = pickEx(context)?.let { it.link to it.title }

    internal fun pickIn(context: Context, storage: Storage): Pick? {
        val rows = ConfigRepository.load(storage)
        // последний конфиг этого режима; если сервер в списке с тех пор сменил адрес — берём свежую ссылку с тем же именем
        var last = storage.lastConnection()
        if (last == null && storage.mode == Mode.WHITELIST) {
            val old = AppSettings(context)
            if (old.lastLink.isNotBlank()) last = old.lastLink to old.lastTitle // перенос из версий до 3.6
        }
        if (last != null && XrayConfig.supports(last.first)) {
            if (rows.isEmpty()) return Pick(last.first, last.second.ifBlank { "Phoenix" })
            val id = ConfigIdentity.key(last.first)
            val fresh = rows.firstOrNull { it.raw == last.first } ?: rows.firstOrNull { ConfigIdentity.key(it.raw) == id }
            if (fresh != null && XrayConfig.supports(fresh.raw)) return Pick(fresh.raw, fresh.displayName)
        }
        if (rows.isEmpty()) return null
        val checks = CheckStore(storage.checksFile).load()
        val best = Ranking.rank(SpeedBook.overlay(Ranking.candidates(rows, checks, history = storage.historyView(context), mode = storage.mode, priority = storage.priorityView(), svcIds = storage.selectedServiceIds()), speeds(context, storage)))
            .firstOrNull { XrayConfig.supports(it.link) } ?: return null
        return Pick(best.link, rows.firstOrNull { it.raw == best.link }?.displayName ?: "Phoenix")
    }
}
