package com.phoenix.app

import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.net.ConnectivityManager
import android.net.VpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat

class PhoenixVpnService : VpnService() {
    // необработанная ошибка в фоновой задаче службы не должна ронять всё приложение: пишем в журнал и продолжаем
    internal val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            try { Storage(this).log("ERROR: необработанная ошибка в службе: ${e.javaClass.simpleName}: ${e.message}") } catch (_: Throwable) {}
        }
    )
    internal val opLock = Mutex()

    internal var tun: ParcelFileDescriptor? = null
    internal var controller: XrayCore.Controller? = null
    internal var mainLink = ""
    internal var mainTitle = ""
    internal var healthPort = 0
    @Volatile internal var healthAuth: SocksAuth? = null
    /** Почему последняя проверка здоровья не прошла (по каждому адресу): идёт в строку HEALTH. */
    @Volatile internal var healthDetail = ""
    /** Идёт принудительная смена сервера (повторные нажатия игнорируются). */
    @Volatile internal var switching = false

    /** IPv6 «в туннель» включён, но сервер IPv6 не пропускает: временно закрываем IPv6 правилом, чтобы приложения сразу шли по IPv4. */
    @Volatile internal var ipv6Auto: Ipv6Mode? = null
    internal var activeRoutes: List<AppRoute> = emptyList()
    internal var monitors: List<Job> = emptyList()
    internal var netCallback: ConnectivityManager.NetworkCallback? = null
    internal var screenReceiver: BroadcastReceiver? = null
    internal var idleReceiver: BroadcastReceiver? = null
    @Volatile internal var wantRunning = false
    @Volatile internal var failures = 0
    /** Когда связь была в порядке в последний раз (подключение или восстановление): начало перерыва не может быть раньше (С1). */
    @Volatile internal var lastConnectedAt = 0L
    /** Прямой замер, начатый заранее (на неудаче перед решающей); относится к эпизоду [directAheadSince] и сети эпохи [directAheadEpoch] (С3). */
    @Volatile internal var directAhead: kotlinx.coroutines.Deferred<Boolean>? = null
    @Volatile internal var directAheadSince = 0L
    @Volatile internal var directAheadEpoch = 0L
    @Volatile internal var directAheadAt = 0L
    /** Эпизод потери связи: начало не сбрасывается защитами «сейчас не виню сервер» (см. OutageEpisode). */
    internal val outage = OutageEpisode()
    @Volatile internal var lastPrewarmSlot = -1
    /** Счётчики сеанса для строки SESSION при отключении (в памяти). */
    internal val session = SessionStats()
    /** Вердикт последнего поиска серверов «нет интернета / закрыты зарубежные адреса» (для решения, нужна ли полная перепроверка). */
    @Volatile internal var lastSearchVerdict = OfflineVerdict.Kind.NOT_SUSPECTED
    // шаг 42: смена в белых списках
    /** Прошлый поиск ничего не нашёл — ждём следующий (тройки проверок на мёртвом сервере не гоняем). */
    @Volatile internal var searchEmpty = false
    /** Следующий поиск — узкий (только группа 1, до 30 серверов): прошлый ничего не нашёл, а сервер упал вскоре после выбора. */
    @Volatile internal var narrowNext = false
    /** Прошлый сервер упал вскоре после выбора (по проверке связи). */
    @Volatile internal var lastFellEarly = false
    /** Плановую проверку связи не раньше этого момента (одна в минуту, пока ждём следующий поиск). */
    @Volatile internal var deadWaitUntil = 0L
    /** Поиск при выключенном экране на мобильной сети ничего не нашёл: полную перепроверку запустим на Wi-Fi или при включении экрана. */
    @Volatile internal var recheckAfterSearch = false
    /** Ранний признак «закрыто всё зарубежное» остановил последний поиск. */
    @Volatile internal var lastSearchEarly = false
    /** Накопленный ночной сон телефона (норма): хвост к строке PAUSE и итог дня. */
    internal val pauseTallyHolder = PauseVerdict.SleepTally()
    @Volatile internal var startPending = false
    internal var pendingLink = ""
    internal var lastStartAt = 0L
    /** Режим, данные которого сейчас в работе: при его смене подключение переносится на сервер нового режима. */
    internal var connectedMode: Mode = Mode.WHITELIST
    internal var foreignNote = ""
    internal val slow = SlowMonitor(0.5)
    internal val shape = ShapingDetector()
    internal val appHours by lazy { AppHours(java.io.File(filesDir, "app_hours")) }
    @Volatile internal var lastAppPrepSlot = -1
    internal var lastRx = -1L
    internal var lastTx = -1L
    internal var lastOkRecordAt = 0L
    internal var nextFailoverAt = 0L
    @Volatile internal var modeSwitchedAt = 0L
    /** Сервер, выбранный вручную: автоперебор его не трогает, пока ядро работает (иначе telegram-only уходит из-за общей проверки). */
    @Volatile internal var pinBacking: String? = null
    internal var manualPinLink: String?
        get() = pinBacking
        set(v) { if (v != pinBacking) pinSetAt = if (v != null) System.currentTimeMillis() else 0L; pinBacking = v; VpnState.pinned.value = v != null }
    @Volatile internal var pinSetAt = 0L

    /** Закреплён ли [link] вручную. Закрепление с истёкшим сроком (настройка «Закреплённый сервер») снимается здесь же. */
    internal fun pinned(link: String): Boolean {
        if (manualPinLink == null || manualPinLink != link) return false
        if (PinPolicy.expired(pinSetAt, System.currentTimeMillis(), settings.pinHours)) {
            storage.log("PIN: закрепление [$mainTitle] истекло (${PinPolicy.label(settings.pinHours)}) — дальше сервер выбирается само")
            manualPinLink = null
            return false
        }
        return true
    }
    /** С какого момента у закреплённого вручную сервера не проходит общая проверка (0 — проходит). */
    @Volatile internal var pinFailSince = 0L
    internal var failoverBackoffMs = FAILOVER_BACKOFF_START_MS
    internal val autoSwitchTimes = ArrayList<Long>()
    internal var lastDetectAt = 0L
    /** Проверки на паузе, пока у телефона нет сети (шаг 37). */
    internal val netPause = NetPause()
    internal val lastSwitchAt = HashMap<String, Long>()
    /** Кэш [hasSwitchTargets]: иначе опрос переднего плана читает targets.tsv дважды за круг, в том числе при выключенном экране. Сбрасывается через [PlanBus]. */
    @Volatile internal var switchTargetsCache: Boolean? = null
    internal lateinit var settings: AppSettings

    /** Каждый раз свежий: режим (белые/чёрные списки) мог смениться, пока служба работает. */
    internal val storage: Storage get() = Storage(this)

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { val from = intent.getStringExtra(EXTRA_FROM); scope.launch { disconnect(from) } }
            ACTION_SWITCH -> {
                if (!wantRunning || tun == null) storage.log("SWITCH: VPN не запущен — менять нечего")
                else if (switching) storage.log("SWITCH: смена уже идёт — повторное нажатие проигнорировано")
                else if (refuseManualWithoutNetwork("SWITCH")) { }
                else {
                    switching = true
                    storage.log("SWITCH: запрос на принудительную смену сервера, сеть ${NetInfo.label(this)}")
                    scope.launch {
                        try {
                            failover(forced = true, who = "кнопка «Сменить сервер»")
                        } finally {
                            switching = false
                        }
                    }
                }
            }
            ACTION_SMART -> {
                if (!wantRunning || tun == null) storage.log("SMART: VPN не запущен — менять нечего")
                else if (switching) storage.log("SMART: смена уже идёт — повторное нажатие проигнорировано")
                else if (refuseManualWithoutNetwork("SMART")) { }
                else {
                    switching = true
                    scope.launch {
                        try {
                            smartSwitch()
                        } finally {
                            switching = false
                        }
                    }
                }
            }
            ACTION_FIX -> {
                if (!wantRunning || tun == null) storage.log("FIX: VPN не запущен — менять нечего")
                else if (switching) storage.log("FIX: смена уже идёт — повторное нажатие проигнорировано")
                else if (refuseManualWithoutNetwork("FIX")) { }
                else {
                    switching = true
                    scope.launch {
                        try {
                            fixCurrent()
                        } finally {
                            switching = false
                        }
                    }
                }
            }
            ACTION_SLOW -> {
                if (!wantRunning || tun == null) storage.log("SLOW: VPN не запущен — менять нечего")
                else if (switching) storage.log("SLOW: смена уже идёт — повторное нажатие проигнорировано")
                else if (refuseManualWithoutNetwork("SLOW")) { }
                else {
                    switching = true
                    scope.launch {
                        try {
                            slowNow()
                        } finally {
                            switching = false
                        }
                    }
                }
            }
            ACTION_BYPASS -> {
                // приложения «мимо VPN» задаются при создании туннеля; без пересоздания новый список начинал работать только после ручного переподключения
                if (wantRunning && tun != null && !switching) {
                    switching = true
                    scope.launch {
                        try {
                            applyBypassNow()
                        } finally {
                            switching = false
                        }
                    }
                }
            }
            ACTION_VETO -> {
                if (!wantRunning || tun == null) storage.log("VETO: VPN не запущен")
                else if (switching) storage.log("VETO: смена уже идёт — повторное нажатие проигнорировано")
                else {
                    switching = true
                    scope.launch {
                        try {
                            vetoCurrent()
                        } finally {
                            switching = false
                        }
                    }
                }
            }
            ACTION_UNPIN -> {
                if (manualPinLink == null) storage.log("PIN: закрепления нет — снимать нечего")
                else {
                    manualPinLink = null
                    pinFailSince = 0L
                    nextFailoverAt = 0L
                    storage.log("PIN: закрепление снято пользователем — [$mainTitle] теперь меняется само, как обычно")
                    if (wantRunning && VpnState.status.value.phase == VpnPhase.CONNECTED) setConnected(foreignNote)
                }
            }
            ACTION_SWITCH_TO -> {
                val link = intent.getStringExtra(EXTRA_LINK).orEmpty()
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Phoenix" }
                if (!wantRunning || tun == null) storage.log("SWITCH: VPN не запущен — переключаться некуда")
                else if (link.isBlank()) storage.log("SWITCH: сервер для переключения не указан")
                else if (switching) storage.log("SWITCH: смена уже идёт — выбор [$title] проигнорирован")
                else {
                    switching = true
                    storage.log("SWITCH: выбран вручную [$title], сеть ${NetInfo.label(this)}")
                    scope.launch {
                        try {
                            switchTo(link, title)
                        } finally {
                            switching = false
                        }
                    }
                }
            }
            ACTION_START -> {
                var link = intent.getStringExtra(EXTRA_LINK).orEmpty()
                var title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
                val now = android.os.SystemClock.elapsedRealtime()
                // Несколько команд «подключить» подряд (плитка, открытие приложения, загрузка телефона) не должны
                // превращаться в серию переподключений: повтор того же самого сразу после запуска игнорируем.
                val busyOrUp = startPending || (wantRunning && VpnState.status.value.phase != VpnPhase.ERROR)
                if (busyOrUp && now - lastStartAt < START_DEBOUNCE_MS && (link.isBlank() || link == mainLink || link == pendingLink)) {
                    storage.log("VPN: повторная команда подключения проигнорирована")
                    return START_NOT_STICKY
                }
                lastStartAt = now
                disconnectDone = false // «Подключить → Отключить → Подключить → Отключить» до начала connect(): иначе второе «Отключить» осталось бы без действия
                // выставляем сразу, а не только внутри connect() при успехе: раньше между этой командой и её завершением
                // (десятки — сотни мс до начала корутины, иногда секунды на сам connect) settings.vpnWanted оставался
                // старым значением, и итоговый START_STICKY/START_NOT_STICKY в конце функции зависел от гонки — случись
                // гибель процесса именно в этом окне, служба не поднималась бы заново (находка Фейбла №3). Если подключение
                // в итоге не выйдет и kill switch не держит туннель, fail() сам вернёт значение в false.
                settings.vpnWanted = true
                val explicit = link.isNotBlank() // конфиг выбран пользователем (кнопка «Подключить» у конфига)
                // Сначала сразу поднимаем уведомление: Android требует вызвать startForeground за считаные секунды после
                // startForegroundService, иначе приложение «падает». Выбор конфига (рейтинг тысяч конфигов) — уже в фоне.
                showForeground(title.ifBlank { "Phoenix" }, tr("Подключение…"))
                startPending = true
                pendingLink = link
                scope.launch {
                    try {
                        var foreign: Mode? = null
                        if (link.isBlank()) {
                            QuickConnect.pickEx(this@PhoenixVpnService)?.let { p -> link = p.link; title = p.title; foreign = p.foreign }
                        }
                        if (link.isBlank()) {
                            fail(tr("Нет конфига для подключения: выберите его в списке"), title)
                        } else {
                            pendingLink = link
                            connect(link, title, foreign)
                            if (explicit && wantRunning && mainLink == link) { manualPinLink = link; setConnected(foreignNote) }
                        }
                    } catch (e: Throwable) {
                        storage.log("VPN: ошибка запуска: ${e.javaClass.simpleName}: ${e.message}")
                        fail(tr("Ошибка запуска: {}", e.message ?: e.javaClass.simpleName), title)
                    }
                }
            }
            else -> if (!wantRunning) {
                // Служба перезапущена системой без команды: это либо гибель процесса, пока VPN должен был работать
                // (прошивка выгрузила, обновление поставили поверх), либо системный запуск «Постоянного VPN»
                // (android.net.VpnService). В обоих случаях поднимаем туннель заново сами, а не сворачиваемся
                // до ручного открытия приложения — с защитой от цикла, если процесс гибнет снова и снова.
                val wanted = settings.vpnWanted || intent?.action == VpnService.SERVICE_INTERFACE
                if (wanted && XrayCore.available && VpnService.prepare(this) == null && settings.noteVpnRestart()) {
                    storage.log("VPN: автоподключение [процесс перезапущен]")
                    return onStartCommand(Intent(this, PhoenixVpnService::class.java).setAction(ACTION_START), flags, startId)
                }
                settings.vpnWanted = false
                stopSelf()
            }
        }
        return if (settings.vpnWanted) START_STICKY else START_NOT_STICKY
    }

    // ---- подключение ----

    /** Набор приложений, не идущих через VPN в текущем туннеле (в режиме «только выбранные» — набор «+пакет» разрешённых). */
    @Volatile internal var appliedBypass: Set<String> = emptySet()
    /** DNS, с которым создан текущий туннель: если в настройках стал другой, туннель пересоздаётся. */
    @Volatile internal var appliedDns: String = ""

    internal suspend fun connect(link: String, title: String, foreign: Mode? = null) = opLock.withLock {
        startPending = false
        wantRunning = true
        disconnectDone = false
        failures = 0
        outage.end()
        hevCrashed = false
        manualPinLink = null
        stopMonitors()
        teardown()
        mainLink = link
        mainTitle = title
        connectedMode = storage.mode
        foreignNote = if (foreign != null) "в режиме «${connectedMode.title}» своих серверов нет — сервер из режима «${foreign.title}»" else ""
        homeLink = null
        switchedPkg = ""
        awaySince = 0L
        lastRx = -1L
        slow.reset()
        ipv6Auto = null
        VpnState.set(VpnStatus(VpnPhase.CONNECTING, title, link = link))
        try {
            withContext(Dispatchers.IO) {
                XrayCore.init(this@PhoenixVpnService)
                tun = buildInterface()
                startCore(link)
            }
            if (foreign == null) storage.saveLastConnection(link, title)
            setConnected(foreignNote)
            statLast = System.currentTimeMillis()
            stat(UsageStats.SESSIONS)
            recordHist(link, true)
            try { session.begin(android.os.SystemClock.elapsedRealtime(), android.os.Process.getElapsedCpuTime(), android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid()), android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid()), PowerInfo.percent(this)) } catch (e: Throwable) { logCaught(this, "начало учёта сеанса", e) }
            storage.log("VPN: подключено [$title] (режим ${connectedMode.title})")
            settings.vpnWanted = true
            logEnvironment()
            startMonitors()
        } catch (e: kotlinx.coroutines.CancellationException) {
            // отмена (ручное «Отключить» во время подключения) — не ошибка: без этого на главной появлялась «Ошибка VPN», а с «Не пускать без VPN» туннель мог остаться поднятым
            storage.log("VPN: подключение к [$title] отменено")
            throw e
        } catch (e: Throwable) {
            val message = e.message ?: e.javaClass.simpleName
            storage.log("VPN: ошибка [$title]: $message")
            if (settings.killSwitch && tun != null) {
                // Защита от утечек: туннель остаётся поднятым, трафик никуда не уходит; наблюдатель будет искать рабочий сервер.
                // vpnWanted ставим явно и здесь: если это самое первое подключение (после установки или ручного «Отключить»),
                // оно было false, и раньше здесь не менялось — после гибели процесса или перезагрузки служба не поднялась бы
                // заново, и телефон вышел бы в сеть напрямую, хотя пользователь последним видел «интернет заблокирован» (находка №4)
                settings.vpnWanted = true
                controller?.stop()
                controller = null
                activeRoutes = emptyList()
                VpnState.set(VpnStatus(VpnPhase.CONNECTED, title, note = tr("нет защищённого соединения — интернет заблокирован ({})", message), link = link, sub = VpnSub.BLOCKED))
                showForeground(title.ifBlank { "Phoenix" }, tr("Интернет заблокирован: ищу сервер"))
                startMonitors()
            } else {
                teardown()
                wantRunning = false
                fail(message, title)
            }
        }
    }

    internal fun fail(message: String, title: String) {
        startPending = false
        settings.vpnWanted = false
        VpnState.set(VpnStatus(VpnPhase.ERROR, title, message))
        stopForegroundCompat()
        stopSelf()
    }

    internal fun setConnected(note: String = "") {
        lastConnectedAt = System.currentTimeMillis()
        try { // метрика первого запуска (шаг 38, п. 5): от первой карточки до первого подключения
            val st = AppSettings(this)
            OnboardResult.line(st.onboardStartedAt, lastConnectedAt)?.let { Storage(this).log(it); st.onboardStartedAt = 0L }
        } catch (_: Throwable) { }
        // закреплённый вручную сервер помечаем, чтобы было видно, почему автоперебор молчит
        val shown = if (pinned(mainLink)) "📌 закреплён" + (if (note.isBlank()) "" else " · $note") else note
        VpnState.set(VpnStatus(VpnPhase.CONNECTED, mainTitle, note = shown, link = mainLink))
        showForeground(mainTitle.ifBlank { "Phoenix" }, shown.ifBlank { tr("Подключено") })
    }

    /** Узнаёт ли ядро приложение по соединению (проверяется при первом запуске ядра с маршрутами по приложениям). */
    @Volatile internal var finderOk = true

    /** Запускает ядро с [link] как основным; интерфейс TUN остаётся тем же (как делает v2rayNG при перезагрузке). */
    internal fun startCore(link: String, forceBuiltin: Boolean = false) {
        HevTunnel.stop()
        hevActive = false
        val routes = currentRoutes(link)
        val engine = if (forceBuiltin) TunEngine.Choice(TunEngine.Kind.BUILTIN, "hev не запустился")
        else TunEngine.choose(settings.hevEngine, HevTunnel.available && !hevCrashed, routes.any { it.uids.isNotEmpty() })
        val useHev = engine.kind == TunEngine.Kind.HEV
        val tunPort = if (useHev) freePort() else 0
        val tunAuth = if (useHev) SocksAuth.random() else null
        healthPort = freePort()
        val auth = SocksAuth.random()
        healthAuth = auth
        LocalProxy.auth = auth
        LocalProxy.port = healthPort
        // адреса серверов-доменов находим сами (приложение вне VPN, системный DNS работает)
        val hosts = HashMap<String, String>()
        for (l in listOf(link) + routes.map { it.link }) {
            val h = ServerHosts.hostsForLink(l)
            hosts += h
            // домен сервера не разрешился/не ответил — раньше молча; теперь видно в журнале, почему ядро может не подключиться (находка №10)
            val host = LinkParser.parse(l)?.host
            if (h.isEmpty() && host != null && !host.any { it == ':' } && !host.all { it.isDigit() || it == '.' }) {
                storage.log("DNS: домен сервера не удалось разрешить заранее (${LogMask.host(host)}) — ядро попробует само")
            }
        }
        val opts = XrayOptions(
            routes = routes,
            bypassDomains = BypassStore(storage.base, storage.mode, NetInfo.label(this)).let { b ->
                // сайты выбранных для обхода приложений (ссылки в браузере открываются так же, как приложение) — тоже мимо VPN
                val appSites = if (b.appLinksEnabled) try { AppLinks.rulesFor(this, b.effective(installedPackagesForBypass())) } catch (e: Throwable) { logCaught(this, "правила обхода по ссылкам приложений", e); emptyList() } else emptyList()
                b.siteRules(appSites)
            },
            healthPort = healthPort,
            healthAuth = auth,
            hosts = hosts,
            ipv6 = ipv6Auto ?: settings.ipv6Mode,
            blockQuic = settings.blockQuic,
            tunSocksPort = tunPort,
            tunSocksAuth = tunAuth,
            dns = DnsProvider.fromId(settings.dnsProvider).plain,
            secureServers = DnsProvider.fromId(settings.dnsProvider).secure,
        )
        val config = XrayConfig.vpnConfig(link, opts) // понятная ошибка, если ссылка не поддерживается
        // для разбора жалоб «работает только часть приложений»: какие маршруты и настройки действовали при запуске
        storage.log(
            "VPN: движок туннеля — ${engine.kind.title} (${engine.why}). " +
            "VPN: ядро запущено с настройками режима «${storage.mode.title}»: IPv6 ${opts.ipv6.name}, QUIC ${if (opts.blockQuic) "закрыт" else "открыт"}, " +
                "защита от обрыва ${if (settings.killSwitch) "вкл" else "выкл"}; маршрутов по приложениям/сайтам: ${routes.size}" +
                routes.joinToString("") { " [${it.tag}: приложений ${it.uids.size}, сайтов ${it.domains.size}]" }
        )
        val c = XrayCore.Controller()
        session.onCoreStart()
        storage.log("CORE: обработчик ядра — ${if (c.handlerKind == "класс") "обычный класс" else "через Proxy (запасной: настоящего класса нет в сборке)"}")
        if (routes.any { it.uids.isNotEmpty() }) {
            val ok = c.registerProcessFinder(::findUid)
            if (!ok && finderOk) {
                // ядро не умеет определять приложение по соединению: маршруты по приложениям не сработают.
                // Пересоберём план без них (приложения перейдут на вариант Б, если выдан доступ, иначе останутся на общем сервере).
                finderOk = false
                storage.log("VPN: ядро не определяет приложения по соединению, переход на вариант Б")
                c.stop()
                return startCore(link, forceBuiltin)
            }
        }
        c.start(config, if (useHev) 0 else tun!!.fd)
        if (!c.isRunning) throw IllegalStateException("Ядро не запустилось")
        if (useHev) {
            val yaml = TunEngine.hevYaml(
                mtu = MTU, ipv4 = TUN_ADDRESS, ipv6 = if (settings.ipv6Mode != Ipv6Mode.OFF) TUN_ADDRESS_V6 else null,
                port = tunPort, user = tunAuth?.user, pass = tunAuth?.pass,
            )
            if (!HevTunnel.start(this, yaml, tun!!.fd)) {
                storage.log("VPN: hev не запустился, переход на встроенный движок")
                c.stop()
                return startCore(link, forceBuiltin = true)
            }
        }
        hevActive = useHev
        controller = c
        activeRoutes = routes
    }

    /** hev-туннель сейчас работает / упал в этой сессии (до её конца остаётся встроенный движок). */
    @Volatile internal var hevActive = false
    @Volatile internal var hevCrashed = false

    /** Перезапуск ядра с другим основным конфигом. Вызывать под opLock. */
    internal fun reloadCore(link: String) {
        coreGen++
        try {
            controller?.stop()
            controller = null
            startCore(link)
            mainLink = link
            mainChosenAt = System.currentTimeMillis()
            disturbedAt = System.currentTimeMillis()
        } finally {
            coreGen++
        }
    }

    /** Меняется при каждом перезапуске ядра: результат проверки связи, начатой при другом значении, устарел. */
    @Volatile internal var coreGen = 0

    @Volatile internal var lastNetLabel = ""

    /** Когда в последний раз менялись сеть, режим или ядро: сразу после этого проверки целей дают ложные «не отвечает». */
    @Volatile internal var disturbedAt = 0L

    /** Когда выбран текущий основной сервер. */
    @Volatile internal var mainChosenAt = 0L

    /** Последний запуск определения режима по смене сети: при двух сменах подряд (wifi → none → mobile) второй отменяет первый, а не бежит параллельно с ним. */
    @Volatile internal var detectJob: Job? = null

    /** Режим, взятый по подсказке сети до подтверждения определением (см. ModeHint). */
    internal val provisional = ProvisionalMode()

    @Volatile internal var hintDoubtAt = 0L

    @Volatile internal var statLast = 0L

    internal val flight = SingleFlight()

    @Volatile internal var lastBusySkipLogAt = 0L

    /** Этап идущей смены сервера (для сторожа в журнале; см. startSwitchWatchdog). */
    @Volatile internal var switchStage = ""

    /** Серверы, подходящие открытому приложению/сайту (для проверки запасного): null — контекста нет, ограничений нет. */
    @Volatile internal var appFit: Set<String>? = null

    /** Контекст, под который сейчас идёт смена сервера по DIAG (не меняется, если пользователь успел открыть другое приложение). */
    @Volatile internal var diagCtx: AppContext.Now? = null

    internal val flap = FlapGuard()

    @Volatile internal var diagAt = 0L
    @Volatile internal var diagRunning = false
    internal val autoVeto = AutoVetoGate()
    /** Сообщение «для <сервис> подходящего сервера пока нет» уже показано (одно на серию отказов). */
    @Volatile internal var autoVetoNotified = false
    @Volatile internal var diagLastKey = ""

    /** Когда началась потеря связи из-за смены режима/сервера (0 — перерыва нет); для строки DOWNTIME в журнале. */
    @Volatile internal var outageAt = 0L

    @Volatile internal var smartVerdictText = ""

    // ---- подготовка серверов к приложениям по часам их открытия ----

    // ---- низкая скорость ----

    internal val snapshotUid = android.os.Process.myUid()
    internal var speedProbeFailedLogged = false
    /** Авто-смена по скорости: сколько поисков подряд ничего не нашли и до какого времени пауза (см. SpeedBook.searchPause). */
    @Volatile internal var slowFailRow = 0
    @Volatile internal var slowPauseUntil = 0L
    internal var slowPauseLogged = false
    @Volatile internal var speedErr = ""

    internal val routeFails = java.util.concurrent.ConcurrentHashMap<String, Int>()
    internal val ROUTE_QUIET_MS = 120_000L

    // Вариант Б: основной конфиг до переключения и когда пользователь ушёл из приложения (для возврата).
    internal var homeLink: String? = null
    internal var homeTitle = ""
    internal var switchedPkg = ""
    internal var awaySince = 0L

    // ---- отключение ----

    internal suspend fun disconnect(from: String? = null) {
        // сразу останавливаем наблюдение: перебор запасных серверов держит блокировку, и «Отключить» не должно ждать его конца
        wantRunning = false
        settings.vpnWanted = false
        stopMonitors()
        opLock.withLock { doDisconnect(from) }
    }

    /** Отключение уже выполнено: повторный вызов (двойное нажатие, «Отключить» из уведомления и из окна, onRevoke) ничего не делает. Сбрасывается в [connect]. */
    @Volatile private var disconnectDone = false

    @Volatile private var repeatDisconnectLoggedAt = 0L

    internal fun doDisconnect(from: String? = null) {
        if (disconnectDone) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (DisconnectFrom.mayLogRepeat(repeatDisconnectLoggedAt, now)) { repeatDisconnectLoggedAt = now; storage.log(DisconnectFrom.repeatLine(from)) }
            return
        }
        disconnectDone = true
        teardown()
        VpnState.set(VpnStatus())
        try {
            session.finish(android.os.SystemClock.elapsedRealtime(), android.os.Process.getElapsedCpuTime(), android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid()), android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid()), PowerInfo.percent(this))
                ?.let { storage.log("SESSION: $it") }
        } catch (e: Throwable) { logCaught(this, "итог сеанса", e) }
        storage.log("VPN: отключено (${DisconnectFrom.label(from)})")
        stopForegroundCompat()
        stopSelf()
    }

    internal fun teardown() {
        statTick()
        statLast = 0L
        try { UsageStats.of(storage.statsFile).save(System.currentTimeMillis()) } catch (e: Throwable) { logCaught(this, "сохранение статистики", e) }
        LocalProxy.port = 0
        LocalProxy.auth = null
        // Сначала ядро, потом интерфейс (порядок важен: иначе ядро может не освободить порты).
        HevTunnel.stop()
        controller?.stop()
        controller = null
        try {
            tun?.close()
        } catch (e: Exception) {
            logCaught(this, "закрытие TUN", e)
        }
        tun = null
        activeRoutes = emptyList()
    }

    override fun onRevoke() {
        // Пользователь отключил VPN из системы или включил другой.
        scope.launch { disconnect(DisconnectFrom.SYSTEM) }
    }

    override fun onDestroy() {
        wantRunning = false
        stopMonitors()
        teardown()
        scope.cancel()
        VpnState.pinned.value = false
        try { EnergyMeter.of(java.io.File(filesDir, "energy.tsv")).save(System.currentTimeMillis()) } catch (e: Throwable) { logCaught(this, "сохранение расхода энергии", e) }
        try { ArmStore.of(java.io.File(storage.base, "bandit.tsv")).save(System.currentTimeMillis()) } catch (e: Throwable) { logCaught(this, "сохранение обучения серверов", e) }
        if (VpnState.status.value.phase != VpnPhase.ERROR) VpnState.set(VpnStatus())
        super.onDestroy()
    }

    @Volatile internal var lastTone: NotifyTone? = null
    @Volatile internal var lastNotifTitle = ""
    @Volatile internal var lastNotifText = ""

    companion object {
        const val ACTION_START = "com.phoenix.app.VPN_START"
        const val ACTION_STOP = "com.phoenix.app.VPN_STOP"
        const val ACTION_SWITCH = "com.phoenix.app.VPN_SWITCH"
        const val ACTION_SWITCH_TO = "com.phoenix.app.VPN_SWITCH_TO"
        /** Сколько ждать ответа TCP при поиске: мёртвые серверы отсеиваются быстрее (в V2rayNG — 1 с). */
        const val SEARCH_TCP_TIMEOUT_MS = 1_500
        const val ACTION_SMART = "com.phoenix.app.VPN_SMART"
        const val ACTION_FIX = "com.phoenix.app.VPN_FIX"
        const val ACTION_SLOW = "com.phoenix.app.VPN_SLOW"
        const val ACTION_UNPIN = "com.phoenix.app.VPN_UNPIN"
        const val ACTION_VETO = "com.phoenix.app.VPN_VETO"
        const val ACTION_BYPASS = "com.phoenix.app.VPN_BYPASS"
        const val EXTRA_LINK = "link"
        const val EXTRA_FROM = "from"
        const val EXTRA_TITLE = "title"
        internal const val CHANNEL_ID = "phoenix_vpn"
        internal const val NOTIFICATION_ID = 4712
        internal const val TUN_ADDRESS = "10.89.64.2"
        internal const val TUN_ADDRESS_V6 = "fd89:6400::2"
        internal const val MTU = 1500
        internal const val FOREGROUND_PERIOD_MS = 4_000L
        internal const val IDLE_PERIOD_MS = 60_000L
        internal const val MODE_QUICK_TRIES = 4
        internal const val MODE_PREFILTER_PARALLEL = 4
        internal const val MODE_PREFILTER_GRACE_MS = 1_500L
        internal const val MODE_PREFILTER_MAX_MS = 15_000L
        internal const val ROUTE_WATCH_FIRST_MS = 90_000L
        internal const val ROUTE_WATCH_PERIOD_MS = 8 * 60_000L
        internal const val AWAY_BEFORE_RETURN_MS = 60_000L
        internal const val DETECT_GAP_MS = 30_000L
        internal const val WHITELIST_CONFIRM_MS = 45_000L
        internal const val START_DEBOUNCE_MS = 8_000L
        internal const val AUTO_START_GAP_MS = 20_000L
        @Volatile internal var lastAutoAt = -AUTO_START_GAP_MS
        internal const val SPEED_PERIOD_MS = 60_000L
        internal const val ACTIVE_BYTES = 150L * 1024
        internal const val FAILOVER_BACKOFF_START_MS = 30_000L
        internal const val TARGETS_AFTER_REBUILD_SEC = 45L
        internal const val FAILOVER_BACKOFF_MAX_MS = 5 * 60_000L
        internal const val FAILOVER_BUDGET_MS = 120_000L
        internal const val SLOW_SEARCH_BUDGET_MS = 45_000L
        internal val SPEED_URLS = listOf(
            "https://speed.cloudflare.com/__down?bytes=400000",
            "https://proof.ovh.net/files/1Mb.dat",
            "https://cachefly.cachefly.net/1mb.test",
            "https://ash-speed.hetzner.com/100MB.bin",
        )
        internal val HEALTH_URLS = listOf(
            "http://connectivitycheck.gstatic.com/generate_204",
            "http://cp.cloudflare.com/generate_204",
            // тот же адрес, что у пробы при поиске сервера (TLS, порт 443): бесплатные серверы часто открывают наружу только 443,
            // и поиск говорил «жив», а проверка по порту 80 писала «пустой ответ» (журналы 20–21.11: 13 и 7 случаев)
            "https://www.gstatic.com/generate_204",
        )

        /** Вызывать после того, как пользователь дал системное разрешение на VPN (VpnService.prepare). Пустая ссылка — взять лучший конфиг. */
        fun start(context: Context, link: String = "", title: String = "") {
            val intent = Intent(context, PhoenixVpnService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_LINK, link)
                .putExtra(EXTRA_TITLE, title)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                // Android 12+ запрещает запуск службы из фона (ForegroundServiceStartNotAllowedException) — не роняем приложение
                try { Storage(context).log("VPN: система не разрешила запустить службу: ${e.javaClass.simpleName}: ${e.message}") } catch (_: Throwable) {}
                VpnState.set(VpnStatus(VpnPhase.ERROR, "", tr("Система не разрешила запуск VPN из фона — откройте приложение и подключите вручную")))
            }
        }

        /**
         * Автоподключение: при включении настройки «Подключать само», а также всегда, если VPN был явно включён
         * (vpnWanted) — чтобы после загрузки или обновления телефон не остался без защиты только из-за того, что
         * человек не открыл приложение. Без системного разрешения на VPN молча ничего не делает (окно разрешения
         * показывается только в приложении).
         */
        fun autoStart(context: Context, reason: String, onDone: () -> Unit = {}) {
            val settings = AppSettings(context)
            if (!settings.autoConnect && !settings.vpnWanted) { onDone(); return }
            // не IDLE/ERROR — уже подключаемся или подключены; а вот одну неудачную попытку (ERROR) не считаем
            // причиной молчать до перезапуска процесса — иначе один отказ ядра выключает автоподключение насовсем.
            val phase = VpnState.status.value.phase
            if (phase == VpnPhase.CONNECTING || phase == VpnPhase.CONNECTED) { onDone(); return }
            if (!XrayCore.available || VpnService.prepare(context) != null) { onDone(); return }
            val app = context.applicationContext
            // выбор сервера читает все конфиги и строит рейтинг — на главном потоке (открытие приложения, приёмник загрузки) это риск ANR
            val job = Runnable {
                try {
                    if (QuickConnect.pick(app) == null) return@Runnable
                    synchronized(PhoenixVpnService::class.java) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastAutoAt < AUTO_START_GAP_MS) return@Runnable // открытие приложения и загрузка телефона не должны запускать подключение пачкой
                        lastAutoAt = now
                    }
                    Storage(app).log("VPN: автоподключение [$reason]")
                    start(app)
                } catch (e: Throwable) {
                    logCaught(app, "автоподключение", e)
                } finally {
                    onDone()
                }
            }
            Thread(job, "phoenix-autostart").start()
        }

        fun stop(context: Context, from: String = DisconnectFrom.APP) {
            context.startService(Intent(context, PhoenixVpnService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_FROM, from))
        }

        /** Переключиться на сервер, выбранный в списке. */
        fun switchTo(context: Context, link: String, title: String) {
            context.startService(
                Intent(context, PhoenixVpnService::class.java).setAction(ACTION_SWITCH_TO).putExtra(EXTRA_LINK, link).putExtra(EXTRA_TITLE, title)
            )
        }

        /** Принудительно сменить сервер на другой рабочий (не дожидаясь отказа текущего). Если другого нет — остаётся прежний. */
        fun switchServer(context: Context) {
            context.startService(Intent(context, PhoenixVpnService::class.java).setAction(ACTION_SWITCH))
        }

        /** «Умная смена»: принудительная проверка сети и туннеля, затем сервер под то приложение, которое открыто сейчас. */
        fun smartSwitch(context: Context) {
            try { context.startService(Intent(context, PhoenixVpnService::class.java).setAction(ACTION_SMART)) } catch (e: Exception) { logCaught(context, "запуск службы: «умная» смена", e) }
        }

        /** DNS туннеля сменили: если VPN работает, туннель пересоздаётся с новым (тот же путь, что и у списка обхода). */
        fun reapplyDns(context: Context) = applyBypass(context)

        /** Список обхода изменился: если VPN работает и набор приложений в обход другой — пересоздать туннель с новым набором. */
        fun applyBypass(context: Context) {
            if (VpnState.status.value.phase != VpnPhase.CONNECTED) return // VPN не работает — список подхватится при подключении
            try { context.startService(Intent(context, PhoenixVpnService::class.java).setAction(ACTION_BYPASS)) } catch (e: Exception) { logCaught(context, "запуск службы: обход", e) }
        }

        /** «Медленно»: сначала виновата ли сама сеть, потом самый быстрый из уже измеренных серверов (см. slowNow). */
        fun slow(context: Context) {
            try { context.startService(Intent(context, PhoenixVpnService::class.java).setAction(ACTION_SLOW)) } catch (e: Exception) { logCaught(context, "запуск службы: «Медленно»", e) }
        }

        /** «Не работает»: гибрид «умной смены» и «не открывается» (см. fixCurrent). */
        fun fix(context: Context) {
            try { context.startService(Intent(context, PhoenixVpnService::class.java).setAction(ACTION_FIX)) } catch (e: Exception) { logCaught(context, "запуск службы: «Не работает»", e) }
        }

        /** «Открытый сервис не работает на этом сервере»: пометить и подобрать другой. */
        fun veto(context: Context) {
            try { context.startService(Intent(context, PhoenixVpnService::class.java).setAction(ACTION_VETO)) } catch (e: Exception) { logCaught(context, "запуск службы: «закрыт» по кнопке", e) }
        }

        /** Снять ручное закрепление сервера: автоперебор снова может его менять. */
        fun unpin(context: Context) {
            try { context.startService(Intent(context, PhoenixVpnService::class.java).setAction(ACTION_UNPIN)) } catch (e: Exception) { logCaught(context, "запуск службы: открепление", e) }
        }
    }
}
