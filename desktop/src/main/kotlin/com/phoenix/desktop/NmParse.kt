package com.phoenix.desktop

import com.phoenix.app.NetLabel
import com.phoenix.app.WifiId

/**
 * Разбор вывода NetworkManager (`nmcli`) в данные о сети. Чистые функции: строки на входе, данные на выходе, без процессов.
 *
 * Команда (запускает [LinuxNet], язык принудительно C, чтобы значения не переводились):
 * `nmcli -t -f GENERAL.DEVICE,GENERAL.TYPE,GENERAL.STATE,GENERAL.METERED,IP4.GATEWAY,IP4.DNS,IP4.DOMAIN,IP4.ADDRESS device show`
 * Вывод — строки `ключ:значение` (в значении `:` и `\` экранированы обратной косой чертой); ключи списков идут с номером
 * (`IP4.DNS[1]`); новое устройство начинается со строки `GENERAL.DEVICE`.
 * Слежение за событиями: `nmcli monitor` (одна строка — одно событие, см. [LinuxNet]).
 */
enum class NmKind { WIFI, ETHERNET, MOBILE, NONE }

/** Одно устройство из `nmcli device show`. */
data class NmDevice(
    val name: String,
    val type: String,
    val connected: Boolean,
    val metered: Boolean,
    val gateway: String?,
    val dns: List<String>,
    val domains: List<String>,
    val addresses: List<String>,
)

/** Сеть, по которой идёт трафик: вид, оператор (для мобильной), данные для отпечатка Wi-Fi и признак лимитной сети. */
data class NmNet(
    val kind: NmKind,
    val operator: String? = null,
    val gateway: String? = null,
    val dns: List<String> = emptyList(),
    val domains: String? = null,
    val subnets: List<String> = emptyList(),
    val metered: Boolean = false,
    val device: String = "",
) {
    companion object { val NONE = NmNet(NmKind.NONE) }
}

object NmParse {
    const val DEVICE_FIELDS = "GENERAL.DEVICE,GENERAL.TYPE,GENERAL.STATE,GENERAL.METERED,IP4.GATEWAY,IP4.DNS,IP4.DOMAIN,IP4.ADDRESS"

    /** Тип устройства → вид сети. Всё остальное (tun, wireguard, bridge, veth, loopback, vlan…) сетью не считается, как VPN на телефоне. */
    private fun kindOf(type: String): NmKind = when (type.lowercase()) {
        "wifi" -> NmKind.WIFI
        "ethernet" -> NmKind.ETHERNET
        "gsm", "cdma" -> NmKind.MOBILE
        else -> NmKind.NONE
    }

    /** Кто главнее, если подключено несколько: кабель, потом Wi-Fi, потом модем. */
    private fun rank(k: NmKind): Int = when (k) { NmKind.ETHERNET -> 0; NmKind.WIFI -> 1; NmKind.MOBILE -> 2; NmKind.NONE -> 3 }

    /** Значение терсного вывода: `\:` → `:`, `\\` → `\`. */
    fun unescape(v: String): String {
        if ('\\' !in v) return v
        val sb = StringBuilder()
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) { sb.append(v[i + 1]); i += 2 } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    /** «ключ:значение» → пара; `IP4.DNS[1]` приводится к `IP4.DNS`. Строка без двоеточия — null. */
    fun splitLine(line: String): Pair<String, String>? {
        val i = line.indexOf(':')
        if (i <= 0) return null
        return line.substring(0, i).substringBefore('[').trim() to unescape(line.substring(i + 1)).trim()
    }

    /** «лимитная сеть»: yes, guess-yes, «yes (guessed)»; no, unknown и пусто — нет. */
    fun isMetered(v: String): Boolean = v.lowercase().contains("yes")

    fun parseDevices(text: String): List<NmDevice> {
        val out = ArrayList<NmDevice>()
        var name = ""; var type = ""; var state = ""; var metered = ""; var gw: String? = null
        var dns = ArrayList<String>(); var dom = ArrayList<String>(); var addr = ArrayList<String>()
        var open = false
        fun flush() {
            if (open) out += NmDevice(name, type, state.trim().startsWith("100"), isMetered(metered), gw, dns, dom, addr)
            name = ""; type = ""; state = ""; metered = ""; gw = null
            dns = ArrayList(); dom = ArrayList(); addr = ArrayList(); open = false
        }
        for (raw in text.lineSequence()) {
            val (k, v) = splitLine(raw.trimEnd('\r')) ?: continue
            if (k == "GENERAL.DEVICE") { flush(); open = true; name = v; continue }
            if (!open) continue
            when (k) {
                "GENERAL.TYPE" -> type = v
                "GENERAL.STATE" -> state = v
                "GENERAL.METERED" -> metered = v
                "IP4.GATEWAY" -> gw = v.takeIf { it.isNotEmpty() && it != "--" }
                "IP4.DNS" -> if (v.isNotEmpty()) dns += v
                "IP4.DOMAIN" -> if (v.isNotEmpty()) dom += v
                "IP4.ADDRESS" -> if (v.isNotEmpty()) addr += v
            }
        }
        flush()
        return out
    }

    /**
     * Какая сеть сейчас основная: среди подключённых устройств «настоящих» типов берём те, у которых есть шлюз (то есть маршрут по умолчанию);
     * если их несколько, кабель важнее Wi-Fi, Wi-Fi важнее модема (так же выбирает NetworkManager по метрикам). VPN и туннели не в счёт.
     * Оператора для модема `nmcli` не отдаёт, поэтому он всегда null (метка получится «mobile:?»).
     */
    fun pick(devices: List<NmDevice>): NmNet {
        val real = devices.filter { it.connected && kindOf(it.type) != NmKind.NONE }
        val pool = real.filter { it.gateway != null }.ifEmpty { real }
        val d = pool.minByOrNull { rank(kindOf(it.type)) } ?: return NmNet.NONE
        return NmNet(
            kind = kindOf(d.type), operator = null, gateway = d.gateway, dns = d.dns,
            domains = d.domains.joinToString(",").ifEmpty { null },
            subnets = d.addresses.mapNotNull { subnetOf(it) }, metered = d.metered, device = d.name,
        )
    }

    fun parse(text: String): NmNet = pick(parseDevices(text))

    /** «192.0.2.15/24» → «192.0.2.0/24» (как на телефоне: без собственного адреса). */
    fun subnetOf(addr: String): String? {
        val parts = addr.split('/')
        if (parts.size != 2) return null
        val octets = parts[0].split('.').map { it.toIntOrNull() ?: return null }
        val prefix = parts[1].toIntOrNull() ?: return null
        if (octets.size != 4 || octets.any { it !in 0..255 }) return null
        return WifiId.subnet(ByteArray(4) { octets[it].toByte() }, prefix).ifEmpty { null }
    }

    /** Имя вида для [NetLabel.of]. */
    fun label(net: NmNet): String = NetLabel.of(net.kind.name, net.operator)

    /** Метка с местом: для Wi-Fi с отпечатком «wifi#a1b2c3», иначе просто метка (как `NetInfo.place` на телефоне). */
    fun place(net: NmNet): String {
        val id = if (net.kind == NmKind.WIFI) WifiId.of(net.gateway, net.dns, net.domains, net.subnets) else ""
        return WifiId.place(label(net), id)
    }
}
