package com.example.auranote.call

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import com.example.auranote.MainActivity

internal class CallNotifier(private val context: Context) {

    private val notificationManager = context.getSystemService(NotificationManager::class.java)
    private var shownForCall = false
    private var dismissedForCall = false
    private var lastText: String? = null

    init {
        createChannel()
    }

    @Synchronized
    fun syncState(state: VoiceCallState) {
        if (!state.callActive) {
            cancelNotification()
            shownForCall = false
            dismissedForCall = false
            lastText = null
            return
        }
        if (state.localInCall) {
            cancelNotification()
            shownForCall = false
            dismissedForCall = true
            lastText = null
            return
        }
        if (!state.connectedToGroup || dismissedForCall) return

        val joined = state.joinedParticipants
        val names = joined.take(3).joinToString(", ") { it.displayName }
        val text = when {
            joined.isEmpty() -> "Tap to join the Wi-Fi Direct call"
            names.isNotBlank() -> "${joined.size} in call • $names"
            else -> "${joined.size} in call • Tap to join"
        }
        if (shownForCall && text == lastText) return
        postNotification(text)
        shownForCall = true
        lastText = text
    }

    @Synchronized
    fun dismissForActiveCall() {
        dismissedForCall = true
        shownForCall = false
        lastText = null
        cancelNotification()
    }

    private fun postNotification(text: String) {
        val joinIntent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_JOIN_CALL
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val joinPendingIntent = PendingIntent.getActivity(
            context,
            2,
            joinIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val dismissIntent = Intent(context, CallNotificationReceiver::class.java).apply {
            action = CallNotificationReceiver.ACTION_DISMISS_INCOMING
        }
        val dismissPendingIntent = PendingIntent.getBroadcast(
            context,
            3,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, INCOMING_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentTitle("Voice call in progress")
            .setContentText(text)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("$text. Tap to join over Wi-Fi Direct — no internet needed.")
            )
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(joinPendingIntent)
            .addAction(0, "Join", joinPendingIntent)
            .addAction(0, "Dismiss", dismissPendingIntent)
            .build()

        runCatching {
            notificationManager?.notify(INCOMING_NOTIFICATION_ID, notification)
        }
    }

    private fun cancelNotification() {
        runCatching {
            notificationManager?.cancel(INCOMING_NOTIFICATION_ID)
        }
    }

    private fun createChannel() {
        val manager = notificationManager ?: return
        val channel = NotificationChannel(
            INCOMING_CHANNEL_ID,
            "Incoming voice calls",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Rings when someone starts a Wi-Fi Direct voice call."
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            val ringtone = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            if (ringtone != null) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                setSound(ringtone, attrs)
            }
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val INCOMING_CHANNEL_ID = "auranote_incoming_call"
        private const val INCOMING_NOTIFICATION_ID = 4104
    }
}

class CallNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_DISMISS_INCOMING) {
            VoiceCallManager.getInstance(context.applicationContext)
                .dismissIncomingCallNotification()
        }
    }

    companion object {
        const val ACTION_DISMISS_INCOMING = "com.example.auranote.call.ACTION_DISMISS_INCOMING"
    }
}
