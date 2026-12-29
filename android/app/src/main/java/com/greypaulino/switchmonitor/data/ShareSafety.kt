package com.greypaulino.switchmonitor.data

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import org.json.JSONArray
import org.json.JSONObject

/**
 * What protects the screen of this phone: which computers may start showing it without a tap (none until the person says so),
 * a buzz when it starts, and a list of when and where it was shown.
 */
object ShareSafety {
    private const val TRUSTED = "autoShare"
    private const val HISTORY = "shareHistory"
    private const val KEPT = 20

    private fun prefs(context: Context) = context.getSharedPreferences("switchmonitor", Context.MODE_PRIVATE)

    private const val REFUSED = "autoShareOff"

    /** A device of the group may start sharing by itself unless the person turned that off here: who asks proves who they are there. */
    fun trusted(context: Context, device: String): Boolean {
        if (prefs(context).getStringSet(REFUSED, emptySet())!!.contains(device)) return false
        return MyDevices.isMember(device) || prefs(context).getStringSet(TRUSTED, emptySet())!!.contains(device)
    }

    fun trust(context: Context, device: String, on: Boolean) {
        val set = prefs(context).getStringSet(TRUSTED, emptySet())!!.toMutableSet()
        if (on) set.add(device) else set.remove(device)
        val refused = prefs(context).getStringSet(REFUSED, emptySet())!!.toMutableSet()
        if (on) refused.remove(device) else refused.add(device)
        prefs(context).edit().putStringSet(TRUSTED, set).putStringSet(REFUSED, refused).apply()
    }

    class Entry(val at: Long, val computer: String, val seconds: Long)   // seconds < 0: still going, or cut short

    fun history(context: Context): List<Entry> = runCatching {
        val list = JSONArray(prefs(context).getString(HISTORY, "[]"))
        (0 until list.length()).map { list.getJSONObject(it) }.map { Entry(it.getLong("at"), it.getString("computer"), it.optLong("seconds", -1)) }
    }.getOrDefault(emptyList())

    private fun save(context: Context, entries: List<Entry>) {
        val list = JSONArray()
        for (e in entries.take(KEPT)) list.put(JSONObject().put("at", e.at).put("computer", e.computer).put("seconds", e.seconds))
        prefs(context).edit().putString(HISTORY, list.toString()).apply()
    }

    fun started(context: Context, computer: String): Long {
        val at = System.currentTimeMillis()
        save(context, listOf(Entry(at, computer, -1)) + history(context))
        buzz(context)
        return at
    }

    fun ended(context: Context, at: Long) =
        save(context, history(context).map { if (it.at == at) Entry(at, it.computer, (System.currentTimeMillis() - at) / 1000) else it })

    private fun buzz(context: Context) = runCatching {
        @Suppress("DEPRECATION") val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 180, 120, 180), -1))
        else @Suppress("DEPRECATION") vibrator.vibrate(longArrayOf(0, 180, 120, 180), -1)
    }
}
