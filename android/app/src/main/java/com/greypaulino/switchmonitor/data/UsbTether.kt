package com.greypaulino.switchmonitor.data

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import com.greypaulino.switchmonitor.MainActivity
import com.greypaulino.switchmonitor.R

/**
 * Android does not let an app turn USB tethering on by itself (only the person, in Settings). What this does: when the phone is plugged into a
 * computer and tethering is off, it offers a notification; tapping it opens Settings on the tethering page and, with the Accessibility service
 * the person already allowed, switches "USB tethering" on there. Only what the person tapped is acted on, for 25 seconds.
 */
object UsbTether {
    private const val CHANNEL = "tether"
    private const val ID = 4704
    private val names = listOf("usb tethering", "anclaje usb", "anclaje a red usb", "compartir internet por usb", "compartir conexión por usb", "compartir conexion por usb")

    private val verbs = listOf("tether", "anclaje", "módem", "modem", "compartir")

    /** Until when (SystemClock.elapsedRealtime) the Settings page is being worked on; 0 = not at all. */
    @Volatile var armedUntil = 0L

    private var wanted = true   // whether the switch is to be left on or off

    /** The Settings apps that carry the tethering page: Android's own and the one some makers split out. */
    fun isSettings(app: CharSequence?) = app?.toString().let { it == "com.android.settings" || it == "com.oplus.wirelesssettings" }

    /** (plugged into something, USB tethering on) as Android last said it. */
    fun state(context: Context): Pair<Boolean, Boolean> {
        val last = context.registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE"))
        return (last?.getBooleanExtra("connected", false) == true) to (last?.getBooleanExtra("rndis", false) == true)
    }

    fun offer(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL, "USB cable", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 4, Intent(context, MainActivity::class.java).putExtra("tether", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.g_monitor)
            .setContentTitle("Phone plugged into a computer")
            .setContentText("Tap to turn on USB tethering: a faster, smoother screen.")
            .setContentIntent(open).setAutoCancel(true).setTimeoutAfter(120_000).build()
        runCatching { manager.notify(ID, notification) }
    }

    fun clear(context: Context) {
        runCatching { (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID) }
    }

    /** Opens Settings on the tethering page and gets ready to switch USB tethering on (or off) there. */
    fun open(context: Context, on: Boolean = true) {
        wanted = on
        armedUntil = SystemClock.elapsedRealtime() + 25_000
        clear(context)
        val page = listOf("android.settings.TETHER_SETTINGS", android.provider.Settings.ACTION_WIRELESS_SETTINGS)
        val starter = MirrorControl.service() ?: context
        for (action in page) if (runCatching { starter.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) {
            android.util.Log.i("UsbTether", "opened $action to switch tethering ${if (on) "on" else "off"}")
            return
        }
        android.util.Log.w("UsbTether", "no tethering page could be opened")
    }

    /** One look at the Settings window in front: finds the "USB tethering" row and its switch, and turns it on. */
    fun work(service: AccessibilityService) {
        if (armedUntil == 0L) return
        if (SystemClock.elapsedRealtime() > armedUntil) { armedUntil = 0; return }
        val root = service.rootInActiveWindow ?: run { android.util.Log.i("UsbTether", "no window to read yet"); return }
        if (!isSettings(root.packageName)) { android.util.Log.i("UsbTether", "in front: ${root.packageName}"); return }
        val row = find(root) ?: run { android.util.Log.i("UsbTether", "row not found yet"); scroll(root); return }   // some phones have the row further down the page
        val toggle = switchOf(row) ?: run { android.util.Log.i("UsbTether", "row without a switch: ${row.text}"); return }
        armedUntil = 0
        // Some makers' switch does not say whether it is on; Android's USB state does.
        val on = if (toggle.isCheckable) toggle.isChecked else state(service).second
        if (on != wanted) {
            val target = if (toggle.isClickable) toggle else generateSequence(toggle.parent) { it.parent }.take(4).firstOrNull { it.isClickable } ?: toggle
            val done = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            android.util.Log.i("UsbTether", "clicked the switch (${target.className}): $done")
        } else android.util.Log.i("UsbTether", "the switch already was ${if (on) "on" else "off"}")
        // Back to where the person was: Back until Settings is no longer the window in front (the page may be a few levels deep).
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var presses = 0
        val back = object : Runnable {
            override fun run() {
                val inSettings = isSettings(service.rootInActiveWindow?.packageName)
                if (!inSettings || presses >= 5) return
                presses++
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                main.postDelayed(this, 700)
            }
        }
        main.postDelayed(back, 1500)
    }

    private fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val text = (node.text ?: "").toString().lowercase()
        // Each maker words it its own way ("USB tethering", "Anclaje de red USB", "Módem USB"...).
        if (text.isNotEmpty() && (names.any { text.contains(it) } || text.contains("usb") && verbs.any { text.contains(it) })) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { child -> find(child)?.let { return it } }
        return null
    }

    private fun scroll(node: AccessibilityNodeInfo): Boolean {
        if (node.isScrollable) return node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        for (i in 0 until node.childCount) node.getChild(i)?.let { if (scroll(it)) return true }
        return false
    }

    /** The switch of a row: in the row itself or beside its text, up to a few levels above. */
    private fun switchOf(row: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var level: AccessibilityNodeInfo? = row
        repeat(5) {
            level ?: return null
            check(level)?.let { return it }
            // Never above the row itself: the next switch up is another row's (Bluetooth tethering).
            if (level!!.isClickable) return null
            level = level.parent
        }
        return null
    }

    private fun check(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        node ?: return null
        if (node.isCheckable || node.className?.endsWith("Switch") == true) return node
        for (i in 0 until node.childCount) check(node.getChild(i))?.let { return it }
        return null
    }
}
