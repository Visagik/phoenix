package com.phoenix.desktop

import com.phoenix.app.BackupCodec
import com.phoenix.app.LanguageChoice
import com.phoenix.app.Mode
import com.phoenix.app.SettingsKeys

/**
 * Какие настройки переносятся между телефоном и ПК и как (чистая логика, без файлов и окна).
 *
 * Файл резервной копии общий (`Backup.export/import`), ключи в нём — телефонные (`SettingsKeys`). У каждого ключа одно из решений:
 *  - ОБЩИЙ — смысл одинаков на телефоне и ПК: превращается в настройку ПК и обратно ([SHARED]);
 *  - ТОЛЬКО ТЕЛЕФОН — на ПК бессмысленен: хранится как есть в отдельном файле ПК и возвращается в следующий экспорт
 *    (цепочка «телефон → ПК → телефон» ничего не теряет) ([PHONE_ONLY], режимные `sep_*`/`m_*_*`, списки);
 *  - ТОЛЬКО ПК — в файл копии не попадает ([PC_ONLY]);
 *  - НЕ В КОПИИ — служебные ключи `SettingsKeys.NOT_IN_BACKUP`: не принимаются и не хранятся.
 */
object DesktopBackupSettings {
    /** Общая настройка: [phone] — ключ в файле копии, [pc] — ключ в [DesktopSettings]. */
    class Shared(
        val phone: String,
        val pc: String,
        val note: String,
        /** Значение из файла → значение ПК; null — не принимать. */
        val toPc: (String) -> String?,
        /** Значение ПК → значение для файла; null — в файл не писать (на телефоне останется своё). */
        val toPhone: (String) -> String?,
        /** Принимать ли значение при импорте с учётом остальных настроек файла. */
        val importIf: (Map<String, String>) -> Boolean = { true },
    )

    private fun bool(v: String): String? = v.takeIf { it == "true" || it == "false" }

    /** Ближайшее из значений выбора на экране ПК (3, 6, 12, 24 ч); ничья — меньшее. */
    internal val INTERVAL_CHOICES = listOf(3, 6, 12, 24)

    internal fun nearestInterval(hours: Int): Int = INTERVAL_CHOICES.minByOrNull { Math.abs(it - hours) * 1000 + it }!!

    val SHARED: List<Shared> = listOf(
        Shared(
            "interval_hours", "intervalHours", "интервал автосбора, часы (на ПК выбор 3/6/12/24; 0 — выключено, в файл не пишется)",
            toPc = { v -> v.toIntOrNull()?.takeIf { it in 1..168 }?.let { nearestInterval(it).toString() } },
            toPhone = { v -> v.toIntOrNull()?.takeIf { it > 0 }?.toString() },
            // у телефона «каждый день в точное время» — интервал там не действует и не должен менять расписание ПК
            importIf = { f -> f["schedule_kind"].let { it == null || it == "INTERVAL" } },
        ),
        Shared(
            "language", "lang", "язык интерфейса (пусто — как в системе, в файл не пишется)",
            toPc = { v -> v.takeIf { it.isEmpty() || LanguageChoice.items.any { l -> l.first == it } } },
            toPhone = { v -> v.takeIf { it.isNotEmpty() } },
        ),
        Shared("auto_reconnect", "autoFailover", "переключаться на запасной сервер при обрыве", ::bool, ::bool),
        Shared("auto_service_check", "checkServices", "проверять выбранные сервисы", ::bool, ::bool),
        Shared("auto_backup", "autoBackup", "автокопия раз в неделю, хранятся 3 последние", ::bool, ::bool),
    )

    /** Ключи ПК, которых нет в копии: [DesktopSettings] ключ → почему. */
    val PC_ONLY: Map<String, String> = linkedMapOf(
        "mode" to "активный режим: у телефона он в отдельном файле `mode.txt` и в копию не входит (данные обоих режимов в копии есть)",
        "socksPort" to "порт SOCKS локального прокси",
        "httpPort" to "порт HTTP локального прокси",
        "systemProxy" to "системный прокси (gsettings)",
        "autoConnect" to "на ПК: подключиться после автосбора; у телефона `auto_connect` — «при включении телефона», смысл другой",
        "parallel" to "число параллельных проверок: у телефона оно вычисляется само (`parallel_limits.tsv`)",
        "bypass" to "сайты напрямую, мимо сервера (у телефона свой список `bypass_sites.txt` в файлах режима)",
        "startMinimized" to "открываться свернутым в трей",
        "closeAction" to "что делать при закрытии окна крестиком: спросить, свернуть в трей или выйти",
        "lastRunMs" to "служебная отметка последнего сбора",
        "lastAutoBackupMs" to "служебная отметка автокопии",
        "lastBackupDir" to "папка, где в последний раз выбирали файл копии (путь с именем пользователя)",
    )

    /** Ключи телефона, которые на ПК не используются: ключ → почему. Сторож в тесте: новая настройка телефона без решения роняет тест. */
    val PHONE_ONLY: Map<String, String> = linkedMapOf(
        "run_hour" to "расписание «каждый день» (на ПК только интервал)", "run_minute" to "расписание «каждый день»",
        "schedule_kind" to "вид расписания телефона", "only_charging" to "сбор только на зарядке", "auto_mode" to "автоопределение режима по сети",
        "app_aware_failover" to "смена сервера по открытому приложению: на ПК пока только журнал", "focus_mode" to "режим «Фокус» телефона",
        "autostart_confirmed" to "автозапуск Android", "quiet_auto" to "тихие часы, уведомления", "quiet_manual" to "тихие часы, уведомления",
        "quiet_from" to "тихие часы, уведомления", "quiet_to" to "тихие часы, уведомления", "animations" to "анимации интерфейса телефона",
        "theme" to "тема телефона", "activity_style" to "вид экрана активности", "recheck_speed" to "скорость перепроверки телефона",
        "apps_mode" to "приложения через VPN (Android)", "pin_hours" to "закрепление сервера", "bg_wifi_only" to "фоновый сбор только по Wi-Fi",
        "bg_mobile_mb" to "лимит фонового трафика по мобильной сети", "dns_provider" to "DNS VPN-службы Android", "carry_days" to "хранение конфигов прошлых сборов",
        "tun_engine_hev" to "движок туннеля Android", "log_size" to "размер журнала телефона", "facts_ticker" to "строка фактов на экране телефона",
        "geo_rules_url" to "правила регионов телефона",
        "update_channel" to "версия приложения для обновлений телефона («Обычная» / «Для тестировщиков»)",
        // режимные (SCOPED), которых на ПК нет
        "global_policy" to "политика целей", "speed_on_metered" to "замеры на мобильной сети", "auto_connect" to "VPN при включении телефона (на ПК смысл другой)",
        "ipv6_mode" to "IPv6 на VPN телефона", "kill_switch" to "защита от обрыва VPN Android", "slow_switch" to "смена при низкой скорости",
        "slow_min_mbps" to "порог скорости", "block_quic" to "закрыть QUIC", "auto_recheck" to "автоперепроверка",
    )

    /** Списки из секций «lists:…» — на ПК не используются, хранятся как есть. */
    val PHONE_ONLY_LISTS: List<String> = SettingsKeys.LISTS

    enum class Kind { SHARED, PHONE_ONLY, NOT_IN_BACKUP, UNKNOWN }

    private val SCOPED_PER_MODE: Set<String> by lazy {
        val out = HashSet<String>()
        for (m in Mode.entries) {
            out += SettingsKeys.separateKey(m.name)
            for (k in SettingsKeys.SCOPED.keys) out += SettingsKeys.scopedKey(k, m.name)
        }
        out
    }

    /** Решение по ключу из файла копии. Режимные `sep_*`, `m_*_*` — «только телефон». */
    fun classify(phoneKey: String): Kind = when {
        SHARED.any { it.phone == phoneKey } -> Kind.SHARED
        phoneKey in SettingsKeys.NOT_IN_BACKUP -> Kind.NOT_IN_BACKUP
        phoneKey in PHONE_ONLY || phoneKey in SCOPED_PER_MODE -> Kind.PHONE_ONLY
        else -> Kind.UNKNOWN
    }

    /** Ключи, которые телефон кладёт в копию (общие, режимные и по каждому режиму): все должны получить решение. */
    fun allPhoneKeys(): Set<String> = SettingsKeys.portable(Mode.entries.map { it.name }).keys

    /** Суффикс ключа в `raw`: значение настройки ПК на момент загрузки копии. */
    private const val SNAP = "@pc"

    private val KEY_OK = Regex("[A-Za-z0-9_]{1,64}")
    private const val MAX_KEYS = 400
    private const val MAX_VALUE = 4096

    /** То, что ПК хранит для телефона: значения «только телефон», списки и исходные телефонные значения общих ключей. */
    class PhoneOnly(
        val settings: Map<String, String> = emptyMap(),
        val lists: Map<String, List<String>> = emptyMap(),
        /** Телефонное значение общего ключа в том виде, как пришло: если ПК его не менял, вернём без искажений (интервал 100 ч не станет 24). */
        val raw: Map<String, String> = emptyMap(),
    ) {
        fun encode(): String {
            val sections = LinkedHashMap<String, List<String>>()
            sections["settings"] = settings.map { (k, v) -> "$k=$v" }
            sections["raw"] = raw.map { (k, v) -> "$k=$v" }
            for ((k, v) in lists) if (v.isNotEmpty()) sections[SettingsKeys.LISTS_PREFIX + k] = v
            return BackupCodec.encode(sections)
        }

        companion object {
            private fun pairs(lines: List<String>?): Map<String, String> {
                val m = LinkedHashMap<String, String>()
                lines?.forEach { l ->
                    val eq = l.indexOf('=')
                    if (eq > 0) m[l.substring(0, eq)] = l.substring(eq + 1)
                }
                return m
            }

            /** Битый или чужой текст — пустой набор: хранилище вспомогательное, оно не должно ломать запуск. */
            fun decode(text: String): PhoneOnly = try {
                val s = BackupCodec.decode(text)
                PhoneOnly(
                    pairs(s["settings"]), PHONE_ONLY_LISTS.mapNotNull { k -> s[SettingsKeys.LISTS_PREFIX + k]?.let { k to it } }.toMap(), pairs(s["raw"]),
                )
            } catch (_: Exception) {
                PhoneOnly()
            }
        }
    }

    /** Результат разбора файла: что применить на ПК, что сохранить для телефона, что не принято. */
    class Imported(val pc: Map<String, String>, val store: PhoneOnly, val notes: List<String>)

    /** Значения настроек ПК ([pc]: ключ ПК → строка) → словарь для `Backup.export`. */
    fun export(pc: Map<String, String>, store: PhoneOnly): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (s in SHARED) {
            val cur = pc[s.pc] ?: continue
            val raw = store.raw[s.phone]
            // значение ПК с момента загрузки не менялось → возвращаем телефонное как было (в том числе не принятое: «каждый день» и т. п.)
            val v = if (raw != null && cur == (store.raw[s.phone + SNAP] ?: s.toPc(raw))) raw else s.toPhone(cur)
            if (v != null) out[s.phone] = v
        }
        for ((k, v) in store.settings) if (classify(k) != Kind.SHARED && classify(k) != Kind.NOT_IN_BACKUP) out[k] = v
        return out
    }

    fun exportLists(store: PhoneOnly): Map<String, List<String>> = store.lists.filterValues { it.isNotEmpty() }

    /**
     * Разбор настроек из файла. [prev] — то, что уже хранится для телефона: ключи, которых нет в новом файле, остаются
     * (импорт ничего не стирает, как и на телефоне).
     */
    fun import(file: Map<String, String>, lists: Map<String, List<String>>, prev: PhoneOnly, current: Map<String, String>): Imported {
        val pc = LinkedHashMap<String, String>()
        val raw = LinkedHashMap(prev.raw)
        val keep = LinkedHashMap(prev.settings)
        var dropped = 0
        var skippedUnits = 0
        for (s in SHARED) {
            val v = file[s.phone] ?: continue
            val p = if (s.importIf(file)) s.toPc(v) else null
            raw[s.phone] = v
            if (p == null) {
                skippedUnits++
                raw[s.phone + SNAP] = current[s.pc] ?: ""
                continue
            }
            pc[s.pc] = p
            raw[s.phone + SNAP] = p
        }
        var phoneOnly = 0
        for ((k, v) in file) {
            when (classify(k)) {
                Kind.SHARED -> {}
                Kind.NOT_IN_BACKUP -> dropped++
                Kind.PHONE_ONLY, Kind.UNKNOWN -> {
                    if (!KEY_OK.matches(k) || v.length > MAX_VALUE || (k !in keep && keep.size >= MAX_KEYS)) { dropped++; continue }
                    if (classify(k) == Kind.UNKNOWN && !SettingsKeys.importValueOk(k, v)) { dropped++; continue }
                    keep[k] = v
                    phoneOnly++
                }
            }
        }
        val keepLists = LinkedHashMap(prev.lists)
        for (k in PHONE_ONLY_LISTS) lists[k]?.let { keepLists[k] = it }
        val notes = ArrayList<String>()
        notes += "Настройки ПК из файла: ${pc.size}" + (if (skippedUnits > 0) " (не принято: $skippedUnits)" else "")
        notes += "Сохранено для телефона (на ПК не действует): $phoneOnly" + (if (keepLists.isNotEmpty()) ", списков ${keepLists.size}" else "")
        if (dropped > 0) notes += "Отброшено служебных или некорректных ключей: $dropped"
        return Imported(pc, PhoneOnly(keep, keepLists, raw), notes)
    }
}
