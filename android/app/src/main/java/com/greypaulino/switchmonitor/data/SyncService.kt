package com.greypaulino.switchmonitor.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.greypaulino.switchmonitor.MainActivity
import com.greypaulino.switchmonitor.R

/**
 * Keeps the phone connected to the group while the app is in the background, so what is copied on a computer (and the files sent to
 * this phone) still arrives. It runs only while Shared clipboard or screen brightness sharing is on, and shows a quiet notification, as Android requires.
 * (Android does not let a background app READ the clipboard, so what is copied on the phone goes out only while the app is open.)
 */
class SyncService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL, "Connection with your computers", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.g_monitor)
            .setContentTitle("SwitchMonitor")
            .setContentText("Connected to your computers")
            .setContentIntent(open).setOngoing(true).setPriority(NotificationCompat.PRIORITY_MIN).build()
        val presence = getSharedPreferences("switchmonitor", Context.MODE_PRIVATE).getBoolean("presence", false) &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= 34) {
            // Reading the access point in the background needs the "location" kind; Android refuses it when the service is
            // started from the background, and then presence waits for the app to be opened.
            try {
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or if (presence) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
            } catch (_: SecurityException) {
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            }
        } else startForeground(ID, notification)
        Remote.init(this)
        Remote.hold("service")
        return START_STICKY
    }

    override fun onDestroy() {
        Remote.release("service")
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "sync"
        private const val ID = 4701

        /** Starts or stops the service to match the Shared clipboard switch. */
        fun update(context: Context, on: Boolean) {
            val intent = Intent(context, SyncService::class.java)
            try {
                if (on) ContextCompat.startForegroundService(context, intent) else context.stopService(intent)
            } catch (_: Exception) { }   // started from the background where Android does not allow it: the next time the app opens it starts
        }
    }
}
