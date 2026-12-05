package com.phoenix.desktop

/** Версия окна: Gradle кладёт `version` из desktop/build.gradle.kts в ресурс [RESOURCE]; не нашлось — [UNKNOWN]. */
object AppVersion {
    const val RESOURCE = "phoenix-desktop.properties"
    const val UNKNOWN = "неизвестно"

    /** Берёт значение `version=…` из текста ресурса; пусто или без такой строки — [UNKNOWN]. */
    fun parse(text: String?): String {
        if (text == null) return UNKNOWN
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.startsWith("version=")) return t.removePrefix("version=").trim().ifEmpty { UNKNOWN }
        }
        return UNKNOWN
    }

    val current: String by lazy {
        parse(runCatching { AppVersion::class.java.getResourceAsStream("/$RESOURCE")?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull())
    }
}
