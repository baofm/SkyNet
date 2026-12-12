package com.skynet.capture.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.skynet.capture.MainActivity
import com.skynet.capture.data.api.DaemonApiClient
import com.skynet.capture.data.model.CaptureStartRequest
import com.skynet.capture.data.prefs.SkyNetPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Android Quick Settings Tile for one-tap capture start/stop from the notification shade.
 */
class SkyNetTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val apiClient = DaemonApiClient()

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        scope.launch {
            val health = apiClient.getHealth().getOrNull()
            if (health == null) {
                openMainApp()
                updateTile(state = Tile.STATE_INACTIVE, subtitle = "Daemon 离线")
                return@launch
            }

            if (health.capturing) {
                val res = apiClient.stopCapture()
                if (res.isSuccess) {
                    CaptureForegroundService.stop(applicationContext)
                    updateTile(state = Tile.STATE_INACTIVE, subtitle = "已停止")
                } else {
                    updateTile(state = Tile.STATE_ACTIVE, subtitle = "停止失败")
                }
            } else {
                val prefs = SkyNetPreferences(applicationContext)
                val req = CaptureStartRequest(
                    mode = prefs.captureMode,
                    targetUids = prefs.targetUids.toList().sorted(),
                    bypassHosts = prefs.bypassHosts,
                    blockQuic = prefs.blockQuic,
                    portMode = prefs.portMode,
                    customPorts = SkyNetPreferences.parsePorts(prefs.customPorts)
                )
                val res = apiClient.startCapture(req)
                if (res.isSuccess && res.getOrNull()?.ok == true) {
                    CaptureForegroundService.start(applicationContext, health.flowCount)
                    updateTile(state = Tile.STATE_ACTIVE, subtitle = "抓包中 (${health.flowCount})")
                } else {
                    updateTile(state = Tile.STATE_INACTIVE, subtitle = "启动失败")
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshTileState() {
        scope.launch {
            val health = apiClient.getHealth().getOrNull()
            when {
                health == null -> updateTile(Tile.STATE_INACTIVE, "Daemon 离线")
                health.capturing -> updateTile(Tile.STATE_ACTIVE, "抓包中 (${health.flowCount})")
                else -> updateTile(Tile.STATE_INACTIVE, "待机")
            }
        }
    }

    private fun updateTile(state: Int, subtitle: String) {
        val tile = qsTile ?: return
        tile.state = state
        tile.label = "SkyNet 抓包"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = subtitle
        }
        tile.updateTile()
    }

    private fun openMainApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
