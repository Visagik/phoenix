package com.phoenix.app

/**
 * «Много серверов подряд не открыли TCP» ещё не значит «у телефона нет интернета»: в «Белых» закрыты зарубежные адреса, а российские открываются.
 * Если в этой же сети недавно открывался хотя бы один российский адрес — интернет есть, закрыто зарубежное.
 */
object OfflineVerdict {
    const val FRESH_MS = 3 * 60_000L

    enum class Kind { NOT_SUSPECTED, OFFLINE, FOREIGN_BLOCKED }

    fun decide(suspected: Boolean, lastRuOkAt: Long, lastRuNet: String, net: String, now: Long): Kind = when {
        !suspected -> Kind.NOT_SUSPECTED
        lastRuOkAt > 0L && lastRuNet.isNotEmpty() && lastRuNet == net && now - lastRuOkAt in 0..FRESH_MS -> Kind.FOREIGN_BLOCKED
        else -> Kind.OFFLINE
    }

    /** После поиска с таким вердиктом полную перепроверку не запускаем: она тут же упёрлась бы в те же закрытые зарубежные адреса. */
    fun skipFullRecheck(kind: Kind): Boolean = kind == Kind.FOREIGN_BLOCKED

    /** «SEARCH/RECHECK: 50 серверов подряд не открыли TCP, но российские сайты в этой сети открывались 40 с назад — интернет есть, закрыты зарубежные адреса». */
    fun text(failN: Int, lastRuOkAt: Long, now: Long): String =
        "$failN серверов подряд не открыли TCP, но российские сайты в этой сети открывались ${(now - lastRuOkAt) / 1000} с назад — интернет есть, закрыты зарубежные адреса"
}
