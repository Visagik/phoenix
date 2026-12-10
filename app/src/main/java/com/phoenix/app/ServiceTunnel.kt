package com.phoenix.app

import android.content.pm.PackageManager
import android.net.ConnectivityManager
import java.net.InetSocketAddress
import java.net.ServerSocket
import android.os.Build
import android.os.ParcelFileDescriptor

// Туннель и обход (шаг 4б этапа 1 версии 3.9.69: перенос из PhoenixVpn.kt без изменения поведения).

/**
 * Правила приложений для туннеля: (true, разрешённые) в режиме «только выбранные», иначе (false, обход).
 * Если выбранных установленных приложений нет, режим не применяется: пустой список разрешённых Android понял бы как «все».
 */
internal fun PhoenixVpnService.appRules(installed: Collection<String>): Pair<Boolean, Set<String>> {
    if (settings.appsMode == AppsMode.ONLY_SELECTED) {
        val targetPkgs = try {
            TargetStore(storage.targetsFile).load().filter { it.kind == TargetKind.APP }.map { it.value }.toSet()
        } catch (_: Throwable) { emptySet() }
        val allowed = AppsMode.allowed(AppsMode.decode(settings.onlyApps), targetPkgs, installed, packageName)
        if (allowed.isNotEmpty()) return true to allowed
        storage.log("VPN: режим «только выбранные» без установленных приложений — работаю в режиме «все, кроме списка»")
    }
    return false to BypassStore(storage.base, storage.mode, NetInfo.label(this)).effective(installed)
}

internal suspend fun PhoenixVpnService.applyBypassNow() {
    val want = appRules(installedPackagesForBypass()).let { (only, set) -> if (only) set.map { "+$it" }.toSet() else set }
    val dnsNow = DnsProvider.fromId(settings.dnsProvider).name
    if (want == appliedBypass && dnsNow == appliedDns) {
        storage.log("BYPASS: список обхода не изменился (${want.size}) — туннель не трогаю")
        return
    }
    if (dnsNow != appliedDns) storage.log("DNS: сменился на ${DnsProvider.fromId(dnsNow).title} — пересоздаю туннель, сервер прежний [$mainTitle]")
    val added = (want - appliedBypass).size
    val removed = (appliedBypass - want).size
    storage.log("BYPASS: список обхода изменился (добавлено $added, убрано $removed) — пересоздаю туннель с новым списком, сервер прежний [$mainTitle]")
    val link = mainLink
    val title = mainTitle
    if (!wantRunning || link.isBlank()) return
    connect(link, title)
}

/** Одна строка с условиями, в которых работает туннель: без неё по журналу не понять, почему на разных телефонах по-разному. */
internal fun PhoenixVpnService.logEnvironment() {
    try {
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        val fw = try { Background.firmware().text() } catch (_: Throwable) { "прошивка неизвестна" }
        storage.log(
            "ENV: Phoenix $version · сборка ${if (BuildConfig.DEBUG) "debug" else "release"} · $fw · сеть ${NetInfo.label(this)} · автопереподключение ${if (settings.autoReconnect) "вкл" else "выкл"}, " +
                "смена при низкой скорости ${if (settings.slowSwitch) "вкл (порог ${"%.1f".format(java.util.Locale.US, settings.slowMinMbps)} Мбит/с)" else "выкл"}, " +
                "политика целей «${settings.globalPolicy.title}», автоопределение режима ${if (settings.autoMode) "вкл" else "выкл"}" +
                BgLimits.envText(BgLimitsProbe.read(this, if (Build.VERSION.SDK_INT >= 29) (if (isAlwaysOn) 1 else 0) else -1).also { BgLimitsProbe.remember(it) })
        )
    } catch (_: Throwable) {
    }
}

internal fun PhoenixVpnService.uidOf(pkg: String): String? = try {
    // getPackageUid — с API 24; раньше тот же uid даёт getApplicationInfo
    (if (Build.VERSION.SDK_INT >= 24) packageManager.getPackageUid(pkg, 0) else packageManager.getApplicationInfo(pkg, 0).uid).toString()
} catch (_: Exception) {
    null
}

internal fun PhoenixVpnService.freePort(): Int = try {
    ServerSocket(0).use { it.localPort }
} catch (_: Exception) {
    0
}

internal fun PhoenixVpnService.currentRoutes(link: String): List<AppRoute> {
    TargetSyncIO.merge(this) // список целей общий для режимов (после смены режима не терять цели)
    // цели «мимо VPN», которым напрямую в нынешней сети не открывается, идут общим путём (см. DirectLearn.blockedTargets)
    val directBlocked = try {
        val net = NetInfo.label(this)
        if (net.isEmpty()) emptySet() else DirectLearn.blockedTargets(DirectLearn.load(BypassStore(storage.base, storage.mode, net).learnFile), net)
    } catch (_: Throwable) { emptySet() }
    return PlanBuilder.routes(
        link, TargetStore(storage.targetsFile).load(), settings.globalPolicy,
        finderOk = finderOk, usageOk = ForegroundWatcher.hasAccess(this), uidOf = ::uidOf, directBlocked = directBlocked,
    )
}

internal fun PhoenixVpnService.findUid(protocol: String, srcIp: String, srcPort: Long, dstIp: String, dstPort: Long): Long {
    val cm = getSystemService(ConnectivityManager::class.java)
    val proto = if (protocol.equals("udp", true)) 17 else 6
    if (Build.VERSION.SDK_INT < 29) return -1L // getConnectionOwnerUid есть с Android 10: приложение неизвестно
    return try {
        cm.getConnectionOwnerUid(proto, InetSocketAddress(srcIp, srcPort.toInt()), InetSocketAddress(dstIp, dstPort.toInt())).toLong()
    } catch (_: Throwable) {
        -1L
    }
}

internal fun PhoenixVpnService.installedPackagesForBypass(): List<String> = try {
    packageManager.getInstalledApplications(0).map { it.packageName }
} catch (_: Throwable) {
    emptyList()
}

internal fun PhoenixVpnService.buildInterface(): ParcelFileDescriptor {
    // непроверенный вовремя DNS не оставляем: если проба просрочена (приложение закрыли, пока шёл отсчёт), возвращаем прежний
    if (settings.settleDnsTrial(System.currentTimeMillis())) storage.log("DNS: проба не подтверждена — возвращён ${DnsProvider.fromId(settings.dnsProvider).title}")
    val dns = DnsProvider.fromId(settings.dnsProvider)
    appliedDns = dns.name
    val builder = this.Builder()
        .setSession("Phoenix")
        .setMtu(PhoenixVpnService.MTU)
        .addAddress(PhoenixVpnService.TUN_ADDRESS, 30)
        .addRoute("0.0.0.0", 0)
    dns.tun.forEach { builder.addDnsServer(it) }
    if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)

    // IPv6: если его не заводить в туннель, трафик по IPv6 пойдёт мимо VPN (утечка).
    if (settings.ipv6Mode != Ipv6Mode.OFF) {
        builder.addAddress(PhoenixVpnService.TUN_ADDRESS_V6, 126).addRoute("::", 0)
    }

    val installed = try {
        packageManager.getInstalledApplications(0).map { it.packageName }
    } catch (_: Throwable) {
        emptyList()
    }
    val (onlySelected, appSet) = appRules(installed)
    if (onlySelected) {
        // «только выбранные»: через туннель идут перечисленные приложения; Phoenix в список не входит, поэтому остаётся мимо туннеля
        appliedBypass = appSet.map { "+$it" }.toSet()
        var added = 0
        for (pkg in appSet) {
            try {
                builder.addAllowedApplication(pkg)
                added++
            } catch (_: PackageManager.NameNotFoundException) {
            }
        }
        // ни одно не добавилось: Phoenix остался бы внутри собственного туннеля, поэтому выводим его из туннеля явно
        if (added == 0) try { builder.addDisallowedApplication(packageName) } catch (_: PackageManager.NameNotFoundException) { }
        storage.log("VPN: через туннель только выбранные приложения ($added)")
    } else {
        // Само приложение всегда мимо VPN: иначе соединения ядра к серверу пошли бы в собственный туннель.
        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: PackageManager.NameNotFoundException) {
        }
        val store = BypassStore(storage.base, storage.mode, NetInfo.label(this))
        val bypass = store.effective(installed)
        appliedBypass = bypass
        val found = store.discovered(installed)
        if (found.isNotEmpty()) storage.log("BYPASS: найдено российских приложений вне набора: ${found.size} (${found.take(8).joinToString()}${if (found.size > 8) "…" else ""}) — добавлены в обход")
        var skipped = 0
        for (pkg in bypass) {
            try {
                builder.addDisallowedApplication(pkg)
            } catch (_: PackageManager.NameNotFoundException) {
                skipped++ // приложения нет на телефоне — это нормально
            }
        }
        storage.log("VPN: в обход ${bypass.size - skipped} приложений (не установлено: $skipped)")
        // по Steam и подобным: видно, в обходе ли они и какие из них установлены (если пакет не виден системе — его в списке нет)
        val openKeys = OpenServices.PACKAGES.filter { it in installed || it in bypass }
        storage.log("BYPASS: из зарубежных открытых сервисов установлено ${openKeys.size}: " + openKeys.joinToString { p -> p.substringAfterLast('.') + (if (p in bypass) " ✓обход" else " ✗не в обходе") })
    }

    return builder.establish() ?: throw IllegalStateException("Система не выдала VPN-интерфейс (нет разрешения на VPN?)")
}

/** Включён ли системный «Постоянный VPN» для Phoenix: 1/0, −1 если неизвестно (VpnService.isAlwaysOn — с API 29). */
internal fun PhoenixVpnService.alwaysOnFlag(): Int = try { if (android.os.Build.VERSION.SDK_INT >= 29) (if (isAlwaysOn) 1 else 0) else -1 } catch (_: Throwable) { -1 }
