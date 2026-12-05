package com.phoenix.app

/** Пояснение к строке VETO: что автопроверка думала о сервисе на сервере до нажатия кнопки. Время ответа ≥ 0 — открывался, коды в [CheckServices]. */
object VetoWhy {
    fun prevText(prev: Long?): String = when {
        prev == null -> "не проверялась"
        prev >= 0L -> "«открывается» ($prev мс)"
        prev == -1L -> "«не открылся»"
        prev == -2L -> "«не поддерживается»"
        prev == -3L -> "«открылся частично»"
        else -> "код $prev"
    }
}
