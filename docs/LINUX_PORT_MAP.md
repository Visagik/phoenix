# Карта переноса службы на Linux (3.9.69, шаг 12)

Снята с кода после шага 11; `ServiceFailover.kt` с шага 13 разделён на четыре файла (в таблице п. 1 они отдельными строками). Код не менялся. Опора — `docs/PHOENIXVPN_MAP.md` (поля, мониторы, `opLock`).

**Цель (решение владельца).** Linux-версия — копия телефонной по поведению. Логика общая, отличается слой «система»: туннель, сеть, приложения, служба, уведомления.

**Целевая платформа (проверено у владельца).** Основная — Arch, KDE Plasma 6 на Wayland (`XDG_SESSION_TYPE=wayland`, `XDG_CURRENT_DESKTOP=KDE`), сеть через NetworkManager. Вторая — Linux Mint Cinnamon на X11, тоже NetworkManager.

**Как снято.** Строки — `wc -l`. «Android-вызовы» — по тексту без импортов и строк; имя `PhoenixVpnService` в расширениях (`PhoenixVpnService.f()`) за Android-вызов не считалось. «Чистые / нечистые объекты» в п. 2 — по принадлежности файла объекта к `tools/kt-harness/pure.txt` (149 файлов); это эвристика: нечистый объект может быть нечистым только в одной функции. Где внутреннее устройство я не читал, написано «не ясно».

## Главный вывод одной строкой

Решения смены сервера уже вынесены в чистые объекты (`FailoverBudget`, `FailoverGate`, `Quarantine`, `SpareServer`, `HealthGate`, `HealthDecision`, `NetState`, `NetEpoch`, `RankScore`, `ProtocolQuota` и др. — все в `pure.txt`). Непереносимое — это «обвязка» в расширениях `PhoenixVpnService.*`: они зависят не от Android-API, а от **полей и методов самого класса службы** (86 полей, `controller`, `tun`, `opLock`, `reloadCore`, `showForeground`). Пока приёмник — Android-класс, ни одна из этих функций не соберётся на десктопе.

## 1. Файлы службы

| Файл | Строк | Android-вызовы (по тексту) | Оценка | В `pure.txt` |
|---|---|---|---|---|
| `PhoenixVpn.kt` | 731 | `VpnService` (`onStartCommand`, `onRevoke`, `stopSelf`, `startForeground`), `ParcelFileDescriptor` (`tun`), поля `ConnectivityManager.NetworkCallback` и два `BroadcastReceiver`, `Intent`, `Process.myUid()`, `HevTunnel`/`XrayCore.Controller` | только Android; на Linux заменяется (служба `systemd --user`), поля и `opLock` — в общий класс (п. 3) | нет |
| `ServiceFailover.kt` | 326 | `failoverLocked`: `NetInfo.*`, `VpnState`, `reloadCore`, `tunnelWorks`, `quickAlive`, `controller`; `searchFor`: `XrayCore.measureDelay`, `NetInfo.*` | переносится за интерфейсом (`Tunnel`, `NetSource`, `Notifier`) | нет |
| `ServiceOrder.kt` | 131 | `appAwareOrder` (через `AppContext`), `quickAlive` (`XrayCore.measureDelay`), `rememberGood`/`recordHist` (`NetInfo.label`) | переносится за интерфейсом (`ForegroundApp`, `Tunnel`, `NetSource`) | нет |
| `ServiceSmart.kt` | 181 | `AppContext`, `VpnState`, `showForeground`, `PlanBus`, `TargetsWorker` (WorkManager) | переносится за интерфейсом (`ForegroundApp`, `Notifier`, `Scheduler`) | нет |
| `ServiceSwitch.kt` | 146 | `reloadCore`, `tunnelWorks`, `QuickConnect`, `Recheck`, `TargetsWorker`, `NetInfo` | переносится за интерфейсом (`Tunnel`, `NetSource`, `Scheduler`) | нет |
| `ServiceHealth.kt` | 282 | `NetInfo.*` (13), `controller.isRunning`, `HevTunnel.isRunning` (1), `reloadCore` (1) | переносится за интерфейсом (`NetSource`, `Tunnel`) | нет |
| `ServiceMonitors.kt` | 218 | `PowerManager.isInteractive` (2: `launchHealthMonitor`, `launchModeMonitor`), `ConnectivityManager` (отписка в `stopMonitors`), `showForeground` | переносится за интерфейсом (`PowerSource`, `NetSource`); сами `scope.launch`-циклы переносятся как есть | нет |
| `ServiceNetwork.kt` | 255 | `ConnectivityManager` + `NetworkRequest` + `NetworkCapabilities` (`registerNetwork`), `BroadcastReceiver` + `IntentFilter` + `PowerManager` + `Build.VERSION` (`registerScreen`) | `registerNetwork`, `registerScreen` — заменяются на Linux (NetworkManager, logind); остальные 7 функций — за интерфейсом | нет |
| `ServiceNotify.kt` | 70 | `NotificationCompat`, `PendingIntent` (15), `startForeground`/`stopForeground`, `NotificationManager`, `Build.VERSION` | только Android; заменяется (трей и `libnotify`) | нет |
| `ServiceTunnel.kt` | 166 | `VpnService.Builder` (`buildInterface`: `addAllowedApplication`, `addDisallowedApplication`, `setMetered`), `PackageManager` (4), `ConnectivityManager.getConnectionOwnerUid` (`findUid`, API 29+), `ParcelFileDescriptor`, `Build.VERSION` (3) | только Android; заменяется (TUN + `nftables`, cgroup) | нет |
| `ServiceSpeed.kt` | 249 | `PowerManager` (1), `ConnectivityManager` и `NET_CAPABILITY_CAPTIVE_PORTAL` (строки 80–84) | за интерфейсом (`PowerSource`, `NetSource.captivePortal()`) | нет |
| `ServiceWatch.kt` | 258 | `PowerManager` (2: строки 54 и 135), `XrayCore`/`XrayConfig` (2) | за интерфейсом (`PowerSource`, `Tunnel`) | нет |
| `ServiceDiag.kt` | 147 | прямых нет (`LocalSocks`, `LocalProxy`, `NetInfo` ×1) | как есть после выделения общего приёмника (п. 3) | нет |
| `ServiceStats.kt` | 47 | прямых нет | как есть после выделения приёмника | нет |
| `ServiceWatchdog.kt` | 27 | прямых нет (`NetInfo` ×2) | как есть после выделения приёмника | нет |
| `VpnState.kt` | 44 | нет, импортов `android.*` — 0 | в `pure.txt` с шага 15, стенд принимает без изменений | нет |
| `QuickConnect.kt` | 75 | `Context` (5), `XrayConfig` (4), `NetInfo` (1); импортов `android.*` — 1 | за интерфейсом (`Context` нужен для `Storage` и `NetInfo.label`) | нет |
| `SearchSink.kt` | 76 | `Context` (1), `NetInfo` (1); `android.*` — 1 | за интерфейсом | нет |
| `ServiceBlocks.kt`, `ServiceCheck.kt`, `ServiceChecker.kt`, `ServiceOdds.kt`, `ServiceStores.kt`, `ServiceVeto.kt` | 53 / 140 / 253 / 16 / 235 / 65 | нет (в `ServiceChecker.kt` один `Context`, подменяется заглушкой десктопа) | как есть. **Имя вводит в заблуждение:** «Service» здесь — «сервисы проверки» (Gemini, YouTube и т. п.), а не служба Android | да, все шесть |

Рядом, но вне списка (важно для переноса, см. п. 2):
- `Recheck.kt` (с шага 14 — 464 строки, `SearchPool` вынесен в `SearchPool.kt`) остаётся с `RecheckWorker` на WorkManager. Прежде `SearchPool` лежал здесь же и брал метку сети через `storage.historyView(context)` → `NetInfo.label(context)`; теперь — `NetHooks.label()` (ставит `PhoenixApp`, на десктопе `Engine`).
- `AppSettings.kt` (513 строк, `SharedPreferences`) не чистый; у десктопа своя `DesktopSettings` (файл `.properties`).
- `ModeDetector.kt` (285 строк) использует `ConnectivityManager` в `physicalNetwork`/`measuredOnCellular`.

## 2. Функции четырёх файлов

Чистое решение — то, что берётся из объектов `pure.txt` (перечислено по вызовам в тексте функции). Строки — как в текущих файлах.

### `ServiceFailover.kt` (с шага 13 — четыре файла)

Функции по файлам: `ServiceFailover.kt` — `failover`, `failoverLocked`, `searchFor`; `ServiceOrder.kt` — `appAwareOrder`, `rememberGood`, `quickAlive`, `prefilterPicks`, `recordHist`; `ServiceSmart.kt` — `openAppLabel`, `smartSwitch`, `oracleClosed`, `markServiceClosed`, `fixCurrent`, `vetoCurrent`; `ServiceSwitch.kt` — `switchModeInsteadOfServer`, `switchTo`, `applyModeIfChanged`, `switchToModeServer`. Таблица ниже снята до разделения, содержание функций не изменилось.

| Функция | Строк | Зависит от Android-стороны | Чистое решение |
|---|---|---|---|
| `appAwareOrder` | 49 | `AppContext.now` (→ `ForegroundWatcher`, `PackageManager`) | порядок очереди: `AppFit`, `QueueMix`, `ServiceMatch`, `GeoGate`, `ServerKind` |
| `rememberGood` | 14 | `NetInfo.label` | `LastGoodStore` |
| `quickAlive` | 13 | `XrayCore.measureDelay` (внутри — рефлексия к нативной библиотеке) | `ServerHosts`, `XrayConfig.probeConfig`, `ProbeShare` |
| `prefilterPicks` | 30 | `quickAlive` | отбор по TCP |
| `recordHist` | 13 | `NetInfo.label` | `ConfigHistory` (`storage.history()`), `ArmStore` |
| `switchModeInsteadOfServer` | 16 | `NetInfo`, `applicationContext` | `Mode`, голоса режима |
| `openAppLabel` | 10 | `AppContext.now` | — |
| `smartSwitch` | 50 | `AppContext`, `VpnState`, `showForeground`, `NetInfo` | `SmartVerdict`, `GoogleDiag` |
| `oracleClosed` | 18 | `LocalProxy`, `LocalSocks` (чистые) | `RegionBlock` |
| `markServiceClosed` | 25 | нет | запись закрытого сервиса |
| `fixCurrent` | 17 | `AppContext`, `VpnState` | замер одним `healthy()` (шаг 6) |
| `vetoCurrent` | 62 | `AppContext`, `VpnState`, `PlanBus`, `TargetsWorker` (WorkManager, **не ясно, как работает**) | `UsageStats`, `LinkParser` |
| `failover` | 14 | замок `opLock` | вход |
| `failoverLocked` | 267 | `NetInfo` (4), `VpnState`, `reloadCore`, `tunnelWorks`, `quickAlive`, `controller`, `SearchPool`, `Recheck`, `ModeDetector` | **ядро решений:** `FailoverBudget`, `FailoverGate`, `Quarantine`, `SpareServer`, `ProtocolQuota`, `Shadow`, `RankScore`, `ReadyFirst`, `SwitchStorm`, `SwitchTiming`, `DowntimeStats`, `RegionBlock`, `CheckStore`, `ConfigRepository` |
| `switchTo` | 42 | `reloadCore` (2), `tunnelWorks`, `VpnState` | `ConfigIdentity` |
| `searchFor` | 36 | `XrayCore`, `NetInfo` (5), `MemInfo`, `GatewayProbe`, `CheckLimits`, `GovernedLimits`, `ModeDetector` (устройство **не ясно**) | `ParallelGovernor`, `ProbeShare`, `ServerSearch`, `MemGuard` |
| `applyModeIfChanged` | 8 | нет | вход |
| `switchToModeServer` | 62 | `reloadCore`, `QuickConnect`, `Recheck`, `TargetsWorker` | `DowntimeStats`, `ConfigIdentity` |

### `ServiceHealth.kt`

| Функция | Строк | Зависит от Android-стороны | Чистое решение |
|---|---|---|---|
| `healthy` | 41 | `controller.isRunning`, поля `healthPort`/`healthAuth` | `LocalSocks.get`, `HealthVerdict`, `HealthSummary` — **весь HTTP-замер уже чистый** |
| `checkHealthOnce` | 10 | замок | — |
| `checkHealth` | 186 | `NetInfo` (10), `VpnState` (7), `controller`, `HevTunnel`, `reloadCore`, `ModeDetector`, `GovernedLimits` | `HealthGate`, `HealthDecision`, `BlockDetector`, `ModeHold`, `NetState`, `NetEpoch`, `FailoverGate`, `Quarantine`, `DowntimeStats` |

### `ServiceNetwork.kt`

| Функция | Строк | Зависит от Android-стороны | Чистое решение |
|---|---|---|---|
| `registerNetwork` | 36 | `ConnectivityManager.registerNetworkCallback`, `NetworkRequest`, `NetworkCapabilities` | — (заменяется) |
| `registerScreen` | 26 | `BroadcastReceiver` `SCREEN_ON/OFF`, `PowerManager`, `Build.VERSION` | — (заменяется) |
| `annulProvisional` | 7 | нет | отмена «временного» решения |
| `doubtHint` | 14 | нет | подсказка «сомнение» |
| `applyModeHint` | 23 | `NetInfo.label`, `PlanBus` | `ModeHint`, `ModeGate`, `Mode` |
| `onNetworkChanged` | 79 | `NetInfo` (5), `reloadCore`, `controller`, `Scheduler`, `TargetsWorker`, `DirectProbe` | `NetState`, `NetEpoch`, `NetFlap`, `NetReload`, `DowntimeStats`, `ServerHosts` |
| `detectMode` | 31 | `ModeDetector` (физическая сеть), `PlanBus` | `ModeDecider`, `Mode` |
| `tunnelWorks` | 11 | `healthy()` | два замера с паузами 900 и 800 мс — **чистое решение, но привязано к приёмнику** |
| `quickNetState` | 8 | `NetInfo` | — |

### `ServiceMonitors.kt`

| Функция | Строк | Зависит от Android-стороны | Чистое решение |
|---|---|---|---|
| `launchHealthMonitor` | 37 | `PowerManager.isInteractive`, `NetInfo`, `PlanBus`, `PowerInfo`, `ActivityStore` | `HealthPace` |
| `launchNotifyToneMonitor` | 13 | `showForeground`, `VpnState` | — |
| `launchPlanMonitor` | 10 | `PlanBus` | — |
| `launchForegroundAppMonitor` | 17 | не ясно (зовёт `ForegroundWatcher` и `AppContext` косвенно) | — |
| `launchModeMonitor` | 26 | `PowerManager`, `NetInfo` | `ModeGate` |
| `launchFirstCheck` | 6 | нет | вход |
| `launchIpv6Check` | 21 | `reloadCore` | — |
| `launchTargetRoutesMonitor` | 16 | не ясно | — |
| `launchSpeedMonitor` | 15 | → `ServiceSpeed.kt` (`PowerManager`, captive-portal) | — |
| `startMonitors` | 20 | `registerNetwork`, `registerScreen` | порядок запуска |
| `stopMonitors` | 21 | `ConnectivityManager.unregisterNetworkCallback`, `BroadcastReceiver` | — |

## 3. Черновик интерфейсов платформы

Только имена и сигнатуры в документе, кода в проекте нет. Это эскиз; окончательный состав решает Opus.

**Что уже есть.** `NetHooks` (`FetchPolicy.kt`) — набор «крючков» (`offline`, `mobile`, `label`, `mem`, `level`, `carryDays`), которые ставит `PhoenixApp` на телефоне и `Engine` на десктопе; чистая логика сбора через них не знает про Android. Интерфейсы ниже продолжают этот приём, а не вводят новый.

**Главная проблема — приёмник.** Все 86 полей и все функции п. 2 живут в `PhoenixVpnService` (расширения `PhoenixVpnService.f()`). Для общего кода нужен обычный Kotlin-класс без `android.*` (рабочее имя: `ServiceCore`), который держит поля, `opLock`, `scope` и зовёт интерфейсы ниже; класс `PhoenixVpnService` в Android становится тонкой оболочкой с `onStartCommand`/`onRevoke`. Куда переносить: расширения службы — в файлы `Core<Тема>.kt` (по одному на нынешний `Service<Тема>.kt`), поля — в `ServiceCore.kt`. Как именно разрезать 86 полей по `opLock`, карта `PHOENIXVPN_MAP.md` не решает (возможные гонки записаны в `IDEAS.md`).

| Интерфейс | Сигнатуры (эскиз) | Android сейчас | Linux |
|---|---|---|---|
| `Tunnel` | `start(link): Boolean`, `reload(link): Boolean`, `isRunning(): Boolean`, `healthPort/healthAuth`, `measureDelay(cfg, url, urgent, fast): Long` | `ServiceTunnel.buildInterface` (`VpnService.Builder.establish`), `XrayCore.Controller.start(config, tunFd)`, `HevTunnel.start`, `reloadCore` (в `PhoenixVpn.kt`), `XrayCore.measureDelay` | TUN через `hev` как процесс, маршруты и перехват через `nftables`; ядро Xray как процесс (в десктопе уже есть `XrayProc`, `XrayInstaller`, `ClientConfig`) |
| `NetSource` | `kind(): Kind`, `label(): String`, `place(): String`, `wifiId(): String`, `isUnmetered()`, `captivePortal(): Boolean`, события `onChanged`, `onLosing` | `NetInfo` (`ConnectivityManager.allNetworks`, `NetworkCapabilities`, `TelephonyManager`), `registerNetwork`, `ModeDetector.physicalNetwork`, `ServiceSpeed` (`CAPTIVE_PORTAL`) | NetworkManager по D-Bus (`PrimaryConnection`, `Connectivity`, `StateChanged`, `Ip4Config`) |
| `PowerSource` | `isInteractive(): Boolean`, события `screenOn/screenOff`, `onSleep/onWake`, `battery()` | `PowerManager.isInteractive`, `registerScreen`, `PowerInfo` | `logind` (`PrepareForSleep`, `IdleHint`, `LockedHint`), `upower` для батареи |
| `ForegroundApp` | `recent(): List<String>`, `isSystem(id): Boolean`, `hasAccess(): Boolean`, `currentSite(): Site?` | `ForegroundWatcher` (`UsageStatsManager`), `AppContext.isSystemApp` (`PackageManager.FLAG_SYSTEM`), `CurrentSite` (источник — **не ясно**) | активное окно + `/proc/<pid>`; на Wayland единого API нет — **не ясно** |
| `AppRules` | `allow(ids)`, `disallow(ids)`, `uidOf(id)`, `findOwner(proto, src, dst)` | `appRules`, `buildInterface`, `uidOf`, `findUid` (API 29+), `registerProcessFinder` | cgroup + `nftables`; идентификаторы приложений — имена исполняемых файлов или `.desktop`, формат целей `Target.kind == APP` на Linux **не ясно** |
| `Notifier` | `show(state)`, `stopForeground()`, `showActions(...)` | `ServiceNotify` (`NotificationCompat`, `PendingIntent`), `NotifChannels` | значок в трее (StatusNotifierItem) и `libnotify` |
| `ServiceHost` | `start()`, `stop()`, `onRevoked()` | `onStartCommand`, `onRevoke`, `stopSelf`, `startForeground` | служба `systemd --user`, сигналы `SIGTERM`/`SIGHUP`; права администратора один раз при установке (TUN, `nftables`) |
| `Scheduler` | `later(task, at)`, `every(task, period)` | WorkManager: `RecheckWorker`, `TargetsWorker`, `Background`, `Scheduler` | таймеры `systemd --user` или корутины (в десктопе есть `startScheduler`) |
| `SettingsStore` | `get/put` по ключам `SettingsKeys` | `AppSettings` (`SharedPreferences`) | `DesktopSettings` (`.properties`) |

Что ещё понадобится по карте: `MemInfo` (нужен `searchFor`; на Linux `/proc/meminfo`), `GatewayProbe`, `GovernedLimits`, `CheckLimits` (используются в `searchFor`; Android-часть **не ясна**, не читал), `ExitReasons`/`ApplicationExitInfo` (нужны ли на Linux — **не ясно**).

Куда вынести то, что мешает: `SearchPool` — уже вынесен в `SearchPool.kt` (шаг 14, метка через `NetHooks.label`); `RecheckState` — тоже вынесен (шаг 15, `RecheckState.kt`), `VpnState.kt` в `pure.txt` (шаг 15); `VpnState` — добавить в `pure.txt` после проверки стендом.

### Что сделано по `NetSource` (шаг 16, только `desktop/`)
- Десктоп знает свою сеть: `NetHooks.label` = `NetLabel.of` по виду сети (`wifi`, `cable`, `mobile:?`, `none`), `offline` = нет сети, `mobile` = модем. Старая метка `linux` остаётся только если нет `nmcli`; история под ней просто лежит в файле.
- Вид сети — по подключённым устройствам NetworkManager с маршрутом по умолчанию; VPN и туннели (tun, wireguard, bridge…) не считаются (как `TRANSPORT_VPN` на телефоне). Кабель важнее Wi-Fi, Wi-Fi важнее модема. Отпечаток Wi-Fi — тот же `WifiId.of` (шлюз, DNS, домены, подсети).
- Оператор мобильной сети `nmcli` не отдаёт, поэтому метка мобильной сети пока `mobile:?`. Признак «лимитная сеть» (`GENERAL.METERED`) читается и пишется в журнал, на логику не влияет.
- Смена сети: `nmcli monitor` → строка `NET: сеть сменилась: A → B (лимитная: …)` и `NetState.shake`. Монитор соединения не считает неудачи, пока сеть «встряхнута», а при отсутствии сети сервер не меняет.
- Не сделано: общий интерфейс `NetSource`, `captivePortal`, `onLosing`, оператор мобильной сети.

### Что сделано по `PowerSource` (шаг 17, только `desktop/`)
- Сон и пробуждение: `gdbus monitor --system --dest org.freedesktop.login1 --object-path /org/freedesktop/login1` (без root), сигнал `PrepareForSleep(true/false)` разбирает `SleepParse.kt`, слушатель — `LinuxSleep.kt` (перезапуск не чаще раза в 5 с, закрытие при выходе; нет `gdbus` или он сразу падает три раза подряд — одна строка в журнал, без этой функции). Запасной `busctl monitor` не используется: без root на системной шине он не проверен. Сну не мешаем (inhibit нет).
- Реакция (с шага 18 в `DesktopMonitor`): засыпаем — `SLEEP: система засыпает`, монитор на паузе; проснулись — `SLEEP: проснулся после N мин`, `NetState.shake`, кеш `LinuxNet` сброшен, монитор ждёт сеть (не `NONE`) плюс 3 с, но не дольше 60 с после пробуждения; если ядро Xray после сна не живо — переподключение к тому же серверу.
- Не сделано: экран (`isInteractive`, `screenOn/screenOff`) и батарея (`battery()`); общий интерфейс `PowerSource`.

### Что сделано по `ForegroundApp` (шаг 19, только `desktop/`; KDE Plasma 6 на Wayland — да, X11 — нет)
- На Wayland чужое окно знает только KWin, поэтому по кнопке в «Настройках» («Следить за открытым приложением (KDE)», видна при `XDG_CURRENT_DESKTOP` с `KDE`) ставится скрипт KWin `phoenix-active` (`desktop/src/main/resources/kwin/phoenix-active/`, команды в `KwinScript.kt`). Без нажатия кнопки ничего не ставится. Скрипт на `workspace.windowActivated` вызывает по сессионной шине `org.phoenix.Desktop` `/Active` метод `Activated(s resourceClass, s pid)`. **Заголовок окна не передаётся и нигде не хранится.**
- Приём — `DbusActive.kt` (dbus-java 5.2.2; только он зависит от библиотеки, стенд проверяет его на синтаксис), логика — `ForegroundLog.kt` (чистая): pid → имя исполняемого файла из `/proc/<pid>/exe`, запасной — класс окна; оболочка (`plasmashell`, `krunner`, `kwin_wayland`, `ksplashqml`, polkit-агент, портал KDE и др.) и сам Phoenix не считаются; недавние — окно 20 минут, без повторов подряд; в журнал `APP: открыто <id>` — только при смене и не чаще раза в 10 с на одно приложение.
- Общей логике отдаётся `Engine.recentApps()`: список (идентификатор, время активации), свежие первыми. Это идентификаторы десктопа (`firefox`, `telegram`), а не пакеты Android: чтобы `appAwareOrder` их понял, шаг 22 должен сопоставить их целям. **Выбор сервера на этом шаге не меняется.**
- Не сделано: X11 (Mint/Cinnamon), сайт в браузере (`currentSite`), `isSystem` для обычных приложений вне списка оболочки, `hasAccess`.

## 4. Десктоп сегодня и что выбросить

`desktop/.../Engine.kt` (с шага 18 — 398 строк; монитор вынесен в `DesktopMonitor.kt`, 125 строк) устроен так:
- **Монитор** `DesktopMonitor.start` (шаг 18: класс в `DesktopMonitor.kt`, `Engine` передаёт ему журнал, `autoFailover`, `bestLink`, `connectInternal`, «ядро живо?», `_connection`, `_message`; поведение не менялось; **именно его в шаге 22 заменит общая логика**; раньше `startMonitor`): раз в 20 с один запрос на `Baseline.PRIMARY` через локальный SOCKS (`healthPort`), три неудачи подряд (или процесс ядра упал) — `bestLink(tried)`, то есть первый `alive == true` из снимка рейтинга, которого ещё не пробовали; `connectInternal` и выход из монитора.
- **`bestLink`**: просто первый живой в списке. Без бюджета, карантина, повторных кругов, запасного сервера.
- **`connectInternal`**: порт SOCKS и HTTP, `ClientConfig.build`, запуск `XrayProc`, системный прокси: `gsettings` (GNOME, Cinnamon, MATE) или `kioslaverc` (KDE), выбор по `XDG_CURRENT_DESKTOP` (`SystemProxy`, `ProxyPlan`), `saveLastConnection`.
- **Проверки** (`doChecks`) уже на общих файлах: `ServiceChecker`, `Ranking`, `CheckStore`, `ServicePlan`.

| Что на десктопе | Судьба |
|---|---|
| `DesktopMonitor.start` (бывший `startMonitor`; цикл 20 с, три неудачи) | **заменится** общими `checkHealth` + `HealthGate`/`HealthDecision`/`FailoverGate` |
| `bestLink`, список `tried` | **заменится** `failoverLocked` (`SearchPool.build`, `FailoverBudget`, `Quarantine`, `SpareServer`, `ProtocolQuota`) |
| `DesktopMonitor.connectInternalFromMonitor` | уходит вместе с монитором |
| `connectInternal`, `stopClient`, `XrayProc`, `XrayInstaller`, `ClientConfig`, `Ports` | **остаются своими** → станут реализацией `Tunnel` (вариант без TUN) |
| `SystemProxy`, `Autostart`, `Paths`, `DesktopSettings` | **остаются своими** (`SettingsStore`, `ServiceHost`) |
| `CorePool`, `DesktopCore`, `CoreSession` (временные процессы Xray для проверок) | остаются; в общей логике они играют роль `XrayCore.measureDelay` |
| `Engine.doCollect`, `doChecks`, `startScheduler` | остаются, дальше переедут на `Scheduler` |
| окно (Compose) | остаётся своим |

Чего нет сегодня в десктопе, но есть на телефоне (по документации и коду): реакция на смену сети (`onNetworkChanged`), определение режима «белые/чёрные списки» (`ModeDetector`), открытое приложение (`AppContext`), режим «по открытию приложения», карантин и бюджет смены, запасной сервер, отчёт `DOWNTIME`, сторож `ServiceWatchdog`, TUN-режим «весь трафик» (в README указан как отсутствующий).

## 5. Порядок переноса

| № | Шаг | Риск | Примечание |
|---|---|---|---|
| 13 | **Сделано (шаг 13).** `ServiceFailover.kt` разделён на `ServiceFailover.kt`, `ServiceOrder.kt`, `ServiceSmart.kt`, `ServiceSwitch.kt` без изменения поведения | низкий | Функции по файлам — в начале п. 2 |
| 14 | **Сделано (шаг 14).** `SearchPool` вынесен из `Recheck.kt` в `SearchPool.kt` (в `pure.txt`); метка сети берётся из `NetHooks.label()` вместо `NetInfo.label(context)`; тест `DesktopSearchPoolTest`. `RecheckState` остаётся в `Recheck.kt` | низкий | поведение на телефоне прежнее |
| 15 | **Сделано (шаг 15).** `VpnState.kt` и новый `RecheckState.kt` (вынесен из `Recheck.kt` без изменений, `RecheckDetail` лежит в `ActivityText.kt`) — в `pure.txt`; тест `VpnStateTest`; десктоп снова собирается (заглушки `Build`/`BuildConfig`/`RequiresApi` из стенда в `check.sh` и `desktop/build.gradle.kts`). **СТОП до журнала с телефона:** дальше интерфейсы платформы и `ServiceCore` меняют службу | низкий | поведение прежнее |
| 16 | Ввести интерфейсы `NetSource`, `PowerSource`, `ForegroundApp`, `Notifier` с **Android-реализациями поверх текущих вызовов**; функции п. 2 берут их через поле службы | средний | поведение не меняется; без устройства не проверить, нужна сборка и журнал |
| 17 | Приёмник `ServiceCore` (поля, `opLock`, `scope`), `PhoenixVpnService` — оболочка | **высокий** | 86 полей и `opLock` (карта `PHOENIXVPN_MAP.md`); возможные гонки не разобраны |
| 18 | Расширения `PhoenixVpnService.*` → `ServiceCore.*` в общих файлах, в `pure.txt` | средний | механический перенос, как шаг 2–4 этапа 1 |
| 19 | `Tunnel`: Android-реализация поверх `VpnService.Builder`, `XrayCore.Controller`, `HevTunnel` | **высокий** | самая чувствительная часть (`reloadCore`, `tun`, `controller` под `opLock`) |
| 20 | Linux: `NetSource` (NetworkManager), `PowerSource` (logind), `Notifier` (трей) | средний | можно без root. **`NetSource` (сеть) сделан раньше срока, в шаге 16 по решению владельца:** `desktop/.../NmParse.kt` (чистый разбор `nmcli`) и `LinuxNet.kt` (запуск `nmcli`, кеш 2,5 с, `nmcli monitor`); общего интерфейса `NetSource` ещё нет, он появится вместе с остальными интерфейсами после журнала с телефона |
| 21 | Linux: `Tunnel` (hev + `nftables`), `AppRules`, `ServiceHost` | **высокий** | нужны права администратора один раз (проект: `docs/LINUX_TUN.md`); `ForegroundApp` на KDE/Wayland сделан в шаге 19 (скрипт KWin + D-Bus), на X11 — нет |
| 22 | Десктопный `Engine` отдаёт монитор и выбор сервера общей логике | средний | старый `DesktopMonitor` и `bestLink` удаляются |

Каждый шаг — отдельный архив, проверка владельцем на телефоне там, где затронута служба (шаги 16–19).

## 6. Бэкап

**Что общее.** `Backup.kt` (220 строк), `AutoBackupPolicy.kt` (17), `SettingsKeys.kt` — в `pure.txt`, импортов `android.*` — 0 (проверено). Формат — текстовый файл с разделами (`BackupCodec`), записываются только файлы режима из списка `FILES` (21 имя: `targets.tsv`, `bypass_*.txt`, `my_sources.txt`, `blacklist.txt`, `config_history.tsv`, `service_history.tsv`, `direct_watch.tsv`, `parallel_limits.tsv`, `activity_hours.tsv`, `download.log` и др.), для каждого из режимов `Mode.entries`. Есть тесты: `BackupTest`, `BackupListsTest`, `AutoBackupPolicyTest`.

**Сделано в шаге 21 (3.9.69-dev): десктоп использует общий бэкап.** Ниже — как было до шага 21 и что закрыто; «Чего не хватает» — историческое описание.

**Чего не хватало десктопу (до шага 21).** Десктоп **вообще не использует** `Backup`/`AutoBackupPolicy` (поиск по `desktop/src` ничего не нашёл).
- `Backup.export(root, settings, stamp, ...)` получает настройки готовым словарём `Map<String, String>`; на телефоне его собирает вызывающий код из `AppSettings`. У десктопа свой формат настроек (`DesktopSettings`, `.properties`), поэтому нужен слой, который сопоставляет их с `SettingsKeys` (около 11 режимных и около 29 общих ключей; счёт по строкам `SettingsKeys.kt`). Сколько из них на Linux не имеют смысла (уведомления, плитка, `vpn_wanted`), **не ясно**: не разбирал.
- Файловый выбор: на телефоне системный выбор файла (`ActivityResultContracts.CreateDocument`, `SettingsBackup.kt`), на десктопе нужен свой диалог или аргумент командной строки.
- Автокопия: `AutoBackup.kt` (Android, `Context.filesDir/auto_backup`, `runIfDue`) не общий; общая только политика (`due`, `toDelete`, `fileName`: раз в 7 суток, хранятся 3 копии).
- Разделы режимов: `Mode.entries` — оба режима; Lite пропускает белые списки через `skip`. На Linux «белые списки» нужны (российские сети), но нужно ли отключить что-то из `FILES`, **не ясно**.

**Шаг 21: как это устроено на десктопе.**
- `DesktopBackupSettings.kt` (чистый) — таблица «общий / только телефон / только ПК» и преобразование настроек; `DesktopBackup.kt` — файлы: `Backup.export/import` с корнем данных ПК (`Paths.dataDir`), запись с правами `0600`, автокопия. `Backup.kt`, `BackupCodec`, `SettingsKeys` и всё в `app/` не менялись.
- Файлы режимов: `Storage` общий, имена файлов и папки режимов (`mode_bl` и корень) у ПК и телефона **совпадают** (проверено тестом `modeFilesOfDesktopMatchPhoneNames`). Файлы Android-обхода (`bypass_apps.txt` и т. п.) ПК не использует, но принимает и возвращает как есть.
- «Только телефон»: значения хранятся в `~/.local/share/phoenix/phone_only_backup.txt` (права `0600`) и возвращаются в следующий экспорт; новый файл заменяет значения тех же ключей, остальные остаются (импорт ничего не стирает). Телефонное значение общего ключа, который ПК не менял, возвращается без искажений (интервал 100 ч не станет 24).
- Автокопия: политика `AutoBackupPolicy` (раз в 7 суток, 3 копии, без журнала загрузок) работает на ПК в `~/.local/share/phoenix/backups/`, после автосбора; выключатель в окне (на телефоне `auto_backup`, по умолчанию включено).
- Имя файла по умолчанию как на телефоне: `phoenix-backup-ГГГГММДД-ЧЧММ.txt` (при экспорте с телефона через системный выбор файла имя `phoenix-backup.txt`).
- Окно: «Настройки» → «Резервная копия» (диалог выбора файла — стандартный AWT `FileDialog`, у владельца проверить, как он выглядит на KDE). Итог показывается в окне и пишется в журнал строкой `BACKUP: …`.

**Решение по каждому ключу копии (таблица шага 21).**

| Ключ | Решение | Ключ ПК / причина |
|---|---|---|
| `interval_hours` | общий | `intervalHours` — интервал автосбора; на ПК выбор 3/6/12/24 ч (ближайшее), 0 не пишется; принимается только если расписание телефона «раз в несколько часов» |
| `language` | общий | `lang` — язык интерфейса (пустой не пишется) |
| `auto_reconnect` | общий | `autoFailover` — переключаться на запасной сервер при обрыве (общее значение; значения отдельных режимов — «только телефон») |
| `auto_service_check` | общий | `checkServices` — проверять выбранные сервисы (так же) |
| `auto_backup` | общий | `autoBackup` — автокопия раз в неделю |
| `run_hour` | только телефон | расписание «каждый день» (на ПК только интервал) |
| `run_minute` | только телефон | расписание «каждый день» |
| `schedule_kind` | только телефон | вид расписания телефона |
| `only_charging` | только телефон | сбор только на зарядке |
| `auto_mode` | только телефон | автоопределение режима по сети |
| `app_aware_failover` | только телефон | смена сервера по открытому приложению: на ПК пока только журнал |
| `focus_mode` | только телефон | режим «Фокус» телефона |
| `autostart_confirmed` | только телефон | автозапуск Android |
| `quiet_auto` | только телефон | тихие часы, уведомления |
| `quiet_manual` | только телефон | тихие часы, уведомления |
| `quiet_from` | только телефон | тихие часы, уведомления |
| `quiet_to` | только телефон | тихие часы, уведомления |
| `animations` | только телефон | анимации интерфейса телефона |
| `theme` | только телефон | тема телефона |
| `activity_style` | только телефон | вид экрана активности |
| `recheck_speed` | только телефон | скорость перепроверки телефона |
| `apps_mode` | только телефон | приложения через VPN (Android) |
| `pin_hours` | только телефон | закрепление сервера |
| `bg_wifi_only` | только телефон | фоновый сбор только по Wi-Fi |
| `bg_mobile_mb` | только телефон | лимит фонового трафика по мобильной сети |
| `dns_provider` | только телефон | DNS VPN-службы Android |
| `carry_days` | только телефон | хранение конфигов прошлых сборов |
| `tun_engine_hev` | только телефон | движок туннеля Android |
| `log_size` | только телефон | размер журнала телефона |
| `facts_ticker` | только телефон | строка фактов на экране телефона |
| `geo_rules_url` | только телефон | правила регионов телефона |
| `global_policy` | только телефон | политика целей |
| `speed_on_metered` | только телефон | замеры на мобильной сети |
| `auto_connect` | только телефон | VPN при включении телефона (на ПК смысл другой) |
| `kill_switch` | только телефон | защита от обрыва VPN Android |
| `slow_switch` | только телефон | смена при низкой скорости |
| `slow_min_mbps` | только телефон | порог скорости |
| `block_quic` | только телефон | закрыть QUIC |
| `auto_recheck` | только телефон | автоперепроверка |
| `sep_<РЕЖИМ>`, `m_<РЕЖИМ>_<ключ>` | только телефон | настройки отдельных режимов (на ПК одно общее значение) |
| `lists:pool_prefer`, `pool_avoid`, `pool_hidden`, `only_apps` | только телефон | списки стран и приложений; на ПК пока не используются |
| `alarm_at` … `vpn_wanted` (весь `SettingsKeys.NOT_IN_BACKUP`, 33 ключа) | не в копии | служебные отметки; при импорте отбрасываются |

| Ключ ПК | Решение | Почему |
|---|---|---|
| `mode` | только ПК | активный режим: у телефона он в отдельном файле `mode.txt` и в копию не входит (данные обоих режимов в копии есть) |
| `socksPort` | только ПК | порт SOCKS локального прокси |
| `httpPort` | только ПК | порт HTTP локального прокси |
| `systemProxy` | только ПК | системный прокси (gsettings / kioslaverc) |
| `autoConnect` | только ПК | на ПК: подключиться после автосбора; у телефона `auto_connect` — «при включении телефона», смысл другой |
| `parallel` | только ПК | число параллельных проверок: у телефона оно вычисляется само (`parallel_limits.tsv`) |
| `bypass` | только ПК | сайты напрямую, мимо сервера (у телефона свой список `bypass_sites.txt` в файлах режима) |
| `startMinimized` | только ПК | открываться свернутым в трей |
| `closeAction` | только ПК | крестик окна: спросить / в трей / выйти |
| `lastRunMs` | только ПК | служебная отметка последнего сбора |
| `lastAutoBackupMs` | только ПК | служебная отметка автокопии |

Что не переносится и почему (на проверку Opus): активный режим (на телефоне `mode.txt`, в копию не входит); настройка ПК «сайты напрямую» (`bypass`) — у телефона аналог лежит в файле режима `bypass_sites.txt`, но десктоп его пока не читает, поэтому не связаны; `auto_connect` телефона («при включении телефона») и `autoConnect` ПК («после автосбора») — разные смыслы, не связаны.

**Где в копии ключи и адреса серверов** (без значений):
- `targets.tsv`: при экспорте оставляются первые 7 колонок, потому что дальше идут серверы и ключи доступа (`targetsForExport`; так сказано в комментарии, содержимое колонок не сверял).
- Исключено из копии: `last_link`, `last_title` (последний выбранный сервер) и `xray_key_b64` («ключ установки: в копию не кладём ни при каких условиях»); список `NOT_IN_BACKUP` с причиной на каждый ключ и тест-сторож.
- `config_history.tsv`, `service_history.tsv`, `direct_watch.tsv`: ключ записи — `ConfigIdentity.key`, то есть `протокол|нормализованное имя`, а если имя короче порога — `addr|протокол|адрес`. **Значит, адрес сервера в копию может попасть.** Какая доля записей идёт по второму варианту — **не ясно**, надо смотреть на живых файлах.
- `download.log` (журнал до 5 МБ): есть `LogMask` (маскирует хосты сайтов), но про адреса серверов в этом журнале **не ясно**, не проверял.
- `my_sources.txt`, `list_url.txt`: адреса списков конфигов; если владелец использует приватную ссылку с токеном, он попадёт в копию как есть. Есть ли проверка в `importValueOk`: она есть только для `geo_rules_url` (только `https://` или пусто).
- Раздел `lists:` (`pool_prefer`, `pool_avoid`, `pool_hidden`, `only_apps`): по названию это списки серверов и приложений; формат записей **не ясен**.

**Для будущего пароля на экспорт.** Шифровать надо весь текст результата `Backup.export` целиком (одна точка выхода: `BackupCodec.encode`), а не отдельные разделы. Сначала решить, что оставить (`targets.tsv` и истории), потому что пароль защищает только от чтения файла чужим, а не от потери копии.

## Главные выводы

1. Решения уже чистые и покрыты тестами (`pure.txt`: 149 файлов). Непереносимое — приёмник `PhoenixVpnService`, а не Android-API.
2. Android-вызовов в четырёх основных файлах мало: `PowerManager` (в `ServiceMonitors`, `ServiceNetwork`, `ServiceSpeed`, `ServiceWatch`), `ConnectivityManager` (регистрация, отписка, captive-portal), `NetInfo` (оболочка над `ConnectivityManager`), `AppContext` → `ForegroundWatcher` (`UsageStatsManager`, `PackageManager`).
3. Полностью Android (на Linux заменяются): `ServiceTunnel.kt`, `ServiceNotify.kt`, `registerNetwork`, `registerScreen` и каркас в `PhoenixVpn.kt`.
4. ~~Мешает перенести `SearchPool`~~ — снято в шаге 14: он вынесен в `SearchPool.kt`; параметр `context` в `poolOf` теперь не используется.
5. Уже есть приём «крючков» (`NetHooks`) — интерфейсы лучше строить по нему.
6. Десктоп сегодня не имеет ничего из бюджета, карантина, повторных кругов, реакции на сеть и режимов; его `DesktopMonitor` (бывший `startMonitor`) и `bestLink` заменяются общей логикой целиком, остальное (Xray-процесс, системный прокси, автозапуск, окно) остаётся своим.
7. Самые рискованные шаги — приёмник `ServiceCore` (86 полей, `opLock`) и `Tunnel` (`reloadCore`, `tun`, `controller`). Разделение `ServiceFailover.kt` сделано в шаге 13.
8. Бэкап общий; с шага 21 десктоп им пользуется (см. выше); для пароля на экспорт сначала нужно решить, что в копии лежит из адресов серверов (`config_history.tsv`, `service_history.tsv`, `direct_watch.tsv`, журнал).
9. В документе много «не ясно» — это места, где нужен ответ владельца или чтение кода, которое я не делал (формат целей приложений на Linux, источник `CurrentSite`, Wayland, содержимое `lists:` и `download.log`).

Полная опись возможностей телефона, цели и порядок переноса — `docs/LINUX_PARITY.md` (шаг 22).
