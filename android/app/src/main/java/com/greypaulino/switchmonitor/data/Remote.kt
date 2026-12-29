package com.greypaulino.switchmonitor.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class Phase {
    /** No computer chosen yet: the search screen. */
    Choose,
    /** Opening the connection to the chosen computer. */
    Connecting,
    /** Connected, but this phone is not paired with that computer: type the code. */
    NeedCode,
    /** Connected and paired: the control screen. */
    Connected,
    /** The chosen computer can't be reached right now (it retries on its own). */
    Offline,
}

/**
 * How the air mouse feels: how little turn covers the screen (to the sides and up/down), smoothing, the tremor ignored (degrees)
 * and the tilt that means the middle of the screen (degrees above level).
 */
data class AirTune(
    val side: Float = 1f, val up: Float = 1f, val smooth: Float = 0.5f, val still: Float = 0.2f,
    val flipSide: Boolean = false, val flipUp: Boolean = false, val rest: Float = 0f,
    /** The pointer holds on to buttons, fields and links ("snap"), instead of going just where the hand points. */
    val snap: Boolean = false,
    /** The colour of the circle and border in snap mode, "#RRGGBB". */
    val color: String = SNAP_COLORS[0],
)

val SNAP_COLORS = listOf("#7FC8FF", "#4CD97B", "#FFD54A", "#FF9F45", "#FF7AB6", "#FFFFFF")

data class RemoteUi(
    val phase: Phase = Phase.Choose,
    val host: String? = null,
    val computer: String? = null,
    val state: PcState? = null,
    val found: List<Found> = emptyList(),
    /** Computers this phone is paired with (its token is kept), newest first. */
    val paired: List<Found> = emptyList(),
    val searching: Boolean = false,
    /** USB tethering (a cable to a computer) is on. */
    val cable: Boolean = false,
    val message: String? = null,
    /** This phone belongs to "My devices" (the group of the person's computers and phones). */
    val inGroup: Boolean = false,
    /** What the person called the group ("" = not named yet). */
    val groupName: String = "",
    /** The computers of that group (their address is found by the search). */
    val group: List<Found> = emptyList(),
    /** Waiting for the computer's person to allow this phone into the group. */
    val enrolling: Boolean = false,
    /** The 4-digit number of this connection: the computer shows the same one when it asks to allow this phone. */
    val verification: String = "",
    /** The device id of the computer this phone is connected through (a member of the group). */
    val gateway: String = "",
    /** The computer of the group the mouse and keyboard act on ("" = the one connected). */
    val target: String = "",
    /** What each computer (by device id) offers to open or close, as last asked. */
    val apps: Map<String, AppsList> = emptyMap(),
    /** The favorite programs of each computer (kept on this phone). */
    val favorites: Map<String, List<AppItem>> = emptyMap(),
    /** The mouse: pointer and scroll speed (1 = as is). */
    val pointerSpeed: Float = 1f,
    val scrollSpeed: Float = 1f,
    val air: AirTune = AirTune(),
    /** Brightness moves together across the whole group (the chain / link button with several computers). */
    val chain: Boolean = false,
    /** What is copied on this phone is shared with the group, and theirs here (needs the switch on the computers too). */
    val clipboard: Boolean = false,
    /** The computers are told which access point this phone hears, and how strong (the Presence section). */
    /** The computers may set this device's screen brightness. */
    val screen: Boolean = false,
    /** Others of the group may use the mouse on this device and ask to see its screen. */
    val others: Boolean = false,
    /** The brightness sharing switches itself on while this device shows spacedesk of a computer. */
    val screenAuto: Boolean = false,
    /** The icons of the favorite programs, by "device id|program". */
    val icons: Map<String, android.graphics.Bitmap> = emptyMap(),
    /** The computers of the group that answer right now (device id → it is a laptop). The mouse and Remote tabs list only these. */
    val available: Map<String, Boolean> = emptyMap(),
    /** Phones and tablets of the group sharing their brightness, reached directly (id to name). The mouse and Remote do not act on them. */
    val devices: Map<String, String> = emptyMap(),
    /** What the program that plays media is doing on each computer (device id): silenced, audible, playing. */
    val media: Map<String, MediaState> = emptyMap(),
    /** How this phone connects: "none" (the start screen asks), "group" (My devices) or "computer" (one computer, by pairing code). */
    val mode: String = "none",
    /** The computer this phone is connected to has sent its challenge: a code can be answered now. */
    val ready: Boolean = false,
) {
    /** The app works for the whole group: it connects by itself to the computers of My devices and has no chosen computer. */
    val groupMode: Boolean get() = inGroup && mode == "group"

    /** The phone chose the group but is not in it yet: it waits for the code of a computer of the group. */
    val joiningGroup: Boolean get() = mode == "group" && !inGroup

    /** The computers of the group that answer right now. */
    fun liveGroup(): List<Found> = group.filter { it.deviceId in available } + devices.map { Found(it.value, "", Remote.DEFAULT_PORT, it.key) }
}

/**
 * The one connection to the SwitchMonitor computer, shared by the app (and later the widgets, notification and tile).
 * Protocol: ws://<computer>:47820/ws, JSON both ways; see RemoteServer/PhoneBridge on the PC.
 */
object Remote {
    const val DEFAULT_PORT = 47820

    private lateinit var appContext: Context
    private lateinit var prefs: SharedPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Small messages (a pointer step) go out at once instead of waiting to be bundled with the next one (Nagle's algorithm).
    private val noDelay = object : javax.net.SocketFactory() {
        private val base = javax.net.SocketFactory.getDefault()
        private fun <T : java.net.Socket> T.fast(): T = apply { tcpNoDelay = true }
        override fun createSocket() = base.createSocket().fast()
        override fun createSocket(host: String?, port: Int) = base.createSocket(host, port).fast()
        override fun createSocket(host: String?, port: Int, local: java.net.InetAddress?, localPort: Int) = base.createSocket(host, port, local, localPort).fast()
        override fun createSocket(host: java.net.InetAddress?, port: Int) = base.createSocket(host, port).fast()
        override fun createSocket(address: java.net.InetAddress?, port: Int, local: java.net.InetAddress?, localPort: Int) = base.createSocket(address, port, local, localPort).fast()
    }
    private val client = OkHttpClient.Builder()
        .socketFactory(noDelay)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    private val _ui = MutableStateFlow(RemoteUi())
    val ui: StateFlow<RemoteUi> = _ui

    // The computer has proved who it is (welcome / memberWelcome checked, or the pairing this phone started finished): only then are
    // its states, clipboard, files and program lists believed. Before that, a device pretending to be it could push anything.
    @Volatile private var verified = false
    @Volatile private var pairingSent = false
    @Volatile private var socket: SecureSocket? = null
    @Volatile private var wanted = false
    private var retry: Job? = null
    private var messageClear: Job? = null

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        prefs = appContext.getSharedPreferences("switchmonitor", Context.MODE_PRIVATE)
        MyDevices.init(appContext)
        MirrorControl.ensure(appContext)
        watchCable()
        Macro.init(appContext)
        // 0.1 kept one token for the current computer only.
        prefs.getString("token", null)?.let { old ->
            val host = prefs.getString("host", null)
            if (host != null) keep(prefs.getString("computer", null) ?: host, host, prefs.getInt("port", DEFAULT_PORT), old)
            prefs.edit().remove("token").apply()
        }
        val saved = loadFavorites()
        _ui.update {
            it.copy(favorites = saved, air = loadAir(), pointerSpeed = prefs.getFloat("pointerSpeed", 1f), scrollSpeed = prefs.getFloat("scrollSpeed", 1f),
                chain = prefs.getBoolean("chain", false), clipboard = prefs.getBoolean("clipboardShare", false), screen = prefs.getBoolean("screenShare", false), others = prefs.getBoolean("others", prefs.getBoolean("screenShare", false)), screenAuto = prefs.getBoolean("screenAuto", false), icons = loadIcons(saved))
        }
        val host = prefs.getString("host", null)
        // A known computer starts as Connecting, so the first frame is already the control screen (not the search).
        _ui.update { it.copy(phase = if (host != null) Phase.Connecting else it.phase, host = host, computer = prefs.getString("computer", null), paired = pairedList(), inGroup = MyDevices.inGroup(), groupName = MyDevices.groupName(), group = groupList(), mode = initialMode()) }
        // Until now one switch did both: what it was stays for each, from here on apart.
        prefs.edit().putBoolean("others", _ui.value.others).apply()
        DirectScreens.dims = _ui.value.screen
        if (_ui.value.screen || _ui.value.others) DirectScreens.listen(appContext, true)
        DirectLink.received = ::directMessage
        scope.launch { DirectScreens.screens.collect { rebuild() } }
        latest = prefs.getString("lastState", null)?.let { try { parseState(JSONObject(it)).let { s -> s.copy(displays = s.displays.filter { d -> !d.remote }) } } catch (_: Exception) { null } }
    }

    /** The way this phone connects: what was chosen last; for an older install, the group when it is in one, else the saved computer. */
    private fun initialMode(): String {
        prefs.getString("mode", null)?.let { return it }
        return if (MyDevices.inGroup() && !prefs.getBoolean("manual", false)) "group" else if (prefs.getString("host", null) != null) "computer" else "none"
    }

    private fun setMode(mode: String) {
        prefs.edit().putString("mode", mode).apply()
        _ui.update { it.copy(mode = mode) }
    }

    private val savedHost get() = prefs.getString("host", null)
    private val savedPort get() = prefs.getInt("port", DEFAULT_PORT)

    // ---- Paired computers: name, last address and token of each, so switching computers never needs a new code ----

    /** The paired computers with their tokens, sealed with the Keystore (see Vault); older plain lists are sealed on read. */
    private fun pairedJson(): org.json.JSONArray {
        val text = prefs.getString("computersSealed", null)?.let { Vault.open(it) }
            ?: prefs.getString("computers", null)?.also { plain -> saveComputers(plain) }
            ?: "[]"
        return try { org.json.JSONArray(text) } catch (_: Exception) { org.json.JSONArray() }
    }

    private fun saveComputers(json: String) {
        val sealed = Vault.seal(json) ?: return
        prefs.edit().putString("computersSealed", sealed).remove("computers").apply()
    }

    private fun pairedList(): List<Found> {
        val a = pairedJson()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { Found(it.optString("name"), it.optString("host"), it.optInt("port", DEFAULT_PORT)) }
    }

    /** The token for this computer: found by its name (its address can change), else by its address. */
    private fun tokenFor(name: String?, host: String): String? {
        val a = pairedJson()
        val all = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        val entry = all.firstOrNull { name != null && it.optString("name").equals(name, ignoreCase = true) }
            ?: all.firstOrNull { it.optString("host") == host }
        return entry?.optString("token")?.takeIf { it.isNotEmpty() }
    }

    /** Remembers (or refreshes) a paired computer; a null token keeps the one already saved. */
    private fun keep(name: String, host: String, port: Int, token: String?) {
        val a = pairedJson()
        val rest = org.json.JSONArray()
        var oldToken: String? = null
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (o.optString("name").equals(name, ignoreCase = true) || o.optString("host") == host) oldToken = oldToken ?: o.optString("token")
            else rest.put(o)
        }
        val t = token ?: oldToken ?: return
        val list = org.json.JSONArray().put(JSONObject().put("name", name).put("host", host).put("port", port).put("token", t))
        for (i in 0 until rest.length()) list.put(rest.get(i))
        saveComputers(list.toString())
        _ui.update { it.copy(paired = pairedList()) }
    }

    private fun dropToken(name: String?, host: String) {
        val a = pairedJson()
        val list = org.json.JSONArray()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if ((name != null && o.optString("name").equals(name, ignoreCase = true)) || o.optString("host") == host) continue
            list.put(o)
        }
        saveComputers(list.toString())
        _ui.update { it.copy(paired = pairedList()) }
    }

    /** No longer paired with this computer (from the search screen); the computer keeps it until removed there. */
    fun unpair(pc: Found) = dropToken(pc.name, pc.host)

    // ---- Lifecycle: connected while something needs it (the app on screen, the notification, the quick panel, a
    // widget's tap for a few seconds). Each of them holds the connection by a name and lets it go when done. ----

    private val holders = mutableSetOf<String>()

    /** The app came to the front. */
    fun start() {
        DirectScreens.watch(true)
        if (savedHost == null) {
            _ui.update { it.copy(phase = Phase.Choose) }
            if (_ui.value.found.isEmpty()) search()
        }
        hold("app")
        if (_ui.value.screen) watchScreen()
        if (needsService() || CameraWatch.wanted(appContext) || AirBrightness.wanted(appContext)) SyncService.update(appContext, true)
    }

    /** The app went to the background. */
    fun stop() {
        DirectScreens.watch(false)
        release("app")
    }

    @Synchronized
    fun hold(who: String) {
        holders += who
        // Also after Android restarts the service: what is changed on this screen still reaches the computers.
        if (_ui.value.screen) watchScreen()
        wanted = true
        val host = savedHost
        if (host != null && socket == null) open(host, savedPort)
        startGroupLoop()
    }

    @Synchronized
    fun release(who: String) {
        holders -= who
        if (holders.isNotEmpty()) return
        wanted = false
        retry?.cancel()
        groupJob?.cancel(); groupJob = null
        closeLinks()
        socket?.close(1000, null)
        socket = null
    }

    val isPaired: Boolean get() = savedHost != null && (MyDevices.inGroup() || savedHost?.let { tokenFor(prefs.getString("computer", null), it) } != null)

    // ---- My devices: this phone in the group of the person's computers and phones ----

    private fun groupList(): List<Found> = MyDevices.computers().map { Found(it.name, "", DEFAULT_PORT, it.deviceId) }

    private fun refreshGroup() = _ui.update { it.copy(inGroup = MyDevices.inGroup(), groupName = MyDevices.groupName(), group = groupList(), enrolling = false) }

    /** Leaves the group on this phone only; the computers keep it (and the phone can be taken out there). */
    fun leaveGroup() {
        // Tell the computers first (signed with this phone's key), so each one takes it out of its list; then leave.
        MyDevices.createLeave()?.let { leaving ->
            val text = JSONObject().put("type", "group").put("members", org.json.JSONArray()).put("revoked", org.json.JSONArray().put(leaving.toJson())).toString()
            if (verified) socket?.send(text)
            for (link in links.values) link.send(text)
        }
        scope.launch {
            delay(500)
            MyDevices.leave()
            refreshGroup()
            forget()
        }
    }

    /** A computer of the group, signed in, told this phone it was taken out: the phone leaves the group on its own side and goes back to the start screen. */
    private fun removedFromGroup() {
        if (!MyDevices.inGroup()) return
        MyDevices.leave()
        refreshGroup()
        show("This phone was removed from the group.")
        forget()
    }

    /** What a computer of the group told or sent changed the group (somebody left or was taken out): the list follows, and the phone leaves when it was the one taken out. */
    private fun groupChanged() {
        val was = _ui.value.inGroup
        refreshGroup()
        if (was && !MyDevices.inGroup()) {
            show("This phone is no longer in the group.")
            forget()
        }
    }

    /** From the start screen: the group (straight in when the phone is in one, else it waits for a code) or one computer. */
    fun chooseMode(mode: String) {
        when (mode) {
            "group" -> if (MyDevices.inGroup()) backToGroup() else { forget(); setMode("group") }
            "computer" -> { forget(); setMode("computer") }
            else -> forget()
        }
    }

    @Volatile private var challenge = ""
    @Volatile private var memberNonce: String? = null
    @Volatile private var enrollCode: String? = null

    private fun deviceName(): String = listOfNotNull(Build.MANUFACTURER?.replaceFirstChar { it.uppercase() }, Build.MODEL)
        .joinToString(" ").ifBlank { "Android phone" }

    /** Joins the group of the computer this phone is connected to, with the code its Settings > Devices > My devices shows. */
    fun enroll(code: String) {
        val s = socket
        if (s == null || challenge.isEmpty()) { show("Not connected to the computer."); return }
        val clean = code.trim()
        enrollCode = clean
        _ui.update { it.copy(enrolling = true) }
        val nonce = challenge
        // The proof takes a moment to compute: not on the screen's thread.
        scope.launch(kotlinx.coroutines.Dispatchers.Default) {
            s.send(JSONObject().put("type", "enroll").put("deviceId", MyDevices.deviceId).put("name", deviceName()).put("kind", "phone")
                .put("key", MyDevices.publicKey).put("proof", MyDevices.enrollProof(clean, nonce, s.binding)).toString())
        }
    }

    // ---- The group: the phone talks to EVERY computer of "My devices", not to one that passes the others on. Each gives its own
    // displays; the screen shows them together and a command goes to the computer that owns the display. ----

    private class Link(val deviceId: String, val name: String, val host: String, val port: Int) {
        @Volatile var socket: SecureSocket? = null
        @Volatile var state: PcState? = null
        @Volatile var connected = false
        @Volatile private var active = true
        private var challenge = ""
        private var mine: String? = null
        private var retry: Job? = null

        fun open() {
            if (!active) return
            val secure = SecureSocket()
            socket = secure
            connected = false
            secure.raw = client.newWebSocket(Request.Builder().url("http://$host:$port/ws").build(), object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) = receive(secure, text, encrypted = false)

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (secure !== socket) return
                    val plain = secure.decrypt(bytes.toByteArray())
                    if (plain == null) { secure.close(1000, null); return }   // not the next frame, or changed: the link is closed
                    receive(secure, plain, encrypted = true)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { if (secure === socket) closed(deviceId, null); lost(secure) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { if (secure === socket) closed(deviceId, t); lost(secure) }
            })
        }

        private fun receive(secure: SecureSocket, text: String, encrypted: Boolean) {
            if (secure !== socket) return
            if (secure.keyed && !encrypted) return   // after the key exchange only encrypted frames count
            val m = try { JSONObject(text) } catch (_: Exception) { return }
            val type = m.optString("type")
            if (!secure.keyed && type != "challenge" && type != "reveal") return
            when (type) {
                "challenge" -> if (!secure.keyed && secure.start(m) != null) { secure.close(1000, null); return }
                "reveal" -> {
                    if (secure.keyed) return
                    if (secure.reveal(m) != null) { secure.close(1000, null); return }
                    challenge = secure.nonce
                    val (nonce, hello) = memberHello(challenge, secure.binding)
                    mine = nonce
                    secure.send(hello)
                }
                "group" -> if (connected) { MyDevices.merge(m.optJSONArray("members"), m.optJSONArray("revoked"), m.optJSONObject("name")); groupChanged() }
                "error" -> if (connected && m.optString("code") == "removed") removedFromGroup()
                "memberWelcome" -> {
                    MyDevices.merge(m.optJSONArray("members"), m.optJSONArray("revoked"), m.optJSONObject("name"))
                    groupChanged()
                    val theirs = m.optString("deviceId")
                    if (theirs != deviceId || mine == null || !MyDevices.verify(theirs, "server:$mine:$challenge:$theirs:${secure.binding}", m.optString("signature"))) {
                        secure.close(1000, null)
                        return
                    }
                    connected = true
                    secure.send(MirrorService.modelMessage().toString())
                    MirrorService.reconnected(deviceId)
                    if (_ui.value.screen || _ui.value.screenAuto) secure.send(screenMessage())
                    rebuild()
                }
                "bye" -> if (connected) { byeAt[deviceId] = System.currentTimeMillis(); state = null; rebuild() }
                "state" -> {
                    if (!connected || saidBye(deviceId)) return
                    state = try { parseState(m) } catch (_: Exception) { return }
                    rebuild()
                }
                "screenUse" -> if (connected) screenUse(deviceId, m.optBoolean("used"))
                "screenSet" -> if (connected) screenAsked(m.optInt("percent"))
                "recorded" -> if (connected) Macro.recorded(m)
                "macros" -> if (connected) Macro.shared(m)
                "monitor" -> if (connected) ExternalMonitor.handle(deviceId, m)
                "mirrorAck" -> if (connected) MirrorService.ack(deviceId, m.optLong("id"))
                "mirrorStop" -> if (connected) MirrorService.stopFrom(deviceId)
                "mirrorLink" -> if (connected && MirrorService.isTarget(deviceId)) switchLink(m.optString("to"))
                "mirrorCodec" -> if (connected) MirrorService.useJpegFrom(deviceId)
                "mirrorKey" -> if (connected) MirrorService.keyFrom(deviceId)
                "mirrorInput" -> if (connected) MirrorControl.handle(deviceId, m)
                "ringList" -> if (connected) ringListArrived(m)
                "locate" -> if (connected) { if (m.optBoolean("on")) Locator.start(appContext, deviceId) else Locator.stop(false) }
                "mirrorRequest" -> if (connected) MirrorRequest.ask(appContext, deviceId, MyDevices.computers().firstOrNull { it.deviceId == deviceId }?.name ?: m.optString("name"))
                "apps" -> if (connected) appsArrived(deviceId, m)
                "clip" -> if (connected) clipboardArrived(m.optString("text"))
                "blob" -> if (connected) Transfers.onBlob(appContext, m)
            }
        }

        private fun lost(secure: SecureSocket) {
            if (secure !== socket) return
            socket = null
            connected = false
            state = null
            rebuild()
            if (!active || !wanted) return
            retry = scope.launch { delay(4000); if (active && wanted && socket == null) open() }
        }

        fun send(text: String): Boolean = connected && socket?.send(text) == true

        fun close() {
            active = false
            retry?.cancel()
            socket?.close(1000, null)
            socket = null
            connected = false
            state = null
        }
    }

    private val links = ConcurrentHashMap<String, Link>()
    private var groupJob: Job? = null

    /** Opens what a member sends to sign in: its signature of the challenge and what it knows of the group. Returns (our nonce, the message). */
    private fun memberHello(challenge: String, binding: String): Pair<String, String> {
        val mine = android.util.Base64.encodeToString(ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }, android.util.Base64.NO_WRAP)
        val known = MyDevices.export()
        val hello = JSONObject().put("type", "member").put("deviceId", MyDevices.deviceId).put("nonce", mine)
            .put("signature", MyDevices.sign("member:$challenge:$mine:${MyDevices.deviceId}:$binding"))
            .put("members", known.getJSONArray("members")).put("revoked", known.getJSONArray("revoked")).put("name", known.opt("name")).toString()
        return mine to hello
    }

    /** While something needs the connection: look for the computers of the group every half minute and keep one link to each. */
    private fun startGroupLoop() {
        if (groupJob?.isActive == true || !MyDevices.inGroup()) return
        groupJob = scope.launch {
            while (wanted) {
                val now = _ui.value
                if (now.groupMode && socket == null) search()   // nobody connected: look for the group's computers (and connect to the first)
                else if (now.groupMode && now.gateway.isNotEmpty() &&
                    (MyDevices.computers().any { it.deviceId != now.gateway && links[it.deviceId]?.connected != true })) search()
                else syncLinks()
                delay(if (now.groupMode && socket == null) 6_000 else 30_000)
            }
        }
    }

    /** In group mode with no computer connected: connects to the first computer of the group the search found. */
    private fun autoConnect() {
        val now = _ui.value
        if (!wanted || !now.groupMode || socket != null) return
        val members = MyDevices.computers()
        val here = now.found.firstOrNull { f -> members.any { it.deviceId == f.deviceId } } ?: return
        choose(here.host, here.port, here.name, viaGroup = true)
    }

    /** Back from "Use another computer" to the group: the isolated connection is dropped and the group's computers are looked for. */
    fun backToGroup() {
        setMode("group")
        prefs.edit().remove("host").remove("computer").remove("lastState").apply()
        synchronized(this) {
            retry?.cancel()
            socket?.close(1000, null)
            socket = null
            holders += "app"
            wanted = true
        }
        primaryState = null
        selectedId = null
        closeLinks()
        latest = null
        changed()
        _ui.update { it.copy(host = null, computer = null, state = null, gateway = "", available = emptyMap(), phase = Phase.Offline, target = "") }
        startGroupLoop()
        search()
    }

    /** One link per computer of the group (other than the one the phone connected through), at the address the search found. */
    private fun syncLinks() {
        if (!_ui.value.groupMode || !wanted) { closeLinks(); return }
        val gateway = _ui.value.gateway
        val members = MyDevices.computers().filter { it.deviceId != gateway && it.deviceId != MyDevices.deviceId }
        for ((id, link) in links.entries.toList()) if (members.none { it.deviceId == id }) { link.close(); links.remove(id) }
        for (m in members) {
            val found = _ui.value.found.firstOrNull { it.deviceId == m.deviceId } ?: continue
            val old = links[m.deviceId]
            if (old != null && old.host == found.host && old.port == found.port) continue
            old?.close()
            links[m.deviceId] = Link(m.deviceId, m.name, found.host, found.port).also { it.open() }
        }
        rebuild()
    }

    private fun closeLinks() {
        for (link in links.values) link.close()
        links.clear()
        rebuild()
    }

    // The state the screens show: every computer's own displays together. What the phone selected is the phone's own choice.
    @Volatile private var primaryState: PcState? = null
    @Volatile private var selectedId: String? = null
    @Volatile private var severalSources = false
    private val owners = ConcurrentHashMap<String, Pair<String, String>>()   // display id (as shown) -> owner, id for the owner
    private var followedId: String? = null

    // A computer that joins (or comes back after more than a moment) is announced on its displays' rows.
    private var present = emptySet<String>()
    private val byeAt = ConcurrentHashMap<String, Long>()   // said goodbye (closing, sleeping): gone at once
    private val greyFor = ConcurrentHashMap<String, Long>()  // how long this lost computer's rows stay grey
    private val closedAt = ConcurrentHashMap<String, Long>() // its connection was closed (the program ended), not just silent
    private const val CLOSED_GREY = 1000L

    private fun closed(owner: String, error: Throwable?) {
        screenUse(owner, false)
        if (error == null || error is java.io.EOFException || error.message?.contains("reset", ignoreCase = true) == true)
            closedAt[owner] = System.currentTimeMillis()
    }
    private const val BYE_GREY = 500L    // it said goodbye
    private const val LOST_GREY = 6000L  // silence: it may come back
    private const val BONE_FOR = 600L
    private const val FOLD_FOR = 600L
    private const val BYE_QUIET = 5000L  // its last messages after the goodbye don't bring it back

    private fun saidBye(owner: String) = System.currentTimeMillis() - (byeAt[owner] ?: 0L) < BYE_QUIET
    private fun leftFor(owner: String) = (greyFor[owner] ?: LOST_GREY) + BONE_FOR + FOLD_FOR
    private val goneAt = HashMap<String, Long>()
    private val arrivedAt = HashMap<String, Long>()
    private var chainHeldUntil = 0L   // just switched here: the computers' older answer doesn't undo it
    private val lastStates = HashMap<String, PcState>()   // what each computer last showed: a lost one folds away from it
    private val linkedSeen = HashMap<String, Boolean>()

    private fun noteArrivals(owners: Set<String>) {
        val now = System.currentTimeMillis()
        for (owner in present - owners) {
            goneAt[owner] = now
            val grey = if (saidBye(owner)) BYE_GREY
                else if (now - (closedAt[owner] ?: 0L) < BYE_QUIET) CLOSED_GREY else LOST_GREY
            greyFor[owner] = grey
            // Grey, then placeholders, then the rows fold away and are gone.
            scope.launch { delay(grey + 30); rebuild(); delay(BONE_FOR); rebuild(); delay(FOLD_FOR); rebuild() }
        }
        for (owner in owners - present) {
            val gone = goneAt[owner]
            // The first computer of all is not news: it is the screen appearing.
            if ((present.isNotEmpty() || goneAt.isNotEmpty()) && (gone == null || now - gone > (greyFor[owner] ?: LOST_GREY))) {
                arrivedAt[owner] = now
                scope.launch { delay(900); rebuild(); delay(2700); rebuild() }
            }
        }
        present = owners
    }

    /** The screen of a phone or tablet, as a computer lists it. */
    private fun Display.isDeviceScreen() = remote && id.startsWith("phone:")

    @Synchronized private fun rebuild() {
        val gateway = _ui.value.gateway
        val sources = mutableListOf<Pair<String, PcState>>()
        primaryState?.let { sources += gateway to it }
        for ((id, link) in links) link.state?.let { sources += id to it }
        val availableNow = sources.associate { (id, s) -> id to s.portable }
        // The phones and tablets that share their brightness stand in the group like a computer with that one display.
        val devices = if (_ui.value.groupMode) DirectScreens.screens.value else emptyList()
        val deviceNames = devices.associate { it.id to it.name }
        if (_ui.value.devices != deviceNames) _ui.update { it.copy(devices = deviceNames) }
        for (screen in devices) sources += screen.id to PcState(screen.name, linked = false, canLink = false, displays = if (!screen.dim) emptyList() else listOf(
            Display("screen", screen.name, isLaptop = false, on = true, ready = true, brightness = screen.percent, selected = false, main = false,
                preferred = false, canBeMain = false, inputs = emptyList())), profiles = emptyList(), modes = null)
        val mediaNow = sources.mapNotNull { (id, s) -> s.media?.let { id to it } }.toMap()
        if (_ui.value.available != availableNow || _ui.value.media != mediaNow) _ui.update { it.copy(available = availableNow, media = mediaNow) }
        // A computer or device that went away is no longer the one the mouse and Remote act on; with only devices, one of them is.
        _ui.update {
            val kept = it.target.takeIf { t -> t in availableNow || t in deviceNames }.orEmpty()
            it.copy(target = kept.ifEmpty { if (availableNow.isEmpty()) deviceNames.keys.firstOrNull().orEmpty() else "" })
        }
        noteArrivals(sources.map { it.first }.toSet())
        val now = System.currentTimeMillis()
        // The last computer of the group leaves like the others: its rows stay until they have folded away.
        val folding = _ui.value.groupMode && lastStates.keys.any { now - (goneAt[it] ?: 0L) < leftFor(it) }
        if (sources.isEmpty() && !folding) {
            lastStates.clear()
            if (_ui.value.state != null) { _ui.update { it.copy(state = null) }; latest = latest }
            return
        }
        for ((owner, state) in sources) lastStates[owner] = state
        // A computer just lost: its rows stay, grey, then as placeholders, then fold away (the arrival backwards).
        val ghosts = lastStates.keys.filter { k -> sources.none { it.first == k } && now - (goneAt[k] ?: 0L) < leftFor(k) }
        val several = sources.size + ghosts.size > 1
        val shown = mutableListOf<Display>()
        owners.clear()
        // What each computer also sees of the others ("peer:{computer}|{display}" rows): the filter by computer shows those too.
        val seenAs = HashMap<Pair<String, String>, MutableSet<String>>()
        for ((viewer, state) in sources) for (d in state.displays.filter { it.remote && it.id.startsWith("peer:") }) {
            val bar = d.id.indexOf('|')
            if (bar > 5) seenAs.getOrPut(d.id.substring(5, bar) to d.id.substring(bar + 1)) { mutableSetOf() } += viewer
        }
        // Computers first: the display chosen at the start, with its modes and volume, is one of theirs.
        val listed = (sources + ghosts.map { it to lastStates.getValue(it) })
            .sortedWith(compareBy({ it.first in deviceNames }, { it.second.computer.lowercase() }))
        // Screens of phones and tablets that share their brightness: a computer passes them on. Each device tells every
        // computer, so one row each, from a computer that is there.
        val screensNow = sources.flatMap { it.second.displays }.filter { it.isDeviceScreen() }.map { it.id }.toSet()
        val screensShown = HashSet<String>()
        for ((owner, state) in listed) for (d in state.displays.filter {
            !it.remote || (it.isDeviceScreen() && it.id.removePrefix("phone:").removePrefix("eco-") != MyDevices.deviceId && it.id.removePrefix("phone:").removePrefix("eco-") !in deviceNames && !(owner in ghosts && it.id in screensNow) && screensShown.add(it.id))
        }) {
            val id = if (several) "$owner|${d.id}" else d.id
            owners[id] = owner to d.id
            val seenBy = (seenAs[owner to d.id] ?: emptySet<String>()) + owner +
                if (d.isDeviceScreen()) sources.filter { s -> s.second.displays.any { it.id == d.id } }.map { it.first } else emptyList()
            shown += if (owner in ghosts) {
                val gone = now - (goneAt[owner] ?: 0L)
                val grey = greyFor[owner] ?: LOST_GREY
                d.copy(id = id, owner = owner, key = d.id, seenBy = seenBy, away = true, ready = d.ready && gone < grey,
                    arrival = if (gone >= grey) "${state.computer} disconnected" else null, leaving = gone >= grey + BONE_FOR)
            } else {
                val since = now - (arrivedAt[owner] ?: 0L)
                // Arriving: the name's place says who, and the slider stays as a placeholder for a moment.
                d.copy(id = id, owner = owner, key = d.id, seenBy = seenBy, ready = d.ready && since >= 850,
                    arrival = if (since < 3500) "${state.computer} connected" else null)
            }
        }
        val chosen = selectedId?.takeIf { s -> shown.any { it.id == s && !it.away } }
            ?: shown.firstOrNull { d -> !d.away && sources.firstOrNull { it.first == d.owner }?.second?.displays?.any { it.id == d.key && it.selected } == true }?.id
            ?: shown.firstOrNull { !it.away }?.id
        selectedId = chosen
        val displays = shown.map { it.copy(selected = it.id == chosen) }
        val selected = displays.firstOrNull { it.selected }
        val ownerState = sources.firstOrNull { it.first == selected?.owner }?.second ?: listed.first().second
        val base = primaryState ?: sources.firstOrNull()?.second ?: listed.first().second
        // The picture modes and the volume belong to the computer of the selected display (and only while it also has it selected).
        val ownerFollows = selected == null || ownerState.displays.firstOrNull { it.selected }?.id == selected.key
        severalSources = several
        // The chain is the group's: the computer that switched it last says how it is.
        // Older computers send no stamp: their own chain button changing is followed.
        for ((owner, state) in sources) {
            val before = linkedSeen.put(owner, state.linked)
            if (state.chainAt == 0L && before != null && before != state.linked && now > chainHeldUntil) {
                prefs.edit().putBoolean("chain", state.linked).apply()
                _ui.update { it.copy(chain = state.linked) }
            }
        }
        val newest = sources.map { it.second }.filter { it.chainAt > 0 }.maxByOrNull { it.chainAt }
        if (newest != null && System.currentTimeMillis() > chainHeldUntil && newest.chain != _ui.value.chain) {
            prefs.edit().putBoolean("chain", newest.chain).apply()
            _ui.update { it.copy(chain = newest.chain) }
        }
        val merged = base.copy(
            displays = displays,
            modes = ownerState.modes.takeIf { ownerFollows },
            volume = ownerState.volume,
            volumeFor = ownerState.volumeFor,
            // With several computers the chain is the group's: every display of every computer moves together.
            canLink = if (several) displays.count { it.on && !it.away } > 1 else base.canLink,
            linked = if (several) _ui.value.chain else base.linked,
            linkOwner = "",
        )
        latest = merged
        _ui.update { it.copy(state = merged, computer = merged.computer.ifBlank { it.computer }) }
        changed()
        // The owner of the selected display must have it selected too, so its modes and volume follow.
        // Asked once for each display chosen here: asking again whenever the computer differs fought the person using its panel.
        if (selected != null && !ownerFollows && selected.id != followedId) {
            sendTo(selected.owner, JSONObject().put("type", "select").put("display", selected.key))
        }
        followedId = selected?.id
    }

    /** The message to the computer with this device id (the one connected through, or a link); false when it is not reachable. */
    private fun sendTo(owner: String, message: JSONObject): Boolean {
        if (direct(owner)) return when (message.optString("type")) {
            "brightness" -> { DirectScreens.set(owner, message.optInt("value")); true }
            "select" -> true
            else -> DirectLink.send(owner, message)
        }
        val text = message.toString()
        if (owner.isEmpty() || owner == _ui.value.gateway) { send(message); return true }
        return links[owner]?.send(text) == true
    }

    /** A command about one display goes to its computer, with the id that computer knows. */
    private fun sendDisplay(display: String, message: JSONObject) {
        val (owner, key) = owners[display] ?: ("" to display)
        sendTo(owner, message.put("display", key))
    }

    private fun selectedOwner(): String = owners[selectedId ?: ""]?.first ?: ""

    // ---- What the widgets, the notification and the tile show: the last state seen, kept across restarts ----

    @Volatile var latest: PcState? = null
        private set
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private var notifyJob: Job? = null

    /** Called (at most every 200 ms) when the state, the connection or a widget's own guess changes. */
    fun onChange(listener: () -> Unit) { listeners += listener }

    fun removeListener(listener: () -> Unit) { listeners -= listener }

    private fun changed() {
        if (notifyJob?.isActive == true) return
        notifyJob = scope.launch { delay(200); for (l in listeners) try { l() } catch (_: Exception) { } }
    }

    val connected: Boolean get() = _ui.value.phase == Phase.Connected && socket != null

    // ---- Commands from outside the app (widgets, notification, tile) ----

    private val queue = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private var burst: Job? = null

    /** Sends now when connected, else connects, sends once paired-in, and lets the connection go 10 s later. */
    fun background(message: JSONObject) {
        val shown = message.optString("display")
        owners[shown]?.first?.let { if (direct(it)) { sendTo(it, message); return } }
        if (savedHost == null) return
        if (shown.isNotEmpty()) {
            val (owner, key) = owners[shown] ?: ("" to shown)
            message.put("display", key)
            if (owner.isNotEmpty() && owner != _ui.value.gateway && links[owner]?.send(message.toString()) == true) return
        }
        val text = message.toString()
        val s = socket
        if (!(_ui.value.phase == Phase.Connected && s != null && s.send(text))) queue.add(text)
        hold("burst")
        burst?.cancel()
        burst = scope.launch { delay(10_000); release("burst") }
    }

    /** Suspends until the queued commands went out (or 6 s passed): a widget's broadcast waits for it. */
    suspend fun flushed() {
        val until = System.currentTimeMillis() + 6000
        while (queue.isNotEmpty() && System.currentTimeMillis() < until) delay(100)
    }

    private fun flushQueue() {
        val s = socket ?: return
        while (true) { val t = queue.poll() ?: break; s.send(t) }
    }

    /** A widget shows the new level at once, before the computer answers. */
    fun guess(display: String, value: Int) {
        val st = latest ?: return
        latest = st.copy(displays = st.displays.map { if (it.id == display || (st.linked && it.on)) it.copy(brightness = value) else it })
        changed()
    }

    fun guessProfile(name: String) {
        val st = latest ?: return
        latest = st.copy(profiles = st.profiles.map { it.copy(active = it.name == name, modified = false) })
        changed()
    }

    // ---- Choosing a computer ----

    fun search() {
        if (_ui.value.searching) return
        _ui.update { it.copy(searching = true) }
        scope.launch {
            val found = Discovery.search(appContext)
            _ui.update { it.copy(found = found, searching = false, cable = Discovery.cableUp()) }
            autoConnect()
            preferCable()
            syncLinks()
        }
    }

    /**
     * The computer this phone is connected through, when it answers on the cable and the phone reaches it by Wi-Fi (or the cable went and the
     * phone still aims at it): the connection moves. A screen being shared is not interrupted for that, unless the connection is already lost.
     */
    private fun preferCable() {
        val now = _ui.value
        if (!wanted || now.gateway.isEmpty() || now.host == null) return
        val f = now.found.firstOrNull { it.deviceId == now.gateway } ?: return
        if (f.host == now.host) return
        // The cable went while the connection used it: back to Wi-Fi at once. A screen being shown goes on by the new connection.
        val cableGone = cableHost && !Discovery.isCable(now.host) && !f.wired
        val leaveCable = Discovery.avoidCable && !f.wired && Discovery.isCable(now.host)
        if ((f.wired && !Discovery.avoidCable) || leaveCable || cableGone || !now.ready) {
            // The computer showing this screen puts up its waiting picture before the connection moves.
            if (MirrorService.active.value && now.ready) MirrorService.tellSwitch(if (f.wired) "usb" else "wifi")
            choose(f.host, f.port, f.name, viaGroup = now.groupMode)
        }
    }

    private var tetherOffered = false   // turning tethering on was already offered (or it was turned off on purpose) for this plug
    private var unpluggedFor = 0

    /** Asked from the computer that shows this screen: go by Wi-Fi (USB tethering goes off) or by the cable (it goes on). */
    fun switchLink(to: String) {
        Discovery.avoidCable = to == "wifi"
        val (plugged, tethering) = UsbTether.state(appContext)
        if (to == "usb" && !plugged && !Discovery.cableUp()) return
        tetherOffered = true   // the person chose: nothing is turned on again by itself while the cable stays in
        UsbTether.clear(appContext)
        if (tethering != (to == "usb") && MirrorControl.enabled) UsbTether.open(appContext, on = to == "usb")
        follow(to == "usb")
    }

    private var followJob: Job? = null

    /** Moves the connection to the cable (or off it) as soon as that network is there: short searches that end at the right answer. */
    private fun follow(toCable: Boolean) {
        followJob?.cancel()
        followJob = scope.launch {
            val began = android.os.SystemClock.elapsedRealtime()
            var reached = 0L   // when the connection was first aimed at the right network
            android.util.Log.i("Mirror", "Moving to ${if (toCable) "the cable" else "Wi-Fi"}")
            while (wanted && android.os.SystemClock.elapsedRealtime() - began < 30_000) {
                // The network takes a moment to appear or go; if it does not (tethering could not be switched), search anyway after a while.
                if (Discovery.cableUp() == toCable || android.os.SystemClock.elapsedRealtime() - began > 5_000) {
                    val gateway = _ui.value.gateway
                    val found = Discovery.search(appContext, 900) { it.deviceId == gateway && Discovery.isCable(it.host) == toCable }
                    if (found.isNotEmpty()) {
                        _ui.update { it.copy(found = found, cable = Discovery.cableUp()) }
                        preferCable()
                    }
                    val now = _ui.value
                    val host = now.host
                    if (host != null && Discovery.isCable(host) == toCable) {
                        val clock = android.os.SystemClock.elapsedRealtime()
                        if (now.phase == Phase.Connected) { android.util.Log.i("Mirror", "Moved in ${clock - began} ms"); break }
                        // A first try on a network that was not ready yet can hang for half a minute: try again soon.
                        if (reached == 0L) reached = clock
                        else if (clock - reached > 2_500) {
                            reached = clock
                            val f = now.found.firstOrNull { it.deviceId == gateway }
                            if (f != null) choose(f.host, f.port, f.name, viaGroup = now.groupMode)
                        }
                    }
                }
                delay(250)
            }
        }
    }

    private var cableJob: Job? = null
    /** Whether the connection to the computer was opened on the cable. */
    private var cableHost = false

    /** Notices the cable coming or going (the phone is told nothing about it), and looks for the computers again when it does. */
    private fun watchCable() {
        if (cableJob?.isActive == true) return
        cableJob = scope.launch {
            var last = false
            var tries = 0
            var waited = 0
            while (true) {
                delay(1000)
                // Plugged into a computer with tethering off: the person is offered to turn it on (Android lets only them do it).
                val (plugged, tethering) = UsbTether.state(appContext)
                // Switching tethering makes the cable blink: only a cable out for a while counts as unplugged.
                unpluggedFor = if (plugged) 0 else unpluggedFor + 1
                if (unpluggedFor >= 8) { tetherOffered = false; Discovery.avoidCable = false }
                // Just started (or just updated): Android takes a few seconds to connect the service that is turned on. Deciding before
                // that would only leave a notification to be tapped on this phone.
                val connecting = !MirrorControl.enabled && MirrorControl.allowed(appContext) && waited++ < 15
                if (wanted && plugged && !tethering && !tetherOffered && !connecting) {
                    tetherOffered = true
                    android.util.Log.i("UsbTether", "plugged in with tethering off; accessibility=${MirrorControl.enabled}")
                    if (MirrorControl.enabled) {
                        // With the Accessibility service on, the page opens and the switch is turned on by itself; if Android did not let it (screen off, say), the notification is the way.
                        UsbTether.open(appContext)
                        scope.launch {
                            delay(4000)
                            if (UsbTether.armedUntil != 0L) { UsbTether.armedUntil = 0; UsbTether.offer(appContext) }
                        }
                    } else UsbTether.offer(appContext)
                }
                if (!plugged || tethering) UsbTether.clear(appContext)
                val up = Discovery.cableUp()
                if (up != last) {
                    last = up
                    tries = 0
                    _ui.update { it.copy(cable = up) }
                    if (wanted) follow(up)
                    continue
                }
                // The cable is up but no computer has answered on it yet (the computer takes seconds to set its adapter up): keep asking for a minute.
                if (up && wanted && tries < 40 && _ui.value.found.none { it.wired }) { tries++; search() }
            }
        }
    }

    /** Connect to a computer from the search, or typed by hand ("10.0.0.45" or "10.0.0.45:47820"). [viaGroup]: the app did it for the group, not the person. */
    fun choose(host: String, port: Int = DEFAULT_PORT, name: String? = null, viaGroup: Boolean = false) {
        val clean = host.trim().removePrefix("http://").removeSuffix("/")
        val (h, p) = clean.split(':').let { if (it.size == 2) it[0] to (it[1].toIntOrNull() ?: port) else clean to port }
        if (h.isEmpty()) return
        val sameComputer = h == savedHost
        cableHost = Discovery.isCable(h)
        val known = name ?: pairedList().firstOrNull { it.host == h }?.name
        val edit = prefs.edit().putString("host", h).putInt("port", p)
        if (known != null) edit.putString("computer", known) else if (!sameComputer) edit.remove("computer")
        edit.putString("mode", if (viaGroup) "group" else "computer").apply()
        wanted = true
        socket?.close(1000, null)
        socket = null
        primaryState = null
        _ui.update { it.copy(host = h, computer = known ?: it.computer.takeIf { sameComputer }, state = null, mode = if (viaGroup) "group" else "computer", ready = false) }
        rebuild()
        open(h, p)
    }

    /** Back to the search screen. The pairing is kept, so coming back to this computer needs no code. */
    fun forget() {
        synchronized(this) {
            holders.retainAll(setOf("notification"))   // the notification follows whichever computer comes next
            wanted = false
            retry?.cancel()
            socket?.close(1000, null)
            socket = null
        }
        val inGroup = MyDevices.inGroup()
        prefs.edit().remove("host").remove("computer").remove("lastState").putString("mode", "none").apply()
        primaryState = null
        selectedId = null
        latest = null
        changed()
        _ui.update {
            it.copy(phase = Phase.Choose, host = null, computer = null, state = null, gateway = "", target = "", available = emptyMap(), verification = "",
                paired = pairedList(), inGroup = inGroup, groupName = MyDevices.groupName(), group = groupList(), mode = "none", ready = false, enrolling = false)
        }
        closeLinks()
        holders += "app"
        wanted = true
        search()
    }

    fun pair(code: String) {
        val name = deviceName()
        pairingSent = true
        _ui.update { it.copy(enrolling = true) }   // the computer asks its owner before it answers
        send(JSONObject().put("type", "pair").put("code", code.trim()).put("name", name))
    }

    // ---- Commands ----

    private val pendingBrightness = ConcurrentHashMap<String, Int>()
    private var brightnessJob: Job? = null

    /** Slider moves arrive many times a second; the latest value per display goes out every 70 ms. */
    fun brightness(display: String, value: Int) {
        pendingBrightness[display] = value.coerceIn(0, 100)
        if (prefs.getString("lastBrightnessScreen", null) != display) prefs.edit().putString("lastBrightnessScreen", display).apply()
        if (brightnessJob?.isActive == true) return
        brightnessJob = scope.launch {
            while (pendingBrightness.isNotEmpty()) {
                for (key in pendingBrightness.keys.toList()) {
                    val v = pendingBrightness.remove(key) ?: continue
                    if (severalSources && _ui.value.chain) {
                        // Chain: every display of the group goes to the same level.
                        for (d in latest?.displays.orEmpty().filter { it.on && it.ready && !it.away }) sendDisplay(d.id, JSONObject().put("type", "brightness").put("value", v))
                    } else sendDisplay(key, JSONObject().put("type", "brightness").put("value", v))
                }
                delay(70)
            }
        }
    }

    /**
     * A level given without a slider (Air brightness): it goes where the last slider move went, as a move of that slider would,
     * so with the chain on every screen follows. What was set, to be said: null when there is no screen.
     */
    /** The displays a gesture would set now. */
    fun gestureTargets(): Set<String> {
        val screens = _ui.value.state?.displays.orEmpty().filter { it.on && it.ready && !it.away && !it.isDeviceScreen() }
        val last = prefs.getString("lastBrightnessScreen", null)
        val screen = screens.firstOrNull { it.id == last } ?: screens.firstOrNull { it.selected } ?: screens.firstOrNull() ?: return emptySet()
        val chain = screens.size > 1 && (if (severalSources) _ui.value.chain else _ui.value.state?.linked == true)
        return if (chain) screens.map { it.id }.toSet() else setOf(screen.id)
    }

    /** The level a gesture starts from: that of the display it would set. */
    fun gestureLevel(): Int {
        val ids = gestureTargets()
        return _ui.value.state?.displays?.firstOrNull { it.id in ids }?.brightness ?: 50
    }

    /** The volume a gesture starts from. */
    fun volumeLevel(): Int = _ui.value.state?.volume?.percent ?: 50
    fun hasVolume(): Boolean = _ui.value.state?.volume != null

    private var airSent = ""
    private var airSentAt = 0L

    /**
     * What a gesture is about to set, or has set ([set], with [where]), shown by the computer it acts on: its island comes
     * down there, not on this device. A null [value] takes it away.
     */
    fun air(value: Int?, sound: Boolean, set: Boolean = false, where: String = "") {
        val owner = if (sound) selectedOwner() else owners[gestureTargets().firstOrNull() ?: ""]?.first ?: ""
        val message = JSONObject().put("type", "air").put("sound", sound)
        if (value == null) message.put("off", true) else message.put("value", value).put("set", set).put("where", where)
        // Said when it changes, and now and then while it holds, so the island there does not leave.
        val text = owner + message
        val now = android.os.SystemClock.uptimeMillis()
        if (text == airSent && now - airSentAt < 800) return
        airSent = text; airSentAt = now
        if (!direct(owner)) sendTo(owner, message)
    }

    fun brightnessFromGesture(value: Int): String? {
        val screens = _ui.value.state?.displays.orEmpty().filter { it.on && it.ready && !it.away && !it.isDeviceScreen() }
        val last = prefs.getString("lastBrightnessScreen", null)
        val screen = screens.firstOrNull { it.id == last } ?: screens.firstOrNull { it.selected } ?: screens.firstOrNull() ?: return null
        val chain = screens.size > 1 && (if (severalSources) _ui.value.chain else _ui.value.state?.linked == true)
        brightness(screen.id, value)
        return if (chain) "all screens" else screen.name
    }

    private var pendingVolume: Int? = null
    private var volumeJob: Job? = null

    /** The computer's Windows volume; slider moves are thinned out like brightness. */
    fun volume(value: Int) {
        pendingVolume = value.coerceIn(0, 100)
        if (volumeJob?.isActive == true) return
        volumeJob = scope.launch {
            while (true) {
                val v = pendingVolume ?: break
                pendingVolume = null
                sendTo(selectedOwner(), JSONObject().put("type", "volume").put("value", v))
                delay(70)
            }
        }
    }

    fun mute(on: Boolean) {
        latest?.let { st -> st.volume?.let { latest = st.copy(volume = it.copy(muted = on)); changed() } }
        sendTo(selectedOwner(), JSONObject().put("type", "mute").put("on", on))
    }

    fun select(display: String) {
        selectedId = display
        followedId = display   // sent right below: rebuild() must not send it again
        rebuild()
        sendDisplay(display, JSONObject().put("type", "select"))
    }
    fun link(on: Boolean) {
        if (severalSources) {
            // The chain is one for the whole group: every computer is told, and they pass it on to each other.
            chainHeldUntil = System.currentTimeMillis() + 3000
            prefs.edit().putBoolean("chain", on).apply()
            for (owner in present) sendTo(owner, JSONObject().put("type", "link").put("on", on))
            _ui.update { it.copy(chain = on) }
            rebuild()
        } else send(JSONObject().put("type", "link").put("on", on))
    }
    fun profile(name: String) = send(JSONObject().put("type", "profile").put("name", name))
    fun mode(value: Int) { sendTo(selectedOwner(), JSONObject().put("type", "mode").put("value", value)) }
    fun input(display: String, code: Int) = sendDisplay(display, JSONObject().put("type", "input").put("code", code))
    fun cycle(display: String, code: Int, on: Boolean) =
        sendDisplay(display, JSONObject().put("type", "cycle").put("code", code).put("on", on))
    // ---- The mouse: how fast the pointer and the scroll go ----

    val pointerSpeed: Float get() = _ui.value.pointerSpeed
    val scrollSpeed: Float get() = _ui.value.scrollSpeed

    val air: AirTune get() = _ui.value.air

    fun setAir(tune: AirTune) {
        prefs.edit().putFloat("aimSide", tune.side).putFloat("aimUp", tune.up).putFloat("aimSmooth", tune.smooth).putFloat("aimStill", tune.still)
            .putFloat("aimLevel", tune.rest).putBoolean("aimFlipSide", tune.flipSide).putBoolean("aimFlipUp", tune.flipUp).putBoolean("aimSnap", tune.snap).putString("aimColor", tune.color).apply()
        _ui.update { it.copy(air = tune) }
    }

    private fun loadAir() = AirTune().let { d ->
        AirTune(prefs.getFloat("aimSide", d.side), prefs.getFloat("aimUp", d.up), prefs.getFloat("aimSmooth", d.smooth), prefs.getFloat("aimStill", d.still),
            prefs.getBoolean("aimFlipSide", false), prefs.getBoolean("aimFlipUp", false), prefs.getFloat("aimLevel", d.rest), prefs.getBoolean("aimSnap", false), prefs.getString("aimColor", null) ?: d.color)
    }

    fun setPointerSpeed(value: Float) {
        val v = value.coerceIn(0.4f, 3f)
        prefs.edit().putFloat("pointerSpeed", v).apply()
        _ui.update { it.copy(pointerSpeed = v) }
    }

    fun setScrollSpeed(value: Float) {
        val v = value.coerceIn(0.4f, 3f)
        prefs.edit().putFloat("scrollSpeed", v).apply()
        _ui.update { it.copy(scrollSpeed = v) }
    }

    // ---- The Remote tab: media keys, programs and power of one computer of the group (the one chosen, or the one connected) ----

    /** The device id of the computer the Remote tab and the mouse act on. */
    fun aimed(): String = _ui.value.target.ifEmpty { _ui.value.gateway }

    fun media(key: String) { sendTo(aimed(), JSONObject().put("type", "media").put("key", key)) }

    /** Asks the computer for its programs (and the icons of the favorites, which the phone keeps). */
    fun requestApps() {
        val owner = aimed()
        val ids = org.json.JSONArray().also { a -> _ui.value.favorites[owner].orEmpty().forEach { a.put(it.id) } }
        sendTo(owner, JSONObject().put("type", "apps").put("icons", ids))
    }
    /** The icons of some programs (the list being shown in the picker) that are not favorites yet. */
    fun requestIcons(ids: List<String>) {
        if (ids.isEmpty()) return
        sendTo(aimed(), JSONObject().put("type", "apps").put("icons", org.json.JSONArray().also { a -> ids.forEach { a.put(it) } }))
    }
    fun launch(id: String) { sendTo(aimed(), JSONObject().put("type", "launch").put("id", id)) }
    fun closeApp(id: String) { sendTo(aimed(), JSONObject().put("type", "closeapp").put("id", id)) }
    fun power(action: String) { sendTo(aimed(), JSONObject().put("type", "power").put("action", action)) }

    private fun loadFavorites(): Map<String, List<AppItem>> = try {
        val o = JSONObject(prefs.getString("favorites", "{}") ?: "{}")
        o.keys().asSequence().associateWith { id ->
            val a = o.getJSONArray(id)
            (0 until a.length()).map { a.getJSONObject(it).let { f -> AppItem(f.optString("id"), f.optString("name")) } }
        }
    } catch (_: Exception) { emptyMap() }

    private fun saveFavorites(map: Map<String, List<AppItem>>) {
        val o = JSONObject()
        for ((id, list) in map) o.put(id, org.json.JSONArray().also { a -> list.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name)) } })
        prefs.edit().putString("favorites", o.toString()).apply()
        _ui.update { it.copy(favorites = map) }
    }

    fun addFavorite(app: AppItem) {
        val owner = aimed()
        val map = _ui.value.favorites.toMutableMap()
        val list = map[owner].orEmpty()
        if (list.none { it.id == app.id }) map[owner] = list + AppItem(app.id, app.name)
        saveFavorites(map)
        requestApps()   // brings its icon
    }

    fun removeFavorite(id: String) {
        val owner = aimed()
        val map = _ui.value.favorites.toMutableMap()
        map[owner] = map[owner].orEmpty().filter { it.id != id }
        saveFavorites(map)
    }

    private fun parseApps(m: JSONObject): AppsList {
        val a = m.optJSONArray("apps")
        val items = (0 until (a?.length() ?: 0)).mapNotNull { a?.optJSONObject(it) }
            .map { AppItem(it.optString("id"), it.optString("name"), it.optBoolean("running")) }
        return AppsList(m.optBoolean("allowed"), items)
    }

    private fun iconFile(owner: String, id: String) =
        java.io.File(java.io.File(appContext.filesDir, "appicons").also { it.mkdirs() }, "${owner}_$id".replace(Regex("[^A-Za-z0-9._-]"), "_") + ".png")

    private fun loadIcons(favorites: Map<String, List<AppItem>>): Map<String, android.graphics.Bitmap> {
        val map = HashMap<String, android.graphics.Bitmap>()
        for ((owner, list) in favorites) for (app in list) {
            val file = iconFile(owner, app.id)
            if (file.exists()) android.graphics.BitmapFactory.decodeFile(file.path)?.let { map["$owner|${app.id}"] = it }
        }
        return map
    }

    private fun appsArrived(owner: String, m: JSONObject) {
        val icons = HashMap<String, android.graphics.Bitmap>()
        m.optJSONObject("icons")?.let { o ->
            for (id in o.keys()) try {
                val bytes = android.util.Base64.decode(o.getString(id), android.util.Base64.DEFAULT)
                iconFile(owner, id).writeBytes(bytes)
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { icons["$owner|$id"] = it }
            } catch (_: Exception) { }
        }
        _ui.update { it.copy(apps = it.apps + (owner to parseApps(m)), icons = it.icons + icons) }
    }

    // ---- The shared clipboard: text copied on this phone goes to every computer of the group, and theirs lands here ----

    @Volatile private var lastClip = ""

    fun setClipboardShare(on: Boolean) {
        prefs.edit().putBoolean("clipboardShare", on).apply()
        _ui.update { it.copy(clipboard = on) }
        SyncService.update(appContext, needsService())
    }

    // ---- This screen's brightness, set from the computers ----

    /** The menu's switch. The first time, Android asks to let the app change system settings. */
    fun setScreenShare(on: Boolean) {
        // Switched off by hand while spacedesk is showing: it stays off until spacedesk connects again.
        declined = !on && usedBy.isNotEmpty()
        prefs.edit().putBoolean("screenByAuto", false).apply()
        switchScreen(on)
    }

    private fun switchScreen(on: Boolean) {
        if (on && !ScreenShare.allowed(appContext)) {
            show("Allow SwitchMonitor to change system settings, then turn this on again.")
            ScreenShare.ask(appContext)
            return
        }
        if (on) prefs.edit().putInt("screenMode", ScreenShare.mode(appContext)).apply()
        prefs.edit().putBoolean("screenShare", on).apply()
        _ui.update { it.copy(screen = on) }
        DirectScreens.dims = on
        DirectScreens.listen(appContext, on || _ui.value.others)
        if (on) watchScreen() else {
            ScreenShare.unwatch(appContext)
            ScreenShare.restore(appContext, prefs.getInt("screenMode", 1))
        }
        tellScreen()
        SyncService.update(appContext, needsService())
    }

    /** The switch for the mouse and the screen. */
    fun setOthers(on: Boolean) {
        prefs.edit().putBoolean("others", on).apply()
        _ui.update { it.copy(others = on) }
        DirectScreens.listen(appContext, on || _ui.value.screen)
        SyncService.update(appContext, needsService())
    }

    private fun needsService() = CameraWatch.on.value || AirBrightness.on.value || Macro.armed || _ui.value.clipboard || _ui.value.others || _ui.value.screen || _ui.value.screenAuto

    private fun sendToAll(text: String) {
        if (verified) socket?.send(text)
        for (link in links.values) link.send(text)
    }

    // ---- On by itself while this device is a spacedesk screen ----

    /** Computers that say their spacedesk display is this device. */
    private val usedBy = HashSet<String>()
    private var declined = false
    private var offLater: Job? = null

    fun setScreenAuto(on: Boolean) {
        if (on && !ScreenShare.allowed(appContext)) {
            show("Allow SwitchMonitor to change system settings, then turn this on again.")
            ScreenShare.ask(appContext)
            return
        }
        prefs.edit().putBoolean("screenAuto", on).apply()
        _ui.update { it.copy(screenAuto = on) }
        declined = false
        if (!on) {
            offLater?.cancel()
            if (prefs.getBoolean("screenByAuto", false) && _ui.value.screen) switchScreen(false)
        }
        tellScreen()   // the computers answer whether this device is their spacedesk display
        SyncService.update(appContext, needsService())
    }

    @Synchronized private fun screenUse(computer: String, used: Boolean) {
        if (used) usedBy += computer else usedBy -= computer
        if (!_ui.value.screenAuto) return
        offLater?.cancel()
        if (usedBy.isNotEmpty()) {
            if (_ui.value.screen || declined || !ScreenShare.allowed(appContext)) return
            prefs.edit().putBoolean("screenByAuto", true).apply()
            switchScreen(true)
        } else offLater = scope.launch {
            delay(5000)   // a connection that drops and comes back does not flicker the screen
            if (usedBy.isNotEmpty()) return@launch
            declined = false
            if (prefs.getBoolean("screenByAuto", false) && _ui.value.screen) {
                prefs.edit().putBoolean("screenByAuto", false).apply()
                switchScreen(false)
            }
        }
    }

    private var screenTold = -1

    private fun watchScreen() = ScreenShare.watch(appContext) { if (ScreenShare.percent(appContext) != screenTold) tellScreen() }

    private fun screenMessage(): String {
        screenTold = ScreenShare.percent(appContext)
        return JSONObject().put("type", "screen").put("on", _ui.value.screen && ScreenShare.allowed(appContext)).put("percent", screenTold)
            .put("auto", _ui.value.screenAuto)
            .put("w", ScreenShare.size(appContext).first).put("h", ScreenShare.size(appContext).second).toString()
    }

    /** Every computer connected hears how this screen is (or that it is no longer offered). */
    private fun tellScreen() {
        val text = screenMessage()
        if (verified) socket?.send(text)
        for (link in links.values) link.send(text)
    }

    private fun screenAsked(percent: Int) {
        if (!_ui.value.screen) return
        screenTold = percent
        ScreenShare.set(appContext, percent)
    }

    /** Something was copied on this phone (the app's clipboard listener): it goes out when sharing is on. */
    fun clipboardChanged(text: String) {
        if (!_ui.value.clipboard || text.isEmpty() || text == lastClip || text.length > 100_000) return
        val message = JSONObject().put("type", "clip").put("id", java.util.UUID.randomUUID().toString().replace("-", ""))
            .put("text", text).put("from", MyDevices.deviceId).toString()
        val s = socket
        var sent = false
        if (s != null && _ui.value.phase == Phase.Connected) sent = s.send(message)
        for (link in links.values) if (link.send(message)) sent = true
        if (sent) lastClip = text   // not connected yet: it stays pending and goes out the next time the app is in front
    }

    /** "Send my clipboard now" (the menu): sends what is on the clipboard even if it was copied before sharing was turned on. */
    fun sendClipboardNow(text: String) {
        if (!_ui.value.clipboard) { show("Turn on Shared clipboard first."); return }
        lastClip = ""
        clipboardChanged(text)
        show("Clipboard sent.")
    }

    // ---- What Transfers needs: a short message on screen, and a way to reach the computers ----

    fun notice(text: String) = show(text)

    /** The message to the computer this phone aims at; false when it is not reachable. */
    fun sendToTarget(message: JSONObject, device: String = ""): Boolean {
        val ui = _ui.value
        return sendTo(device.ifEmpty { ui.target.ifEmpty { ui.gateway } }, message)
    }

    /** The message to every computer of the group this phone is connected to. */
    fun sendToAll(message: JSONObject) {
        val text = message.toString()
        val s = socket
        if (s != null && _ui.value.phase == Phase.Connected) s.send(text)
        for (link in links.values) link.send(text)
    }

    /** Bytes still waiting to go out to the computer this phone aims at. */
    fun queuedBytes(device: String = ""): Long {
        val ui = _ui.value
        val target = device.ifEmpty { ui.target.ifEmpty { ui.gateway } }
        if (direct(target)) return DirectLink.queuedBytes(target)
        return (if (target.isEmpty() || target == ui.gateway) socket?.queueSize() else links[target]?.socket?.queueSize()) ?: 0L
    }

    private fun clipboardArrived(text: String) {
        if (!_ui.value.clipboard || text.isEmpty() || text == lastClip) return
        lastClip = text
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val manager = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            manager.setPrimaryClip(android.content.ClipData.newPlainText("SwitchMonitor", text))
        }
    }

    // ---- The phone as the computer's mouse and keyboard (dropped, never queued, when not connected) ----

    private fun sendInput(op: JSONObject) {
        Macro.heard(op)
        sendRecorded(op, _ui.value.target)
    }

    /** The computer the mouse acts on, as recordings know it: its id, or its name when it has none. */
    fun aimedComputer(ui: RemoteUi = _ui.value): String = ui.target.ifEmpty { ui.gateway }.ifEmpty { ui.computer?.let { "name:$it" } ?: "" }

    /** The monitor layout of a computer of [aimedComputer], "" when not known. */
    fun screensOf(computer: String): String =
        (if (computer == _ui.value.gateway || computer.startsWith("name:")) primaryState else links[computer]?.state)?.screens ?: ""

    private fun stateOf(computer: String) =
        if (computer == _ui.value.gateway || computer.startsWith("name:")) primaryState else links[computer]?.state

    /** An older SwitchMonitor there: it does not know recordings shared by the group, nor showing its monitors. */
    fun outdated(computer: String): Boolean = stateOf(computer)?.let { !it.relay } == true

    /** Another device with the app, as a computer sees it connected: the Locator can make it ring. */
    data class Ringable(val id: String, val name: String, val ringing: Boolean)

    private val _ringable = kotlinx.coroutines.flow.MutableStateFlow<List<Ringable>>(emptyList())
    val ringable: kotlinx.coroutines.flow.StateFlow<List<Ringable>> = _ringable

    private fun ringListArrived(m: JSONObject) {
        val list = m.optJSONArray("devices") ?: return
        _ringable.value = (0 until list.length()).map { list.getJSONObject(it) }.map { Ringable(it.optString("id"), it.optString("name"), it.optBoolean("ringing")) }
    }

    /** A computer's Presence settings as it last said them, or null when it cannot use a camera (or is not connected). */
    fun presenceSettings(computer: String): Triple<Boolean, Int, Boolean?>? = stateOf(computer)?.let { s -> s.presenceDim?.let { Triple(it, s.presenceLevel, s.presencePause) } }

    /** To every computer of the group connected. */
    fun tellAll(message: String) = sendToAll(message)

    /** A computer that can pass a message to the other devices: [preferred] if it can, else another one connected; null when none can. */
    fun relay(preferred: String): String? {
        val able = (listOf(_ui.value.gateway) + links.keys).filter { it.isNotEmpty() && stateOf(it)?.relay == true }
        val chosen = if (preferred in able) preferred else able.minOrNull() ?: return null
        return if (chosen == _ui.value.gateway) "" else chosen
    }

    /** Input for one computer ([target], empty = the one connected); false when it could not be sent. */
    fun sendRecorded(op: JSONObject, target: String): Boolean {
        val s = socket
        val ui = _ui.value
        if (direct(target)) return DirectLink.send(target, op.put("type", "input"))
        if (target.isNotEmpty() && target != ui.gateway) {
            // Another computer of the group: straight to it when linked, else the one connected passes it on.
            val link = links[target]
            if (link?.connected == true) return link.send(op.put("type", "input").toString())
            op.put("target", target)
        }
        return s != null && ui.phase == Phase.Connected && s.send(op.put("type", "input").toString())
    }

    /** A message for one computer over its own connection, never passed on by another; false when there is none. */
    fun tellComputer(message: JSONObject, target: String): Boolean {
        val ui = _ui.value
        if (direct(target)) return DirectLink.send(target, message)
        if (target.isNotEmpty() && target != ui.gateway) return links[target]?.takeIf { it.connected }?.send(message.toString()) == true
        return socket?.takeIf { ui.phase == Phase.Connected }?.send(message.toString()) == true
    }

    private var inputRefused = 0L

    /** Whether [id] is a phone or tablet reached without a computer. */
    private fun direct(id: String) = id.isNotEmpty() && (id in _ui.value.devices || DirectLink.has(id))

    /** What another device says over its own connection: what a computer would have said, and what a device is asked for. */
    private fun directMessage(from: String, m: JSONObject) {
        val name = MyDevices.nameOf(from)
        // What acts on this device is only for those it lets in.
        val mine = _ui.value.others
        when (m.optString("type")) {
            "mirrorAck" -> MirrorService.ack(from, m.optLong("id"))
            "mirrorStop" -> MirrorService.stopFrom(from)
            "mirrorCodec" -> MirrorService.useJpegFrom(from)
            "mirrorKey" -> MirrorService.keyFrom(from)
            "mirrorInput" -> MirrorControl.handle(from, m)
            "drive" -> if (mine) ExternalMonitor.driven(appContext, from, m)
            "input" -> if (mine && MirrorControl.enabled) MirrorControl.mouse(m) else {
                // Said on the device that holds the mouse, not too often: why nothing moves here.
                val now = System.currentTimeMillis()
                if (now - inputRefused > 5000) {
                    inputRefused = now
                    DirectLink.send(from, JSONObject().put("type", "note").put("text",
                        if (!mine) "Turn on \"Others control this device\" on that device."
                        else "To use the mouse there, turn on SwitchMonitor in that device's Accessibility settings."))
                }
            }
            "monitor" -> when (m.optString("op")) {
                "list" -> if (mine) {
                    val (w, h) = ScreenShare.size(appContext)
                    DirectLink.send(from, JSONObject().put("type", "monitor").put("op", "screens").put("screens", org.json.JSONArray()
                        .put(JSONObject().put("id", "screen").put("name", deviceName()).put("number", 1).put("w", w).put("h", h).put("main", true))))
                }
                "start" -> if (mine) MirrorRequest.ask(appContext, from, name, m.optBoolean("control", true))
                "stop" -> MirrorService.stopFrom(from)
                "screens" -> ExternalMonitor.handle(from, m)
            }
            // Pictures only: the video is for computers.
            "mirrorVideo" -> DirectLink.send(from, JSONObject().put("type", "mirrorCodec"))
            "mirrorFrame" -> ExternalMonitor.deviceFrame(appContext, from, name, m)
            "mirror" -> if (!m.optBoolean("on")) ExternalMonitor.deviceStopped(from)
            "clip" -> clipboardArrived(m.optString("text"))
            "note", "mirrorNote" -> show(m.optString("text"))
        }
    }

    /** The background service follows what needs it. */
    fun refreshService() = SyncService.update(appContext, needsService())

    /** The computer of the group the touchpad and keyboard act on. */
    fun aim(deviceId: String) = _ui.update { it.copy(target = deviceId) }

    // Moves pile up here and go out together every 8 ms (about 125 a second): even steps instead of bursts, and never a flood.
    private val pendingX = java.util.concurrent.atomic.AtomicInteger()
    private val pendingY = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var pumping = false

    private fun flushMoves() {
        val x = pendingX.getAndSet(0)
        val y = pendingY.getAndSet(0)
        if (x != 0 || y != 0) sendInput(JSONObject().put("op", "move").put("dx", x).put("dy", y))
    }

    fun pointer(dx: Int, dy: Int) {
        pendingX.addAndGet(dx); pendingY.addAndGet(dy)
        if (pumping) return
        pumping = true
        scope.launch {
            try {
                var idle = 0
                while (idle < 60) {
                    delay(8)
                    if (pendingX.get() != 0 || pendingY.get() != 0) { idle = 0; flushMoves() } else idle++
                }
            } finally { pumping = false }
        }
    }

    /**
     * The air mouse: the pointer goes to this place of the active monitor (0..1 across and down). [fresh] makes the monitor the
     * pointer is on the active one.
     */
    fun pointerAt(x: Float, y: Float, fresh: Boolean) =
        sendInput(JSONObject().put("op", "at").put("x", (x * 65535).toInt()).put("y", (y * 65535).toInt()).put("fresh", fresh).put("snap", air.snap).put("color", air.color))

    /** The air mouse was switched on: the computer waits for its circle to be brought onto the pointer. */
    fun pairAir() = sendInput(JSONObject().put("op", "pair"))

    /** The air mouse was put away: the computer's ordinary pointer comes back. */
    fun snapOff() = sendInput(JSONObject().put("op", "snapoff"))

    // A click or key never overtakes the moves before it.
    fun button(name: String, down: Boolean) { flushMoves(); sendInput(JSONObject().put("op", "btn").put("b", name).put("down", down)) }
    fun click(name: String) { button(name, true); button(name, false) }
    fun wheel(delta: Int) = sendInput(JSONObject().put("op", "wheel").put("d", delta).put("h", false))
    fun hwheel(delta: Int) = sendInput(JSONObject().put("op", "wheel").put("d", delta).put("h", true))
    fun key(code: Int, up: Boolean) = sendInput(JSONObject().put("op", "key").put("vk", code).put("up", up))
    fun text(value: String) = sendInput(JSONObject().put("op", "text").put("s", value))

    fun main(display: String) = sendDisplay(display, JSONObject().put("type", "main"))
    fun preferred(display: String) = sendDisplay(display, JSONObject().put("type", "preferred"))

    private fun send(message: JSONObject) {
        val s = socket
        if (s != null && _ui.value.phase == Phase.Connected && s.send(message.toString())) return
        // Still connecting (the quick panel just opened, a reconnect): queued and sent as soon as the computer answers.
        if (savedHost != null && message.optString("type") != "pair") { background(message); return }
        if (s == null || !s.send(message.toString())) show("Not connected to the computer.")
    }

    // ---- The WebSocket ----

    private fun open(host: String, port: Int) {
        retry?.cancel()
        _ui.update { it.copy(phase = if (it.phase == Phase.Offline) Phase.Offline else Phase.Connecting, host = host, ready = false) }
        val request = Request.Builder().url("http://$host:$port/ws").build()
        val secure = SecureSocket()
        socket = secure
        secure.raw = client.newWebSocket(request, Listener(secure))
    }

    private class Listener(private val secure: SecureSocket) : WebSocketListener() {
        // The computer's answer to our own challenge, expected in "welcome" (see "challenge" below).
        @Volatile private var expected: String? = null

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (secure !== socket) return
            verified = false
            // The computer speaks first with a challenge; without a token for it, the code is needed.
            if (!MyDevices.inGroup() && savedHost?.let { tokenFor(prefs.getString("computer", null), it) } == null) _ui.update { it.copy(phase = Phase.NeedCode) }
        }

        override fun onMessage(webSocket: WebSocket, text: String) = receive(text, encrypted = false)

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (secure !== socket) return
            val plain = secure.decrypt(bytes.toByteArray())
            if (plain == null) { show("The connection to the computer was not safe and was closed."); secure.close(1000, null); return }   // not the next frame, or changed
            receive(plain, encrypted = true)
        }

        private fun receive(text: String, encrypted: Boolean) {
            if (secure !== socket) return
            val webSocket: WebSocket = secure   // every send below is encrypted
            if (secure.keyed && !encrypted) return   // after the key exchange only encrypted frames count
            val m = try { JSONObject(text) } catch (_: Exception) { return }
            if (!secure.keyed && m.optString("type") != "challenge" && m.optString("type") != "reveal") return   // before the keys only the challenge is believed
            when (m.optString("type")) {
                "recorded" -> if (verified) Macro.recorded(m)
                "macros" -> if (verified) Macro.shared(m)
                "monitor" -> if (verified) ExternalMonitor.handle(_ui.value.gateway, m)
                "challenge" -> if (!secure.keyed) secure.start(m)?.let { show(it); secure.close(1000, null) }
                "reveal" -> {
                    if (secure.keyed) return
                    val problem = secure.reveal(m)
                    if (problem != null) { show(problem); secure.close(1000, null); return }
                    challenge = secure.nonce
                    _ui.update { it.copy(verification = secure.verification, ready = true) }
                    if (MyDevices.inGroup()) {
                        // A member of the group signs the challenge with its key: no token, no code. It tells what it knows of the
                        // group, and checks the computer's answer the same way.
                        val mine = nonce()
                        memberNonce = mine
                        val known = MyDevices.export()
                        webSocket.send(JSONObject().put("type", "member").put("deviceId", MyDevices.deviceId).put("nonce", mine)
                            .put("signature", MyDevices.sign("member:$challenge:$mine:${MyDevices.deviceId}:${secure.binding}"))
                            .put("members", known.getJSONArray("members")).put("revoked", known.getJSONArray("revoked")).toString())
                        return
                    }
                    val t = savedHost?.let { tokenFor(prefs.getString("computer", null), it) } ?: return
                    signInWithToken(webSocket, t)
                }
                "bye" -> if (verified) {
                    byeAt[_ui.value.gateway] = System.currentTimeMillis()
                    socket?.close(1000, null)
                    lost()   // connects through another computer of the group, or waits for this one
                }
                "screenUse" -> if (verified) screenUse(_ui.value.gateway, m.optBoolean("used"))
                "screenSet" -> if (verified) screenAsked(m.optInt("percent"))
                "mirrorAck" -> if (verified) MirrorService.ack(_ui.value.gateway, m.optLong("id"))
                "mirrorStop" -> if (verified) MirrorService.stopFrom(_ui.value.gateway)
                "mirrorLink" -> if (verified && MirrorService.isTarget(_ui.value.gateway)) switchLink(m.optString("to"))
                "mirrorCodec" -> if (verified) MirrorService.useJpegFrom(_ui.value.gateway)
                "mirrorKey" -> if (verified) MirrorService.keyFrom(_ui.value.gateway)
                "mirrorInput" -> if (verified) MirrorControl.handle(_ui.value.gateway, m)
                "ringList" -> if (verified) ringListArrived(m)
                "locate" -> if (verified) { if (m.optBoolean("on")) Locator.start(appContext, _ui.value.gateway) else Locator.stop(false) }
                "mirrorRequest" -> if (verified) MirrorRequest.ask(appContext, _ui.value.gateway, MyDevices.computers().firstOrNull { it.deviceId == _ui.value.gateway }?.name ?: m.optString("name"))
                "apps" -> if (verified) appsArrived(_ui.value.gateway, m)
                "clip" -> if (verified) clipboardArrived(m.optString("text"))
                "blob" -> if (verified) Transfers.onBlob(appContext, m)
                "group" -> if (verified) { MyDevices.merge(m.optJSONArray("members"), m.optJSONArray("revoked"), m.optJSONObject("name")); groupChanged() }
                "memberWelcome" -> {
                    MyDevices.merge(m.optJSONArray("members"), m.optJSONArray("revoked"), m.optJSONObject("name"))
                    groupChanged()
                    val theirs = m.optString("deviceId")
                    val mine = memberNonce
                    if (mine == null || !MyDevices.verify(theirs, "server:$mine:$challenge:$theirs:${secure.binding}", m.optString("signature"))) {
                        show("This computer could not prove it is in your group.")
                        webSocket.close(1000, null)
                        return
                    }
                    verified = true
                    val name = m.optString("computer")
                    prefs.edit().putString("computer", name).apply()
                    _ui.update { it.copy(phase = Phase.Connected, computer = name, group = groupList(), gateway = theirs) }
                    flushQueue()
                    webSocket.send(MirrorService.modelMessage().toString())
                    MirrorService.reconnected(_ui.value.gateway)
                    if (_ui.value.screen || _ui.value.screenAuto) webSocket.send(screenMessage())
                    links.remove(theirs)?.close()   // the computer connected through is not also a link
                    startGroupLoop()
                    scope.launch { if (_ui.value.found.isEmpty()) search() else syncLinks() }
                }
                "enrolled" -> {
                    val code = enrollCode
                    val eco = m.optJSONObject("ecosystem")
                    if (code == null || eco == null) return
                    val answer = MyDevices.enrollAnswer(code, challenge, m.optString("deviceId"), eco.optString("id"), secure.binding)
                    if (!java.security.MessageDigest.isEqual(answer.toByteArray(), m.optString("answer").toByteArray())) {
                        show("That computer could not prove it showed the code.")
                        _ui.update { it.copy(enrolling = false) }
                        return
                    }
                    if (!MyDevices.join(eco)) {
                        show("The group it sent is not valid.")
                        _ui.update { it.copy(enrolling = false) }
                        return
                    }
                    enrollCode = null
                    refreshGroup()
                    setMode("group")
                    show("This phone is now one of your devices.")
                    // The computer hangs up after letting us in: connect again, this time signing in as a member.
                    val host = savedHost
                    val port = savedPort
                    socket = null
                    webSocket.close(1000, null)
                    if (host != null) open(host, port)
                }
                "paired" -> {
                    // Only the answer to the pairing this phone asked for: a stray "paired" would replace the saved token.
                    if (!pairingSent) return
                    pairingSent = false
                    verified = true
                    prefs.edit().putString("computer", m.optString("computer")).apply()
                    savedHost?.let { keep(m.optString("computer").ifBlank { it }, it, savedPort, m.optString("token")) }
                    _ui.update { it.copy(phase = Phase.Connected, computer = m.optString("computer"), message = null, enrolling = false) }
                    flushQueue()
                }
                "welcome" -> {
                    val sure = expected
                    if (sure == null || !java.security.MessageDigest.isEqual(sure.toByteArray(), m.optString("proof").toByteArray())) {
                        // Not the computer we paired with (or one that lost our pairing): keep the token, say so, hang up.
                        show("This computer could not prove it is the one you paired with.")
                        webSocket.close(1000, null)
                        return
                    }
                    verified = true
                    prefs.edit().putString("computer", m.optString("computer")).apply()
                    savedHost?.let { keep(m.optString("computer").ifBlank { it }, it, savedPort, null) }   // its address may have changed
                    _ui.update { it.copy(phase = Phase.Connected, computer = m.optString("computer")) }
                    flushQueue()
                    webSocket.send(MirrorService.modelMessage().toString())
                    MirrorService.reconnected(_ui.value.gateway)
                    if (_ui.value.screen || _ui.value.screenAuto) webSocket.send(screenMessage())
                }
                "state" -> {
                    if (!verified) return
                    val state = try { parseState(m) } catch (_: Exception) { return }
                    primaryState = state
                    prefs.edit().putString("lastState", text).apply()
                    rebuild()
                }
                "error" -> {
                    _ui.update { it.copy(enrolling = false) }
                    if (m.optString("code") == "removed") {
                        // Only believed from a computer that proved it is in the group (an impostor cannot make the phone leave).
                        if (verified) removedFromGroup()
                        return
                    }
                    if (m.optString("code") == "unpaired" && _ui.value.groupMode) {
                        // A computer of the group stopped serving this phone (it left the group, say): nothing to pair again; the phone keeps looking.
                        _ui.update { it.copy(phase = Phase.Offline, state = null) }
                        return
                    }
                    if (m.optString("code") == "notMember") {
                        // This computer is not in our group (or does not know us yet): its pairing token, if we have one, else a code.
                        val t = savedHost?.let { tokenFor(prefs.getString("computer", null), it) }
                        if (t != null) signInWithToken(webSocket, t) else _ui.update { it.copy(phase = Phase.NeedCode) }
                        return
                    }
                    if (m.optString("code") == "unpaired") {
                        savedHost?.let { dropToken(prefs.getString("computer", null), it) }
                        _ui.update { it.copy(phase = Phase.NeedCode, state = null) }
                    }
                    // A computer with an older version does not know the background messages (presence, the screen): nothing to tell the person.
                    val problem = m.optString("error")
                    if (Regex("^Unknown command \\\"(presence|screen|mirror\\w*)\\\"").containsMatchIn(problem)) return
                    show(problem)
                }
            }
        }

        /** Proves we hold the token without sending it, and asks the computer to prove it holds it too (a device pretending to be the computer learns nothing). */
        private fun signInWithToken(webSocket: WebSocket, token: String) {
            val mine = nonce()
            val theirs = challenge
            val tail = ":" + secure.binding
            expected = proof(token, "computer:$mine:$theirs$tail")
            webSocket.send(JSONObject().put("type", "hello").put("nonce", mine).put("proof", proof(token, "phone:$theirs:$mine$tail")).toString())
        }

        private fun nonce(): String = android.util.Base64.encodeToString(ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }, android.util.Base64.NO_WRAP)

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { if (secure === socket) closed(_ui.value.gateway, null); lost() }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { if (secure === socket) closed(_ui.value.gateway, t); lost() }

        private fun lost() {
            if (secure !== socket) return
            socket = null
            primaryState = null
            changed()
            if (!wanted) return
            links.values.firstOrNull { it.connected }?.let { other ->
                // Another computer of the group is live: connect through it (the lost one becomes a link when it is back).
                scope.launch { choose(other.host, other.port, other.name, viaGroup = true) }
                return
            }
            rebuild()
            _ui.update { it.copy(phase = Phase.Offline, ready = false) }
            retry?.cancel()
            // Quick retries while something is on screen; slower ones for the notification (away from home, say).
            val wait = if ("app" in holders || "panel" in holders) 3000L else 20000L
            retry = scope.launch {
                delay(wait)
                val host = savedHost
                if (wanted && socket == null && host != null) open(host, savedPort)
            }
        }
    }

    /** HMAC-SHA256 of [text] with the token as key, base64 (same as PhoneStore.Proof on the computer). */
    private fun proof(token: String, text: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return android.util.Base64.encodeToString(mac.doFinal(text.toByteArray(Charsets.UTF_8)), android.util.Base64.NO_WRAP)
    }

    private fun show(text: String) {
        if (text.isBlank()) return
        _ui.update { it.copy(message = text) }
        messageClear?.cancel()
        messageClear = scope.launch {
            delay(4000)
            _ui.update { if (it.message == text) it.copy(message = null) else it }
        }
    }
}
