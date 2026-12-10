package com.phoenix.app

import android.content.Context
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Пользовательские настройки и служебные отметки (SharedPreferences).
 *
 * Часть настроек можно задать отдельно для каждого режима (белые / чёрные списки): см. [SettingsKeys.SCOPED].
 * По умолчанию ([Scope.AUTO]) значения читаются и пишутся для активного режима: если у него включены «свои настройки» —
 * из них, иначе из общих. Экран настроек открывает нужную область явно: общие или конкретный режим.
 */
class AppSettings(context: Context, private val scope: Scope = Scope.AUTO) {
    enum class Scope { AUTO, COMMON, WHITELIST, BLACKLIST }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("phoenix", Context.MODE_PRIVATE)

    /** Имя режима, чьи ключи сейчас в работе; null — общие. */
    private fun modeName(): String? = when (scope) {
        Scope.COMMON -> null
        Scope.WHITELIST -> Mode.WHITELIST.name
        Scope.BLACKLIST -> Mode.BLACKLIST.name
        Scope.AUTO -> Mode.read(appContext.filesDir).name.takeIf { prefs.getBoolean(SettingsKeys.separateKey(it), false) }
    }

    private fun k(base: String): String = SettingsKeys.scopedKey(base, modeName())

    private fun bool(base: String, def: Boolean) = prefs.getBoolean(k(base), def)
    private fun putBool(base: String, v: Boolean) = prefs.edit().putBoolean(k(base), v).apply()

    /** Есть ли у режима свои настройки (иначе действуют общие). */
    fun isSeparate(mode: Mode): Boolean = prefs.getBoolean(SettingsKeys.separateKey(mode.name), false)

    /** Включить или выключить режиму «свои настройки». При включении сначала копируются текущие общие значения. */
    fun setSeparate(mode: Mode, on: Boolean) {
        val e = prefs.edit()
        if (on && !isSeparate(mode)) {
            val all = prefs.all
            for ((from, to) in SettingsKeys.copyPlan(all.keys, mode.name)) {
                when (val v = all[from]) {
                    is Boolean -> e.putBoolean(to, v)
                    is Int -> e.putInt(to, v)
                    is Float -> e.putFloat(to, v)
                    is Long -> e.putLong(to, v)
                    is String -> e.putString(to, v)
                    else -> {}
                }
            }
        }
        e.putBoolean(SettingsKeys.separateKey(mode.name), on).apply()
    }

    /** Названия настроек режима, которые отличаются от общих. */
    fun overriddenLabels(mode: Mode): List<String> {
        if (!isSeparate(mode)) return emptyList()
        return SettingsKeys.overridden(prefs.all, mode.name).map { SettingsKeys.LABELS[it] ?: it }
    }

    /** Вернуть режим к общим настройкам: убрать его значения и выключить «свои настройки». */
    fun resetOverrides(mode: Mode) {
        val e = prefs.edit()
        SettingsKeys.resetKeys(prefs.all.keys, mode.name).forEach { e.remove(it) }
        e.putBoolean(SettingsKeys.separateKey(mode.name), false).apply()
    }

    /** Во сколько запускать ночной сбор. По умолчанию 00:05, как в cron. */
    var runHour: Int
        get() = prefs.getInt("run_hour", 0).coerceIn(0, 23)
        set(v) = prefs.edit().putInt("run_hour", v.coerceIn(0, 23)).apply()

    var runMinute: Int
        get() = prefs.getInt("run_minute", 5).coerceIn(0, 59)
        set(v) = prefs.edit().putInt("run_minute", v.coerceIn(0, 59)).apply()

    /** Запускать сбор только когда телефон на зарядке (экономия батареи). */
    var onlyCharging: Boolean
        get() = prefs.getBoolean("only_charging", LiteProfile.defaultOnlyCharging(false))
        set(v) = prefs.edit().putBoolean("only_charging", v).apply()

    /** Сбор и перепроверку выполнять только по Wi-Fi (см. [WifiOnlyPolicy]: через трое суток без сбора ограничение снимается). */
    var wifiOnly: Boolean
        get() = prefs.getBoolean("bg_wifi_only", false)
        set(v) = prefs.edit().putBoolean("bg_wifi_only", v).apply()

    /** Исключение из оптимизации батареи когда-то действовало (шаг 43): без этого предупреждение о его потере не показываем. */
    var batteryExemptEver: Boolean
        get() = prefs.getBoolean("battery_exempt_ever", false)
        set(v) = prefs.edit().putBoolean("battery_exempt_ever", v).apply()

    /** Когда последний раз показали уведомление о потере исключения (не чаще раза в сутки). */
    var batteryNoticeAt: Long
        get() = prefs.getLong("battery_notice_at", 0L)
        set(v) = prefs.edit().putLong("battery_notice_at", v).apply()

    /** Суточный лимит фоновых проверок по мобильной сети, МБ; 0 — без лимита (см. [BackgroundBudget]). */
    var mobileBudgetMb: Int
        get() = BackgroundBudget.clampMb(prefs.getInt("bg_mobile_mb", BackgroundBudget.DEFAULT_MB))
        set(v) = prefs.edit().putInt("bg_mobile_mb", BackgroundBudget.clampMb(v)).apply()

    /** Страны, которые предпочитать, страны и серверы, к которым не подключаться (по одному в строке; см. [PoolPolicy]). */
    var poolPrefer: String
        get() = prefs.getString("pool_prefer", "") ?: ""
        set(v) = prefs.edit().putString("pool_prefer", v).apply()
    var poolAvoid: String
        get() = prefs.getString("pool_avoid", "") ?: ""
        set(v) = prefs.edit().putString("pool_avoid", v).apply()
    var poolHidden: String
        get() = prefs.getString("pool_hidden", "") ?: ""
        set(v) = prefs.edit().putString("pool_hidden", v).apply()

    // ---- режим, переподключение, политика целей ----

    /** Сам определять тип блокировок (белые/чёрные списки) и переключать режим. */
    var autoMode: Boolean
        get() = LiteProfile.autoMode(prefs.getBoolean("auto_mode", true))
        set(v) = prefs.edit().putBoolean("auto_mode", v).apply()

    /** Когда и в какой сети режим выбран вручную (автоопределение после этого ненадолго молчит). */
    var manualModeAt: Long
        get() = prefs.getLong("manual_mode_at", 0L)
        set(v) = prefs.edit().putLong("manual_mode_at", v).apply()

    var manualModeNet: String
        get() = prefs.getString("manual_mode_net", "") ?: ""
        set(v) = prefs.edit().putString("manual_mode_net", v).apply()

    /** Результат последнего определения типа блокировок (для показа). */
    var lastDetect: String
        get() = prefs.getString("last_detect", "") ?: ""
        set(v) = prefs.edit().putString("last_detect", v).apply()

    var lastDetectAt: Long
        get() = prefs.getLong("last_detect_at", 0L)
        set(v) = prefs.edit().putLong("last_detect_at", v).apply()

    /** Сам переподключаться на запасной конфиг, если туннель перестал работать. */
    var autoReconnect: Boolean
        get() = bool("auto_reconnect", true)
        set(v) = putBool("auto_reconnect", v)

    /** Общий выбор для целей: А (только она через свой сервер) или Б (переключить весь VPN). */
    var globalPolicy: Policy
        get() = Policy.entries.firstOrNull { it.name == prefs.getString(k("global_policy"), null) && it != Policy.DEFAULT } ?: Policy.AUTO
        set(v) = prefs.edit().putString(k("global_policy"), v.name).apply()

    /** Мерить скорость и по мобильной сети (тратит трафик, по умолчанию только Wi-Fi). */
    var speedOnMetered: Boolean
        get() = bool("speed_on_metered", false)
        set(v) = putBool("speed_on_metered", v)

    /** Раз в неделю сохранять копию настроек и данных во внутреннюю память (последние три). */
    var autoBackup: Boolean
        get() = prefs.getBoolean("auto_backup", true)
        set(v) = prefs.edit().putBoolean("auto_backup", v).apply()

    var lastAutoBackupAt: Long
        get() = prefs.getLong("auto_backup_at", 0L)
        set(v) = prefs.edit().putLong("auto_backup_at", v).apply()

    /** DNS туннеля (имя из [DnsProvider]); одно значение на все режимы. */
    var dnsProvider: String
        get() = DnsProvider.fromId(prefs.getString("dns_provider", null)).name
        set(v) = prefs.edit().putString("dns_provider", DnsProvider.fromId(v).name).apply()

    /** Проба нового DNS: какой был раньше и когда началась (0 — пробы нет). */
    var dnsTrialPrev: String
        get() = DnsProvider.fromId(prefs.getString("dns_trial_prev", null)).name
        set(v) = prefs.edit().putString("dns_trial_prev", DnsProvider.fromId(v).name).apply()

    var dnsTrialAt: Long
        get() = prefs.getLong("dns_trial_at", 0L)
        set(v) = prefs.edit().putLong("dns_trial_at", v).apply()

    /** Если проба DNS просрочена — вернуть прежний. @return true, если откат был сделан */
    fun settleDnsTrial(now: Long): Boolean {
        if (!DnsTrial.expired(dnsTrialAt, now)) return false
        dnsProvider = dnsTrialPrev
        dnsTrialAt = 0L
        return true
    }

    /** Сколько часов держать сервер, выбранный вручную (0 — пока не отключу). Одно значение на все режимы. */
    var pinHours: Int
        get() = PinPolicy.clamp(prefs.getInt("pin_hours", 0))
        set(v) = prefs.edit().putInt("pin_hours", PinPolicy.clamp(v)).apply()

    /** Менять сервер, если через него почти ничего не качается (интернет «есть», но страницы и фото не грузятся). */
    var slowSwitch: Boolean
        get() = bool("slow_switch", LiteProfile.defaultSlowSwitch())
        set(v) = putBool("slow_switch", v)

    /** Ниже этой скорости (Мбит/с) при активной работе считаем сервер медленным. */
    var slowMinMbps: Float
        get() = prefs.getFloat(k("slow_min_mbps"), 0.5f).coerceIn(0.1f, 20f)
        set(v) = prefs.edit().putFloat(k("slow_min_mbps"), v.coerceIn(0.1f, 20f)).apply()

    /** Устаревшее общее поле: теперь последнее подключение хранится по режимам (Storage.lastConnection). Нужно только для переноса. */
    var lastLink: String
        get() = prefs.getString("last_link", "") ?: ""
        set(v) = prefs.edit().putString("last_link", v).apply()

    var lastTitle: String
        get() = prefs.getString("last_title", "") ?: ""
        set(v) = prefs.edit().putString("last_title", v).apply()

    /** Подключать VPN сам при включении телефона и при открытии приложения. По умолчанию выключено. */
    var autoConnect: Boolean
        get() = bool("auto_connect", false)
        set(v) = putBool("auto_connect", v)

    /**
     * Техническая отметка (не настройка, не зависит от режима): пользователь хочет, чтобы VPN был включён.
     * Ставится при удачном подключении, снимается при «Отключить», отзыве VPN системой и ошибке запуска.
     * Нужна, чтобы служба, перезапущенная системой без явной команды (гибель процесса, «Постоянный VPN»),
     * знала, поднимать ли туннель заново, а не просто сворачиваться до открытия приложения.
     */
    var vpnWanted: Boolean
        get() = prefs.getBoolean("vpn_wanted", false)
        set(v) = prefs.edit().putBoolean("vpn_wanted", v).apply()

    /**
     * Разрыв цикла: не больше трёх самостоятельных перезапусков VPN за 10 минут (если прошивка убивает процесс
     * быстрее, чем он успевает подняться). Возвращает true, если перезапуск разрешён, и сразу его засчитывает.
     */
    fun noteVpnRestart(now: Long = System.currentTimeMillis()): Boolean {
        val key = "vpn_restart_times"
        val kept = (prefs.getString(key, "") ?: "").split(",").mapNotNull { it.toLongOrNull() }.filter { now - it < 10 * 60_000L }
        if (kept.size >= 3) return false
        prefs.edit().putString(key, (kept + now).joinToString(",")).apply()
        return true
    }

    /** Как быть с IPv6: по умолчанию перехватывается и блокируется (приложения переходят на IPv4), утечек мимо VPN нет. */
    var ipv6Mode: Ipv6Mode
        get() = Ipv6Mode.entries.firstOrNull { it.name == prefs.getString(k("ipv6_mode"), null) } ?: Ipv6Mode.BLOCK
        set(v) = prefs.edit().putString(k("ipv6_mode"), v.name).apply()

    /** Если VPN не удалось поднять или он оборвался — держать туннель и не пускать трафик в обход. По умолчанию выключено. */
    var killSwitch: Boolean
        get() = bool("kill_switch", false)
        set(v) = putBool("kill_switch", v)

    /**
     * Закрывать QUIC (UDP 443). Многие серверы не пропускают UDP, и приложения долго ждут, прежде чем перейти на обычный TCP;
     * при закрытом QUIC они переходят сразу. Включено по умолчанию.
     */
    var blockQuic: Boolean
        get() = bool("block_quic", true)
        set(v) = putBool("block_quic", v)

    /** Движок туннеля hev-socks5-tunnel (как у v2rayNG) вместо встроенного в ядро. Общая настройка, по умолчанию выключено. */
    var hevEngine: Boolean
        get() = LiteProfile.hevEngine(prefs.getBoolean("tun_engine_hev", false))
        set(v) = prefs.edit().putBoolean("tun_engine_hev", v).apply()

    /** Необязательная ссылка (https) на файл правил регионов: какие сайты закрыты по стране выхода и по каким фразам узнавать страницу-заглушку. */
    var geoRulesUrl: String
        get() = prefs.getString("geo_rules_url", "") ?: ""
        set(v) = prefs.edit().putString("geo_rules_url", v.trim()).apply()

    /** Если запасной сервер не нашёлся, само запускать полную перепроверку всех конфигов (не чаще раза в 30 минут). */
    var autoRecheck: Boolean
        get() = bool("auto_recheck", true)
        set(v) = putBool("auto_recheck", v)

    /** Сами проверять выбранные сервисы у рабочих конфигов (после перепроверки и в фоне). По умолчанию включено. */
    var autoServiceCheck: Boolean
        get() = LiteProfile.autoServiceCheck(bool("auto_service_check", true))
        set(v) = putBool("auto_service_check", v)

    // ---- расписание сбора (общее) ----

    var scheduleKind: ScheduleKind
        get() = ScheduleKind.entries.firstOrNull { it.name == prefs.getString("schedule_kind", null) } ?: ScheduleKind.DAILY
        set(v) = prefs.edit().putString("schedule_kind", v.name).apply()

    /** Для режима «раз в несколько часов»: через сколько часов после последнего удачного сбора собирать снова. */
    var intervalHours: Int
        get() = prefs.getInt("interval_hours", 12).coerceIn(1, 168)
        set(v) = prefs.edit().putInt("interval_hours", v.coerceIn(1, 168)).apply()

    /** Сколько дней рабочие конфиги прошлого сбора остаются в пуле, если источник их больше не отдаёт; 0 — не переносить (см. [CarryOver]). */
    var carryDays: Int
        get() = prefs.getInt("carry_days", 3).coerceIn(0, 14)
        set(v) = prefs.edit().putInt("carry_days", v.coerceIn(0, 14)).apply()

    /** Последняя найденная на GitHub версия приложения и ссылка на её страницу (см. [UpdateChecker]); о какой версии уже уведомили; когда проверяли. */
    var updateTag: String
        get() = prefs.getString("update_tag", "") ?: ""
        set(v) = prefs.edit().putString("update_tag", v).apply()
    var updateUrl: String
        get() = prefs.getString("update_url", "") ?: ""
        set(v) = prefs.edit().putString("update_url", v).apply()
    /** Файл новой версии: ссылка, контрольная сумма и размер (для скачивания по выбору пользователя). */
    var updateApkUrl: String
        get() = prefs.getString("update_apk_url", "") ?: ""
        set(v) = prefs.edit().putString("update_apk_url", v).apply()
    var updateApkSha: String
        get() = prefs.getString("update_apk_sha", "") ?: ""
        set(v) = prefs.edit().putString("update_apk_sha", v).apply()
    var updateApkSize: Long
        get() = prefs.getLong("update_apk_size", 0L)
        set(v) = prefs.edit().putLong("update_apk_size", v).apply()
    /** Новая версия подписана другим ключом: поверх не встанет, нужно удалить приложение (см. [ReinstallPlan]). */
    var updateReinstall: Boolean
        get() = prefs.getBoolean("update_reinstall", false)
        set(v) = prefs.edit().putBoolean("update_reinstall", v).apply()
    /**
     * Какую версию получать: «release» (обычная) или «debug» (для тестировщиков); null — ещё не выбирал. Только full: в Lite не используется.
     * Входит в резервную копию.
     */
    var updateChannel: String?
        get() = prefs.getString("update_channel", null)?.takeIf { it == UpdateCheck.CHANNEL_RELEASE || it == UpdateCheck.CHANNEL_DEBUG }
        set(v) = prefs.edit().apply { if (v == UpdateCheck.CHANNEL_RELEASE || v == UpdateCheck.CHANNEL_DEBUG) putString("update_channel", v) else remove("update_channel") }.apply()
    /** В последнем найденном релизе есть оба файла full (с «debug» и без): тогда можно предложить ту же версию другим вариантом. */
    var updateVariantsBoth: Boolean
        get() = prefs.getBoolean("update_variants_both", false)
        set(v) = prefs.edit().putBoolean("update_variants_both", v).apply()
    var updateNotified: String
        get() = prefs.getString("update_notified", "") ?: ""
        set(v) = prefs.edit().putString("update_notified", v).apply()
    var updateCheckedAt: Long
        get() = prefs.getLong("update_checked_at", 0L)
        set(v) = prefs.edit().putLong("update_checked_at", v).apply()

    /** Когда последний раз сбор удался для всех режимов (мс); нужен режиму «раз в несколько часов». */
    var lastSuccessAt: Long
        get() = prefs.getLong("last_success_at", 0L)
        set(v) = prefs.edit().putLong("last_success_at", v).apply()

    /** Когда показана первая карточка обучения (мс); сбрасывается в 0, когда записана метрика ONBOARD о первом подключении. */
    var onboardStartedAt: Long
        get() = prefs.getLong("onboard_started_at", 0L)
        set(v) = prefs.edit().putLong("onboard_started_at", v).apply()

    /** Когда последний раз делали запас белых (мс) — не чаще раза в сутки. */
    var whiteReserveAt: Long
        get() = prefs.getLong("white_reserve_at", 0L)
        set(v) = prefs.edit().putLong("white_reserve_at", v).apply()

    /** Когда последний раз показано «в белых нет рабочих серверов» (мс) — не чаще раза в час. */
    var whiteWarnAt: Long
        get() = prefs.getLong("white_warn_at", 0L)
        set(v) = prefs.edit().putLong("white_warn_at", v).apply()

    /** Когда последний раз полная перепроверка обновила серии «мало живых» у источников (мс) — не чаще раза в сутки. */
    var lowShareDay: String
        get() = prefs.getString("low_share_day", "") ?: ""
        set(v) = prefs.edit().putString("low_share_day", v).apply()

    /** Когда последний раз запускалась полная перепроверка конфигов (мс). */
    var lastRecheckAt: Long
        get() = prefs.getLong("last_recheck_at", 0L)
        set(v) = prefs.edit().putLong("last_recheck_at", v).apply()

    /** Автоматические тихие часы по часам активности (когда телефоном обычно не пользуются). */
    var quietAuto: Boolean
        get() = prefs.getBoolean("quiet_auto", true)
        set(v) = prefs.edit().putBoolean("quiet_auto", v).apply()

    /** «Фокус»: пока открыто приложение из целей, тяжёлые проверки и смена сервера по скорости ждут. */
    var focusMode: Boolean
        get() = prefs.getBoolean("focus_mode", false)
        set(v) = prefs.edit().putBoolean("focus_mode", v).apply()

    /** Бегущая строка с фактами о приложении вверху главного экрана (см. [Facts]); переключатель в «Ещё → Фишки». */
    var factsTicker: Boolean
        get() = prefs.getBoolean("facts_ticker", LiteProfile.defaultFactsTicker(false))
        set(v) = prefs.edit().putBoolean("facts_ticker", v).apply()

    /** Анимации главного экрана (свечение круга); системное «Убрать анимацию» их выключает независимо от этого переключателя. */
    var animations: Boolean
        get() = prefs.getBoolean("animations", LiteProfile.defaultAnimations())
        set(v) = prefs.edit().putBoolean("animations", v).apply()

    /** Язык интерфейса на Android 10–12 (на 13+ его выбирает система); пусто — как в системе. */
    var language: String
        get() = LanguageChoice.clamp(prefs.getString("language", ""))
        set(v) = prefs.edit().putString("language", LanguageChoice.clamp(v)).apply()

    /** Какие приложения идут через VPN: 0 все, кроме списка обхода; 1 только выбранные (см. [AppsMode]). */
    var appsMode: Int
        get() = AppsMode.clamp(prefs.getInt("apps_mode", 0))
        set(v) = prefs.edit().putInt("apps_mode", AppsMode.clamp(v)).apply()

    /** Приложения, идущие через VPN в режиме «только выбранные» (по одному в строке). */
    var onlyApps: String
        get() = prefs.getString("only_apps", "") ?: ""
        set(v) = prefs.edit().putString("only_apps", v).apply()

    /** Скорость перепроверки: 0 бережно, 1 обычно, 2 быстро (см. [RecheckSpeed]). */
    var recheckSpeed: Int
        get() = RecheckSpeed.clamp(prefs.getInt("recheck_speed", LiteProfile.defaultRecheckSpeed(RecheckSpeed.DEFAULT, RecheckSpeed.GENTLE)))
        set(v) = prefs.edit().putInt("recheck_speed", RecheckSpeed.clamp(v)).apply()

    var activityStyle: Int
        get() = ActivityStyle.clamp(prefs.getInt("activity_style", ActivityStyle.DEFAULT))
        set(v) = prefs.edit().putInt("activity_style", ActivityStyle.clamp(v)).apply()

    /** Тема: 0 как в системе, 1 светлая, 2 тёмная (см. [ThemeChoice]). */
    var theme: Int
        get() = ThemeChoice.clamp(prefs.getInt("theme", 0))
        set(v) = prefs.edit().putInt("theme", ThemeChoice.clamp(v)).apply()

    /** Размер журнала: 0 короткий, 1 обычный, 2 подробный (см. [LogSize]). */
    var logSize: Int
        get() = LogSize.clamp(prefs.getInt("log_size", 1))
        set(v) = prefs.edit().putInt("log_size", LogSize.clamp(v)).apply()

    /** Номер пройденной версии первого запуска (см. [Onboarding]); 0 — не проходил. */
    var onboardingSeen: Int
        get() = prefs.getInt("onboarding_seen", 0)
        set(v) = prefs.edit().putInt("onboarding_seen", v).apply()

    /** Версия, для которой пользователь уже видел окно «Что нового» (см. [WhatsNew]); пусто — не видел. */
    var whatsNewSeen: String
        get() = prefs.getString("whats_new_seen", "") ?: ""
        set(v) = prefs.edit().putString("whats_new_seen", v).apply()

    /** Пользователь сам отметил, что включил автозапуск (система не даёт это проверить). */
    var autostartConfirmed: Boolean
        get() = prefs.getBoolean("autostart_confirmed", false)
        set(v) = prefs.edit().putBoolean("autostart_confirmed", v).apply()

    /** При смене сервера учитывать, какое приложение открыто сейчас: первыми пробуются серверы, на которых оно работает. */
    var appAwareFailover: Boolean
        get() = LiteProfile.appAwareFailover(prefs.getBoolean("app_aware_failover", true))
        set(v) = prefs.edit().putBoolean("app_aware_failover", v).apply()

    /** Свои тихие часы: сильнее автоматических. */
    var quietManual: Boolean
        get() = prefs.getBoolean("quiet_manual", false)
        set(v) = prefs.edit().putBoolean("quiet_manual", v).apply()

    var quietFrom: Int
        get() = prefs.getInt("quiet_from", 23).coerceIn(0, 23)
        set(v) = prefs.edit().putInt("quiet_from", v.coerceIn(0, 23)).apply()

    var quietTo: Int
        get() = prefs.getInt("quiet_to", 7).coerceIn(0, 23)
        set(v) = prefs.edit().putInt("quiet_to", v.coerceIn(0, 23)).apply()

    /** Когда последний раз целиком отработала перепроверка целей (мс): нужно, чтобы тяжёлое без зарядки не голодало. */
    var lastTargetsAt: Long
        get() = prefs.getLong("last_targets_at", 0L)
        set(v) = prefs.edit().putLong("last_targets_at", v).apply()

    /** «Вернуть рекомендуемые»: удаляет сохранённые значения (без них действуют умолчания). Личные настройки, расписание и данные не трогаются. */
    fun resetRecommended(): Int {
        val present = prefs.all.keys
        val keys = SettingsKeys.recommendedResetKeys(modeName()).filter { it in present }
        if (keys.isEmpty()) return 0
        val e = prefs.edit()
        keys.forEach { e.remove(it) }
        e.apply()
        return keys.size
    }

    /** Настройки, которые уходят в резервную копию (ключ → тип: b, i, f, s). Служебные отметки сбора не переносим. */
    private val portable = SettingsKeys.portable(Mode.entries.map { it.name })

    /** Списки «по одному в строке» для копии (пустые не отдаём). */
    fun exportLists(): Map<String, List<String>> =
        SettingsKeys.LISTS.associateWith { k -> (prefs.getString(k, "") ?: "").lines().map { it.trim() }.filter { it.isNotEmpty() } }.filterValues { it.isNotEmpty() }

    /** Записать списки из копии; ключи только из [SettingsKeys.LISTS]. @return сколько списков записано */
    fun importLists(lists: Map<String, List<String>>): Int {
        val e = prefs.edit()
        var n = 0
        for (k in SettingsKeys.LISTS) {
            val v = lists[k] ?: continue
            e.putString(k, v.map { it.trim() }.filter { it.isNotEmpty() && !it.contains('\n') }.distinct().sorted().joinToString("\n")); n++
        }
        e.apply()
        return n
    }

    fun exportMap(): Map<String, String> {
        val all = prefs.all
        return portable.keys.filter { all[it] != null }.associateWith { all[it].toString() }
    }

    /** @return сколько настроек применено */
    fun importMap(map: Map<String, String>): Int {
        val e = prefs.edit()
        var n = 0
        for ((k, t) in portable) {
            val v = map[k] ?: continue
            when (t) {
                'b' -> v.toBooleanStrictOrNull()?.let { e.putBoolean(k, it); n++ }
                'i' -> v.toIntOrNull()?.let { e.putInt(k, it); n++ }
                'f' -> v.toFloatOrNull()?.let { e.putFloat(k, it); n++ }
                else -> {
                    val ok = when {
                        k.endsWith("global_policy") -> Policy.entries.any { it.name == v }
                        k.endsWith("ipv6_mode") -> Ipv6Mode.entries.any { it.name == v }
                        k == "schedule_kind" -> ScheduleKind.entries.any { it.name == v }
                        k == "dns_provider" -> DnsProvider.entries.any { it.name == v }
                        else -> SettingsKeys.importValueOk(k, v)
                    }
                    if (ok) { e.putString(k, v); n++ }
                }
            }
        }
        e.apply()
        return n
    }

    fun timeText(): String = "%02d:%02d".format(runHour, runMinute)

    // ---- диагностика запусков ----

    /** Когда началась последняя попытка сбора (мс), 0 — не было. */
    var lastAttemptAt: Long
        get() = prefs.getLong("last_attempt_at", 0L)
        set(v) = prefs.edit().putLong("last_attempt_at", v).apply()

    /** Кто запустил последний сбор: alarm / worker / manual / catch-up / boot. */
    var lastTrigger: String
        get() = prefs.getString("last_trigger", "") ?: ""
        set(v) = prefs.edit().putString("last_trigger", v).apply()

    var lastResult: String
        get() = prefs.getString("last_result", "") ?: ""
        set(v) = prefs.edit().putString("last_result", v).apply()

    /** На какое время (мс) поставлен будильник и точный ли он. */
    var alarmAt: Long
        get() = prefs.getLong("alarm_at", 0L)
        set(v) = prefs.edit().putLong("alarm_at", v).apply()

    var alarmExact: Boolean
        get() = prefs.getBoolean("alarm_exact", false)
        set(v) = prefs.edit().putBoolean("alarm_exact", v).apply()

    fun recordAttempt(trigger: String) {
        prefs.edit().putLong("last_attempt_at", System.currentTimeMillis()).putString("last_trigger", trigger)
            .putString("last_result", "выполняется…").apply()
    }

    fun recordResult(summary: String) {
        prefs.edit().putString("last_result", summary).apply()
    }

    fun lastRunText(): String {
        val at = lastAttemptAt
        if (at == 0L) return "ещё не запускался"
        val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .format(LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(at), java.time.ZoneId.systemDefault()))
        return "$time · ${lastTrigger.ifBlank { "?" }} · ${lastResult.ifBlank { "?" }}"
    }
}
