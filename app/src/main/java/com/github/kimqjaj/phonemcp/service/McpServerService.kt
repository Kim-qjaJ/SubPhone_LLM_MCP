package com.github.kimqjaj.phonemcp.service

import com.github.kimqjaj.phonemcp.linux.BotRunner
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.github.kimqjaj.phonemcp.R
import com.github.kimqjaj.phonemcp.core.net.NetAddresses
import com.github.kimqjaj.phonemcp.core.security.OriginValidator
import com.github.kimqjaj.phonemcp.graph
import com.github.kimqjaj.phonemcp.server.McpHttpServer
import com.github.kimqjaj.phonemcp.server.McpServerConfig
import com.github.kimqjaj.phonemcp.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.net.BindException

private inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}

sealed interface ServerStatus {
    data object Stopped : ServerStatus
    data class Starting(val port: Int) : ServerStatus
    data class Running(val port: Int) : ServerStatus
    data class Failed(val message: String) : ServerStatus
}

/**
 * Foreground service (type specialUse) that owns the Ktor server. The port is open only while
 * this service runs. Holds a partial wake lock and a low-latency Wi-Fi lock so the phone keeps
 * answering with the screen off.
 */
class McpServerService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var server: McpHttpServer? = null
    private var startJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            graph.settings.serverWanted = false
            stopEverything()
            return START_NOT_STICKY
        }

        val port = graph.settings.port.value
        createChannel()
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, buildNotification(port, starting = true),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        if (server != null || startJob?.isActive == true) return START_STICKY

        _status.value = ServerStatus.Starting(port)
        graph.settings.serverWanted = true
        acquireLocks()
        startJob = scope.launch {
            val g = graph
            val s = McpHttpServer(
                port,
                McpServerConfig(
                    protocol = g.protocol,
                    token = { g.tokens.token.value },
                    originValidator = OriginValidator(),
                    log = g.log,
                ),
            )
            try {
                s.start()
                server = s
                _status.value = ServerStatus.Running(port)
                g.log.add("server", true, "listening on 0.0.0.0:$port")
                notify(buildNotification(port, starting = false))
                if (g.settings.botWanted) BotRunner.start(this@McpServerService)
            } catch (e: Exception) {
                val msg = if (e is BindException || e.cause is BindException) {
                    "포트 $port 를 열 수 없습니다 (이미 사용 중). 다른 포트를 선택하세요."
                } else {
                    "서버 시작 실패: ${e::class.simpleName}: ${e.message}"
                }
                g.log.add("server", false, msg)
                quietly { s.stop() }
                _status.value = ServerStatus.Failed(msg)
                stopEverything(keepStatus = true)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopEverything()
        scope.cancel()
        super.onDestroy()
    }

    private fun stopEverything(keepStatus: Boolean = false) {
        BotRunner.stop()
        server?.let { s -> quietly { s.stop() } }
        if (server != null) graph.log.add("server", true, "stopped")
        server = null
        releaseLocks()
        if (!keepStatus) _status.value = ServerStatus.Stopped
        graph.registry.clear()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @Suppress("WakelockTimeout")
    private fun acquireLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhoneMcp:server")
                .apply { setReferenceCounted(false); acquire() }
        }
        if (wifiLock == null) {
            wifiLock = getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "PhoneMcp:server")
                .apply { setReferenceCounted(false); acquire() }
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock = null
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "MCP 서버", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "서버 실행 중 상주 알림"
                    setShowBadge(false)
                },
            )
        }
    }

    private fun notify(n: Notification) {
        quietly { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n) }
    }

    private fun buildNotification(port: Int, starting: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, McpServerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val addrs = NetworkInfo.addresses()
        val text = when {
            starting -> "시작 중… 포트 $port"
            addrs.isEmpty() -> "포트 $port · 네트워크 없음"
            else -> addrs.joinToString("  ") { "${it.ip}:$port" }
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_server)
            .setContentTitle("Phone MCP 서버 실행 중")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                if (addrs.isEmpty()) text else addrs.joinToString("\n") { NetAddresses.mcpUrl(it.ip, port) },
            ))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "중지", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "server"
        private const val NOTIFICATION_ID = 1
        const val ACTION_START = "com.github.kimqjaj.phonemcp.START"
        const val ACTION_STOP = "com.github.kimqjaj.phonemcp.STOP"

        private val _status = MutableStateFlow<ServerStatus>(ServerStatus.Stopped)
        val status: StateFlow<ServerStatus> = _status

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, McpServerService::class.java).setAction(ACTION_START),
            )
        }

        fun stop(context: Context) {
            context.graph.settings.serverWanted = false
            context.stopService(Intent(context, McpServerService::class.java))
        }
    }
}
