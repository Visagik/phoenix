package com.phoenix.app

/**
 * Строка журнала вместо немого `catch`: где поймали и какой тип ошибки, без текста сообщения (в нём бывают адреса и ключи).
 * Повторы одной и той же строки журнал сворачивает сам (`LogRepeat`), поэтому цикл не засоряет файл.
 */
object CaughtLog {
    /** `WARN: <где> — <ТипОшибки>`; [where] — короткое русское название места без данных. */
    fun line(where: String, e: Throwable): String = "WARN: ${where.take(80)} — ${e.javaClass.simpleName.ifEmpty { "ошибка" }}"
}
