package com.phoenix.app


// Статистика и простои службы (шаг 4 этапа 1 версии 3.9.69: перенос из PhoenixVpn.kt без изменения поведения).

/** Учитывает время работы VPN на текущем сервере (вызывать перед сменой названия сервера, при проверках и при отключении). */
internal fun PhoenixVpnService.statTick(now: Long = System.currentTimeMillis()) {
    val last = statLast
    if (last <= 0L) return
    val delta = now - last
    if (delta < 1000L) return
    try { UsageStats.of(storage.statsFile).addConnected(mainTitle, delta / 1000L, java.time.LocalDate.now().toString(), now) } catch (_: Throwable) { }
    statLast = last + delta / 1000L * 1000L
}

internal fun PhoenixVpnService.stat(key: String) {
    try { UsageStats.of(storage.statsFile).add(key, 1, java.time.LocalDate.now().toString(), System.currentTimeMillis()) } catch (_: Throwable) { }
}

/** Расход на замер скорости кандидата по его настоящему объёму. */
internal fun PhoenixVpnService.energySpeedBytes(bytes: Long) {
    try { EnergyMeter.of(java.io.File(filesDir, "energy.tsv")).addSpeed(bytes, java.time.LocalDate.now().toString(), System.currentTimeMillis()) } catch (_: Throwable) {}
}

internal fun PhoenixVpnService.energy(kind: String, count: Int = 1) {
    try { EnergyMeter.of(java.io.File(filesDir, "energy.tsv")).add(kind, count, java.time.LocalDate.now().toString(), System.currentTimeMillis()) } catch (_: Throwable) {}
}

internal fun PhoenixVpnService.openOutage() {
    val now = System.currentTimeMillis()
    // прежний перерыв так и не закрылся (сервер не нашёлся или сети не было): считаем заново, иначе он приплюсуется к следующему (журнал 07.11: «перерыв 2331 с»)
    if (outageAt == 0L || now - outageAt > DowntimeStats.MAX_SEC * 1000L) outageAt = OutageStart.pick(now, outage.since, lastConnectedAt) // от первой неудачи проверки, а не от начала смены
}

internal fun PhoenixVpnService.closeOutage(kind: String) {
    val start = outageAt
    outageAt = 0L
    if (start <= 0L) return
    val sec = ((System.currentTimeMillis() - start) / 1000L).toInt()
    try {
        val day = java.time.LocalDate.now().toString()
        val st = DowntimeStats.shared(storage.downtimeFile, storage.legacyDowntimeFiles)
        val added = st.add(kind, sec, day)
        if (added) { session.onDowntime(sec.toLong()); DayStats.onDowntime(sec.toLong()) }
        if (added) storage.log("DOWNTIME: связи не было $sec с (${DowntimeStats.kindTitle(kind)}). За сегодня: ${st.summary(day)}${PhoneState.tail(this)}")
        else storage.log("DOWNTIME: перерыв $sec с — дольше ${DowntimeStats.MAX_SEC / 60} мин, в учёт не беру (похоже, интернета не было совсем)")
    } catch (_: Throwable) {
    }
}
