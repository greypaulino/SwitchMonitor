package com.greypaulino.switchmonitor.data

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * Finds SwitchMonitor computers on this Wi-Fi: a UDP broadcast "SWITCHMONITOR?" to port 47821, answered by each
 * computer with {"app":"SwitchMonitor","computer":"...","port":47820}.
 */
object Discovery {
    const val DISCOVERY_PORT = 47821
    private const val QUESTION = "SWITCHMONITOR?"

    /** [enough] ends the search as soon as an answer satisfies it. */
    suspend fun search(context: Context, timeoutMs: Long = 2500, enough: ((Found) -> Boolean)? = null): List<Found> = withContext(Dispatchers.IO) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("switchmonitor-search")?.apply { setReferenceCounted(false) }
        val found = LinkedHashMap<String, Found>()
        try {
            lock?.acquire()
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 300
                val question = QUESTION.toByteArray()
                // On the cable every address of that small network is asked one by one: a broadcast does not always get across it.
                val targets = broadcastAddresses() + cableHosts()
                val deadline = System.currentTimeMillis() + timeoutMs
                var nextAsk = 0L
                val buffer = ByteArray(1024)
                while (System.currentTimeMillis() < deadline) {
                    if (System.currentTimeMillis() >= nextAsk) {   // ask a few times: a single UDP packet can be lost
                        for (target in targets) {
                            try { socket.send(DatagramPacket(question, question.size, target, DISCOVERY_PORT)) } catch (_: Exception) { }
                        }
                        nextAsk = System.currentTimeMillis() + 800
                    }
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val host = packet.address?.hostAddress ?: continue
                    try {
                        val answer = JSONObject(String(packet.data, 0, packet.length, Charsets.UTF_8))
                        if (answer.optString("app") != "SwitchMonitor") continue
                        found[host] = Found(answer.optString("computer", host), host, answer.optInt("port", Remote.DEFAULT_PORT), answer.optString("deviceId"), answer.optString("group").take(40))
                    } catch (_: Exception) { }
                    if (enough != null && found[host]?.let(enough) == true) break
                }
            }
        } catch (_: Exception) {
        } finally {
            try { lock?.release() } catch (_: Exception) { }
        }
        // The same computer can answer on several networks (Wi-Fi and the USB cable): the cable is the one to use.
        val onCable = found.values.map { it.copy(wired = isCable(it.host)) }
        val unique = onCable.groupBy { it.deviceId.ifEmpty { it.host } }.values.map { same -> same.firstOrNull { it.wired != avoidCable } ?: same.first() }
        unique.sortedBy { it.name.lowercase() }
    }

    // ---- The USB cable: with USB tethering on, the phone is the router of a small network of its own that has the computer in it ----

    /** The computer asked to go by Wi-Fi although the cable is there. */
    @Volatile var avoidCable = false

    private val cableName = Regex("^(rndis|usb|ncm|eth)\\d*$")

    /** Whether something is plugged in at the other end (the interface can stay up with USB tethering on and the cable pulled out). */
    private fun carrier(name: String): Boolean =
        try { java.io.File("/sys/class/net/$name/carrier").readText().trim() != "0" } catch (_: Exception) { true }

    private fun cableInterfaces(): List<NetworkInterface> = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { nic ->
            nic.isUp && !nic.isLoopback && cableName.matches(nic.name) && nic.interfaceAddresses.any { it.address is Inet4Address } && carrier(nic.name)
        }
    } catch (_: Exception) { emptyList() }

    /** The other addresses of the wired network (its own /24 at most). */
    private fun cableHosts(): List<InetAddress> {
        val list = mutableListOf<InetAddress>()
        for (nic in cableInterfaces()) for (own in nic.interfaceAddresses) {
            val mine = (own.address as? Inet4Address)?.address ?: continue
            for (last in 1..254) {
                if (last == (mine[3].toInt() and 0xFF)) continue
                list += InetAddress.getByAddress(byteArrayOf(mine[0], mine[1], mine[2], last.toByte()))
            }
        }
        return list
    }

    /** Whether USB tethering (or a network cable) gives this phone a wired network now. */
    fun cableUp(): Boolean = cableInterfaces().isNotEmpty()

    /** Whether [host] is on that wired network. */
    fun isCable(host: String): Boolean {
        val address = try { InetAddress.getByName(host).address } catch (_: Exception) { return false }
        if (address.size != 4) return false
        for (nic in cableInterfaces()) for (own in nic.interfaceAddresses) {
            val mine = (own.address as? Inet4Address)?.address ?: continue
            val bits = own.networkPrefixLength.toInt().coerceIn(0, 32)
            var same = true
            for (i in 0 until 4) {
                val mask = if (bits >= (i + 1) * 8) 0xFF else if (bits <= i * 8) 0 else (0xFF shl (8 - (bits - i * 8))) and 0xFF
                if ((address[i].toInt() and mask) != (mine[i].toInt() and mask)) { same = false; break }
            }
            if (same) return true
        }
        return false
    }

    /** 255.255.255.255 plus each Wi-Fi/Ethernet subnet's own broadcast address (some routers drop the first). */
    internal fun broadcastAddresses(): List<InetAddress> {
        val list = mutableListOf<InetAddress>(InetAddress.getByName("255.255.255.255"))
        try {
            for (nic in NetworkInterface.getNetworkInterfaces()) {
                if (!nic.isUp || nic.isLoopback) continue
                for (address in nic.interfaceAddresses) {
                    if (address.address is Inet4Address) address.broadcast?.let { if (it !in list) list += it }
                }
            }
        } catch (_: Exception) { }
        return list
    }
}
