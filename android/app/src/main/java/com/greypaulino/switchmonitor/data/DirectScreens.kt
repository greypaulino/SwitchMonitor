package com.greypaulino.switchmonitor.data

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketAddress
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Brightness from device to device, with no computer in between. A device that shares its screen listens on UDP port 47822;
 * another one of the group asks who is there and sets the level. Every message is signed with the sender's key and carries
 * its certificate, so only members of "My devices" are heard, and an old message cannot be played again. The whole message is
 * also encrypted with a key only the group can work out: these go to every address of the network, and someone else on it
 * must not learn the devices' names and identifiers.
 */
object DirectScreens {
    private const val PORT = 47822
    private const val FRESH_MS = 120_000L

    /** [dim]: it lets its brightness be set; a device may be in reach (mouse, screen) without that. */
    data class Screen(val id: String, val name: String, val percent: Int, val seen: Long, val dim: Boolean = true)

    /** Whether this device lets its brightness be set. */
    @Volatile var dims = false

    private val _screens = MutableStateFlow<List<Screen>>(emptyList())
    val screens: StateFlow<List<Screen>> = _screens

    private val addresses = java.util.concurrent.ConcurrentHashMap<String, SocketAddress>()
    private val heard = java.util.concurrent.ConcurrentHashMap<String, Long>()   // the newest message of each sender and type
    private var lastAt = 0L

    // ---- Both sides ----

    @Synchronized private fun stamp(): Long = maxOf(System.currentTimeMillis(), lastAt + 1).also { lastAt = it }

    private val MAGIC = "SMD2".toByteArray()
    private val random = java.security.SecureRandom()

    private fun cipher(mode: Int, iv: ByteArray): javax.crypto.Cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, javax.crypto.spec.SecretKeySpec(MyDevices.broadcastKey(), "AES"), javax.crypto.spec.GCMParameterSpec(128, iv))
    }

    private fun seal(plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also(random::nextBytes)
        return MAGIC + iv + cipher(javax.crypto.Cipher.ENCRYPT_MODE, iv).doFinal(plain)
    }

    /** Throws for anything not sealed with this group's key. */
    private fun open(data: ByteArray): ByteArray {
        require(data.size > 32 && data.copyOfRange(0, 4).contentEquals(MAGIC))
        return cipher(javax.crypto.Cipher.DECRYPT_MODE, data.copyOfRange(4, 16)).doFinal(data, 16, data.size - 16)
    }

    private fun message(type: String, to: String, percent: Int): ByteArray {
        val at = stamp()
        val me = MyDevices.deviceId
        return seal(JSONObject().put("t", type).put("from", me).put("to", to).put("percent", percent).put("at", at)
            .put("model", MirrorService.modelMessage().optString("model"))   // only a label, so it is not signed
            .put("sig", MyDevices.sign("direct|$type|$me|$to|$percent|$at"))
            .put("dim", dims)
            .put("cert", MyDevices.ownCert()).put("revoked", MyDevices.export().optJSONArray("revoked"))
            .toString().toByteArray())
    }

    private fun send(socket: DatagramSocket, to: SocketAddress, data: ByteArray) {
        try { socket.send(DatagramPacket(data, data.size, to)) } catch (_: Exception) { }
    }

    /** The message, when it is from a member of the group, for this device, new, and properly signed. */
    private fun read(packet: DatagramPacket): JSONObject? = try {
        val o = JSONObject(String(open(packet.data.copyOf(packet.length)), Charsets.UTF_8))
        val type = o.getString("t")
        val from = o.getString("from")
        val to = o.getString("to")
        val at = o.getLong("at")
        val key = "$from|$type"
        if (from == MyDevices.deviceId || (to.isNotEmpty() && to != MyDevices.deviceId) || abs(System.currentTimeMillis() - at) > FRESH_MS || at <= (heard[key] ?: 0L)) null
        else {
            MyDevices.merge(o.optJSONObject("cert")?.let { JSONArray().put(it) }, o.optJSONArray("revoked"))
            if (!MyDevices.verify(from, "direct|$type|$from|$to|${o.getInt("percent")}|$at", o.getString("sig"))) null
            else o.also { heard[key] = at }
        }
    } catch (_: Exception) { null }

    private fun receive(socket: DatagramSocket, handle: (JSONObject, SocketAddress) -> Unit) {
        val buffer = ByteArray(8192)
        while (!socket.isClosed) {
            val packet = DatagramPacket(buffer, buffer.size)
            try { socket.receive(packet) } catch (_: Exception) { continue }
            read(packet)?.let { runCatching { handle(it, packet.socketAddress) } }
        }
    }

    // ---- This device's screen, offered ----

    private var server: DatagramSocket? = null
    private var lock: WifiManager.MulticastLock? = null

    /** Where that device was last heard from. */
    fun addressOf(id: String): java.net.InetAddress? = (addresses[id] as? InetSocketAddress)?.address

    /** Listens while this screen is shared. */
    @Synchronized fun listen(context: Context, on: Boolean) {
        DirectLink.listen(on)
        val app = context.applicationContext
        if (!on) {
            server?.close(); server = null
            runCatching { lock?.release() }; lock = null
            return
        }
        if (server != null) return
        val socket = try {
            DatagramSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(PORT)) }
        } catch (_: Exception) { return }
        server = socket
        lock = (app.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.createMulticastLock("switchmonitor-direct")?.apply { setReferenceCounted(false); acquire() }
        thread(name = "DirectScreen", isDaemon = true) {
            receive(socket) { m, from ->
                val type = m.getString("t")
                if (type == "set" && dims && ScreenShare.allowed(app)) ScreenShare.set(app, m.getInt("percent").coerceIn(0, 100))
                if (type == "set" || type == "ask") send(socket, from, message("screen", m.getString("from"), ScreenShare.percent(app)))
            }
        }
    }

    // ---- Other devices' screens ----

    private var client: DatagramSocket? = null

    @Synchronized private fun client(): DatagramSocket = client ?: DatagramSocket().also { socket ->
        socket.broadcast = true
        client = socket
        thread(name = "DirectScreens", isDaemon = true) {
            receive(socket) { m, from ->
                if (m.getString("t") != "screen") return@receive
                val id = m.getString("from")
                addresses[id] = from
                val screen = Screen(id, m.optString("model").take(48).ifBlank { MyDevices.nameOf(id) }, m.getInt("percent").coerceIn(0, 100), System.currentTimeMillis(), m.optBoolean("dim", true))
                _screens.update { list -> (list.filter { it.id != id } + screen).sortedBy { it.name.lowercase() } }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watching: Job? = null

    /** While the app is in front: who is sharing a screen is asked every few seconds; those silent for a while are dropped. */
    @Synchronized fun watch(on: Boolean) {
        watching?.cancel(); watching = null
        if (on) watching = scope.launch {
            var turn = 0
            while (true) {
                if (MyDevices.inGroup()) {
                    val question = message("ask", "", 0)
                    for (address in Discovery.broadcastAddresses()) send(client(), InetSocketAddress(address, PORT), question)
                    // Broadcasts are easily lost on Wi-Fi: a device already found is asked at its own address too.
                    for (address in addresses.values) send(client(), address, question)
                    // Some devices never receive broadcasts: every so often each address of this network is asked by itself.
                    if (turn++ % 3 == 0) for (address in neighbours()) send(client(), InetSocketAddress(address, PORT), question)
                    val old = System.currentTimeMillis() - 30_000
                    _screens.update { list -> list.filter { it.seen >= old } }
                } else _screens.value = emptyList()
                delay(4000)
            }
        }
    }

    /** The other addresses of the networks this device is on (its own /24 at most). */
    private fun neighbours(): List<java.net.InetAddress> = try {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && it.name.startsWith("wlan") }
            .flatMap { it.interfaceAddresses }.mapNotNull { it.address as? java.net.Inet4Address }.flatMap { own ->
                val bytes = own.address
                (1..254).filter { it != (bytes[3].toInt() and 0xFF) }.map { java.net.InetAddress.getByAddress(byteArrayOf(bytes[0], bytes[1], bytes[2], it.toByte())) }
            }
    } catch (_: Exception) { emptyList() }

    private val wanted = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private var sending: Job? = null

    /** A new level for one of those screens. Only the newest goes out, a few times a second (each message is signed). */
    @Synchronized fun set(id: String, percent: Int) {
        wanted[id] = percent.coerceIn(0, 100)
        if (sending?.isActive == true) return
        sending = scope.launch {
            while (wanted.isNotEmpty()) {
                for (key in wanted.keys.toList()) {
                    val level = wanted.remove(key) ?: continue
                    val to = addresses[key] ?: continue
                    send(client(), to, message("set", key, level))
                }
                delay(120)
            }
        }
    }
}
