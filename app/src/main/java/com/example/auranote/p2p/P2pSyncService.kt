package com.example.auranote.p2p

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.auranote.MainActivity
import com.example.auranote.call.VoiceCallManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

class P2pSyncService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wifiDirectManager: WifiDirectManager
    private lateinit var notificationManager: NotificationManager
    private var wifiLock: WifiManager.WifiLock? = null
    private var observeJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        wifiDirectManager = WifiDirectManager.getInstance(applicationContext)
        NoteSyncCoordinator.getInstance(applicationContext)
        VoiceCallManager.getInstance(applicationContext)
        notificationManager = getSystemService(NotificationManager::class.java)
        ensureNotificationChannel()

        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wifiLock = wifiManager?.createWifiLock(
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
            "AuraNote:P2pSyncLock"
        )?.apply {
            setReferenceCounted(false)
        }
        runCatching { wifiLock?.acquire() }

        wifiDirectManager.startListening()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val statusText = formatStatus(wifiDirectManager.sessionState.value)
        if (!promoteToForeground(statusText)) {
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_DISCONNECT) {
            observeJob?.cancel()
            wifiDirectManager.disconnect()
            serviceScope.launch {
                withTimeoutOrNull(4_000L.milliseconds) {
                    wifiDirectManager.sessionState.first {
                        it.connectionState is P2pConnectionState.Idle
                    }
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        if (observeJob?.isActive != true) {
            observeJob = serviceScope.launch {
                wifiDirectManager.sessionState.collect { state ->
                    if (state.connectionState is P2pConnectionState.Idle) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        notificationManager.notify(
                            NOTIFICATION_ID,
                            buildNotification(formatStatus(state))
                        )
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        observeJob?.cancel()
        serviceScope.cancel()
        runCatching {
            if (wifiLock?.isHeld == true) {
                wifiLock?.release()
            }
        }
        wifiLock = null
        wifiDirectManager.stopListening()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground(statusText: String): Boolean {
        return try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(statusText),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
            true
        } catch (_: Exception) {
            stopSelf()
            false
        }
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Wi-Fi Direct Sync",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows when AuraNote is sharing notes over Wi-Fi Direct."
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(statusText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectIntent = Intent(this, P2pSyncService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPendingIntent = PendingIntent.getService(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("AuraNote P2P active")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent)
            .addAction(0, "Disconnect", disconnectPendingIntent)
            .build()
    }

    private fun formatStatus(state: P2pSessionState): String = when (val socket = state.socketState) {
        is SocketLinkState.Live -> if (socket.isHost) {
            "Live sync (${socket.connectedPeers} peer${if (socket.connectedPeers == 1) "" else "s"} connected)"
        } else {
            "Live sync active with host"
        }
        SocketLinkState.WaitingForPeers -> "Hosting group — waiting for peer..."
        is SocketLinkState.ConnectingToHost -> "Connecting to host (attempt ${socket.attempt})..."
        is SocketLinkState.Error -> "Sync issue — open AuraNote to check P2P"
        SocketLinkState.Idle -> when (state.connectionState) {
            is P2pConnectionState.Connected -> "Paired — starting sync socket..."
            is P2pConnectionState.Connecting -> "Pairing with ${state.connectionState.peerName}..."
            P2pConnectionState.Idle -> "Disconnecting..."
        }
    }

    companion object {
        private const val CHANNEL_ID = "auranote_p2p_sync"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_DISCONNECT = "com.example.auranote.p2p.ACTION_DISCONNECT"

        fun start(context: Context) {
            val intent = Intent(context, P2pSyncService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}