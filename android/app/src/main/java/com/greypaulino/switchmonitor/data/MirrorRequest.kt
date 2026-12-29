package com.greypaulino.switchmonitor.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.greypaulino.switchmonitor.MainActivity
import com.greypaulino.switchmonitor.R

/**
 * A computer of the group asks to see this phone's screen ("Share screen" in its menu). The app comes up on its Screen tab, with that
 * computer picked; the person presses Start and Android asks to confirm. If the owner allowed it once over adb
 * (`appops set <package> PROJECT_MEDIA allow`), Android asks nothing and sharing starts by itself. When the app cannot be brought up
 * (no Accessibility service, or the phone refuses), a notification asks to tap it.
 */
object MirrorRequest {
    private const val CHANNEL = "mirrorask"
    private const val ID = 4703
    private var pending: Triple<String, String, Long>? = null

    fun ask(context: Context, device: String, name: String, control: Boolean = true) {
        if (MirrorService.active.value || device.isEmpty()) return
        MirrorService.control.value = control
        val shown = name.ifEmpty { "A computer" }
        synchronized(this) { pending = Triple(device, shown, android.os.SystemClock.elapsedRealtime()) }
        Handler(Looper.getMainLooper()).post {
            // Asleep or locked, and allowed without a question: wake the phone and share right over the lock screen.
            val service = MirrorControl.service()
            if (service != null && mayStartAlone(context, device) && com.greypaulino.switchmonitor.WakeShareActivity.asleep(context)) {
                synchronized(this) { pending = null }
                android.util.Log.i("MirrorControl", "waking to share")
                com.greypaulino.switchmonitor.WakeShareActivity.open(service, device, shown)
                return@post
            }
            val front = MainActivity.current
            if (front != null) front.answerScreenRequest()
            else {
                // The accessibility service may start the app from the background; the notification stays as the way in if it could not.
                // A notification only when somebody has to touch the phone.
                if (service == null || !mayStartAlone(context, device)) notify(context.applicationContext, shown)
                else Handler(Looper.getMainLooper()).postDelayed({ if (synchronized(this) { pending != null }) notify(context.applicationContext, shown) }, 4_000)
                val from = MirrorControl.service() ?: context.applicationContext
                runCatching { from.startActivity(Intent(from, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
            }
        }
    }

    /** Whether Android will hand over the screen without its question (only adb or the system can set this). */
    fun preApproved(context: Context): Boolean = Build.VERSION.SDK_INT >= 29 && runCatching {
        context.getSystemService(android.app.AppOpsManager::class.java)
            .unsafeCheckOpNoThrow("android:project_media", android.os.Process.myUid(), context.packageName) == android.app.AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** Whether sharing may begin with nobody touching the phone: Android asks nothing AND the person picked this computer. */
    fun mayStartAlone(context: Context, device: String) = preApproved(context) && ShareSafety.trusted(context, device)

    /** What was asked for, if it was asked in the last two minutes (once). */
    @Synchronized fun take(): Pair<String, String>? {
        val p = pending ?: return null
        pending = null
        MainActivity.current?.let { (it.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID) }
        return if (android.os.SystemClock.elapsedRealtime() - p.third < 120_000) p.first to p.second else null
    }

    private fun notify(context: Context, name: String) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL, "Screen requests", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, 3, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.g_monitor)
            .setContentTitle("$name wants to show this screen")
            .setContentText("Tap to open the Screen tab.")
            .setContentIntent(open).setAutoCancel(true).setTimeoutAfter(120_000)
            .setPriority(NotificationCompat.PRIORITY_HIGH).build()
        runCatching { manager.notify(ID, notification) }
    }
}
