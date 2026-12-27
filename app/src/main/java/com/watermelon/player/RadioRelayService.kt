package com.watermelon.player

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import androidx.core.app.ServiceCompat

/** Persistent notification shown while the phone is relaying internet radio to a DLNA client, so it is never streaming unnoticed. */
class RadioRelayService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            Share.onStopRadio?.invoke(); MediaServer.stopAllRelays()
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("radiorelay", "Radio streaming to DLNA", NotificationManager.IMPORTANCE_LOW))
        val n = intent?.getIntExtra("n", 1) ?: 1
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 3, Intent(this, RadioRelayService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val notif = Notification.Builder(this, "radiorelay")
            .setSmallIcon(R.drawable.ic_watermelon).setContentTitle("📻 Radio is streaming to a DLNA player")
            .setContentText(if (n > 1) "$n streams active. This uses battery and mobile data/Wi-Fi." else "The phone is relaying a radio stream. Tap Stop to end it.")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_watermelon), "Stop radio", stop).build())
            .build()
        ServiceCompat.startForeground(this, 3, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        return START_NOT_STICKY
    }
}
