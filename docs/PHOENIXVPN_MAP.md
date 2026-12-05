# Карта `PhoenixVpnService` (3.9.69, этап 1, шаг 1)

Снята с кода 3.9.68 (`PhoenixVpn.kt`, 1625 строк). Код не менялся. Номера строк — по этой базе: после шагов 2–4 они сдвинутся.

**Шаг 13 (разделение `ServiceFailover.kt`).** Функции разнесены по четырём файлам, поведение не менялось: `ServiceFailover.kt` — `failover`, `failoverLocked`, `searchFor`; `ServiceOrder.kt` — `appAwareOrder`, `rememberGood`, `quickAlive`, `prefilterPicks`, `recordHist`; `ServiceSmart.kt` — `openAppLabel`, `smartSwitch`, `oracleClosed`, `markServiceClosed`, `fixCurrent`, `vetoCurrent`; `ServiceSwitch.kt` — `switchModeInsteadOfServer`, `switchTo`, `applyModeIfChanged`, `switchToModeServer`. В списках «читают/пишут» файл указан новый (сегменты стоят на месте прежнего `ServiceFailover.kt`, не по алфавиту). Номера строк в заголовках раздела 3 для этих функций пересняты; остальные номера в карте — по базе 3.9.68.

**Как снята.** Разделы 1–3 построены разовым скриптом по тексту `*.kt` (комментарии и строки убраны), выборочно сверены чтением кода. Это статический разбор:

- «пишет/читает/вызывает» — то, что встречается в тексте функции, без учёта условий (`if`, ранний выход);
- в «пишут» — присваивания; изменения объекта в поле (`outage.end()`) — в строке «меняет методом», по списку известных изменяющих методов;
- `scope.launch` и объекты-обработчики относятся к функции, в тексте которой написаны;
- «замок» — по путям вызовов: тело `opLock.withLock` и всё вызванное из него против тел `scope.launch`, обработчиков и входов службы. Это не доказательство гонки и не доказательство её отсутствия.

Разделы: 1 — поля, 2 — мониторы, 3 — `opLock`, 4 — куда переносить функции.

## 1. Поля `PhoenixVpnService`

Всего 86. «Замок»: **под** — записи/изменения встречаются только под `opLock`; **оба** — и под замком, и без него; **без** — только без замка; **—** — после объявления не пишется и изменяющих вызовов не найдено. «Меняет методом» — вызов вроде `add`/`clear`/`end` у объекта в поле.

### `scope` — val, строка 154 · замок: без
- пишут: —
- меняет методом: `.cancel` — *PhoenixVpn.kt*: onDestroy
- читают: *PhoenixVpn.kt*: onStartCommand, startMonitors, registerNetwork, registerScreen, doubtHint, onNetworkChanged, onRevoke, onDestroy; *ServiceDiag.kt*: diagGoogle; *ServiceHealth.kt*: checkHealth

### `opLock` — val, строка 159 · замок: —
- пишут: —
- читают: *PhoenixVpn.kt*: connect, startMonitors, onNetworkChanged, disconnect; *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo, applyModeIfChanged; *ServiceHealth.kt*: checkHealth; *ServiceSpeed.kt*: slowFailover; *ServiceWatch.kt*: applyPlanIfChanged, watchForeground

### `tun` — var, строка 161 · замок: оба
- пишут: *PhoenixVpn.kt*: connect, teardown
- читают: *PhoenixVpn.kt*: onStartCommand, connect, startCore, teardown; *ServiceSwitch.kt*: switchToModeServer; *ServiceWatch.kt*: applyPlanIfChanged
- под замком: connect, teardown; без замка: teardown

### `controller` — var, строка 162 · замок: оба
- пишут: *PhoenixVpn.kt*: connect, startCore, reloadCore, teardown
- меняет методом: `.stop` — *PhoenixVpn.kt*: connect, reloadCore, teardown
- читают: *PhoenixVpn.kt*: connect, reloadCore, onNetworkChanged, teardown; *ServiceFailover.kt*: failover; *ServiceHealth.kt*: healthy, checkHealth; *ServiceSpeed.kt*: watchSpeed, slowFailover; *ServiceWatch.kt*: watchForeground
- под замком: connect, reloadCore, startCore, teardown; без замка: teardown

### `mainLink` — var, строка 163 · замок: под
- пишут: *PhoenixVpn.kt*: connect, reloadCore
- читают: *PhoenixVpn.kt*: onStartCommand, applyBypassNow, setConnected, startMonitors, onNetworkChanged; *ServiceDiag.kt*: diagGoogle; *ServiceFailover.kt*: failover; *ServiceSmart.kt*: smartSwitch, fixCurrent, vetoCurrent; *ServiceSwitch.kt*: switchTo, switchToModeServer; *ServiceHealth.kt*: checkHealth; *ServiceSpeed.kt*: watchSpeed, slowFailover; *ServiceWatch.kt*: watchRoutes, applyPlanIfChanged, watchForeground

### `mainTitle` — var, строка 164 · замок: под
- пишут: *PhoenixVpn.kt*: connect; *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo, switchToModeServer; *ServiceSpeed.kt*: slowFailover; *ServiceWatch.kt*: watchForeground
- читают: *PhoenixVpn.kt*: onStartCommand, applyBypassNow, setConnected, onNetworkChanged, statTick; *ServiceDiag.kt*: diagGoogle; *ServiceFailover.kt*: failover; *ServiceSmart.kt*: smartSwitch, fixCurrent, vetoCurrent; *ServiceSwitch.kt*: switchTo; *ServiceHealth.kt*: checkHealth; *ServiceSpeed.kt*: slowFailover; *ServiceWatch.kt*: watchForeground

### `healthPort` — var, строка 165 · замок: под
- пишут: *PhoenixVpn.kt*: startCore
- читают: *PhoenixVpn.kt*: startCore; *ServiceHealth.kt*: healthy; *ServiceSpeed.kt*: watchSpeed, ipv6Verdict, probeSpeed

### `healthAuth` — var, @Volatile, строка 166 · замок: под
- пишут: *PhoenixVpn.kt*: startCore
- читают: *ServiceHealth.kt*: healthy; *ServiceSpeed.kt*: ipv6Verdict, probeSpeed

### `healthDetail` — var, @Volatile, строка 168 · замок: оба
- пишут: *ServiceHealth.kt*: healthy
- читают: *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo; *ServiceHealth.kt*: checkHealth
- под замком: healthy; без замка: healthy

### `switching` — var, @Volatile, строка 170 · замок: без
- пишут: *PhoenixVpn.kt*: onStartCommand
- читают: *PhoenixVpn.kt*: onStartCommand

### `ipv6Auto` — var, @Volatile, строка 173 · замок: под
- пишут: *PhoenixVpn.kt*: connect, startMonitors
- читают: *PhoenixVpn.kt*: startCore, startMonitors

### `activeRoutes` — var, строка 174 · замок: оба
- пишут: *PhoenixVpn.kt*: connect, startCore, teardown
- читают: *ServiceDiag.kt*: diagGoogle; *ServiceSmart.kt*: vetoCurrent; *ServiceWatch.kt*: watchRoutes, applyPlanIfChanged
- под замком: connect, startCore, teardown; без замка: teardown

### `monitors` — var, строка 175 · замок: оба
- пишут: *PhoenixVpn.kt*: startMonitors, stopMonitors
- читают: *PhoenixVpn.kt*: stopMonitors
- под замком: startMonitors, stopMonitors; без замка: stopMonitors

### `netCallback` — var, строка 176 · замок: оба
- пишут: *PhoenixVpn.kt*: stopMonitors, registerNetwork
- читают: *PhoenixVpn.kt*: stopMonitors
- под замком: registerNetwork, stopMonitors; без замка: stopMonitors

### `screenReceiver` — var, строка 177 · замок: оба
- пишут: *PhoenixVpn.kt*: stopMonitors, registerScreen
- читают: *PhoenixVpn.kt*: stopMonitors
- под замком: registerScreen, stopMonitors; без замка: stopMonitors

### `idleReceiver` — var, строка 178 · замок: оба
- пишут: *PhoenixVpn.kt*: stopMonitors, registerScreen
- читают: *PhoenixVpn.kt*: stopMonitors
- под замком: registerScreen, stopMonitors; без замка: stopMonitors

### `wantRunning` — var, @Volatile, строка 179 · замок: оба
- пишут: *PhoenixVpn.kt*: connect, disconnect, onDestroy
- читают: *PhoenixVpn.kt*: onStartCommand, applyBypassNow, startMonitors, onNetworkChanged, detectMode; *ServiceDiag.kt*: diagGoogle; *ServiceFailover.kt*: failover, searchFor; *ServiceSwitch.kt*: switchTo, applyModeIfChanged, switchToModeServer; *ServiceHealth.kt*: checkHealth; *ServiceSpeed.kt*: watchSpeed, slowFailover; *ServiceWatch.kt*: prepareApps, watchRoutes, applyPlanIfChanged, watchForeground
- под замком: connect; без замка: disconnect, onDestroy

### `failures` — var, @Volatile, строка 180 · замок: оба
- пишут: *PhoenixVpn.kt*: connect, annulProvisional; *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo, switchToModeServer; *ServiceHealth.kt*: checkHealth
- читают: *PhoenixVpn.kt*: startMonitors; *ServiceHealth.kt*: checkHealth; *ServiceSpeed.kt*: watchSpeed
- под замком: connect, failover, switchTo, switchToModeServer; без замка: annulProvisional, checkHealth

### `lastConnectedAt` — var, @Volatile, строка 182 · замок: оба
- пишут: *PhoenixVpn.kt*: setConnected; *ServiceHealth.kt*: checkHealth
- читают: *PhoenixVpn.kt*: openOutage
- под замком: setConnected; без замка: checkHealth, setConnected

### `directAhead` — var, @Volatile, строка 184 · замок: без
- пишут: *ServiceHealth.kt*: checkHealth
- меняет методом: `.cancel` — *ServiceHealth.kt*: checkHealth
- читают: *ServiceHealth.kt*: checkHealth

### `directAheadSince` — var, @Volatile, строка 185 · замок: без
- пишут: *ServiceHealth.kt*: checkHealth
- читают: *ServiceHealth.kt*: checkHealth

### `directAheadEpoch` — var, @Volatile, строка 186 · замок: без
- пишут: *ServiceHealth.kt*: checkHealth
- читают: *ServiceHealth.kt*: checkHealth

### `directAheadAt` — var, @Volatile, строка 187 · замок: без
- пишут: *ServiceHealth.kt*: checkHealth
- читают: *ServiceHealth.kt*: checkHealth

### `outage` — val, строка 189 · замок: оба
- пишут: —
- меняет методом: `.end` — *PhoenixVpn.kt*: connect, onNetworkChanged; *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo; *ServiceHealth.kt*: checkHealth; `.fail` — *ServiceHealth.kt*: checkHealth
- читают: *PhoenixVpn.kt*: connect, startMonitors, onNetworkChanged, openOutage; *ServiceFailover.kt*: failover, searchFor; *ServiceSwitch.kt*: switchTo; *ServiceHealth.kt*: checkHealth
- под замком: connect, failover, switchTo; без замка: checkHealth, onNetworkChanged

### `lastPrewarmSlot` — var, @Volatile, строка 190 · замок: без
- пишут: *PhoenixVpn.kt*: startMonitors
- читают: *PhoenixVpn.kt*: startMonitors

### `startPending` — var, @Volatile, строка 191 · замок: оба
- пишут: *PhoenixVpn.kt*: onStartCommand, connect, fail
- читают: *PhoenixVpn.kt*: onStartCommand
- под замком: connect, fail; без замка: fail, onStartCommand

### `pendingLink` — var, строка 192 · замок: без
- пишут: *PhoenixVpn.kt*: onStartCommand
- читают: *PhoenixVpn.kt*: onStartCommand

### `lastStartAt` — var, строка 193 · замок: без
- пишут: *PhoenixVpn.kt*: onStartCommand
- читают: *PhoenixVpn.kt*: onStartCommand

### `connectedMode` — var, строка 195 · замок: под
- пишут: *PhoenixVpn.kt*: connect; *ServiceSwitch.kt*: switchToModeServer
- читают: *PhoenixVpn.kt*: connect, startMonitors; *ServiceDiag.kt*: diagGoogle; *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchToModeServer

### `foreignNote` — var, строка 196 · замок: под
- пишут: *PhoenixVpn.kt*: connect; *ServiceSwitch.kt*: switchToModeServer
- читают: *PhoenixVpn.kt*: onStartCommand, connect; *ServiceSwitch.kt*: switchToModeServer; *ServiceHealth.kt*: checkHealth; *ServiceSpeed.kt*: slowFailover; *ServiceWatch.kt*: watchForeground

### `slow` — val, строка 197 · замок: оба
- пишут: —
- меняет методом: `.report` — *ServiceSpeed.kt*: watchSpeed; `.reset` — *PhoenixVpn.kt*: connect; *ServiceSwitch.kt*: switchToModeServer; *ServiceSpeed.kt*: watchSpeed; `.switched` — *ServiceSpeed.kt*: slowFailover
- читают: *PhoenixVpn.kt*: connect; *ServiceSwitch.kt*: switchToModeServer; *ServiceSpeed.kt*: watchSpeed, slowFailover
- под замком: connect, slowFailover, switchToModeServer; без замка: watchSpeed

### `shape` — val, строка 198 · замок: без
- пишут: —
- меняет методом: `.feed` — *ServiceSpeed.kt*: watchSpeed; `.reset` — *ServiceSpeed.kt*: watchSpeed
- читают: *ServiceSpeed.kt*: watchSpeed

### `appHours` — val, строка 199 · замок: без
- пишут: —
- меняет методом: `.record` — *ServiceWatch.kt*: recordAppUse
- читают: *ServiceWatch.kt*: recordAppUse, prepareApps

### `lastAppPrepSlot` — var, @Volatile, строка 200 · замок: без
- пишут: *ServiceWatch.kt*: prepareApps
- читают: *ServiceWatch.kt*: prepareApps

### `lastRx` — var, строка 201 · замок: оба
- пишут: *PhoenixVpn.kt*: connect; *ServiceSpeed.kt*: watchSpeed, resnapshotTraffic, slowFailover
- читают: *ServiceSpeed.kt*: watchSpeed
- под замком: connect, slowFailover; без замка: resnapshotTraffic, watchSpeed

### `lastTx` — var, строка 202 · замок: без
- пишут: *ServiceSpeed.kt*: watchSpeed, resnapshotTraffic
- читают: *ServiceSpeed.kt*: watchSpeed

### `lastOkRecordAt` — var, строка 203 · замок: без
- пишут: *ServiceHealth.kt*: checkHealth
- читают: *ServiceHealth.kt*: checkHealth

### `nextFailoverAt` — var, строка 204 · замок: оба
- пишут: *PhoenixVpn.kt*: onStartCommand; *ServiceFailover.kt*: failover; *ServiceHealth.kt*: checkHealth
- читают: *ServiceHealth.kt*: checkHealth
- под замком: failover; без замка: checkHealth, onStartCommand

### `modeSwitchedAt` — var, @Volatile, строка 205 · замок: под
- пишут: *ServiceSwitch.kt*: switchToModeServer
- читают: *ServiceHealth.kt*: checkHealth

### `pinBacking` — var, @Volatile, строка 207 · замок: оба
- пишут: *PhoenixVpn.kt*: pinned, onStartCommand, connect; *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo, switchToModeServer
- читают: *PhoenixVpn.kt*: pinned, onStartCommand, connect; *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo, switchToModeServer
- под замком: connect, failover, pinned, switchTo, switchToModeServer; без замка: onStartCommand, pinned

### `manualPinLink` — var, строка 208 · замок: оба
- пишут: *PhoenixVpn.kt*: pinned, onStartCommand, connect; *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo, switchToModeServer
- читают: *PhoenixVpn.kt*: pinned, onStartCommand
- под замком: connect, failover, pinned, switchTo, switchToModeServer; без замка: onStartCommand, pinned

### `pinSetAt` — var, @Volatile, строка 211 · замок: оба
- пишут: *PhoenixVpn.kt*: pinned, onStartCommand, connect; *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo, switchToModeServer
- читают: *PhoenixVpn.kt*: pinned
- под замком: connect, failover, pinned, switchTo, switchToModeServer; без замка: onStartCommand, pinned

### `pinFailSince` — var, @Volatile, строка 224 · замок: без
- пишут: *PhoenixVpn.kt*: onStartCommand; *ServiceHealth.kt*: checkHealth
- читают: *ServiceHealth.kt*: checkHealth

### `failoverBackoffMs` — var, строка 225 · замок: под
- пишут: *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo
- читают: *ServiceFailover.kt*: failover

### `autoSwitchTimes` — val, строка 226 · замок: под
- пишут: —
- меняет методом: `.add` — *ServiceFailover.kt*: failover; `.removeAll` — *ServiceFailover.kt*: failover
- читают: *ServiceFailover.kt*: failover

### `lastDetectAt` — var, строка 227 · замок: без
- пишут: *PhoenixVpn.kt*: detectMode
- читают: *PhoenixVpn.kt*: startMonitors, detectMode

### `lastSwitchAt` — val, строка 228 · замок: без
- пишут: —
- меняет методом: `.[]=` — *ServiceWatch.kt*: watchForeground
- читают: *ServiceWatch.kt*: watchForeground

### `switchTargetsCache` — var, @Volatile, строка 230 · замок: без
- пишут: *PhoenixVpn.kt*: startMonitors; *ServiceWatch.kt*: watchForeground
- читают: *PhoenixVpn.kt*: startMonitors; *ServiceWatch.kt*: watchForeground

### `settings` — var, строка 231 · замок: без
- пишут: *PhoenixVpn.kt*: onCreate
- читают: *PhoenixVpn.kt*: pinned, onStartCommand, appRules, applyBypassNow, connect, logEnvironment, fail, currentRoutes, startCore, buildInterface, startMonitors, applyModeHint, onNetworkChanged, detectMode, disconnect; *ServiceOrder.kt*: appAwareOrder; *ServiceSwitch.kt*: switchModeInsteadOfServer; *ServiceHealth.kt*: checkHealth; *ServiceSpeed.kt*: watchSpeed; *ServiceWatch.kt*: prepareApps, watchRoutes, hasSwitchTargets, watchForeground

### `storage` — val, строка 234 · замок: —
- пишут: —
- читают: *PhoenixVpn.kt*: pinned, onStartCommand, appRules, applyBypassNow, connect, logEnvironment, currentRoutes, startCore, buildInterface, startMonitors, registerNetwork, annulProvisional, doubtHint, applyModeHint, onNetworkChanged, detectMode, statTick, stat, closeOutage, doDisconnect, teardown, onDestroy; *ServiceDiag.kt*: diagGoogle; *ServiceFailover.kt*: failover, searchFor; *ServiceOrder.kt*: appAwareOrder, rememberGood, prefilterPicks, recordHist; *ServiceSmart.kt*: smartSwitch, markServiceClosed, fixCurrent, vetoCurrent; *ServiceSwitch.kt*: switchModeInsteadOfServer, switchTo, switchToModeServer; *ServiceHealth.kt*: checkHealth; *ServiceSpeed.kt*: watchSpeed, slowFailover; *ServiceWatch.kt*: activeTargets, prepareApps, watchRoutes, applyPlanIfChanged, hasSwitchTargets, watchForeground

### `appliedBypass` — var, @Volatile, строка 405 · замок: под
- пишут: *PhoenixVpn.kt*: buildInterface
- читают: *PhoenixVpn.kt*: applyBypassNow; *ServiceWatch.kt*: activeTargets

### `appliedDns` — var, @Volatile, строка 407 · замок: под
- пишут: *PhoenixVpn.kt*: buildInterface
- читают: *PhoenixVpn.kt*: applyBypassNow

### `finderOk` — var, @Volatile, строка 548 · замок: под
- пишут: *PhoenixVpn.kt*: startCore
- читают: *PhoenixVpn.kt*: currentRoutes, startCore; *ServiceWatch.kt*: watchRoutes, hasSwitchTargets, watchForeground

### `hevActive` — var, @Volatile, строка 646 · замок: под
- пишут: *PhoenixVpn.kt*: startCore
- читают: *ServiceHealth.kt*: checkHealth

### `hevCrashed` — var, @Volatile, строка 647 · замок: оба
- пишут: *PhoenixVpn.kt*: connect; *ServiceHealth.kt*: checkHealth
- читают: *PhoenixVpn.kt*: startCore
- под замком: connect; без замка: checkHealth

### `coreGen` — var, @Volatile, строка 665 · замок: под
- пишут: *PhoenixVpn.kt*: reloadCore
- читают: *PhoenixVpn.kt*: reloadCore, onNetworkChanged; *ServiceDiag.kt*: diagGoogle; *ServiceHealth.kt*: checkHealth

### `lastNetLabel` — var, @Volatile, строка 1005 · замок: оба
- пишут: *PhoenixVpn.kt*: startMonitors, onNetworkChanged
- читают: *PhoenixVpn.kt*: registerNetwork, onNetworkChanged
- под замком: startMonitors; без замка: onNetworkChanged

### `disturbedAt` — var, @Volatile, строка 1008 · замок: оба
- пишут: *PhoenixVpn.kt*: reloadCore, registerNetwork, onNetworkChanged
- читают: *PhoenixVpn.kt*: startMonitors, registerNetwork, onNetworkChanged; *ServiceWatch.kt*: watchRoutes
- под замком: reloadCore; без замка: onNetworkChanged, registerNetwork

### `mainChosenAt` — var, @Volatile, строка 1012 · замок: под
- пишут: *PhoenixVpn.kt*: reloadCore
- читают: *ServiceHealth.kt*: checkHealth

### `detectJob` — var, @Volatile, строка 1015 · замок: без
- пишут: *PhoenixVpn.kt*: doubtHint, onNetworkChanged; *ServiceHealth.kt*: checkHealth
- меняет методом: `.cancel` — *PhoenixVpn.kt*: doubtHint, onNetworkChanged; *ServiceHealth.kt*: checkHealth
- читают: *PhoenixVpn.kt*: doubtHint, onNetworkChanged; *ServiceHealth.kt*: checkHealth

### `provisional` — val, строка 1018 · замок: без
- пишут: —
- меняет методом: `.confirm` — *PhoenixVpn.kt*: detectMode; `.revertOnNetChange` — *PhoenixVpn.kt*: applyModeHint; `.start` — *PhoenixVpn.kt*: applyModeHint
- читают: *PhoenixVpn.kt*: doubtHint, applyModeHint, detectMode; *ServiceHealth.kt*: checkHealth

### `hintDoubtAt` — var, @Volatile, строка 1032 · замок: без
- пишут: *PhoenixVpn.kt*: doubtHint
- читают: *PhoenixVpn.kt*: doubtHint

### `statLast` — var, @Volatile, строка 1183 · замок: оба
- пишут: *PhoenixVpn.kt*: connect, statTick, teardown
- читают: *PhoenixVpn.kt*: statTick
- под замком: connect, statTick, teardown; без замка: statTick, teardown

### `flight` — val, строка 1208 · замок: без
- пишут: —
- меняет методом: `.leave` — *ServiceHealth.kt*: checkHealthOnce; `.tryEnter` — *ServiceHealth.kt*: checkHealthOnce
- читают: *ServiceHealth.kt*: checkHealthOnce

### `lastBusySkipLogAt` — var, @Volatile, строка 1210 · замок: без
- пишут: *ServiceHealth.kt*: checkHealth
- читают: *ServiceHealth.kt*: checkHealth

### `appFit` — var, @Volatile, строка 1213 · замок: под
- пишут: *ServiceOrder.kt*: appAwareOrder
- читают: *ServiceFailover.kt*: failover

### `diagCtx` — var, @Volatile, строка 1216 · замок: без
- пишут: *ServiceDiag.kt*: diagGoogle; *ServiceSmart.kt*: smartSwitch
- читают: *ServiceOrder.kt*: appAwareOrder

### `flap` — val, строка 1219 · замок: без
- пишут: —
- меняет методом: `.note` — *PhoenixVpn.kt*: onNetworkChanged
- читают: *PhoenixVpn.kt*: onNetworkChanged

### `diagAt` — var, @Volatile, строка 1221 · замок: без
- пишут: *ServiceDiag.kt*: diagGoogle
- читают: *ServiceDiag.kt*: diagGoogle

### `diagRunning` — var, @Volatile, строка 1222 · замок: без
- пишут: *ServiceDiag.kt*: diagGoogle
- читают: *ServiceDiag.kt*: diagGoogle

### `autoVeto` — val, строка 1223 · замок: без
- пишут: —
- меняет методом: `.allow` — *ServiceDiag.kt*: diagGoogle; `.reset` — *ServiceDiag.kt*: diagGoogle
- читают: *ServiceDiag.kt*: diagGoogle

### `diagLastKey` — var, @Volatile, строка 1224 · замок: без
- пишут: *ServiceDiag.kt*: diagGoogle
- читают: *ServiceDiag.kt*: diagGoogle

### `outageAt` — var, @Volatile, строка 1227 · замок: оба
- пишут: *PhoenixVpn.kt*: openOutage, closeOutage
- читают: *PhoenixVpn.kt*: onNetworkChanged, openOutage, closeOutage
- под замком: closeOutage, openOutage; без замка: closeOutage

### `smartVerdictText` — var, @Volatile, строка 1267 · замок: без
- пишут: *ServiceDiag.kt*: diagGoogle; *ServiceSmart.kt*: smartSwitch, vetoCurrent
- читают: *ServiceFailover.kt*: failover

### `snapshotUid` — val, строка 1273 · замок: —
- пишут: —
- читают: *ServiceSpeed.kt*: watchSpeed, resnapshotTraffic

### `speedProbeFailedLogged` — var, строка 1274 · замок: без
- пишут: *ServiceSpeed.kt*: watchSpeed
- читают: *ServiceSpeed.kt*: watchSpeed

### `speedErr` — var, @Volatile, строка 1275 · замок: без
- пишут: *ServiceSpeed.kt*: probeSpeed
- читают: *ServiceSpeed.kt*: watchSpeed

### `routeFails` — val, строка 1277 · замок: без
- пишут: —
- меняет методом: `.[]=` — *ServiceWatch.kt*: watchRoutes; `.clear` — *PhoenixVpn.kt*: onNetworkChanged; *ServiceWatch.kt*: watchRoutes; `.remove` — *ServiceWatch.kt*: watchRoutes
- читают: *PhoenixVpn.kt*: onNetworkChanged; *ServiceWatch.kt*: watchRoutes

### `ROUTE_QUIET_MS` — val, строка 1278 · замок: —
- пишут: —
- читают: *ServiceWatch.kt*: watchRoutes

### `homeLink` — var, строка 1281 · замок: под
- пишут: *PhoenixVpn.kt*: connect; *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo, switchToModeServer; *ServiceWatch.kt*: watchForeground
- читают: *PhoenixVpn.kt*: onNetworkChanged; *ServiceHealth.kt*: checkHealth; *ServiceSpeed.kt*: watchSpeed, slowFailover; *ServiceWatch.kt*: prepareApps, watchRoutes, watchForeground

### `homeTitle` — var, строка 1282 · замок: под
- пишут: *ServiceWatch.kt*: watchForeground
- читают: *ServiceWatch.kt*: watchForeground

### `switchedPkg` — var, строка 1283 · замок: под
- пишут: *PhoenixVpn.kt*: connect; *ServiceFailover.kt*: failover; *ServiceSwitch.kt*: switchTo, switchToModeServer; *ServiceWatch.kt*: watchForeground
- читают: *ServiceWatch.kt*: watchForeground

### `awaySince` — var, строка 1284 · замок: оба
- пишут: *PhoenixVpn.kt*: connect; *ServiceWatch.kt*: watchForeground
- читают: *ServiceWatch.kt*: watchForeground
- под замком: connect, watchForeground; без замка: watchForeground

### `lastTone` — var, @Volatile, строка 1345 · замок: оба
- пишут: *PhoenixVpn.kt*: showForeground
- читают: *PhoenixVpn.kt*: startMonitors
- под замком: showForeground; без замка: showForeground

### `lastNotifTitle` — var, @Volatile, строка 1346 · замок: оба
- пишут: *PhoenixVpn.kt*: showForeground
- читают: *PhoenixVpn.kt*: startMonitors
- под замком: showForeground; без замка: showForeground

### `lastNotifText` — var, @Volatile, строка 1347 · замок: оба
- пишут: *PhoenixVpn.kt*: showForeground
- читают: *PhoenixVpn.kt*: startMonitors
- под замком: showForeground; без замка: showForeground

### Сводка по замку

- **под** (20): `mainLink`, `mainTitle`, `healthPort`, `healthAuth`, `ipv6Auto`, `connectedMode`, `foreignNote`, `modeSwitchedAt`, `failoverBackoffMs`, `autoSwitchTimes`, `appliedBypass`, `appliedDns`, `finderOk`, `hevActive`, `coreGen`, `mainChosenAt`, `appFit`, `homeLink`, `homeTitle`, `switchedPkg`
- **оба** (28): `tun`, `controller`, `healthDetail`, `activeRoutes`, `monitors`, `netCallback`, `screenReceiver`, `idleReceiver`, `wantRunning`, `failures`, `lastConnectedAt`, `outage`, `startPending`, `slow`, `lastRx`, `nextFailoverAt`, `pinBacking`, `manualPinLink`, `pinSetAt`, `hevCrashed`, `lastNetLabel`, `disturbedAt`, `statLast`, `outageAt`, `awaySince`, `lastTone`, `lastNotifTitle`, `lastNotifText`
- **без** (34): `scope`, `switching`, `directAhead`, `directAheadSince`, `directAheadEpoch`, `directAheadAt`, `lastPrewarmSlot`, `pendingLink`, `lastStartAt`, `shape`, `appHours`, `lastAppPrepSlot`, `lastTx`, `lastOkRecordAt`, `pinFailSince`, `lastDetectAt`, `lastSwitchAt`, `switchTargetsCache`, `settings`, `detectJob`, `provisional`, `hintDoubtAt`, `flight`, `lastBusySkipLogAt`, `diagCtx`, `flap`, `diagAt`, `diagRunning`, `autoVeto`, `diagLastKey`, `smartVerdictText`, `speedProbeFailedLogged`, `speedErr`, `routeFails`
- **—** (4): `opLock`, `storage`, `snapshotUid`, `ROUTE_QUIET_MS`

## 2. Мониторы из `startMonitors()`

**Их 9, а не восемь** (1, 1б, 2, 3, 5, 6, 7, 8, 4). Ниже — в порядке запуска в коде: монитор 4 запускается последним. После мониторов `startMonitors()` вызывает `registerNetwork()` и `registerScreen()`.

«Прямо» — в самом теле. «Через вызовы» — всё достижимое из тела, но без захода внутрь `failover`, `smartSwitch`, `detectMode`, `connect` (их поля — в таблице после мониторов).

### 1 → `launchHealthMonitor` (строки 758–792)
- прямо читает: `connectedMode`, `disturbedAt`, `failures`, `lastPrewarmSlot`, `outage`, `scope`, `settings`, `storage`
- прямо пишет/меняет: `lastPrewarmSlot`
- вызывает прямо: `checkHealthOnce`, `prepareApps`, `recordAppUse`
- через вызовы читает: `activeRoutes`, `appHours`, `appliedBypass`, `autoVeto`, `connectedMode`, `controller`, `coreGen`, `detectJob`, `diagAt`, `diagLastKey`, `diagRunning`, `directAhead`, `directAheadAt`, `directAheadEpoch`, `directAheadSince`, `failures`, `finderOk`, `flight`, `foreignNote`, `healthAuth`, `healthDetail`, `healthPort`, `hevActive`, `hevCrashed`, `hintDoubtAt`, `homeLink`, `ipv6Auto`, `lastAppPrepSlot`, `lastBusySkipLogAt`, `lastOkRecordAt`, `mainChosenAt`, `mainLink`, `mainTitle`, `manualPinLink`, `modeSwitchedAt`, `nextFailoverAt`, `opLock`, `outage`, `outageAt`, `pinBacking`, `pinFailSince`, `pinSetAt`, `provisional`, `scope`, `settings`, `statLast`, `storage`, `tun`, `wantRunning`
- через вызовы пишет/меняет: `activeRoutes`, `appHours`, `autoVeto`, `controller`, `coreGen`, `detectJob`, `diagAt`, `diagCtx`, `diagLastKey`, `diagRunning`, `directAhead`, `directAheadAt`, `directAheadEpoch`, `directAheadSince`, `disturbedAt`, `failures`, `finderOk`, `flight`, `healthAuth`, `healthDetail`, `healthPort`, `hevActive`, `hevCrashed`, `hintDoubtAt`, `lastAppPrepSlot`, `lastBusySkipLogAt`, `lastConnectedAt`, `lastNotifText`, `lastNotifTitle`, `lastOkRecordAt`, `lastTone`, `mainChosenAt`, `mainLink`, `manualPinLink`, `nextFailoverAt`, `outage`, `outageAt`, `pinBacking`, `pinFailSince`, `pinSetAt`, `smartVerdictText`, `statLast`
- `failover`: да, через checkHealthOnce → checkHealth → failover
- `smartSwitch`: нет
- `detectMode`: да, через checkHealthOnce → checkHealth → detectMode
- `opLock`: через checkHealthOnce → checkHealth; checkHealthOnce → checkHealth → failover

### 1б → `launchNotifyToneMonitor` (строки 795–805)
- прямо читает: `lastNotifText`, `lastNotifTitle`, `lastTone`, `scope`, `wantRunning`
- прямо пишет/меняет: —
- вызывает прямо: `showForeground`
- через вызовы читает: —
- через вызовы пишет/меняет: `lastNotifText`, `lastNotifTitle`, `lastTone`
- `failover`: нет
- `smartSwitch`: нет
- `detectMode`: нет
- `opLock`: нет

### 2 → `launchPlanMonitor` (строки 808–815)
- прямо читает: `scope`
- прямо пишет/меняет: `switchTargetsCache`
- вызывает прямо: `applyModeIfChanged`, `applyPlanIfChanged`
- через вызовы читает: `activeRoutes`, `connectedMode`, `controller`, `coreGen`, `finderOk`, `foreignNote`, `healthAuth`, `healthPort`, `hevCrashed`, `ipv6Auto`, `lastConnectedAt`, `mainLink`, `mainTitle`, `manualPinLink`, `opLock`, `outage`, `outageAt`, `pinBacking`, `pinSetAt`, `settings`, `slow`, `storage`, `tun`, `wantRunning`
- через вызовы пишет/меняет: `activeRoutes`, `connectedMode`, `controller`, `coreGen`, `disturbedAt`, `failures`, `finderOk`, `foreignNote`, `healthAuth`, `healthDetail`, `healthPort`, `hevActive`, `homeLink`, `lastConnectedAt`, `lastNotifText`, `lastNotifTitle`, `lastTone`, `mainChosenAt`, `mainLink`, `mainTitle`, `manualPinLink`, `modeSwitchedAt`, `outageAt`, `pinBacking`, `pinSetAt`, `slow`, `switchedPkg`
- `failover`: да, через applyModeIfChanged → failover
- `smartSwitch`: нет
- `detectMode`: нет
- `opLock`: через applyModeIfChanged; applyPlanIfChanged; applyModeIfChanged → failover

### 3 → `launchForegroundAppMonitor` (строки 818–832)
- прямо читает: `scope`, `storage`, `switchTargetsCache`
- прямо пишет/меняет: `switchTargetsCache`
- вызывает прямо: `hasSwitchTargets`, `watchForeground`
- через вызовы читает: `appliedBypass`, `awaySince`, `controller`, `coreGen`, `finderOk`, `foreignNote`, `healthAuth`, `healthPort`, `hevCrashed`, `homeLink`, `homeTitle`, `ipv6Auto`, `lastSwitchAt`, `mainLink`, `mainTitle`, `manualPinLink`, `opLock`, `pinBacking`, `pinSetAt`, `settings`, `storage`, `switchTargetsCache`, `switchedPkg`, `tun`, `wantRunning`
- через вызовы пишет/меняет: `activeRoutes`, `awaySince`, `controller`, `coreGen`, `disturbedAt`, `finderOk`, `healthAuth`, `healthDetail`, `healthPort`, `hevActive`, `homeLink`, `homeTitle`, `lastConnectedAt`, `lastNotifText`, `lastNotifTitle`, `lastSwitchAt`, `lastTone`, `mainChosenAt`, `mainLink`, `mainTitle`, `manualPinLink`, `pinBacking`, `pinSetAt`, `switchTargetsCache`, `switchedPkg`
- `failover`: нет
- `smartSwitch`: нет
- `detectMode`: нет
- `opLock`: через watchForeground

### 5 → `launchModeMonitor` (строки 835–858)
- прямо читает: `lastDetectAt`, `scope`, `settings`, `storage`
- прямо пишет/меняет: —
- вызывает прямо: `detectMode`
- через вызовы читает: —
- через вызовы пишет/меняет: —
- `failover`: нет
- `smartSwitch`: нет
- `detectMode`: **да**, прямо
- `opLock`: нет

### 6 → `launchFirstCheck` (строки 861–864)
- прямо читает: `scope`
- прямо пишет/меняет: —
- вызывает прямо: `checkHealthOnce`
- через вызовы читает: `activeRoutes`, `appliedBypass`, `autoVeto`, `connectedMode`, `controller`, `coreGen`, `detectJob`, `diagAt`, `diagLastKey`, `diagRunning`, `directAhead`, `directAheadAt`, `directAheadEpoch`, `directAheadSince`, `failures`, `finderOk`, `flight`, `foreignNote`, `healthAuth`, `healthDetail`, `healthPort`, `hevActive`, `hevCrashed`, `hintDoubtAt`, `homeLink`, `ipv6Auto`, `lastBusySkipLogAt`, `lastOkRecordAt`, `mainChosenAt`, `mainLink`, `mainTitle`, `manualPinLink`, `modeSwitchedAt`, `nextFailoverAt`, `opLock`, `outage`, `outageAt`, `pinBacking`, `pinFailSince`, `pinSetAt`, `provisional`, `scope`, `settings`, `statLast`, `storage`, `tun`, `wantRunning`
- через вызовы пишет/меняет: `activeRoutes`, `autoVeto`, `controller`, `coreGen`, `detectJob`, `diagAt`, `diagCtx`, `diagLastKey`, `diagRunning`, `directAhead`, `directAheadAt`, `directAheadEpoch`, `directAheadSince`, `disturbedAt`, `failures`, `finderOk`, `flight`, `healthAuth`, `healthDetail`, `healthPort`, `hevActive`, `hevCrashed`, `hintDoubtAt`, `lastBusySkipLogAt`, `lastConnectedAt`, `lastNotifText`, `lastNotifTitle`, `lastOkRecordAt`, `lastTone`, `mainChosenAt`, `mainLink`, `manualPinLink`, `nextFailoverAt`, `outage`, `outageAt`, `pinBacking`, `pinFailSince`, `pinSetAt`, `smartVerdictText`, `statLast`
- `failover`: да, через checkHealthOnce → checkHealth → failover
- `smartSwitch`: нет
- `detectMode`: да, через checkHealthOnce → checkHealth → detectMode
- `opLock`: через checkHealthOnce → checkHealth; checkHealthOnce → checkHealth → failover

### 7 → `launchIpv6Check` (строки 867–884)
- прямо читает: `ipv6Auto`, `mainLink`, `opLock`, `scope`, `settings`, `storage`, `wantRunning`
- прямо пишет/меняет: `ipv6Auto`
- вызывает прямо: `ipv6Verdict`, `reloadCore`
- через вызовы читает: `controller`, `coreGen`, `finderOk`, `healthAuth`, `healthPort`, `hevCrashed`, `ipv6Auto`, `settings`, `storage`, `tun`
- через вызовы пишет/меняет: `activeRoutes`, `controller`, `coreGen`, `disturbedAt`, `finderOk`, `healthAuth`, `healthPort`, `hevActive`, `mainChosenAt`, `mainLink`
- `failover`: нет
- `smartSwitch`: нет
- `detectMode`: нет
- `opLock`: **берёт прямо**; 

### 8 → `launchTargetRoutesMonitor` (строки 888–901)
- прямо читает: `scope`, `storage`
- прямо пишет/меняет: —
- вызывает прямо: `watchRoutes`
- через вызовы читает: `ROUTE_QUIET_MS`, `activeRoutes`, `disturbedAt`, `finderOk`, `homeLink`, `mainLink`, `routeFails`, `settings`, `storage`, `wantRunning`
- через вызовы пишет/меняет: `routeFails`
- `failover`: нет
- `smartSwitch`: нет
- `detectMode`: нет
- `opLock`: нет

### 4 → `launchSpeedMonitor` (строки 904–915)
- прямо читает: `scope`, `storage`
- прямо пишет/меняет: —
- вызывает прямо: `watchSpeed`
- через вызовы читает: `controller`, `coreGen`, `failures`, `finderOk`, `foreignNote`, `healthAuth`, `healthPort`, `hevCrashed`, `homeLink`, `ipv6Auto`, `lastRx`, `lastTx`, `mainLink`, `mainTitle`, `manualPinLink`, `opLock`, `outage`, `pinBacking`, `pinSetAt`, `settings`, `shape`, `slow`, `snapshotUid`, `speedErr`, `speedProbeFailedLogged`, `storage`, `tun`, `wantRunning`
- через вызовы пишет/меняет: `activeRoutes`, `controller`, `coreGen`, `disturbedAt`, `finderOk`, `healthAuth`, `healthDetail`, `healthPort`, `hevActive`, `lastConnectedAt`, `lastNotifText`, `lastNotifTitle`, `lastRx`, `lastTone`, `lastTx`, `mainChosenAt`, `mainLink`, `mainTitle`, `manualPinLink`, `pinBacking`, `pinSetAt`, `shape`, `slow`, `speedErr`, `speedProbeFailedLogged`
- `failover`: нет
- `smartSwitch`: нет
- `detectMode`: нет
- `opLock`: через watchSpeed → slowFailover

### Поля тяжёлых функций (всё достижимое из них)

- `failover` пишет/меняет: `activeRoutes`, `appFit`, `autoSwitchTimes`, `controller`, `coreGen`, `disturbedAt`, `failoverBackoffMs`, `failures`, `finderOk`, `healthAuth`, `healthDetail`, `healthPort`, `hevActive`, `homeLink`, `lastConnectedAt`, `lastNotifText`, `lastNotifTitle`, `lastTone`, `mainChosenAt`, `mainLink`, `mainTitle`, `manualPinLink`, `nextFailoverAt`, `outage`, `outageAt`, `pinBacking`, `pinSetAt`, `statLast`, `switchedPkg`
  - читает: `appFit`, `appliedBypass`, `autoSwitchTimes`, `connectedMode`, `controller`, `coreGen`, `diagCtx`, `failoverBackoffMs`, `finderOk`, `healthAuth`, `healthDetail`, `healthPort`, `hevCrashed`, `ipv6Auto`, `lastConnectedAt`, `mainLink`, `mainTitle`, `manualPinLink`, `opLock`, `outage`, `outageAt`, `pinBacking`, `pinSetAt`, `settings`, `smartVerdictText`, `statLast`, `storage`, `tun`, `wantRunning`
- `smartSwitch` пишет/меняет: `activeRoutes`, `appFit`, `autoSwitchTimes`, `controller`, `coreGen`, `diagCtx`, `disturbedAt`, `failoverBackoffMs`, `failures`, `finderOk`, `healthAuth`, `healthDetail`, `healthPort`, `hevActive`, `homeLink`, `lastConnectedAt`, `lastNotifText`, `lastNotifTitle`, `lastTone`, `mainChosenAt`, `mainLink`, `mainTitle`, `manualPinLink`, `nextFailoverAt`, `outage`, `outageAt`, `pinBacking`, `pinSetAt`, `smartVerdictText`, `statLast`, `switchedPkg`
  - читает: `appFit`, `appliedBypass`, `autoSwitchTimes`, `connectedMode`, `controller`, `coreGen`, `diagCtx`, `failoverBackoffMs`, `finderOk`, `healthAuth`, `healthDetail`, `healthPort`, `hevCrashed`, `ipv6Auto`, `lastConnectedAt`, `mainLink`, `mainTitle`, `manualPinLink`, `opLock`, `outage`, `outageAt`, `pinBacking`, `pinSetAt`, `settings`, `smartVerdictText`, `statLast`, `storage`, `tun`, `wantRunning`
- `detectMode` пишет/меняет: `failures`, `lastDetectAt`, `provisional`
  - читает: `lastDetectAt`, `provisional`, `settings`, `storage`, `wantRunning`

## 3. Все места, где берётся `opLock`

JNI/нативное: `XrayCore.*`, `Controller.start/stop`, `reloadCore`, `quickAlive`, `measureDelay`, а также `HevTunnel`. `scope.launch` внутри замка в список не входит: он выполняется уже вне замка.

### PhoenixVpn.kt:442 — `connect`
- вызывает внутри: `buildInterface`, `fail`, `logEnvironment`, `recordHist`, `setConnected`, `showForeground`, `startCore`, `startMonitors`, `stat`, `stopMonitors`, `teardown`
- **JNI/нативное под замком:**
  - `XrayCore.init` (прямо)
  - `controller.stop` (прямо)
  - `XrayCore.Controller` ← startCore
  - `c.registerProcessFinder` ← startCore
  - `c.stop` ← startCore
  - `c.start` ← startCore
  - `HevTunnel.stop` ← startCore
  - `HevTunnel.start` ← startCore
  - `controller.stop` ← teardown
  - `HevTunnel.stop` ← teardown

### PhoenixVpn.kt:872 — монитор 7 (IPv6), внутри `scope.launch` в `startMonitors` (после шага 2 — `ServiceMonitors.kt`, `launchIpv6Check`)
- вызывает внутри: `reloadCore`
- **JNI/нативное под замком:**
  - `reloadCore` (прямо)
  - `controller.stop` ← reloadCore
  - `XrayCore.Controller` ← reloadCore → startCore
  - `c.registerProcessFinder` ← reloadCore → startCore
  - `c.stop` ← reloadCore → startCore
  - `c.start` ← reloadCore → startCore
  - `HevTunnel.stop` ← reloadCore → startCore
  - `HevTunnel.start` ← reloadCore → startCore

### PhoenixVpn.kt:1122 — `onNetworkChanged`
- вызывает внутри: `reloadCore`
- **JNI/нативное под замком:**
  - `reloadCore` (прямо)
  - `controller.stop` ← reloadCore
  - `XrayCore.Controller` ← reloadCore → startCore
  - `c.registerProcessFinder` ← reloadCore → startCore
  - `c.stop` ← reloadCore → startCore
  - `c.start` ← reloadCore → startCore
  - `HevTunnel.stop` ← reloadCore → startCore
  - `HevTunnel.start` ← reloadCore → startCore

### PhoenixVpn.kt:1293 — `disconnect`
- вызывает внутри: `doDisconnect`
- **JNI/нативное под замком:**
  - `controller.stop` ← doDisconnect → teardown
  - `HevTunnel.stop` ← doDisconnect → teardown

### ServiceFailover.kt:18 — `failover`
- вызывает внутри: `appAwareOrder`, `closeOutage`, `energy`, `markServiceClosed`, `networkUsable`, `openOutage`, `quickAlive`, `recordHist`, `reloadCore`, `rememberGood`, `searchFor`, `setConnected`, `stat`, `statTick`, `switchModeInsteadOfServer`, `tunnelWorks`
- **JNI/нативное под замком:**
  - `reloadCore` (прямо)
  - `quickAlive` (прямо)
  - `XrayCore.measureDelay` ← quickAlive
  - `controller.stop` ← reloadCore
  - `XrayCore.measureDelay` ← searchFor
  - `XrayCore.Controller` ← reloadCore → startCore
  - `c.registerProcessFinder` ← reloadCore → startCore
  - `c.stop` ← reloadCore → startCore
  - `c.start` ← reloadCore → startCore
  - `HevTunnel.stop` ← reloadCore → startCore
  - `HevTunnel.start` ← reloadCore → startCore

### ServiceSwitch.kt:32 — `switchTo`
- вызывает внутри: `recordHist`, `reloadCore`, `setConnected`, `tunnelWorks`
- **JNI/нативное под замком:**
  - `reloadCore` (прямо)
  - `controller.stop` ← reloadCore
  - `XrayCore.Controller` ← reloadCore → startCore
  - `c.registerProcessFinder` ← reloadCore → startCore
  - `c.stop` ← reloadCore → startCore
  - `c.start` ← reloadCore → startCore
  - `HevTunnel.stop` ← reloadCore → startCore
  - `HevTunnel.start` ← reloadCore → startCore

### ServiceSwitch.kt:78 — `applyModeIfChanged`
- вызывает внутри: `switchToModeServer`
- **JNI/нативное под замком:**
  - `reloadCore` ← switchToModeServer
  - `controller.stop` ← switchToModeServer → reloadCore
  - `XrayCore.Controller` ← switchToModeServer → reloadCore → startCore
  - `c.registerProcessFinder` ← switchToModeServer → reloadCore → startCore
  - `c.stop` ← switchToModeServer → reloadCore → startCore
  - `c.start` ← switchToModeServer → reloadCore → startCore
  - `HevTunnel.stop` ← switchToModeServer → reloadCore → startCore
  - `HevTunnel.start` ← switchToModeServer → reloadCore → startCore

### ServiceHealth.kt:145 — `checkHealth`
- вызывает внутри: `reloadCore`
- **JNI/нативное под замком:**
  - `reloadCore` (прямо)
  - `controller.stop` ← reloadCore
  - `XrayCore.Controller` ← reloadCore → startCore
  - `c.registerProcessFinder` ← reloadCore → startCore
  - `c.stop` ← reloadCore → startCore
  - `c.start` ← reloadCore → startCore
  - `HevTunnel.stop` ← reloadCore → startCore
  - `HevTunnel.start` ← reloadCore → startCore

### ServiceSpeed.kt:185 — `slowFailover`
- вызывает внутри: `energySpeedBytes`, `recordHist`, `reloadCore`, `searchFor`, `setConnected`, `tunnelWorks`
- **JNI/нативное под замком:**
  - `reloadCore` (прямо)
  - `controller.stop` ← reloadCore
  - `XrayCore.measureDelay` ← searchFor
  - `XrayCore.Controller` ← reloadCore → startCore
  - `c.registerProcessFinder` ← reloadCore → startCore
  - `c.stop` ← reloadCore → startCore
  - `c.start` ← reloadCore → startCore
  - `HevTunnel.stop` ← reloadCore → startCore
  - `HevTunnel.start` ← reloadCore → startCore

### ServiceWatch.kt:154 — `applyPlanIfChanged`
- вызывает внутри: `currentRoutes`, `reloadCore`
- **JNI/нативное под замком:**
  - `reloadCore` (прямо)
  - `controller.stop` ← reloadCore
  - `XrayCore.Controller` ← reloadCore → startCore
  - `c.registerProcessFinder` ← reloadCore → startCore
  - `c.stop` ← reloadCore → startCore
  - `c.start` ← reloadCore → startCore
  - `HevTunnel.stop` ← reloadCore → startCore
  - `HevTunnel.start` ← reloadCore → startCore

### ServiceWatch.kt:188 — `watchForeground`
- вызывает внутри: `recordHist`, `reloadCore`, `setConnected`, `tunnelWorks`
- **JNI/нативное под замком:**
  - `reloadCore` (прямо)
  - `controller.stop` ← reloadCore
  - `XrayCore.Controller` ← reloadCore → startCore
  - `c.registerProcessFinder` ← reloadCore → startCore
  - `c.stop` ← reloadCore → startCore
  - `c.start` ← reloadCore → startCore
  - `HevTunnel.stop` ← reloadCore → startCore
  - `HevTunnel.start` ← reloadCore → startCore

### ServiceWatch.kt:244 — `watchForeground`
- вызывает внутри: `reloadCore`, `setConnected`
- **JNI/нативное под замком:**
  - `reloadCore` (прямо)
  - `controller.stop` ← reloadCore
  - `XrayCore.Controller` ← reloadCore → startCore
  - `c.registerProcessFinder` ← reloadCore → startCore
  - `c.stop` ← reloadCore → startCore
  - `c.start` ← reloadCore → startCore
  - `HevTunnel.stop` ← reloadCore → startCore
  - `HevTunnel.start` ← reloadCore → startCore

Без захвата, только проверка `opLock.isLocked`: `ServiceHealth.kt` — `checkHealth` (два места).

### Заметки к разделу 3

- `connect`, `switchTo`, `failover`, `slowFailover`, `applyPlanIfChanged` берут замок всем телом.
- `disconnect`: `wantRunning = false`, `vpnWanted = false` и `stopMonitors()` выполняются **до** захвата замка.
- `onNetworkChanged`: `healthy()` вызывается до замка; под замком — `NetReload.needed` и `reloadCore`.
- `onDestroy` вызывает `teardown()` без замка.
- `opLock` не реентерабельный (`Mutex`): при переносе нельзя добавлять захват внутрь функций, уже вызываемых под ним.

## 4. Куда переносить функции

### Остаётся в `PhoenixVpn.kt` (по заданию)

Класс с полями (все 86, включая объявленные между переносимыми функциями: строки 1004–1032, 1183, 1208–1286, 1345–1347), `onStartCommand`, `connect`, `startCore`, `reloadCore`, `teardown`, `onDestroy`, `companion`.

### Шаг 2 → `ServiceMonitors.kt`

| Что | Строки сейчас |
|---|---|
| `startMonitors` (внутри — 9 `launch*`, порядок: 1, 1б, 2, 3, 5, 6, 7, 8, 4; затем `registerNetwork`, `registerScreen`) | 752–920 |
| `stopMonitors` | 922–941 |

### Шаг 3 → `ServiceNetwork.kt`

| Что | Строки сейчас |
|---|---|
| `registerNetwork` | 943–977 |
| `registerScreen` | 979–1002 |
| `annulProvisional` | 1020–1030 |
| `doubtHint` | 1034–1042 |
| `applyModeHint` | 1044–1064 |
| `onNetworkChanged` | 1066–1138 |
| `detectMode` | 1140–1173 |
| `tunnelWorks` | 1175–1181 |
| `quickNetState` | 1249–1265 |

### Шаг 4

| Что | Файл |
|---|---|
| `VpnPhase`, `isNoLinkNote`, `VpnStatus`, `VpnState` | `VpnState.kt` |
| `Pick` (в задании не назван), `QuickConnect` | `QuickConnect.kt` |
| `SearchSink` | `SearchSink.kt` |
| `statTick`, `stat`, `energySpeedBytes`, `energy`, `openOutage`, `closeOutage` | `ServiceStats.kt` |

`VpnSub` переносить не нужно: он уже не в `PhoenixVpn.kt`, а в `NotifyTone.kt`.

### Планом не названы (по плану остаются)

`pinned`, `onCreate` (override), `appRules`, `applyBypassNow`, `logEnvironment`, `fail`, `setConnected`, `uidOf`, `freePort`, `currentRoutes`, `findUid`, `installedPackagesForBypass`, `buildInterface`, `disconnect`, `doDisconnect`, `onRevoke` (override), `stopForegroundCompat`, `showForeground`.

### Что в плане не сходится

1. **~700 строк по плану не получится.** Шаги 2–4 уносят примерно 640 строк, останется около 970–1000 (оценка по диапазонам). Можно (решает Опус) добавить:
   - `ServiceNotify.kt`: `stopForegroundCompat`, `showForeground` — около 65 строк;
   - `ServiceTunnel.kt`: `appRules`, `applyBypassNow`, `logEnvironment`, `uidOf`, `freePort`, `currentRoutes`, `findUid`, `installedPackagesForBypass`, `buildInterface` — около 150 строк.

   С обоими останется около 780. Ниже без разрезания `onStartCommand` (160 строк) или переноса того, что задание велит оставить, выйти трудно.
2. **Мониторов девять, а не восемь** — имён `launch*` в задании тоже девять, переносу это не мешает.

### Что учесть при переносе

- Константы `companion` без префикса в расширении не видны: писать `PhoenixVpnService.X` (или импорт). Это `DETECT_PERIOD_MS`, `FOREGROUND_PERIOD_MS`, `IDLE_PERIOD_MS`, `ROUTE_WATCH_FIRST_MS`, `ROUTE_WATCH_PERIOD_MS`, `SPEED_PERIOD_MS` (шаг 2); `TARGETS_AFTER_REBUILD_SEC`, `DETECT_GAP_MS`, `WHITELIST_CONFIRM_MS` (шаг 3).
- `this@PhoenixVpnService` внутри расширения станет меткой с именем функции (`this@registerNetwork` и т. п.); внутри `scope.launch` голый `this` — это корутина, не служба.
- Переносимые функции без модификатора или `internal` — писать `internal fun PhoenixVpnService.…`; `private`-членов класса, которые пришлось бы открывать, не найдено.
- Аннотации и KDoc переносить вместе с функцией. Часть KDoc стоит не над своей функцией (строки 1010–1019, над `quickNetState`, над `flap`) — при переносе «без изменений» это легко перепутать.
- `ARCHITECTURE.md`: после шагов 2–4 дописать новые файлы.
