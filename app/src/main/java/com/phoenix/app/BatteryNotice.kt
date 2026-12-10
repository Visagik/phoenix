package com.phoenix.app

/**
 * Потеря исключения из оптимизации батареи (шаг 43, п. 1). Чистая логика, без Android.
 * Журнал Xiaomi 08.12: «оптимизация батареи отключена → действует» — прошивка сама вернула ограничение, дальше doze во время поиска сервера.
 * Предупреждаем только того, у кого исключение было: человек, не дававший его, уведомления не получает.
 */
object BatteryNotice {
    const val PERIOD_MS = 24 * 3_600_000L

    /** Исключение было и пропало (по двум чтениям). */
    fun lost(prevIgnoring: Int, nowIgnoring: Int): Boolean = prevIgnoring == 1 && nowIgnoring == 0

    /** Запомнить, что исключение когда-то было: [everHad] прежнее значение, [ignoringNow] — 1 исключение действует. */
    fun everHad(everHad: Boolean, ignoringNow: Int): Boolean = everHad || ignoringNow == 1

    /** Строка на главном экране: исключение давали, а сейчас его нет (−1 — не знаем, не показываем). */
    fun showOnMain(everHad: Boolean, ignoringNow: Int): Boolean = everHad && ignoringNow == 0

    /** Уведомление: исключение давали, сейчас нет, и не чаще раза в сутки. */
    fun shouldNotify(everHad: Boolean, ignoringNow: Int, lastNoticeAt: Long, now: Long): Boolean =
        showOnMain(everHad, ignoringNow) && (lastNoticeAt <= 0L || now - lastNoticeAt >= PERIOD_MS)
}
