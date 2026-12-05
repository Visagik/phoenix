package com.phoenix.app

/** Почему сменилась сеть, если это видно дешёвыми вызовами: режим полёта, Wi-Fi выключен вручную, Wi-Fi включён, но сети нет. Только пометка в `NET:`. */
object NetWhy {
    /** Вид сети из метки: `wifi#2bbd39` → wifi, `mobile:megafon pre-5g` → mobile, остальное — none/other. */
    fun kind(label: String): String = when {
        label.startsWith("wifi") -> "wifi"
        label.startsWith("mobile") -> "mobile"
        label.isEmpty() || label == "none" || label.startsWith("нет") -> "none"
        else -> "other"
    }

    /** Хвост строки (с пробелом и скобками) или пусто. null у [wifiEnabled]/[airplane] — не удалось узнать. */
    fun text(oldLabel: String, newLabel: String, wifiEnabled: Boolean?, airplane: Boolean?): String {
        val n = kind(newLabel); val o = kind(oldLabel)
        return when {
            airplane == true && n != "wifi" -> " (режим полёта)"
            n == "wifi" -> ""
            wifiEnabled == false && o == "wifi" -> " (Wi-Fi выключен)"
            wifiEnabled == true && o == "wifi" -> " (Wi-Fi включён, но сети нет)"
            else -> ""
        }
    }
}
