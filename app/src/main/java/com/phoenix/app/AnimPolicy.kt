package com.phoenix.app

import kotlinx.coroutines.flow.MutableStateFlow

/** Когда анимации главного экрана допустимы: включены в приложении и в системе не выставлено «Убрать анимацию» (шкала аниматоров 0). */
object AnimPolicy {
    fun enabled(userOn: Boolean, systemScale: Float): Boolean = userOn && systemScale > 0f

    /** Период «дыхания» свечения круга, мс; доля прозрачности и размера от фазы 0..1. */
    const val GLOW_PERIOD_MS = 2500
    const val GLOW_MAX_SCALE = 0.08f
    const val GLOW_MAX_ALPHA = 0.35f
    fun glowScale(phase: Float): Float = 1f + GLOW_MAX_SCALE * phase.coerceIn(0f, 1f)
    /** Свечение круга «Работает» делает столько вспышек после подключения и замирает (PERF_AUDIT №2: раньше светило без конца). */
    const val GLOW_FLASHES = 3
    /** Бегущая строка с фактом: столько проходов, потом стоит в начале фразы; без анимаций (настройка или система) — 0, строка стоит. */
    const val MARQUEE_PASSES = 2
    fun marqueePasses(animate: Boolean): Int = if (animate) MARQUEE_PASSES else 0
    fun glowAlpha(phase: Float): Float = GLOW_MAX_ALPHA * (1f - phase.coerceIn(0f, 1f))
}

/** Выбор пользователя («Ещё → Внешний вид → Анимации»); читается главным экраном. */
object UiAnim {
    val userOn = MutableStateFlow(true)
}
