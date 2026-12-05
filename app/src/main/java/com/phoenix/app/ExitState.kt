package com.phoenix.app

/**
 * Состояние процесса, которое кладётся в `ActivityManager.setProcessStateSummary` и читается при следующем запуске из записи
 * ApplicationExitInfo: что делал процесс в момент гибели. Чистая логика: байты ASCII, не больше [MAX_BYTES].
 * Пример: `v=1;p=CONN;op=recheck;n=wifi;m=B;h=sd`.
 */
object ExitState {
    const val MAX_BYTES = 128
    const val NOT_RECORDED = "состояние не записано"

    /**
     * @param vpn  VPN включён (служба хочет работать)
     * @param phase фаза VPN (IDLE, CONNECTING, CONNECTED, ERROR…)
     * @param op   идущие тяжёлые операции через «+» (recheck, collect, targets, services, switch) или пусто
     * @param net  метка сети как в NET (`wifi`, `mobile`); идентификаторы обрезаются
     * @param mode режим: B — чёрные списки, W — белые
     * @param phone  состояние телефона: s — экран выключен, d — doze, p — энергосбережение (пусто — обычное)
     */
    fun encode(vpn: Boolean, phase: String, op: String, net: String, mode: String, phone: String = ""): ByteArray {
        val p = phaseCode(phase)
        val o = clean(op, 40, plus = true).ifEmpty { "-" }
        val n = clean(netKind(net), 8).ifEmpty { "-" }
        val m = clean(mode, 1).ifEmpty { "-" }
        val h = clean(phone, 3)
        val s = "v=${if (vpn) 1 else 0};p=$p;op=$o;n=$n;m=$m" + if (h.isNotEmpty()) ";h=$h" else ""
        return s.take(MAX_BYTES).toByteArray(Charsets.US_ASCII)
    }

    /** IDLE → IDLE, CONNECTING → CONN, CONNECTED → UP, ERROR → ERR; незнакомое — первые 4 знака. */
    fun phaseCode(phase: String): String = when (phase.uppercase()) {
        "IDLE" -> "IDLE"
        "CONNECTING" -> "CONN"
        "CONNECTED" -> "UP"
        "ERROR" -> "ERR"
        else -> clean(phase.uppercase(), 4).ifEmpty { "-" }
    }

    /** `wifi#ed66eb` и `mobile:megafon pre-5g` → `wifi` и `mobile`: только вид сети, без идентификаторов. */
    fun netKind(label: String): String = label.trim().lowercase().takeWhile { it in 'a'..'z' }

    private fun clean(s: String, max: Int, plus: Boolean = false): String =
        s.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' || (plus && it == '+') }.take(max)

    /** Русская строка для журнала. Пустые, обрезанные и испорченные байты не бросают исключений и дают [NOT_RECORDED]. */
    fun decode(bytes: ByteArray?): String {
        if (bytes == null || bytes.isEmpty() || bytes.size > MAX_BYTES) return NOT_RECORDED
        val text = try { String(bytes, Charsets.US_ASCII) } catch (_: Throwable) { return NOT_RECORDED }
        val kv = HashMap<String, String>()
        for (part in text.split(';')) {
            val i = part.indexOf('=')
            if (i > 0) kv[part.substring(0, i)] = part.substring(i + 1)
        }
        if (kv["v"] == null && kv["p"] == null) return NOT_RECORDED
        val parts = ArrayList<String>()
        parts += when (kv["v"]) { "1" -> "VPN включён"; "0" -> "VPN выключен"; else -> "VPN: неизвестно" }
        phaseText(kv["p"])?.let { parts += it }
        val ops = kv["op"].orEmpty().split('+').filter { it.isNotEmpty() && it != "-" }.map { opText(it) }
        parts += if (ops.isEmpty()) "тяжёлых операций не шло" else ops.joinToString(" и ")
        netText(kv["n"])?.let { parts += it }
        modeText(kv["m"])?.let { parts += it }
        kv["h"]?.let { phoneText(it) }?.let { parts += it }
        return parts.joinToString(", ")
    }

    private fun phaseText(p: String?): String? = when (p) {
        "IDLE" -> "туннель не поднят"
        "CONN" -> "идёт подключение"
        "UP" -> "туннель поднят"
        "ERR" -> "служба в ошибке"
        else -> null
    }

    fun opText(op: String): String = when (op) {
        "recheck" -> "шла перепроверка"
        "collect" -> "шёл сбор"
        "targets" -> "шла проверка целей"
        "services" -> "шла проверка сервисов"
        "switch" -> "шла смена сервера"
        else -> "операция $op"
    }

    private fun netText(n: String?): String? = when (n) {
        null, "-", "" -> null
        "wifi" -> "сеть wifi"
        "mobile" -> "сеть mobile"
        "none" -> "сети нет"
        else -> "сеть $n"
    }

    private fun modeText(m: String?): String? = when (m) {
        "B" -> "режим Чёрные"
        "W" -> "режим Белые"
        else -> null
    }

    fun phoneText(h: String): String? {
        val t = ArrayList<String>()
        if ('s' in h) t += "экран выкл."
        if ('d' in h) t += "doze"
        if ('p' in h) t += "энергосбережение"
        return if (t.isEmpty()) null else t.joinToString(", ")
    }
}
