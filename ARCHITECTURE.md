# Карта решений Phoenix

Перед добавлением нового правила найди здесь, кто уже отвечает на этот вопрос, и расширь его, а не заводи второе. Искать по именам: номера строк устаревают. Файлы лежат в `app/src/main/java/com/phoenix/app`.

| Вопрос | Кто решает | Файл |
|---|---|---|
| Сеть сейчас нестабильна? (единое состояние) | `NetState` | `NetState.kt` |
| Какая сеть и когда она сменилась (эпоха, факты) | `NetEpoch`, `EpochFact` | `NetEpoch.kt` |
| Это обрыв сети или вина сервера? Что делать | `HealthDecision.decide` | `HealthDecision.kt` |
| Один затяжной обрыв = один эпизод | `OutageEpisode` | `OutageEpisode.kt` |
| Засчитывать ли сбой связи на сервер, когда начался обрыв | `HealthGate`, `OutageStart`, `NetFlap`, `DirectControl` | `HealthGate.kt` |
| Как часто и за какое время менять сервер, порядок очереди | `SwitchStorm`, `FailoverBudget`, `ReadyFirst`, `QueueMix` | `SwitchControl.kt` |
| Сколько проверок одновременно, когда стартовать | `MemGuard`, `ColdStart` | `ProbeLoad.kt` |
| Как читать ответ проверки (сертификат, регион, коды сайта) | `TlsOutcome`, `RegionVote`, `Soft` | `CheckVerdicts.kt` |
| Что написано в названии конфига (белые/чёрные, спецназначение) | `ListHint` | `ListHint.kt` |
| Режим «чёрные / белые списки», когда менять | `ModeDetector`, `ModeGate`, `WobbleGuard` | `ModeDetector.kt`, `ModeGate.kt` |
| Можно ли проверять связь, определять режим и менять сервер, когда у телефона нет сети; как часто определять режим (5 → 10 → 20 мин) | `NetGate`, `NetPause`, `DetectPace` | `NetPause.kt` (проводка: `ServiceNetwork.kt` `pauseIfNoNetwork`, `refuseManualWithoutNetwork`) |
| Цвет, значок и заголовок уведомления, плитки и виджета (только по фазе и `VpnSub`, без разбора текста) | `NotifyTone` | `NotifyTone.kt` |
| Можно ли начинать определение режима (идёт ли прежнее, было ли предупреждение о сети), сбрасывает ли сбой связи рост интервала | `DetectGate` | `DetectGate.kt`, `ModeDetector.kt` |
| Очередь загрузок по хосту и повтор после 429 (gitverse.ru) | `HostPacing` | `HostPacing.kt`, `Collector.kt` |
| Экономия на мобильной сети с выключенным экраном: сколько серверов в авто-перепроверке, пауза до повторной проверки связи | `MobileEconomy` | `MobileEconomy.kt`, `Recheck.kt`, `ServiceHealth.kt` |
| Счётчики своих запросов за час, строки `RADIO:` `BATT:` `SCREEN:` | `RadioCounter`, `RadioLog` | `RadioCounter.kt`, `RadioLog.kt` |
| Смена сервера в белых списках: порядок поиска (работавшие → российские → остальные), ранний признак «закрыто зарубежное», узкий повтор, тишина проверки связи на мёртвом сервере, перепроверка после поиска, что не входит в суточный лимит | `WhiteOrder`, `EarlySign`, `NarrowPlan`, `DeadWait`, `SearchRecheck`, `BudgetPolicy` | `WhiteSearch.kt`, `SearchPool.kt`, `ServiceFailover.kt`, `ServiceHealth.kt`, `ServerSearch.kt` |
| Показывать ли предупреждение о потере исключения из оптимизации батареи (уведомление раз в сутки, строка на главном) | `BatteryNotice` | `BatteryNotice.kt`, `BgLimitsProbe.kt`, `HomeScreen.kt` |
| Что входит в полный снимок, безопасность путей zip, манифест с суммами, принять или отказать (версия, формат, Full↔Lite), настройки `prefs.txt` | `Snapshot` | `Snapshot.kt` (чистая логика), `SnapshotIO.kt` (создание и замена данных), `SettingsBackup.kt` |
| У каких серверов скорость известна в этой сети (свежая сутки), кого домерить, когда можно мерить в фоне, суточный лимит трафика замеров, пауза после неудачных поисков, суточная строка `SPEED:` | `SpeedBook` | `SpeedBook.kt` (чистая логика), `SpeedFill.kt`, `ServiceSlow.kt`, `ServiceSpeed.kt`, `ServiceMonitors.kt` |
| Кнопка «Медленно»: сеть медленная или сервер, на какой из уже измеренных перейти, метка «медленный в этой сети» | `SlowVerdict`, `SlowMarks` | `SlowVerdict.kt`, `ServiceSlow.kt` |
| Писать ли результат проверки обхода, если сеть сменилась за время проверки | `BypassGuard` | `BypassGuard.kt`, `DirectProbe.kt` |
| «Нет интернета» или «закрыты зарубежные адреса» (российские открывались в этой сети) | `OfflineVerdict` | `OfflineVerdict.kt`, `ModeDetector.kt` |
| Сервер выбыл на время (страйки, 24 ч) | `Quarantine` | `Quarantine.kt` |
| Порядок проверки источников и серверов | `SourceBench`, `ServerSearch` | `SourceBench.kt`, `ServerSearch.kt` |
| Порядок кандидатов под цель | `Ranking` (+ теневая оценка `RankScore`) | `Ranking.kt`, `RankScore.kt` |
| Список целей, одинаковый во всех режимах | `TargetStore`, `TargetSync` | `Targets.kt`, `TargetSyncIO.kt` |
| Проверка целей, план маршрутов | `TargetVerifier`, `PlanBuilder` | `TargetPlan.kt` |
| Путь загрузки источника (напрямую / через VPN) в одном сборе; контрольная проверка VPN перед отказом от него и повторная через 15 с, пока путь закрыт; повтор источников после возврата VPN | `FetchRoute` | `FetchRoute.kt`, использует `Collector.fetchWithRetry` |
| Открывается ли цель «мимо VPN» в текущей сети | `DirectLearn` (ключ `T:id`, по сетям), проверяет `DirectProbe`, применяет `PlanBuilder.routes(directBlocked)` | `DirectLearn.kt`, `DirectProbe.kt`, `TargetPlan.kt`, `PhoenixVpn.currentRoutes` |
| Запас серверов на цель (5–10 свежих), новая цель — 30–50 лучших; витринные сервисы и значки в строке сервера (шаг 39) | `TargetQuota`, `ServiceShowcase` | `TargetQuota.kt`, применяют `TargetsWorker.kt`, `AutoServices.kt`, `ServersScreen.kt`, `ServerChoice.kt` |
| Страны выхода, закрытые для сайта «не поддерживается в регионе» (на сутки); не больше 2 автосмен ради сервиса за 15 минут | `RegionMemory` (+ `region_blocked.tsv`), `AutoVetoGate` | `TargetQuota.kt`, `GoogleDiag.kt`, применяют `ServiceOrder.kt`, `ServiceDiag.kt`, `ServiceSmart.kt`, `ServiceFailover.kt` |
| Предупреждение «в белых нет рабочих серверов» по числам итога перепроверки | `WhiteEmpty`, `RecheckOutcome` | `TargetQuota.kt`, применяет `Recheck.kt` |
| Очередь источников и порядок режимов при сборе; запас белых раз в сутки; «проверенные в белых» (шаг 38) | `CollectPlan`, `WhiteReserve` (+ `proven_whitelist.txt`) | `CollectPlan.kt`, применяют `Scheduler.kt`, `Collector.kt`, `Recheck.kt` |
| Какие конфиги берёт перепроверка режима (режимы не смешиваются) | `RecheckScope` | `RecheckScope.kt`, применяет `Recheck.kt` |
| Когда общую проверку прервать для целей («перелом») | `RecheckBreak` | `RecheckBreak.kt`, применяет `Recheck.kt` |
| Источники с долей живых ниже 3 % три круга подряд уходят в конец очереди | `LowShare` (+ `source_low_share.tsv`) | `LowShare.kt`, применяют `Recheck.kt`, `SourcesScreen.kt` |
| Первый запуск: карточка целей, итог, ход сбора | `OnboardTargets`, `OnboardResult`, `OnboardCollect` | `OnboardPlan.kt`, применяет `OnboardingScreen.kt` |
| Какие конфиги прошлого пула переносить в новый сбор (не мёртвые; источник ещё в списке) | `CarryOver` (+ `carry_sources.tsv` «конфиг → источник») | `CarryOver.kt`, применяет `Collector.kt` |
| Причина кода 0 у источника (класс ошибки, время, байты) для строки `FAIL` | `FetchFailure` | `FetchRoute.kt`, вызывает `Collector.kt` |
| Какие корневые сертификаты доверены в Lite (системные + ISRG X1/X2 с проверкой отпечатка) и чей издатель назван в ошибке TLS | `TlsRoots` | `TlsRoots.kt`, ставит `LiteEnv.installTls` |
| Лимиты, принудительно выключенные функции и значения по умолчанию в сборке Lite (проб, TCP, перепроверка, сбор, память, режим, цели, обновления) | `LiteProfile` | `LiteProfile.kt`; применяют `AppSettings`, `Mode`, `Collector`, `Recheck`, `ProbeLoad`, `Backup` |
| Как обновить запись проверки «живого» с той же датой (не стирая сервисы и скорость) | `CheckUpdate` | `CheckUpdate.kt` |
| Статистика проб за проход перепроверки (ошибки ядра, время мёртвых, задержки, запасной адрес) для журнала | `ProbeStats` | `ProbeStats.kt` |
| Продолжение круга перепроверки после обрыва (файл `recheck_round.txt`, какие конфиги уже проверены) | `RecheckRound` | `RecheckRound.kt` |
| Сколько замеров режима нужно для смены (возврат к привычному режиму сети — один) и менять ли режим вместо поиска сервера | `ModeDecider.needFor` / `FailoverGate.modeInsteadOfServer` | `BlockDetector.kt`, `RunGates.kt`; память сети — `ModeHint.kt` (два счётчика WL/BL) |
| Строки журнала о времени смены сервера (кто просил, очередь, подготовка, поиск) | `SwitchTiming` | `SwitchTiming.kt` |
| Автоудаление источника по 404/410 → `SourcePolicy.definitiveGone` | `SourcePolicy` (+ `planGone`, лимит 5; неокончательный код не стирает запомненный 404/410) | `SourceState.kt`, применяет `Collector.kt` |
| Список сервисов для проверки | `CheckServices` (+ `ServiceBlocks`, `GoogleAi`, `GoogleDiag`, `GeoRules`: адреса сейчас в нескольких местах, свести в один каталог) | `ServiceCheck.kt`, `ServiceBlocks.kt`, `AppDomains.kt`, `GoogleDiag.kt`, `RegionBlock.kt` |
| Кнопка «Остановить», цепочка этапов | `StopRequest` | `StopRequest.kt` |
| Смена и перебор серверов в службе: сама смена и поиск (`failover`, `failoverLocked`, `searchFor`) | расширения `PhoenixVpnService` | `ServiceFailover.kt` |
| Порядок очереди и быстрые отборы перед сменой (`appAwareOrder`, `quickAlive`, `prefilterPicks`, `rememberGood`, `recordHist`) | расширения `PhoenixVpnService` | `ServiceOrder.kt` |
| Умная смена и «Не работает» (`smartSwitch`, `fixCurrent`, `vetoCurrent`, `oracleClosed`, `markServiceClosed`, `openAppLabel`) | расширения `PhoenixVpnService` | `ServiceSmart.kt` |
| Ручные переключения и смена режима вместо сервера (`switchTo`, `switchToModeServer`, `switchModeInsteadOfServer`, `applyModeIfChanged`) | расширения `PhoenixVpnService` | `ServiceSwitch.kt` |
| Наблюдатели службы (девять `launch*`, `startMonitors`/`stopMonitors`) | расширения `PhoenixVpnService` | `ServiceMonitors.kt` |
| Сторож долгой смены сервера (пишет в журнал, ничего не прерывает) | `SwitchWatchdog` (+ расширение `startSwitchWatchdog`) | `SwitchWatchdog.kt`, `ServiceWatchdog.kt` |
| Сеть и режим в службе (`registerNetwork`, `onNetworkChanged`, `detectMode`, подсказка режима, `quickNetState`) | расширения `PhoenixVpnService` | `ServiceNetwork.kt` |
| Статистика и простои службы (`statTick`, `stat`, `energy*`, `openOutage`, `closeOutage`) | расширения `PhoenixVpnService` | `ServiceStats.kt` |
| Состояние VPN для интерфейса (`VpnPhase`, `VpnStatus`, `VpnState`, `isNoLinkNote`) | `VpnState` | `VpnState.kt` |
| Выбор конфига для быстрого подключения | `QuickConnect` (+ `Pick`) | `QuickConnect.kt` |
| Итоги поиска серверов (сохраняются разом) | `SearchSink` | `SearchSink.kt` |
| Уведомление службы (`showForeground`, `stopForegroundCompat`) | расширения `PhoenixVpnService` | `ServiceNotify.kt` |
| Туннель и обход приложений (`buildInterface`, `appRules`, `applyBypassNow`, `currentRoutes`, `findUid`) | расширения `PhoenixVpnService` | `ServiceTunnel.kt` |

## Ограничители и ворота («можно ли запускать сейчас»)
Их много, часть отвечает на близкие вопросы. Перед новым ограничителем проверь, нельзя ли расширить один из этих.

| Вопрос | Кто решает | Файл |
|---|---|---|
| Сколько задач одновременно по загрузке роутера (мягкий старт, откат) | `AdaptiveGate`, `GatewayLoad`, `GatewayProbe` | `AdaptiveGate.kt`, `GatewayProbe.kt` |
| Сколько проверок по занятой памяти | `MemGuard` | `ProbeLoad.kt` |
| Лимит фоновых проверок по мобильной сети | `BackgroundBudgetGate` | `BackgroundBudgetGate.kt` |
| Когда идти тяжёлым фоновым задачам (зарядка, давно не запускались) | `HeavyGate` | `HeavyGate.kt` |
| Нужен ли автоматический перебор серверов | `FailoverGate` | `RunGates.kt` |
| Не изменились ли сеть или режим за время долгой работы | `RunGuard` | `RunGates.kt` |
| Можно ли верить итогам массовой перепроверки (сети не было, а не серверы умерли) | `RecheckGuard` | `RunGates.kt` |
| Запускать ли перепроверку после сбора (ручной «Собрать» сильнее настройки) | `RecheckGate` | `RecheckGate.kt` |
| Чей результат определения режима засчитывать, когда замеры перекрылись (последний запущенный) | `DetectSeq` | `DetectSeq.kt` |
| Один ли прямой замер идёт при сбое связи (второй вызов ждёт первый) и годен ли замер, сделанный заранее | `SharedMeasure`, `HealthGate.aheadUsable` | `SharedMeasure.kt`, `HealthGate.kt` |
| Перезагружать ли ядро после смены сети (сервер не сменили за время проверки) | `NetReload` | `NetReload.kt` |
| Сколько автосмен подряд (шторм смен) | `SwitchStorm`; рядом `AutoVetoGate` (смены по итогам проверки Google) | `SwitchControl.kt`, `GoogleDiag.kt` |
| Частые смены сети подтверждают режим дольше | `FlapGuard` (рядом `NetState`, `NetFlap`) | `HealthGate.kt` |
| Сервисы, закрытые по стране выхода | `GeoGate` | `ServiceBlocks.kt` |

Известные пересечения, разобрать после проверки на телефоне: `SwitchStorm` и `AutoVetoGate` оба ограничивают число автосмен; параллельность ограничивают `AdaptiveGate`, `MemGuard`, `BackgroundBudgetGate`, `HeavyGate` и пул проверок службы; `FlapGuard` и `NetState` оба считают частые смены сети.

## Хранилища (данные, не решения)
`CheckStore` (результаты проверок), `ExitStore` (настоящая страна выхода), `LastGoodStore` (последний рабочий сервер), `BypassStore` (обход VPN по режимам), `PoolPolicyStore` (пожелания к выбору сервера), `ActivityStore` (часы активности), `ArmStore` (обучение), `UndoStore` (откат автоправок за сутки).

## Правила для правок
- Разбивка файлов: код только переезжает, исправления отдельно.
- Новое поле состояния сети — в `NetState`, не в `ModeDetector` и не в службе.
- Новый список адресов сервисов — не создавать, добавлять в каталог сервисов.
- Файл называется по предмету («Ranking»), а не по цели (был «Resilience», в нём лежало всё подряд).
