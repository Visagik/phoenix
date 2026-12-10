package com.phoenix.app

import android.content.Context

/** Записать пойманную ошибку одной строкой (см. [CaughtLog]); сама запись никогда не бросает. */
internal fun logCaught(context: Context, where: String, e: Throwable) {
    try { Storage(context).log(CaughtLog.line(where, e)) } catch (_: Throwable) { }
}
