package com.phoenix.app

import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Плитка «Phoenix VPN» в шторке уведомлений: включает и выключает VPN. */
@androidx.annotation.RequiresApi(24) // плитки шторки есть с Android 7; на Android 6 система их не вызывает
class PhoenixTileService : TileService() {
    private var scope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        val s = CoroutineScope(Dispatchers.Main)
        scope = s
        s.launch { VpnState.status.collect { render(it) } }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        // на заблокированном экране плитка не должна выключать/включать VPN чужими руками: сначала просим разблокировать (находка №13)
        if (isLocked) unlockAndRun { act() } else act()
    }

    private fun act() {
        val phase = VpnState.status.value.phase
        if (phase == VpnPhase.CONNECTED || phase == VpnPhase.CONNECTING) {
            PhoenixVpnService.stop(this, DisconnectFrom.TILE)
            return
        }
        if (VpnService.prepare(this) != null) {
            openApp() // нужно один раз дать системное разрешение на VPN
            return
        }
        // выбор читает все конфиги — не на главном потоке; решение возвращается на него
        val ctx = applicationContext
        Thread({
            val has = try { QuickConnect.pick(ctx) != null } catch (_: Throwable) { false }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!has) openApp() // подключаться не к чему — пусть пользователь выберет конфиг
                else PhoenixVpnService.start(ctx) // пустая ссылка: последний или лучший конфиг
            }
        }, "phoenix-tile-pick").start()
    }

    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated") // Intent-вариант вызывается только до API 34
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun render(status: VpnStatus) {
        val tile = qsTile ?: return
        tile.label = "Phoenix VPN"
        when (status.phase) {
            VpnPhase.CONNECTED, VpnPhase.CONNECTING -> {
                // то же состояние, что в уведомлении и виджете (NotifyTone): зелёный — сервер, остальное — заголовок состояния
                tile.state = Tile.STATE_ACTIVE
                val tone = NotifyTone.of(status)
                if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (tone == NotifyTone.GREEN) status.title.ifBlank { tr("Работает") } else tr(NotifyTone.headline(status.phase, status.sub))
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (status.phase == VpnPhase.ERROR) "Ошибка" else "Выключен"
            }
        }
        tile.updateTile()
    }
}
