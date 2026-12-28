package com.greypaulino.switchmonitor.data

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** A saved recording: what it is called and how long it lasts. */
/** [on]: it takes its turns in the playlist. */
data class MacroClip(val name: String, val seconds: Int, val on: Boolean)

data class MacroState(
    val recording: Boolean = false,
    /** The recording in course is of the computer's own mouse, or has ended and is on its way here. */
    val fromComputer: Boolean = false,
    val waiting: Boolean = false,
    /** When the recording in course began, in [SystemClock.elapsedRealtime] milliseconds. */
    val since: Long = 0,
    /** The playlist. */
    val clips: List<MacroClip> = emptyList(),
    /** The recording the next turn plays. */
    val next: Int = 0,
    /** A recording just made, waiting for its name. */
    val naming: Int? = null,
    /** Seconds between turns. */
    val every: Int = 240,
    val repeating: Boolean = false,
    /** The next turn takes any recording, not the one after. */
    val shuffle: Boolean = false,
    /** Each wait is a few seconds more or less than [every]. */
    val jitter: Boolean = false,
    /** When the next turn comes, in [SystemClock.elapsedRealtime] milliseconds. */
    val nextAt: Long = 0,
    val playing: Boolean = false,
    val note: String = "",
)

/**
 * A playlist of recordings of this phone's mouse: every so often the next one is sent again, exactly as if
 * the finger did it. They live on the phone: the computer sees ordinary input. Recording starts where the pointer is, and the
 * computer remembers that place: before every replay the pointer walks back to it.
 */
object Macro {
    /** A recording lasts until it is saved; this only ends one that was forgotten. */
    private const val MAX_MS = 10 * 60_000L
    private const val MAX_STEPS = 20_000
    private const val MAX_CLIPS = 10
    /** How far off a replay may begin, in pixels. */
    private const val OFF = 6

    /** A turn is left out when the person used the mouse of the app this recently. */
    private const val HANDS_OFF_MS = 10_000L

    private class Step(val at: Long, val op: JSONObject)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(MacroState())
    val state: StateFlow<MacroState> = _state

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences
    /** One recording, the computer it was made on and the monitor layout that computer had. */
    private class Clip(val id: Long, val name: String, val pc: String, val screens: String, val steps: List<Step>, val on: Boolean = true, val changed: Long = id) {
        fun with(name: String = this.name, pc: String = this.pc, on: Boolean = this.on) = Clip(id, name, pc, screens, steps, on, System.currentTimeMillis())
    }

    @Volatile private var saved = listOf<Clip>()
    /** The computer whose recordings are listed, and the one the playlist is repeating on. */
    @Volatile private var view = ""
    @Volatile private var repeatOn = ""
    private var target = ""
    private val taking = ArrayList<Step>()
    private var startedAt = 0L
    private var takingId = 0L
    private var takingFor = ""
    private var takingScreens = ""
    @Volatile private var recording = false
    @Volatile private var lastHand = 0L
    private var limit: Job? = null
    private var repeat: Job? = null
    private var playing: Job? = null
    private var awake: android.os.PowerManager.WakeLock? = null
    private var radio: android.net.wifi.WifiManager.WifiLock? = null

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences("switchmonitor", Context.MODE_PRIVATE)
        saved = try {
            val list = JSONArray(prefs.getString("macros", null) ?: "[]")
            (0 until list.length()).map { list.getJSONObject(it) }.map { c ->
                val steps = c.getJSONArray("steps")
                Clip(c.optLong("id"), c.optString("name").ifEmpty { "Record" }, c.optString("target"), c.optString("screens"), (0 until steps.length()).map { steps.getJSONObject(it).let { s -> Step(s.getLong("t"), s.getJSONObject("op")) } }, c.optBoolean("on", true), c.optLong("changed", c.optLong("id")))
            }
        } catch (_: Exception) { emptyList() }
        _state.value = MacroState(every = prefs.getInt("macroEvery", prefs.getInt("macroMinutes", 4) * 60), shuffle = prefs.getBoolean("macroShuffle", false), jitter = prefs.getBoolean("macroJitter", false))
        repeatOn = prefs.getString("macroRepeatPc", "") ?: ""
        try {
            val marks = JSONObject(prefs.getString("macrosGone", null) ?: "{}")
            for (key in marks.keys()) marks.getJSONObject(key).let { gone[key.toLong()] = it.getLong("changed") to it.getString("pc") }
        } catch (_: Exception) { }
        look(Remote.aimedComputer(Remote.ui.value))
        scope.launch { beat() }
        scope.launch { Remote.ui.map { Remote.aimedComputer(it) }.distinctUntilChanged().collect { look(it) } }
        // A computer within reach again (or another one aimed at): the recordings are compared with it.
        scope.launch {
            Remote.ui.map { Triple(Remote.aimedComputer(it), it.phase, it.available.keys.toSet()) }.distinctUntilChanged().collect {
                delay(1500)
                ask()
            }
        }
        if (prefs.getBoolean("macroRepeat", false)) {
            stayAwake()
            _state.update { it.copy(repeating = repeatOn == view) }
            schedule()
            Remote.refreshService()
        }
    }

    /** Shows the recordings of another computer. */
    @Synchronized
    private fun look(computer: String) {
        if (computer.isEmpty()) return
        if (recording && computer != view) stopRecording()
        view = computer
        // Recordings of older versions that do not say where they were made belong to the first computer seen.
        if (saved.any { it.pc.isEmpty() }) { saved = saved.map { if (it.pc.isEmpty()) it.with(pc = view) else it }; save() }
        if (repeatOn.isEmpty()) repeatOn = view
        _state.update { it.copy(clips = playlist(), next = nextIndex(view), naming = null, note = "") }
        refresh()
    }

    private fun repeatArmed() = prefs.getBoolean("macroRepeat", false)

    /** A playlist is repeating, on the computer listed or on another. */
    val armed: Boolean get() = ::prefs.isInitialized && repeatArmed()

    private fun of(computer: String) = saved.filter { it.pc == computer }

    /** The turn of a computer's playlist: the recording kept as next, or the first one in the playlist. */
    private fun nextIndex(computer: String): Int {
        val list = of(computer)
        val at = list.indexOfFirst { it.id == prefs.getLong("macroNext:$computer", 0L) }
        if (at >= 0 && list[at].on) return at
        return list.indexOfFirst { it.on }.coerceAtLeast(0)
    }

    private fun setNext(computer: String, id: Long) {
        prefs.edit().putLong("macroNext:$computer", id).apply()
        if (computer == view) _state.update { it.copy(next = nextIndex(view)) }
    }

    /** The recording at [index] of the listed ones. */
    private fun listed(index: Int) = of(view).getOrNull(index)

    private fun playlist() = of(view).map { MacroClip(it.name, (it.steps.last().at / 1000).toInt().coerceAtLeast(1), it.on) }

    private fun save() {
        val list = JSONArray()
        for (clip in saved) {
            val steps = JSONArray()
            for (s in clip.steps) steps.put(JSONObject().put("t", s.at).put("op", s.op))
            list.put(JSONObject().put("id", clip.id).put("name", clip.name).put("target", clip.pc).put("screens", clip.screens).put("steps", steps).put("on", clip.on).put("changed", clip.changed))
        }
        prefs.edit().putString("macros", list.toString()).apply()
    }

    @Synchronized
    fun delete(index: Int) {
        val clip = listed(index) ?: return
        saved = saved.filter { it !== clip }
        save()
        forget(clip.id, System.currentTimeMillis(), clip.pc)
        send(clip.id)
        _state.update { it.copy(clips = playlist(), next = nextIndex(view), naming = null, note = "") }
        settle()
    }

    /** Puts a recording in the playlist or takes it out; it stays saved, and can still be played by hand. */
    @Synchronized
    fun include(index: Int, on: Boolean) {
        val clip = listed(index) ?: return
        saved = saved.map { if (it === clip) it.with(on = on) else it }
        save()
        send(clip.id)
        _state.update { it.copy(clips = playlist(), next = nextIndex(view), note = "") }
        settle()
    }

    /** With nothing left in the playlist that is repeating, there is nothing to repeat. */
    private fun settle() {
        if (repeatArmed() && of(repeatOn).none { it.on }) disarm()
    }

    // ---- The timing and the random switches are one for the group: the last change made is the one everywhere ----

    private fun tellSettings() {
        val at = prefs.getLong("macroSetAt", 0L)
        if (at == 0L) return   // never touched here: nothing to say over what the others have
        tell(JSONObject().put("op", "set").put("at", at).put("every", _state.value.every).put("shuffle", _state.value.shuffle).put("jitter", _state.value.jitter), view)
    }

    private fun changedHere() {
        prefs.edit().putLong("macroSetAt", System.currentTimeMillis()).apply()
        tellSettings()
    }

    private fun heardSettings(m: JSONObject) {
        val at = m.optLong("at")
        if (at <= prefs.getLong("macroSetAt", 0L)) return
        applyShuffle(m.optBoolean("shuffle"))
        applyJitter(m.optBoolean("jitter"))
        applyEvery(m.optInt("every", _state.value.every))
        prefs.edit().putLong("macroSetAt", at).apply()
    }

    fun setShuffle(on: Boolean) {
        applyShuffle(on)
        changedHere()
    }

    private fun applyShuffle(on: Boolean) {
        if (on == _state.value.shuffle) return
        prefs.edit().putBoolean("macroShuffle", on).apply()
        _state.update { it.copy(shuffle = on) }
        val list = of(view)
        if (on && list.size > 1) list.getOrNull(after(view, nextIndex(view)))?.let { setNext(view, it.id) }
    }

    /** The recording of the playlist whose turn comes after [index]: the following one, or with shuffle any other. */
    private fun after(computer: String, index: Int): Int {
        val list = of(computer)
        val on = list.indices.filter { list[it].on }
        if (on.isEmpty()) return index
        if (_state.value.shuffle) return on.filter { it != index }.randomOrNull() ?: on.first()
        return on.firstOrNull { it > index } ?: on.first()
    }

    /** The recording the next turn starts from. */
    fun select(index: Int) {
        val clip = listed(index) ?: return
        setNext(view, clip.id)
        _state.update { it.copy(note = "") }
    }

    // ---- The group shares the recordings: each computer keeps its own, the devices take from it and give to it ----

    /** Deleted recordings: when, and of which computer. */
    private val gone = HashMap<Long, Pair<Long, String>>()

    private fun forget(id: Long, at: Long, pc: String) {
        gone[id] = at to pc
        val marks = JSONObject()
        for ((key, mark) in gone.entries.sortedByDescending { it.value.first }.take(100)) marks.put(key.toString(), JSONObject().put("changed", mark.first).put("pc", mark.second))
        prefs.edit().putString("macrosGone", marks.toString()).apply()
    }

    /** To the other phones and tablets, through the computer the recording is of. */
    private fun tell(message: JSONObject, pc: String): Boolean {
        val ui = Remote.ui.value
        if (!ui.inGroup || pc.isEmpty() || pc.startsWith("name:")) return false
        // Any computer that passes it on will do: the one the recording is of may be an older version, or off.
        val via = Remote.relay(pc) ?: return false
        return Remote.tellComputer(message.put("type", "macros").put("pc", pc), via)
    }

    /** Says what this device has, computer by computer; the others answer with what is newer and ask for what they lack. */
    @Synchronized
    private fun ask() {
        tellSettings()
        for (pc in (saved.map { it.pc } + gone.values.map { it.second } + view).distinct()) {
            val items = JSONArray()
            for (clip in of(pc)) items.put(JSONObject().put("id", clip.id).put("changed", clip.changed).put("gone", false))
            for ((id, mark) in gone) if (mark.second == pc) items.put(JSONObject().put("id", id).put("changed", mark.first).put("gone", true))
            tell(JSONObject().put("op", "index").put("items", items), pc)
        }
    }

    /** One recording, or its deletion, to the computer it belongs to. */
    private fun send(id: Long) {
        val clip = saved.firstOrNull { it.id == id }
        if (clip != null) {
            val steps = JSONArray()
            for (s in clip.steps) steps.put(JSONObject().put("t", s.at).put("op", s.op))
            tell(JSONObject().put("op", "put").put("clip", JSONObject().put("id", clip.id).put("changed", clip.changed).put("gone", false)
                .put("name", clip.name).put("screens", clip.screens).put("on", clip.on).put("z", pack(steps.toString()))), clip.pc)
        } else gone[id]?.let { (at, pc) -> tell(JSONObject().put("op", "put").put("clip", JSONObject().put("id", id).put("changed", at).put("gone", true)), pc) }
    }

    private fun pack(text: String): String {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(out).use { it.write(text.toByteArray()) }
        return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    }

    private fun unpack(text: String): JSONArray =
        JSONArray(java.util.zip.GZIPInputStream(android.util.Base64.decode(text, android.util.Base64.NO_WRAP).inputStream()).use { it.readBytes().decodeToString() })

    /** What another phone or tablet of the group says about the recordings of a computer. */
    @Synchronized
    fun shared(message: JSONObject) {
        val pc = message.optString("pc")
        if (pc.isEmpty()) return
        when (message.optString("op")) {
            "index" -> {
                val list = message.optJSONArray("items") ?: return
                val there = HashMap<Long, Long>()
                var lost = false
                for (i in 0 until list.length()) {
                    val item = list.getJSONObject(i)
                    val id = item.getLong("id")
                    val changed = item.getLong("changed")
                    there[id] = changed
                    val here = saved.firstOrNull { it.id == id }?.changed ?: gone[id]?.first ?: 0L
                    if (changed <= here) continue
                    if (item.optBoolean("gone")) {
                        forget(id, changed, pc)
                        if (saved.any { it.id == id }) { saved = saved.filter { it.id != id }; lost = true }
                    } else tell(JSONObject().put("op", "get").put("id", id), pc)
                }
                if (lost) { save(); shownAgain() }
                for (clip in of(pc)) if (clip.changed > (there[clip.id] ?: 0L)) send(clip.id)
                for ((id, mark) in gone.entries.toList()) if (mark.second == pc && id in there && mark.first > there.getValue(id)) send(id)
            }
            "get" -> send(message.optLong("id"))
            "state" -> heardElsewhere(pc, message)
            "set" -> heardSettings(message)
            // Stopped from another device.
            "stop" -> if (armed && repeatOn == pc) disarm() else if (playingOn == pc) playing?.cancel()
            "put" -> {
                val c = message.optJSONObject("clip") ?: return
                val id = c.optLong("id")
                val changed = c.optLong("changed")
                if (changed <= (saved.firstOrNull { it.id == id }?.changed ?: gone[id]?.first ?: 0L)) return
                if (c.optBoolean("gone")) {
                    forget(id, changed, pc)
                    if (saved.any { it.id == id }) { saved = saved.filter { it.id != id }; save(); shownAgain() }
                    return
                }
                val steps = try {
                    unpack(c.getString("z")).let { a -> (0 until minOf(a.length(), MAX_STEPS)).map { a.getJSONObject(it).let { s -> Step(s.getLong("t"), s.getJSONObject("op")) } } }
                } catch (_: Exception) { return }
                if (steps.isEmpty()) return
                val clip = Clip(id, c.optString("name").ifEmpty { "Record" }, pc, c.optString("screens"), steps, c.optBoolean("on", true), changed)
                saved = if (saved.any { it.id == id }) saved.map { if (it.id == id) clip else it } else (saved + clip).sortedBy { it.id }
                save()
                shownAgain()
            }
        }
    }

    /** The list changed from outside: what is shown follows, and a playlist left with nothing stops. */
    private fun shownAgain() {
        _state.update { it.copy(clips = playlist(), next = nextIndex(view), naming = null) }
        settle()
    }

    // ---- One playback on each computer: what one device is running shows, and stops, on all of them ----

    /** What another device of the group is running on a computer. */
    private class Elsewhere(val by: String, val repeating: Boolean, val playing: Boolean, val nextAt: Long, val since: Long, val heard: Long)

    private val elsewhere = java.util.concurrent.ConcurrentHashMap<String, Elsewhere>()
    /** The computer this device is playing on just now, and when the next turn of its own playlist comes. */
    @Volatile private var playingOn = ""
    @Volatile private var myNextAt = 0L
    private var since = 0L
    /** A state not heard again in this long is over (that device went away). */
    private const val STALE_MS = 12_000L

    private fun there(computer: String) = elsewhere[computer]?.takeIf { SystemClock.elapsedRealtime() - it.heard < STALE_MS }

    /** Tells the group what this device runs on [computer] (or that it runs nothing there). */
    private fun announce(computer: String) {
        val mine = armed && repeatOn == computer
        tell(JSONObject().put("op", "state").put("by", MyDevices.deviceId).put("repeating", mine).put("playing", playingOn == computer)
            .put("wait", if (mine) maxOf(0L, myNextAt - SystemClock.elapsedRealtime()) else 0L).put("since", since), computer)
    }

    /** The buttons and the countdown show what runs on the computer listed, whichever device runs it. */
    private fun refresh() {
        val other = there(view)
        val mine = armed && repeatOn == view
        _state.update {
            it.copy(
                repeating = mine || other?.repeating == true,
                playing = playingOn == view || other?.playing == true,
                nextAt = if (mine) myNextAt else other?.nextAt ?: 0L,
            )
        }
    }

    /** Says again what is running while it runs, and lets go of what is no longer heard. */
    private suspend fun beat() {
        var ticks = 0
        while (true) {
            delay(1_000)
            // What this device has is told again now and then: one that arrives later, or lacks something, takes it.
            if (++ticks % 10 == 0) ask()
            if (ticks % 4 == 0) for (pc in listOf(if (armed) repeatOn else "", playingOn).filter { it.isNotEmpty() }.distinct()) announce(pc)
            if (elsewhere.isNotEmpty()) {
                elsewhere.entries.removeAll { SystemClock.elapsedRealtime() - it.value.heard >= STALE_MS }
                refresh()
            }
        }
    }

    private fun heardElsewhere(pc: String, m: JSONObject) {
        val by = m.optString("by")
        if (by.isEmpty() || by == MyDevices.deviceId) return
        val repeating = m.optBoolean("repeating")
        val playing = m.optBoolean("playing")
        val theirs = m.optLong("since")
        val now = SystemClock.elapsedRealtime()
        if (repeating || playing) elsewhere[pc] = Elsewhere(by, repeating, playing, now + m.optLong("wait"), theirs, now)
        else if (elsewhere[pc]?.by == by) elsewhere.remove(pc)
        // Both started one: the one started last stays.
        if (repeating && armed && repeatOn == pc && theirs > since) disarm()
        refresh()
    }

    /** Every input the person makes goes through here (the replays do not). */
    fun heard(op: JSONObject) {
        val kind = op.optString("op")
        // The pinch to zoom holds Ctrl while it turns the wheel.
        if (kind != "move" && kind != "at" && kind != "btn" && kind != "wheel" && !(kind == "key" && op.optInt("vk") == 0x11)) return
        lastHand = SystemClock.elapsedRealtime()
        if (!recording || _state.value.fromComputer) return
        synchronized(taking) { if (taking.size < MAX_STEPS) taking.add(Step(lastHand - startedAt, JSONObject(op.toString()))) }
    }

    @Synchronized
    fun record(fromComputer: Boolean = false) {
        if (recording || _state.value.waiting) return
        if (of(view).size >= MAX_CLIPS) {
            _state.update { it.copy(note = "There are $MAX_CLIPS recordings already: delete one first.") }
            return
        }
        // Recording ends what was playing.
        if (_state.value.repeating) setRepeating(false)
        playing?.cancel()
        synchronized(taking) { taking.clear() }
        target = Remote.ui.value.target
        val computer = view
        takingFor = computer
        takingScreens = Remote.screensOf(computer)
        // The computer keeps where the pointer is now, under the id of the recording to be.
        takingId = System.currentTimeMillis()
        if (fromComputer) {
            if (!Remote.tellComputer(JSONObject().put("type", "record").put("on", true).put("id", takingId), target)) {
                _state.update { it.copy(note = "That computer is not connected to this device.") }
                return
            }
        } else Remote.sendRecorded(JSONObject().put("op", "mark").put("id", takingId), target)
        startedAt = SystemClock.elapsedRealtime()
        recording = true
        _state.update { it.copy(recording = true, fromComputer = fromComputer, since = startedAt, note = "") }
        limit = scope.launch { delay(MAX_MS); stopRecording() }
    }

    @Synchronized
    fun stopRecording() {
        if (!recording) return
        recording = false
        limit?.cancel()
        if (_state.value.fromComputer) {
            // The computer has the steps: it sends them when told to stop.
            val told = Remote.tellComputer(JSONObject().put("type", "record").put("on", false).put("id", takingId), target)
            _state.update { it.copy(recording = false, waiting = told, note = if (told) "" else "The connection to the computer was lost.") }
            val asked = takingId
            if (told) scope.launch {
                delay(8_000)
                if (takingId == asked && _state.value.waiting) _state.update { it.copy(waiting = false, note = "The computer did not answer: update SwitchMonitor there.") }
            }
            return
        }
        keep(synchronized(taking) { taking.toList() })
    }

    /** The computer's mouse, as it was recorded over there. */
    @Synchronized
    fun recorded(message: JSONObject) {
        if (!_state.value.waiting || message.optLong("id") != takingId) return
        val list = message.optJSONArray("steps") ?: JSONArray()
        _state.update { it.copy(waiting = false) }
        keep((0 until minOf(list.length(), MAX_STEPS)).map { list.getJSONObject(it).let { s -> Step(s.getLong("t"), s.getJSONObject("op")) } })
    }

    private fun keep(steps: List<Step>) {
        if (steps.isEmpty()) {
            _state.update { it.copy(recording = false, note = "Nothing was recorded.") }
            return
        }
        // The wait before the first movement is left out.
        val first = steps.first().at
        saved = saved + Clip(takingId, "Record ${of(takingFor).size + 1}", takingFor, takingScreens, steps.map { Step(it.at - first, it.op) })
        save()
        send(takingId)
        _state.update { it.copy(recording = false, clips = playlist(), naming = if (takingFor == view) of(view).lastIndex else null, note = "") }
    }

    @Synchronized
    fun rename(index: Int, name: String) {
        val clean = name.trim().take(30)
        val clip = listed(index)
        if (clip != null && clean.isNotEmpty()) {
            saved = saved.map { if (it === clip) it.with(name = clean) else it }
            save()
            send(clip.id)
        }
        _state.update { it.copy(clips = playlist(), naming = null) }
    }

    fun setEvery(seconds: Int) {
        val before = _state.value.every
        applyEvery(seconds)
        if (_state.value.every != before) changedHere()
    }

    private fun applyEvery(seconds: Int) {
        val v = seconds.coerceIn(30, 30 * 60)
        if (v == _state.value.every) return
        prefs.edit().putInt("macroEvery", v).apply()
        _state.update { it.copy(every = v) }
        // Only the device that runs the playlist times it (the others just show it).
        if (armed) schedule()
    }

    /** Repeats the playlist of the computer listed (ending the one of another), or stops. */
    @Synchronized
    fun setRepeating(on: Boolean) {
        if (!on) {
            // Run by another device: it is asked to stop.
            if (!(armed && repeatOn == view) && there(view) != null) {
                tell(JSONObject().put("op", "stop"), view)
                elsewhere.remove(view)
                refresh()
            } else disarm()
            return
        }
        if (of(view).none { it.on }) {
            _state.update { it.copy(note = "Check a recording in the list first.") }
            return
        }
        playing?.cancel()
        repeatOn = view
        prefs.edit().putBoolean("macroRepeat", true).putString("macroRepeatPc", view).apply()
        since = System.currentTimeMillis()
        myNextAt = 0L
        _state.update { it.copy(note = "") }
        stayAwake()
        schedule()
        announce(view)
        refresh()
        Remote.refreshService()
    }

    private fun disarm() {
        prefs.edit().putBoolean("macroRepeat", false).apply()
        _state.update { it.copy(note = "") }
        repeat?.cancel()
        playing?.cancel()
        announce(repeatOn)
        refresh()
        sleep()
        Remote.refreshService()
    }

    /** The wait to the next turn: the interval, or with [MacroState.jitter] up to 15 s (never more than a quarter of it) off, never exact. */
    private fun waitMs(state: MacroState): Long {
        val exact = state.every * 1000L
        if (!state.jitter) return exact
        val most = minOf(15_000L, exact / 4)
        val off = kotlin.random.Random.nextLong(2_000L, most + 1)
        return exact + if (kotlin.random.Random.nextBoolean()) off else -off
    }

    @Synchronized
    fun setJitter(on: Boolean) {
        applyJitter(on)
        changedHere()
    }

    private fun applyJitter(on: Boolean) {
        if (on == _state.value.jitter) return
        prefs.edit().putBoolean("macroJitter", on).apply()
        _state.update { it.copy(jitter = on) }
        if (armed) schedule()
    }

    private fun schedule() {
        repeat?.cancel()
        repeat = scope.launch {
            while (true) {
                // The count starts when the recording before has finished playing.
                playing?.join()
                val wait = waitMs(_state.value)
                myNextAt = SystemClock.elapsedRealtime() + wait
                announce(repeatOn)
                refresh()
                delay(wait)
                if (SystemClock.elapsedRealtime() - lastHand < HANDS_OFF_MS) _state.update { it.copy(note = "Skipped a turn: the mouse was in use.") }
                else start(repeatOn, nextIndex(repeatOn))
            }
        }
    }

    /** Plays one recording of the playlist, by default the one whose turn it is, and moves the turn to the one after it. */
    fun play(index: Int = _state.value.next) {
        start(view, index)
        // Played by hand while repeating: the count begins again after it.
        if (_state.value.repeating) schedule()
    }

    @Synchronized
    private fun start(computer: String, index: Int) {
        val clip = of(computer).getOrNull(index) ?: return
        if (recording || playing?.isActive == true) return
        if (there(computer)?.playing == true) {
            _state.update { it.copy(note = "Another device is playing on this computer.") }
            return
        }
        val now = Remote.screensOf(computer)
        if (clip.screens.isNotEmpty() && now.isNotEmpty() && clip.screens != now) {
            _state.update { it.copy(note = "\"${clip.name}\" was made with other monitors: not played.") }
            setNext(computer, of(computer).getOrNull(after(computer, index))?.id ?: clip.id)
            return
        }
        playing = scope.launch {
            playingOn = computer
            announce(computer)
            _state.update { it.copy(note = "") }
            refresh()
            try {
                if (play(clip)) of(computer).getOrNull(after(computer, index))?.let { setNext(computer, it.id) }
                else _state.update { it.copy(note = "Not connected: \"${clip.name}\" was not played.") }
            } finally {
                playingOn = ""
                announce(computer)
                refresh()
            }
        }
    }

    /** One recording from start to end; false when its computer is not connected. */
    private suspend fun play(clip: Clip): Boolean {
        // The one this device is connected to needs no address.
        val ui = Remote.ui.value
        if (clip.pc.startsWith("name:") && clip.pc != "name:${ui.computer}") return false
        val to = if (clip.pc.startsWith("name:") || clip.pc == ui.gateway) "" else clip.pc
        val held = HashSet<String>()
        var ctrl = false
        try {
            // Back to where the recording began, never quite to the same spot.
            val offX = kotlin.random.Random.nextInt(-OFF, OFF + 1)
            val offY = kotlin.random.Random.nextInt(-OFF, OFF + 1)
            val ms = kotlin.random.Random.nextInt(500, 1100)
            if (!Remote.sendRecorded(JSONObject().put("op", "home").put("id", clip.id).put("dx", offX).put("dy", offY).put("ms", ms), to)) return false
            delay(ms + 150L)
            val start = SystemClock.elapsedRealtime()
            for (s in clip.steps) {
                delay(s.at - (SystemClock.elapsedRealtime() - start))
                when (s.op.optString("op")) {
                    "btn" -> if (s.op.optBoolean("down")) held.add(s.op.optString("b")) else held.remove(s.op.optString("b"))
                    "key" -> ctrl = !s.op.optBoolean("up")
                }
                // A place recorded with the air mouse varies a little too (about 30 of 65535 to the pixel).
                val op = JSONObject(s.op.toString())
                if (op.optString("op") == "at") op.put("x", (op.optInt("x") + offX * 30).coerceIn(0, 65535)).put("y", (op.optInt("y") + offY * 30).coerceIn(0, 65535))
                if (op.optString("op") == "to") op.put("id", clip.id).put("dx", op.optInt("dx") + offX).put("dy", op.optInt("dy") + offY)
                if (!Remote.sendRecorded(op, to)) return false
            }
            return true
        } finally {
            // A replay cut short never leaves a button or Ctrl held on the computer.
            for (b in held) Remote.sendRecorded(JSONObject().put("op", "btn").put("b", b).put("down", false), to)
            if (ctrl) Remote.sendRecorded(JSONObject().put("op", "key").put("vk", 0x11).put("up", true), to)
            Remote.sendRecorded(JSONObject().put("op", "snapoff"), to)
        }
    }

    /** The timer and the connection go on with the screen off. */
    private fun stayAwake() {
        if (awake?.isHeld == true) return
        awake = appContext.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SwitchMonitor:macro").apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        radio = appContext.getSystemService(android.net.wifi.WifiManager::class.java)
            .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SwitchMonitor:macro").apply { setReferenceCounted(false); acquire() }
    }

    private fun sleep() {
        awake?.let { if (it.isHeld) it.release() }
        radio?.let { if (it.isHeld) it.release() }
        awake = null
        radio = null
    }
}
