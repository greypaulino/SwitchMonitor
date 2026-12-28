package com.greypaulino.switchmonitor.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/** One monitor of a computer. */
data class PcScreen(val id: String, val name: String, val number: Int, val width: Int, val height: Int, val main: Boolean)

data class MonitorState(
    /** The computer the list belongs to (as [Remote.aimedComputer] names it). */
    val computer: String = "",
    val screens: List<PcScreen> = emptyList(),
    val viewing: Boolean = false,
    val picture: Bitmap? = null,
    /** Goes up with each change: the picture is drawn over in place. */
    val frame: Long = 0,
    /** The name of the monitor being shown. */
    val showing: String = "",
    val note: String = "",
    /** The picture is another device's screen, over its own connection: it can be touched from here. */
    val device: Boolean = false,
    /** Asked to control it (it may still not let itself be touched). */
    val wanted: Boolean = false,
    /** It may be touched from here (asked to control, and the other device lets it). */
    val control: Boolean = false,
    /** Which of [screens] is being shown. */
    val screenId: String = "",
)

/** This device as a monitor of a computer: the computer sends pictures of one of its monitors over the connection they already have. */
object ExternalMonitor {
    private val _state = MutableStateFlow(MonitorState())
    val state: StateFlow<MonitorState> = _state

    private val _all = MutableStateFlow<Map<String, List<PcScreen>>>(emptyMap())
    /** The displays each computer and device has answered with. */
    val all: StateFlow<Map<String, List<PcScreen>>> = _all

    private fun tell(message: JSONObject, computer: String): Boolean {
        val to = if (computer.startsWith("name:") || computer == Remote.ui.value.gateway) "" else computer
        return Remote.tellComputer(message.put("type", "monitor"), to)
    }

    /** Asks what that computer or device can show; the answer lands in [all]. */
    fun ask(computer: String) {
        if (!Remote.outdated(computer)) tell(JSONObject().put("op", "list"), computer)
    }

    /** [side]: the long side of this device's screen, in pixels (no point in sending more). */
    fun start(computer: String, screen: PcScreen, side: Int) {
        val control = MirrorService.control.value
        asked = computer to control
        val sent = tell(JSONObject().put("op", "start").put("screen", screen.id).put("max", side).put("patches", true).put("control", control), computer)
        val before = _state.value.takeIf { it.computer == computer } ?: MonitorState(computer)
        _state.value = if (sent) before.copy(screens = _all.value[computer].orEmpty(), viewing = true, picture = null, showing = screen.name, note = "",
            device = screen.id == "screen", control = control, wanted = control, screenId = screen.id)
        else before.copy(note = "That one is not connected to this device.")
    }

    /** Asks [master] to control or watch [target] ([screen] for a computer's display); a null [target] ends it. */
    fun drive(master: String, target: String?, screen: PcScreen?, control: Boolean) {
        val message = JSONObject().put("type", "drive")
        if (target != null) message.put("target", target).put("control", control).put("screen", screen?.id ?: "screen")
            .put("name", screen?.name ?: MyDevices.nameOf(target)).put("w", screen?.width ?: 0).put("h", screen?.height ?: 0)
        DirectLink.send(master, message)
    }

    /** Another device of the group asked this one to control or watch a third. */
    fun driven(context: android.content.Context, from: String, m: JSONObject) {
        val target = m.optString("target")
        if (target.isEmpty()) { stop(); return }
        if (target == MyDevices.deviceId || !MyDevices.isMember(target)) return
        MirrorService.control.value = m.optBoolean("control", true)
        runCatching {
            (MirrorControl.service() ?: context).startActivity(android.content.Intent(context, com.greypaulino.switchmonitor.MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        start(target, PcScreen(m.optString("screen", "screen"), m.optString("name").take(60).ifEmpty { "Screen" }, 1, m.optInt("w"), m.optInt("h"), true), 2560)
        Remote.notice(MyDevices.nameOf(from) + " asked this device to " + if (m.optBoolean("control", true)) "control another." else "watch another.")
    }

    /** The computer's next display, when it has more than one. */
    fun next() {
        val now = _state.value
        if (now.screens.size < 2) return
        val screen = now.screens[(now.screens.indexOfFirst { it.id == now.screenId } + 1) % now.screens.size]
        start(now.computer, screen, 2560)
    }

    private var left = 0L
    private var asked: Pair<String, Boolean>? = null   // the device asked for from here, and whether to control it

    fun stop() {
        if (!_state.value.viewing) return
        asked = null
        if (_state.value.device) {
            left = android.os.SystemClock.elapsedRealtime()
            DirectLink.send(_state.value.computer, JSONObject().put("type", "mirrorStop"))
        } else tell(JSONObject().put("op", "stop"), _state.value.computer)
        _state.update { it.copy(viewing = false, picture = null) }
    }

    /** A picture of another device's screen (asked for from here, or sent by it). */
    fun deviceFrame(context: android.content.Context, from: String, name: String, m: JSONObject) {
        DirectLink.send(from, JSONObject().put("type", "mirrorAck").put("id", m.optLong("id")))
        if (android.os.SystemClock.elapsedRealtime() - left < 4000) return   // still on their way after leaving
        val picture = decode(m.optString("data")) ?: return
        val opening = !_state.value.viewing || _state.value.computer != from
        _state.update { it.copy(computer = from, viewing = true, device = true, control = m.optBoolean("control") && asked?.takeIf { a -> a.first == from }?.second != false, showing = name, picture = picture, frame = m.optLong("id"), note = "") }
        // It was sent here with the app closed or behind: it comes up (where Android lets it).
        if (opening && com.greypaulino.switchmonitor.MainActivity.current == null) runCatching {
            (MirrorControl.service() ?: context).startActivity(android.content.Intent(context, com.greypaulino.switchmonitor.MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }

    fun deviceStopped(from: String) {
        if (_state.value.computer == from) asked = null
        if (_state.value.computer == from) _state.update { it.copy(viewing = false, picture = null) }
    }

    /** A touch on the picture of another device (places are 0..1 across and down). */
    fun touch(message: JSONObject) {
        if (_state.value.device) DirectLink.send(_state.value.computer, message.put("type", "mirrorInput"))
    }

    private fun decode(data: String): Bitmap? {
        val bytes = try { Base64.decode(data, Base64.DEFAULT) } catch (_: Exception) { return null }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    /** Draws what changed over the picture there is. */
    private fun patched(w: Int, h: Int, parts: org.json.JSONArray): Bitmap? {
        if (w !in 1..4096 || h !in 1..4096) return null
        val old = _state.value.picture?.takeIf { it.isMutable && it.width == w && it.height == h }
        val target = old ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(target)
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            val piece = decode(part.optString("data")) ?: continue
            canvas.drawBitmap(piece, part.optInt("x").toFloat(), part.optInt("y").toFloat(), null)
        }
        return target
    }

    fun handle(from: String, m: JSONObject) {
        val computer = _state.value.computer
        if (m.optString("op") == "screens") {
            val list = m.optJSONArray("screens") ?: return
            val screens = (0 until list.length()).map { i -> list.getJSONObject(i).let { s -> PcScreen(s.getString("id"), s.optString("name").ifEmpty { "Monitor ${s.getInt("number")}" }, s.getInt("number"), s.getInt("w"), s.getInt("h"), s.optBoolean("main")) } }
            _all.update { it + (from to screens) }
            if (computer == from) _state.update { it.copy(note = "", screens = screens) }
            return
        }
        // Why it cannot be shown is said even before anything was chosen from it.
        if (m.optString("op") == "error" && !_state.value.viewing) { _state.value = MonitorState(from, note = m.optString("text")); return }
        if (computer.isEmpty() || !(computer == from || computer.startsWith("name:"))) return
        when (m.optString("op")) {
            "frame" -> {
                if (!_state.value.viewing) { tell(JSONObject().put("op", "stop"), computer); return }
                val parts = m.optJSONArray("parts")
                val picture = if (parts == null) decode(m.optString("data")) else patched(m.optInt("w"), m.optInt("h"), parts)
                if (picture != null) _state.update { it.copy(picture = picture, frame = m.optLong("n")) }
                tell(JSONObject().put("op", "ack").put("n", m.optLong("n")), computer)
            }
            "error" -> _state.update { it.copy(viewing = false, picture = null, note = m.optString("text")) }
            "stopped" -> _state.update { it.copy(viewing = false, picture = null, note = "The computer stopped sending that monitor.") }
        }
    }
}
