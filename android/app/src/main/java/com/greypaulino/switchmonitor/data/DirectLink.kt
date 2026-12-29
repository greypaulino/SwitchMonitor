package com.greypaulino.switchmonitor.data

import android.util.Base64
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * The connection from device to device (TCP port 47823), for the screen and the mouse: the same messages a computer would
 * pass on, with no computer. Both ends prove they are members of the group by signing the keys of this connection (ECDH
 * P-256), and everything after that goes encrypted (AES-256-GCM, a key for each direction).
 */
internal object DirectLink {
    private const val PORT = 47823
    private const val MOST = 1_500_000

    private class Link(val peer: String, val socket: Socket, val session: SecureSession, val inbound: Boolean) {
        val out = LinkedBlockingQueue<String>()
        val queued = AtomicLong()
    }

    private val links = ConcurrentHashMap<String, Link>()
    private val connecting = ConcurrentHashMap<String, LinkedBlockingQueue<String>>()
    private var server: ServerSocket? = null
    private val greeting = java.util.concurrent.Semaphore(8)

    /** What arrives: the member it comes from and the message. */
    @Volatile var received: (String, JSONObject) -> Unit = { _, _ -> }

    fun has(peer: String) = links.containsKey(peer) || connecting.containsKey(peer)

    fun queuedBytes(peer: String): Long = links[peer]?.queued?.get() ?: 0L

    /** Sends to that device, connecting first when needed; false when it is not known where it is. */
    @Synchronized fun send(peer: String, message: JSONObject): Boolean {
        val text = message.toString()
        links[peer]?.let { put(it, text); return true }
        connecting[peer]?.let { if (it.size < 50) it.add(text); return true }
        val address = DirectScreens.addressOf(peer) ?: return false
        val waiting = LinkedBlockingQueue<String>().apply { add(text) }
        connecting[peer] = waiting
        thread(name = "DirectConnect", isDaemon = true) {
            val link = runCatching { connect(peer, address) }.getOrNull()
            synchronized(this) {
                connecting.remove(peer)
                if (link != null) {
                    start(link)
                    while (true) put(link, waiting.poll() ?: break)
                }
            }
        }
        return true
    }

    private fun put(link: Link, text: String) {
        if (link.queued.addAndGet(text.length.toLong()) > 6_000_000) close(link)   // the other end stopped reading
        else link.out.add(text)
    }

    @Synchronized fun listen(on: Boolean) {
        if (!on) {
            runCatching { server?.close() }; server = null
            links.values.filter { it.inbound }.forEach(::close)
            return
        }
        if (server != null) return
        val socket = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(PORT)) } }.getOrNull() ?: return
        server = socket
        thread(name = "DirectServer", isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: continue
                // Only a few can be introducing themselves at once, each with limited time: nobody can pile up threads here.
                if (!greeting.tryAcquire()) { runCatching { client.close() }; continue }
                thread(name = "DirectAccept", isDaemon = true) {
                    val guard = java.util.Timer(true).apply { schedule(object : java.util.TimerTask() { override fun run() { runCatching { client.close() } } }, 10_000) }
                    val link = runCatching { accept(client) }.getOrNull()
                    guard.cancel()
                    greeting.release()
                    if (link == null) runCatching { client.close() } else synchronized(this) { start(link) }
                }
            }
        }
    }

    private fun start(link: Link) {
        links.put(link.peer, link)?.let(::close)
        thread(name = "DirectWrite", isDaemon = true) {
            runCatching {
                val output = DataOutputStream(link.socket.getOutputStream().buffered())
                while (!link.socket.isClosed) {
                    val text = link.out.poll(10, java.util.concurrent.TimeUnit.SECONDS) ?: ""   // empty: only to notice a dead link
                    write(output, link.session.encrypt(text))
                    link.queued.addAndGet(-text.length.toLong())
                }
            }
            close(link)
        }
        thread(name = "DirectRead", isDaemon = true) {
            runCatching {
                val input = DataInputStream(link.socket.getInputStream().buffered())
                link.socket.soTimeout = 30_000
                while (true) {
                    val text = link.session.decrypt(read(input, MOST)) ?: break
                    if (text.isNotEmpty()) runCatching { received(link.peer, JSONObject(text)) }
                }
            }
            close(link)
        }
    }

    private fun close(link: Link) {
        links.remove(link.peer, link)
        runCatching { link.socket.close() }
        link.out.add("")   // wakes the writer
    }

    private fun write(output: DataOutputStream, bytes: ByteArray) {
        output.writeInt(bytes.size); output.write(bytes); output.flush()
    }

    private fun read(input: DataInputStream, most: Int): ByteArray {
        val size = input.readInt()
        require(size in 1..most)
        return ByteArray(size).also { input.readFully(it) }
    }

    // ---- Who is on the other end ----

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun keys(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun nonce() = b64(ByteArray(16).also { SecureRandom().nextBytes(it) })

    private fun hello(mine: KeyPair, nonce: String) = JSONObject().put("from", MyDevices.deviceId).put("ecdh", b64(mine.public.encoded))
        .put("nonce", nonce).put("cert", MyDevices.ownCert())

    private fun known(hello: JSONObject) {
        MyDevices.merge(hello.optJSONObject("cert")?.let { org.json.JSONArray().put(it) }, hello.optJSONArray("revoked"))
    }

    private fun send(output: DataOutputStream, message: JSONObject) = write(output, message.toString().toByteArray())

    private fun take(input: DataInputStream) = JSONObject(String(read(input, 8192), Charsets.UTF_8))

    private fun transcript(client: JSONObject, server: JSONObject): ByteArray = MessageDigest.getInstance("SHA-256").digest(
        listOf("SwitchMonitor/direct/1", client.getString("from"), server.getString("from"), client.getString("ecdh"), server.getString("ecdh"),
            client.getString("nonce"), server.getString("nonce")).joinToString("|").toByteArray())

    private fun session(mine: KeyPair, theirs: String, transcript: ByteArray, isClient: Boolean): SecureSession {
        val other = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.decode(theirs, Base64.NO_WRAP)))
        val secret = KeyAgreement.getInstance("ECDH").apply { init(mine.private); doPhase(other, true) }.generateSecret()
        fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
        val prk = hmac(transcript, secret)
        var block = ByteArray(0)
        var material = ByteArray(0)
        for (i in 1..3) { block = hmac(prk, block + "SwitchMonitor direct".toByteArray() + byteArrayOf(i.toByte())); material += block }
        val (up, down) = material.copyOfRange(0, 32) to material.copyOfRange(32, 64)
        val (upStart, downStart) = material.copyOfRange(64, 68) to material.copyOfRange(68, 72)
        val binding = b64(transcript)
        return if (isClient) SecureSession(up, upStart, down, downStart, binding) else SecureSession(down, downStart, up, upStart, binding)
    }

    private fun connect(peer: String, address: java.net.InetAddress): Link {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(address, PORT), 4000)
            socket.soTimeout = 6000
            socket.tcpNoDelay = true
            val output = DataOutputStream(socket.getOutputStream())
            val input = DataInputStream(socket.getInputStream())
            val mine = keys()
            val client = hello(mine, nonce())
            send(output, client)
            val server = take(input)
            known(server)
            require(server.getString("from") == peer)
            val transcript = transcript(client, server)
            require(MyDevices.verify(peer, "link|server|${b64(transcript)}", server.getString("sig")))
            send(output, JSONObject().put("sig", MyDevices.sign("link|client|${b64(transcript)}")))
            return Link(peer, socket, session(mine, server.getString("ecdh"), transcript, true), inbound = false)
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    private fun accept(socket: Socket): Link {
        socket.soTimeout = 6000
        socket.tcpNoDelay = true
        val output = DataOutputStream(socket.getOutputStream())
        val input = DataInputStream(socket.getInputStream())
        val client = take(input)
        known(client)
        val peer = client.getString("from")
        require(MyDevices.isMember(peer) && peer != MyDevices.deviceId)
        val mine = keys()
        val server = hello(mine, nonce())
        val transcript = transcript(client, server)
        send(output, server.put("sig", MyDevices.sign("link|server|${b64(transcript)}")))
        require(MyDevices.verify(peer, "link|client|${b64(transcript)}", take(input).getString("sig")))
        return Link(peer, socket, session(mine, client.getString("ecdh"), transcript, false), inbound = true)
    }
}
