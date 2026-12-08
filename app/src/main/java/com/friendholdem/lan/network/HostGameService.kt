package com.friendholdem.lan.network

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.friendholdem.lan.MainActivity
import com.friendholdem.lan.R

class HostGameService : Service() {
    private var closeRoomOnDestroy = true
    override fun onCreate() {
        super.onCreate()
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.host_service_channel), NotificationManager.IMPORTANCE_LOW),
            )
            val openApp = PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle(getString(R.string.host_service_title))
                .setContentText(getString(R.string.host_service_body))
                .setOngoing(true)
                .setContentIntent(openApp)
                .build()
            startForeground(NOTIFICATION_ID, notification)
        }.onFailure {
            // Some OEMs reject a connected-device FGS despite the declared Wi-Fi permissions.
            // The Activity-hosted room remains usable while visible instead of crashing the app.
            closeRoomOnDestroy = false
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (closeRoomOnDestroy) RoomRuntime.close()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "hosted_table"
        private const val NOTIFICATION_ID = 4102
    }
}
