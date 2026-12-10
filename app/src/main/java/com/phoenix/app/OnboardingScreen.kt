package com.phoenix.app

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.clickable
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Что на этом телефоне уже выдано и что к нему относится; считается при каждом возврате из системных окон. */
fun onboardingEnv(context: Context): Onboarding.Env {
    val bg = Background.status(context)
    val vpnOk = try { VpnService.prepare(context) == null } catch (_: Throwable) { false }
    val notifOk = if (Build.VERSION.SDK_INT >= 33) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else {
        androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val vendor = try { Background.vendor() } catch (_: Throwable) { OemGuide.Vendor.OTHER }
    val hasServers = Mode.entries.any { try { Storage(context, it).latestEnriched() != null } catch (_: Throwable) { false } }
    return Onboarding.Env(
        vpnGranted = vpnOk,
        notificationsRelevant = Build.VERSION.SDK_INT >= 33,
        notificationsGranted = notifOk,
        batteryOk = bg.ignoringBatteryOptimization,
        exactRelevant = Build.VERSION.SDK_INT >= 31,
        exactOk = bg.exactAlarmAllowed,
        autostartRelevant = vendor == OemGuide.Vendor.XIAOMI || vendor == OemGuide.Vendor.HUAWEI || vendor == OemGuide.Vendor.OPPO || vendor == OemGuide.Vendor.VIVO,
        autostartConfirmed = AppSettings(context).autostartConfirmed,
        hasServers = hasServers,
        usageGranted = try { ForegroundWatcher.hasAccess(context) } catch (_: Throwable) { true },
        lite = LiteProfile.ON,
        channelChosen = AppSettings(context).updateChannel != null,
        inProgress = AppSettings(context).onboardStartedAt > 0L && AppSettings(context).onboardingSeen == 0,
    )
}

/** Что показывать на карточках «Первые серверы» и итоговой: живых / проверено у текущего режима и число рабочих серверов по каждой цели. */
/** Короткая причина неудачи сбора на языке интерфейса. */
fun failureText(reason: String): String = when (reason) {
    "нет сети" -> tr("нет сети")
    "список источников не открылся" -> tr("список источников не открылся")
    else -> reason
}

data class FirstRunStats(val checked: Int = 0, val alive: Int = 0, val perTarget: List<Pair<String, Int>> = emptyList())

fun firstRunStats(context: Context): FirstRunStats = try {
    val st = Storage(context)
    val checks = CheckStore(st.checksFile).load()
    val targets = TargetStore(st.targetsFile).load().filter { it.kind == TargetKind.APP }
    val per = OnboardTargets.ALL.mapNotNull { ch ->
        val mine = targets.filter { t -> ch.apps.any { it.first == t.value } }
        if (mine.isEmpty()) null else ch.title to mine.maxOf { it.realServers.size }
    }
    FirstRunStats(checks.size, checks.count { !it.value.dead }, per)
} catch (_: Throwable) { FirstRunStats() }

/**
 * Первый запуск: по одному вопросу на экран. Под каждым — что будет, если пропустить. После возврата из системного окна
 * всегда есть «Продолжить» (на Xiaomi окно может вернуть без результата). Статистику использования и спецвозможности здесь не просим.
 */
@Composable
fun OnboardingScreen(steps: List<Onboarding.Step>, vm: MainViewModel, onDone: () -> Unit, onOpenTargets: () -> Unit = {}, onOpenTips: () -> Unit = {}, withFinal: Boolean = OnboardResult.showFinal(steps)) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var index by rememberSaveable { mutableStateOf(0) }
    var tick by remember { mutableStateOf(0) }
    var acted by remember { mutableStateOf(setOf<Onboarding.Step>()) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { tick++ }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val running by RunState.running.collectAsState()
    val message by RunState.message.collectAsState()
    LaunchedEffect(running) { tick++ }
    val env = remember(tick) { onboardingEnv(context) }
    // шаг 38, п. 1: сбор начинается с первой карточки, в фоне; проверка серверов идёт сразу за скачиванием
    LaunchedEffect(Unit) {
        if (steps.firstOrNull() == Onboarding.Step.WELCOME && AppSettings(context).onboardingSeen == 0 && AppSettings(context).onboardStartedAt == 0L) Scheduler.startFirstRun(context)
    }
    val fetched by RunState.fetched.collectAsState()
    val failure by RunState.failure.collectAsState()
    val recheckRunning by RecheckState.running.collectAsState()
    var stats by remember { mutableStateOf(FirstRunStats()) }
    var picked by remember { mutableStateOf(setOf<String>()) }
    var finalShown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) { stats = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { firstRunStats(context) }; kotlinx.coroutines.delay(2000) }
    }

    fun finish() {
        AppSettings(context).onboardingSeen = Onboarding.VERSION
        onDone()
    }
    if (steps.isEmpty()) {
        LaunchedEffect(Unit) { finish() }
        return
    }
    val i = index.coerceIn(0, steps.lastIndex)
    val step = steps[i]
    val last = i == steps.lastIndex
    val satisfied = Onboarding.satisfied(step, env)
    val done = step == Onboarding.Step.WELCOME || step == Onboarding.Step.TIPS || step == Onboarding.Step.TARGETS || satisfied || step in acted || step == Onboarding.Step.SERVERS

    /** Отмеченные цели сразу попадают в настройки целей, и проверка серверов для них стартует (в Lite целей нет). */
    fun applyTargets() {
        if (LiteProfile.ON || picked.isEmpty()) return
        OnboardTargets.ALL.filter { it.id in picked }.forEach { ch -> ch.apps.forEach { (pkg, label) -> vm.addTargetApp(pkg, label, "") } }
        try { Storage(context).log("ONBOARD: цели выбраны — ${picked.joinToString()}; проверка серверов для них запущена") } catch (_: Throwable) { }
        TargetsWorker.enqueue(context)
    }

    fun next() {
        if (step == Onboarding.Step.AUTOSTART && step in acted) AppSettings(context).autostartConfirmed = true
        if (step == Onboarding.Step.TARGETS) applyTargets()
        if (last) { if (withFinal && !finalShown) finalShown = true else finish() } else index = i + 1
    }
    fun act() {
        acted = acted + step
        when (step) {
            Onboarding.Step.VPN -> VpnService.prepare(context)?.let { consent.launch(it) }
            Onboarding.Step.NOTIFICATIONS ->
                if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS) else Background.openNotificationSettings(context)
            Onboarding.Step.BACKGROUND -> Background.requestIgnoreBatteryOptimization(context)
            Onboarding.Step.ALARMS -> Background.requestExactAlarm(context)
            Onboarding.Step.AUTOSTART -> Background.openAutostart(context)
            Onboarding.Step.USAGE -> ForegroundWatcher.openAccessSettings(context)
            Onboarding.Step.SERVERS -> { RunState.failure.value = ""; vm.runNow() } // «Повторить»
            Onboarding.Step.WELCOME, Onboarding.Step.TIPS, Onboarding.Step.CHANNEL, Onboarding.Step.TARGETS -> {}
        }
    }

    val title = when (step) {
        Onboarding.Step.WELCOME -> "Phoenix"
        Onboarding.Step.VPN -> tr("Разрешение VPN")
        Onboarding.Step.NOTIFICATIONS -> tr("Уведомления")
        Onboarding.Step.BACKGROUND -> tr("Работа в фоне")
        Onboarding.Step.ALARMS -> tr("Точные будильники")
        Onboarding.Step.AUTOSTART -> tr("Автозапуск")
        Onboarding.Step.USAGE -> tr("Данные об использовании")
        Onboarding.Step.SERVERS -> tr("Первые серверы")
        Onboarding.Step.TARGETS -> tr("Что открывать через Phoenix?")
        Onboarding.Step.CHANNEL -> tr("Какую версию получать?")
        Onboarding.Step.TIPS -> tr("Напоследок")
    }
    val body = when (step) {
        Onboarding.Step.WELCOME -> tr("Phoenix — полностью автономное приложение. Оно само:") + "\n\n" + listOf(
            tr("Находит рабочий сервер"),
            tr("Проверяет, открываются ли нужные сервисы"),
            tr("Подбирает свой сервер для каждого приложения"),
            tr("Открывает российские сайты напрямую"),
        ).joinToString("\n") { "•  $it" } + "\n\n" + tr("Чтобы всё это работало, приложению нужно быть включённым 24/7. Сейчас за минуту дадим нужные разрешения.")
        Onboarding.Step.VPN -> tr("Без этого Android не даст включить защиту.")
        Onboarding.Step.NOTIFICATIONS -> tr("Видно, что VPN работает, и его можно выключить из шторки.")
        Onboarding.Step.BACKGROUND -> tr("Иначе телефон выключит VPN и ночной сбор.")
        Onboarding.Step.ALARMS -> tr("Сбор в выбранное время, а не когда удобно системе.")
        Onboarding.Step.AUTOSTART -> tr("Разрешите автозапуск для Phoenix в настройках телефона и вернитесь сюда.")
        Onboarding.Step.USAGE -> tr("Нужен, чтобы Phoenix видел, какое приложение открыто, и включал для него свой сервер. Найдите Phoenix в списке и разрешите доступ.")
        Onboarding.Step.SERVERS -> tr("Собираем список серверов в фоне — можно идти дальше, это займёт несколько минут.")
        Onboarding.Step.TARGETS -> if (LiteProfile.ON) tr("В облегчённой версии отдельные серверы для приложений не подбираются: все приложения идут через один сервер.") else tr("Отметьте, что открываете чаще всего: Phoenix сразу начнёт подбирать для этого лучшие серверы.")
        Onboarding.Step.CHANNEL -> ""
        Onboarding.Step.TIPS -> tr("Свой сервер для приложений: привяжите отдельный сервер к Telegram, ChatGPT и другим сервисам — они начнут работать намного быстрее.") + "\n\n" + tr("Фишки: плитки в шторке, виджет, ярлыки и многое другое, о чём в настройках не узнать. Они в «Ещё», вкладка «Фишки».") + "\n\n" + tr("И обязательно пройдитесь по настройкам: их много, и именно они подстроят Phoenix под вас.")
    }
    val ifSkipped = when (step) {
        Onboarding.Step.WELCOME -> ""
        Onboarding.Step.VPN -> tr("Если пропустить: системное окно появится при первом нажатии на круг.")
        Onboarding.Step.NOTIFICATIONS -> tr("Если пропустить: состояния VPN в шторке не будет.")
        Onboarding.Step.BACKGROUND -> tr("Если пропустить: возможны обрывы в фоне.")
        Onboarding.Step.ALARMS -> tr("Если пропустить: время сбора сдвигается.")
        Onboarding.Step.AUTOSTART -> tr("Если пропустить: VPN может пропадать после очистки памяти.")
        Onboarding.Step.USAGE -> tr("Если пропустить: отдельные серверы под приложения не будут включаться при их открытии.")
        Onboarding.Step.SERVERS -> tr("Если пропустить: сбор всё равно идёт в фоне.")
        Onboarding.Step.TARGETS -> tr("Если пропустить: приложения и сайты можно добавить позже в «Ещё → Приложения и сайты».")
        Onboarding.Step.CHANNEL -> ""
        Onboarding.Step.TIPS -> ""
    }
    val icon = when (step) {
        Onboarding.Step.WELCOME -> Icons.Filled.Home
        Onboarding.Step.VPN -> Icons.Filled.Lock
        Onboarding.Step.NOTIFICATIONS -> Icons.Filled.Notifications
        Onboarding.Step.BACKGROUND -> Icons.Filled.Settings
        Onboarding.Step.ALARMS -> Icons.Filled.Refresh
        Onboarding.Step.AUTOSTART -> Icons.Filled.Warning
        Onboarding.Step.USAGE -> Icons.Filled.Check
        Onboarding.Step.SERVERS -> Icons.Filled.Search
        Onboarding.Step.TARGETS -> Icons.Filled.Check
        Onboarding.Step.CHANNEL -> Icons.Filled.Info
        Onboarding.Step.TIPS -> Icons.Filled.Build
    }
    val actionLabel = when (step) {
        Onboarding.Step.AUTOSTART, Onboarding.Step.USAGE -> tr("Открыть настройки")
        Onboarding.Step.SERVERS -> tr("Повторить")
        else -> tr("Разрешить")
    }
    val scheme = MaterialTheme.colorScheme
    val serversCard = OnboardCollect.card(running, failure, stats.alive, env.hasServers || stats.alive > 0)
    val finalState = OnboardResult.finalState(stats.alive, running || recheckRunning, failure.isNotBlank())
    // итог: как только появился первый живой сервер, а право VPN выдано — подключаемся сразу
    var autoConnected by rememberSaveable { mutableStateOf(false) }
    fun connectNow() {
        if (!XrayCore.available) { UiMessages.post(XrayCore.problem); return }
        if (VpnService.prepare(context) == null) PhoenixVpnService.start(context) else VpnService.prepare(context)?.let { consent.launch(it) }
    }
    LaunchedEffect(finalShown, stats.alive) {
        if (finalShown && stats.alive > 0 && !autoConnected && VpnState.status.value.phase != VpnPhase.CONNECTED) {
            autoConnected = true
            if (VpnService.prepare(context) == null) PhoenixVpnService.start(context)
        }
    }
    if (finalShown) {
        Surface(Modifier.fillMaxSize(), color = scheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp)) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Box(Modifier.size(96.dp).clip(CircleShape).background(scheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                        Icon(if (finalState == OnboardResult.FinalState.READY) Icons.Filled.Check else Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(44.dp), tint = scheme.primary)
                    }
                    Spacer(Modifier.height(24.dp))
                    when (finalState) {
                        OnboardResult.FinalState.READY -> {
                            Text(tr("Найдено живых серверов: {}", stats.alive), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                            if (stats.perTarget.isNotEmpty()) {
                                Spacer(Modifier.height(12.dp))
                                Text(OnboardResult.perTarget(stats.perTarget), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
                            }
                        }
                        OnboardResult.FinalState.SEARCHING -> {
                            Text(tr("Ищу дальше…"), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(12.dp))
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(tr("скачано {} источников · проверено {} · живых {}", fetched, stats.checked, stats.alive), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                            Text(tr("Подключусь, как только найду первый рабочий сервер."), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                        }
                        OnboardResult.FinalState.FAILED -> {
                            Text(tr("Не удалось собрать серверы"), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                            Text(failureText(failure), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
                if (finalState == OnboardResult.FinalState.FAILED) {
                    FilledTonalButton(onClick = { RunState.failure.value = ""; vm.runNow() }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(tr("Повторить")) }
                    Spacer(Modifier.height(8.dp))
                }
                if (finalState == OnboardResult.FinalState.READY) {
                    Button(onClick = { connectNow(); finish() }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(tr("Подключиться")) }
                    Spacer(Modifier.height(8.dp))
                }
                TextButton(onClick = { finish() }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(if (finalState == OnboardResult.FinalState.READY) tr("Готово") else tr("Закрыть")) }
            }
        }
        return
    }

    Surface(Modifier.fillMaxSize(), color = scheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(tr("{} из {}", i + 1, steps.size), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                TextButton(onClick = { finish() }) { Text(tr("Пропустить всё")) }
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Box(Modifier.size(96.dp).clip(CircleShape).background(scheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(44.dp), tint = scheme.primary)
                }
                Spacer(Modifier.height(24.dp))
                Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                if (step == Onboarding.Step.CHANNEL) {
                    ChannelCards(AppSettings(context).updateChannel.takeIf { tick >= 0 }) { c ->
                        AppSettings(context).updateChannel = c
                        try { Storage(context).log("UPDATE: " + UpdateChecker.channelLog(c)) } catch (_: Throwable) { }
                        tick++
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(tr("Выбор начнёт действовать со следующего обновления. Изменить можно в «Ещё → Обновления»."), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
                if (body.isNotEmpty()) Text(body, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant, textAlign = if (step == Onboarding.Step.WELCOME || step == Onboarding.Step.TIPS) TextAlign.Start else TextAlign.Center)
                if (satisfied && step != Onboarding.Step.WELCOME && step != Onboarding.Step.CHANNEL) {
                    Spacer(Modifier.height(12.dp))
                    Text(tr("Уже готово"), style = MaterialTheme.typography.titleMedium, color = PhoenixTheme.ok(appDark()))
                }
                if (step == Onboarding.Step.SERVERS) {
                    Spacer(Modifier.height(16.dp))
                    if (serversCard == OnboardCollect.Card.RETRY) {
                        Text(tr("Не удалось собрать серверы") + ": " + failureText(failure), style = MaterialTheme.typography.bodyMedium, color = scheme.error, textAlign = TextAlign.Center)
                    } else {
                        if (serversCard == OnboardCollect.Card.PROGRESS || recheckRunning) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(tr("скачано {} источников · проверено {} · живых {}", fetched, stats.checked, stats.alive), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                        if (running && message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                if (step == Onboarding.Step.TARGETS) {
                    Spacer(Modifier.height(16.dp))
                    OnboardTargets.visible(LiteProfile.ON).forEach { ch ->
                        Row(Modifier.fillMaxWidth().clickable { picked = if (ch.id in picked) picked - ch.id else picked + ch.id }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = ch.id in picked, onCheckedChange = { picked = if (it) picked + ch.id else picked - ch.id })
                            Text(ch.title, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
            if (!done && ifSkipped.isNotEmpty()) Text(ifSkipped, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp))
            if (step == Onboarding.Step.TIPS) {
                FilledTonalButton(onClick = { onOpenTargets() }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(tr("Настроить свой сервер")) }
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(onClick = { onOpenTips() }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(tr("Открыть «Фишки»")) }
                Spacer(Modifier.height(8.dp))
            }
            val showAction = if (step == Onboarding.Step.SERVERS) serversCard == OnboardCollect.Card.RETRY
                else step != Onboarding.Step.WELCOME && step != Onboarding.Step.TIPS && step != Onboarding.Step.CHANNEL && step != Onboarding.Step.TARGETS && !satisfied
            if (showAction) {
                FilledTonalButton(onClick = { act() }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(actionLabel) }
                Spacer(Modifier.height(8.dp))
            }
            if (done) {
                Button(onClick = { next() }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                    Text(if (step == Onboarding.Step.WELCOME) tr("Настроим") else if (last) tr("Готово") else tr("Продолжить"))
                }
            } else if (step != Onboarding.Step.CHANNEL) {
                TextButton(onClick = { next() }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(tr("Пропустить")) }
            }
        }
    }
}
