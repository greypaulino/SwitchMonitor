package com.greypaulino.switchmonitor.data

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import kotlin.math.roundToInt

/**
 * This phone's (or tablet's) screen brightness, as the computers of the home network see and set it, 0 to 100. Android asks
 * the person once to let the app change system settings. Automatic brightness is off while shared, and put back after.
 */
object ScreenShare {
    fun allowed(context: Context) = Settings.System.canWrite(context)

    /** The real size of the screen in pixels: a computer recognizes by it the display spacedesk makes of this device. */
    fun size(context: Context): Pair<Int, Int> {
        val mode = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).mode
        return mode.physicalWidth to mode.physicalHeight
    }

    /** Android's own screen where the person allows it. */
    fun ask(context: Context) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** The highest raw level of this device: 255 on most, more on some (Xiaomi). */
    private val maximum: Int by lazy {
        val id = Resources.getSystem().getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        (if (id != 0) Resources.getSystem().getInteger(id) else 255).coerceAtLeast(255)
    }

    fun percent(context: Context): Int =
        (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, maximum / 2) * 100f / maximum).roundToInt().coerceIn(0, 100)

    fun set(context: Context, percent: Int) {
        if (!allowed(context)) return
        manual(context)
        // Never zero: some devices turn the screen off with it.
        val raw = (percent.coerceIn(0, 100) * maximum / 100f).roundToInt().coerceAtLeast(1)
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, raw)
    }

    private fun manual(context: Context) {
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
    }

    /** The mode in use when sharing started, to give it back. */
    fun mode(context: Context): Int =
        Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)

    fun restore(context: Context, mode: Int) {
        if (allowed(context)) Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, mode)
    }

    private var observer: ContentObserver? = null

    /** Tells [changed] when the brightness moves on the device itself. */
    fun watch(context: Context, changed: () -> Unit) {
        unwatch(context)
        observer = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(selfChange: Boolean) = changed() }.also {
            context.contentResolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, it)
        }
    }

    fun unwatch(context: Context) {
        observer?.let { context.contentResolver.unregisterContentObserver(it) }
        observer = null
    }
}
