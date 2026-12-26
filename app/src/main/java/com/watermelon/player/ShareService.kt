package com.watermelon.player

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import androidx.core.app.ServiceCompat

/** Foreground service that keeps the DLNA/UPnP media server alive while the app is in the background. */
class ShareService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            getSharedPreferences("wm", Context.MODE_PRIVATE).edit().putBoolean("share", false).apply()
            Upnp.stop(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("share", "Wi-Fi sharing", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ShareService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "share")
            .setSmallIcon(R.drawable.ic_watermelon).setContentTitle("Sharing music on Wi-Fi")
            .setContentText("DLNA server: ${Upnp.friendlyName}").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_watermelon), "Stop sharing", stop).build())
            .build()
        ServiceCompat.startForeground(this, 2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        Thread { Share.ensure(this); Upnp.start(this) }.start()
        return START_STICKY
    }

    override fun onDestroy() { Upnp.stop(); super.onDestroy() }
}
