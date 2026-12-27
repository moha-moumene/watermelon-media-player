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
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop" || intent?.action == "expire") {
            handler.removeCallbacksAndMessages(null)
            getSharedPreferences("wm", Context.MODE_PRIVATE).edit().putBoolean("share", false).apply()
            Upnp.shutdownAll()
            stopService(Intent(this, RadioRelayService::class.java))
            Share.onStopped?.invoke(intent.action == "expire")
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
            return START_NOT_STICKY
        }
        val end = getSharedPreferences("wm", Context.MODE_PRIVATE).getLong("shareEnd", 0L)
        handler.removeCallbacksAndMessages(null)
        if (end > 0) handler.postDelayed({ onStartCommand(Intent("expire"), 0, 0) }, (end - System.currentTimeMillis()).coerceAtLeast(0))
        val limit = if (end > 0) "until " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(end)) else "no time limit"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("share", "Wi-Fi sharing", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ShareService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "share")
            .setSmallIcon(R.drawable.ic_watermelon).setContentTitle("Sharing music on Wi-Fi")
            .setContentText("DLNA server: ${Upnp.friendlyName} ($limit)").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_watermelon), "Stop sharing", stop).build())
            .build()
        ServiceCompat.startForeground(this, 2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        Thread { Share.ensure(this); Upnp.start(this) }.start()
        return START_STICKY
    }

    override fun onDestroy() { handler.removeCallbacksAndMessages(null); Upnp.stop(); super.onDestroy() }
}
