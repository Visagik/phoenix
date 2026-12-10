package com.phoenix.app

import android.content.Context

/** Строка о памяти процесса для журнала: по журналу 15–19.11 процесс убивали «из-за нехватки памяти» (до 1446 МБ), а что растёт — неизвестно. */
object MemInfo {
    fun line(tag: String): String = try {
        val rt = Runtime.getRuntime()
        val heapMb = (rt.totalMemory() - rt.freeMemory()) / MB
        val maxMb = rt.maxMemory() / MB
        val nativeMb = android.os.Debug.getNativeHeapAllocatedSize() / MB
        val info = android.os.Debug.MemoryInfo().also { android.os.Debug.getMemoryInfo(it) }
        // для своего процесса — Debug.getMemoryInfo; если он отдал 0 (на новых Android бывает), пробуем Debug.getPss (кБ), иначе пишем «н/д», а не 0
        var pssKb = info.totalPss.toLong()
        if (pssKb <= 0L) pssKb = try { android.os.Debug.getPss() } catch (_: Throwable) { 0L }
        "MEM: $tag — куча Java $heapMb из $maxMb МБ, нативная $nativeMb МБ, ${MemText.pss(pssKb)}"
    } catch (e: Throwable) {
        "MEM: $tag — не удалось измерить (${e.javaClass.simpleName})"
    }

    /** Занятая процессом память (PSS) в МБ; 0 — не удалось измерить. */
    fun currentPssMb(): Int = try { (android.os.Debug.getPss() / 1024L).toInt() } catch (_: Throwable) { 0 }

    fun log(context: Context, tag: String) {
        try { Storage(context).log(line(tag)) } catch (_: Throwable) {}
    }

    private const val MB = 1024L * 1024L
}
