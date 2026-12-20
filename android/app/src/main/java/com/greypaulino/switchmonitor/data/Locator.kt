package com.greypaulino.switchmonitor.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.greypaulino.switchmonitor.LocatorActivity
import com.greypaulino.switchmonitor.R
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos

/**
 * "Phone locator": a computer of the group asks this phone to ring (the alarm at full volume, the screen brightening and dimming in smooth
 * cycles, a vibration) until it is stopped here (the Stop key, the notification) or from the computer.
 */
object Locator {
    private const val CHANNEL = "locator"
    private const val ID = 4705
    private const val PERIOD_MS = 2400.0   // one slow breath of light

    val ringing = MutableStateFlow(false)
    @Volatile var level = 1f   // 0..1, what the screen of LocatorActivity follows

    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var wake: PowerManager.WakeLock? = null
    private var device = ""
    private var savedVolume = -1
    private var savedBrightness = -1
    private var savedMode = -1
    private var startedAt = 0L

    private val breathe = object : Runnable {
        override fun run() {
            if (!ringing.value) return
            val t = (android.os.SystemClock.elapsedRealtime() - startedAt) / PERIOD_MS
            level = (0.5 - 0.5 * cos(2 * PI * t)).toFloat().coerceIn(0.03f, 1f)
            LocatorActivity.apply(level)
            val c = SwitchMonitorContext.app
            if (c != null && LocatorActivity.showing == null && Settings.System.canWrite(c)) {
                runCatching { Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (level * 255).toInt().coerceIn(1, 255)) }
            }
            main.postDelayed(this, 33)
        }
    }

    fun start(context: Context, from: String) {
        main.post {
            if (ringing.value) return@post
            val c = context.applicationContext
            SwitchMonitorContext.app = c
            device = from
            startedAt = android.os.SystemClock.elapsedRealtime()
            ringing.value = true
            // Loudest, whatever the volume was.
            val audio = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            savedVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
            runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
            runCatching {
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                player = MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    setDataSource(c, uri)
                    isLooping = true
                    setVolume(1f, 1f)
                    prepare()
                    start()
                }
            }
            runCatching {
                val vibrator = c.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 400), 0))
            }
            // The screen wakes up and stays lit while it rings.
            runCatching {
                val power = c.getSystemService(Context.POWER_SERVICE) as PowerManager
                @Suppress("DEPRECATION")
                wake = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "switchmonitor:locator").apply { acquire(6 * 60 * 60 * 1000L) }
            }
            if (Settings.System.canWrite(c)) runCatching {
                savedBrightness = Settings.System.getInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
                savedMode = Settings.System.getInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE)
                Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            }
            notifyRinging(c)
            runCatching { c.startActivity(Intent(c, LocatorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
            main.post(breathe)
        }
    }

    /** Stops the alarm; [tell] says it to the computer (when it was stopped here). */
    fun stop(tell: Boolean) {
        main.post {
            if (!ringing.value) return@post
            ringing.value = false
            main.removeCallbacks(breathe)
            runCatching { player?.stop(); player?.release() }
            player = null
            val c = SwitchMonitorContext.app
            if (c != null) {
                runCatching { (c.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).cancel() }
                runCatching { if (savedVolume >= 0) (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0) }
                runCatching {
                    if (savedBrightness >= 0 && Settings.System.canWrite(c)) {
                        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS, savedBrightness)
                        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, savedMode)
                    }
                }
                runCatching { (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID) }
            }
            runCatching { wake?.let { if (it.isHeld) it.release() } }
            wake = null
            savedVolume = -1; savedBrightness = -1; savedMode = -1
            LocatorActivity.close()
            if (tell) Remote.sendToTarget(JSONObject().put("type", "locateStopped"), device)
        }
    }

    private fun notifyRinging(c: Context) {
        val manager = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL, "Phone locator", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(c, 11, Intent(c, LocatorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getActivity(c, 12, Intent(c, LocatorActivity::class.java).putExtra("stop", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.g_monitor)
            .setContentTitle("Your computer is looking for this phone")
            .setContentText("Tap Stop to silence it.")
            .setContentIntent(open).setFullScreenIntent(open, true)
            .addAction(0, "Stop", stop)
            .setOngoing(true).setCategory(NotificationCompat.CATEGORY_ALARM).setPriority(NotificationCompat.PRIORITY_MAX).build()
        runCatching { manager.notify(ID, notification) }
    }
}

/** The application context, for the parts of the locator that run without a screen. */
object SwitchMonitorContext { @Volatile var app: Context? = null }
