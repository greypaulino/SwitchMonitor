package com.greypaulino.switchmonitor.data

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioAttributes
import android.media.AudioRecord
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.greypaulino.switchmonitor.R
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Shows this phone's screen in a window of ONE computer, while the person lets it (Android asks every time).
 * The screen goes as H.264 video over the encrypted connection; when the computer cannot play that (or does not answer), as
 * JPEG pictures, one at a time. Either way nothing piles up: what the computer has not answered yet is limited.
 */
class MirrorService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    @Volatile private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var thread: HandlerThread? = null
    @Volatile private var handler: Handler? = null

    // Everything below is used on the capture thread only.
    private var wantVideo = true
    private var video = false
    private var reader: ImageReader? = null
    private var encoder: MediaCodec? = null
    private var config: ByteArray? = null
    private var frame: Bitmap? = null
    private var padded: Bitmap? = null
    private var width = 0
    private var height = 0
    private var fullLong = 0   // the phone's own long side: the computer sizes its window from it, however small the picture sent
    private var dirty = false
    private var number = 0L
    private var waiting = 0L          // JPEG: the picture the computer has not answered, 0 when none
    private var sentAt = 0L
    private var unansweredSince = 0L
    private var quality = 60
    private var sentId = 0L           // video: the last piece sent, and the last one the computer answered
    private var ackedId = 0L
    private var ackAt = 0L
    private var firstSentAt = 0L
    private var skipping = false      // video: waiting for the next key frame after dropping some
    private var keyAskedAt = 0L
    private var counted = 0
    private var bytes = 0L
    private var countedFrom = 0L
    private val model = modelName()
    private val session = java.util.UUID.randomUUID().toString().replace("-", "")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || intent == null) { finish(); return START_NOT_STICKY }
        if (projection != null) return START_NOT_STICKY
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL, "Showing this screen", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, MirrorService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.g_monitor)
            .setContentTitle("A computer sees this screen")
            .setContentText(intent.getStringExtra(EXTRA_NAME) ?: "SwitchMonitor")
            .addAction(0, "Stop", stop).setOngoing(true).build()
        // Android wants the service in the foreground with this kind BEFORE the capture is asked for.
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(ID, notification)

        lockAfter = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        target = intent.getStringExtra(EXTRA_DEVICE) ?: ""
        @Suppress("DEPRECATION") val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
        val projector = getSystemService(MediaProjectionManager::class.java)
        val granted = data?.let { runCatching { projector.getMediaProjection(intent.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED), it) }.getOrNull() }
        if (granted == null) { Remote.notice("Android did not allow showing the screen."); finish(); return START_NOT_STICKY }
        projection = granted
        Remote.init(this)
        Remote.hold("mirror")
        val capture = HandlerThread("mirror").apply { start() }
        thread = capture
        val on = Handler(capture.looper)
        handler = on
        // Android 14 refuses to capture without this, and it is how the person's "stop sharing" arrives.
        granted.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { Log.w("Mirror", "Android stopped the capture"); finish() }
            override fun onCapturedContentResize(w: Int, h: Int) { resize(w, h) }
        }, on)
        on.post {
            val (w, h, density) = screenSize()
            cableLink = wired()
            link.value = if (cableLink) "usb" else "wifi"
            if (!begin(w, h, density)) { Remote.notice("Android could not capture the screen."); finish() } else { on.post(tick); startAudio(granted) }
        }
        instance = this
        active.value = true
        startedAt = ShareSafety.started(this, intent.getStringExtra(EXTRA_NAME) ?: "A computer")
        return START_NOT_STICKY
    }

    // ---- Sound of the phone (what apps play), when the person allowed the microphone permission Android asks for it ----

    @Volatile private var recorder: AudioRecord? = null
    private var mutedByUs = false
    private var lockAfter = false
    private var startedAt = 0L

    /** Whether the computer this screen goes to is reached by the USB cable now: there is room for much more than Wi-Fi gives. */
    private fun wired(): Boolean {
        val u = Remote.ui.value
        val id = target.ifEmpty { u.gateway }
        val host = u.host
        if (id == u.gateway && host != null) return Discovery.isCable(host)   // the connection in use, whichever it is now
        return u.cable && u.found.any { it.deviceId == id && it.wired }
    }

    private var cableLink = false
    private var made = 0
    private var dropped = 0
    private var skips = 0
    private var big = 0
    private var unsent = 0
    private var maxPending = 0
    private var statAt = 0L
    private var lastReady = true
    private var linkCheckedAt = 0L

    /**
     * The connection to the computer can change under the screen (the cable plugged in or pulled out): when it comes back, the computer gets
     * a key frame at once, and the picture and the sound are made again for what the new connection carries.
     */
    private fun watchLink(now: Long) {
        val ready = Remote.ui.value.ready
        if (ready && !lastReady) {
            ackedId = sentId; ackAt = now; unansweredSince = 0; waiting = 0
            if (video) { skipping = true; askKey() } else dirty = true
        }
        lastReady = ready
        if (!ready) return
        val cable = wired()
        if (cable == cableLink) return
        cableLink = cable
        link.value = if (cable) "usb" else "wifi"
        Log.i("Mirror", "Now by ${if (cable) "the cable" else "Wi-Fi"}")
        ackedId = sentId; ackAt = now
        val (w, h, d) = screenSize()
        begin(w, h, d)
        restartAudio()
    }

    private fun fresh() {
        if (projection == null) return
        Log.i("Mirror", "Connected again: new video")
        ackedId = sentId; ackAt = SystemClock.elapsedRealtime(); unansweredSince = 0; waiting = 0
        val (w, h, d) = screenSize()
        begin(w, h, d)
    }

    private fun restartAudio() {
        val old = recorder ?: return   // there was no sound
        recorder = null
        runCatching { old.stop() }
        runCatching { old.release() }
        projection?.let { startAudio(it) }
    }

    private var stereo = false

    private fun startAudio(granted: MediaProjection) {
        if (Build.VERSION.SDK_INT < 29) return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) { Log.i("Mirror", "No sound: no permission"); return }
        try {
            val config = AudioPlaybackCaptureConfiguration.Builder(granted)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            // By cable: CD quality stereo (48 kHz, 50 ms pieces). By Wi-Fi: mono at 24 kHz, which is what that connection carries without losing pictures.
            stereo = wired()
            val rate = if (stereo) 48000 else AUDIO_RATE
            val channels = if (stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
            val size = if (stereo) 9600 else AUDIO_CHUNK
            val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(channels).build()
            val least = AudioRecord.getMinBufferSize(rate, channels, AudioFormat.ENCODING_PCM_16BIT)
            val record = AudioRecord.Builder().setAudioPlaybackCaptureConfig(config).setAudioFormat(format).setBufferSizeInBytes(maxOf(least, size * 4)).build()
            record.startRecording()
            recorder = record
            // What the computer plays comes from here: the phone itself goes quiet meanwhile (and is as it was when this ends).
            val sound = getSystemService(android.media.AudioManager::class.java)
            if (!sound.isStreamMute(android.media.AudioManager.STREAM_MUSIC)) {
                sound.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_MUTE, 0)
                mutedByUs = true
            }
            Thread({
                val chunk = ByteArray(size)
                while (recorder === record && projection != null) {
                    var got = 0
                    while (got < chunk.size && recorder === record) {
                        val n = record.read(chunk, got, chunk.size - got)
                        if (n <= 0) break
                        got += n
                    }
                    if (got < chunk.size) { if (recorder !== record) break else continue }
                    // Silence is not sent.
                    var loud = false
                    var i = 1
                    while (i < chunk.size) { if (kotlin.math.abs(chunk[i].toInt()) > 0) { loud = true; break }; i += 2 }
                    if (!loud) continue
                    Remote.sendToTarget(JSONObject().put("type", "mirrorAudio").put("session", session).put("rate", rate).put("channels", if (stereo) 2 else 1)
                        .put("data", android.util.Base64.encodeToString(chunk, android.util.Base64.NO_WRAP)), target)
                }
            }, "mirror audio").start()
            Log.i("Mirror", "Sound on: $rate Hz, ${if (stereo) "stereo" else "mono"}")
        } catch (e: Exception) {
            Log.w("Mirror", "No sound: ${e.message}")
            runCatching { recorder?.release() }
            recorder = null
        }
    }

    private fun screenSize(): Triple<Int, Int, Int> {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION") getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics)
        return Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
    }

    /** Starts (or restarts, after the phone was turned) the capture into the encoder, or into pictures when video is not possible. */
    private fun begin(realW: Int, realH: Int, density: Int = screenSize().third): Boolean {
        fullLong = maxOf(realW, realH)
        val oldReader = reader
        val oldEncoder = encoder
        reader = null; encoder = null
        frame = null; padded = null; dirty = false
        waiting = 0; unansweredSince = 0; skipping = false; config = null
        var surface: Surface? = if (wantVideo) openEncoder(realW, realH) else null
        video = surface != null
        if (!video) {
            val (sw, sh) = scaled(realW, realH)
            width = sw; height = sh
            val images = newReader(sw, sh)
            reader = images
            surface = images.surface
        }
        val ok = connect(surface!!, width, height, density)
        oldReader?.close()
        stopEncoder(oldEncoder)
        return ok
    }

    private fun connect(surface: Surface, w: Int, h: Int, density: Int): Boolean {
        val shown = display
        if (shown == null) {
            display = runCatching { projection?.createVirtualDisplay("SwitchMonitor", w, h, density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler) }.getOrNull()
            return display != null
        }
        shown.resize(w, h, density)
        shown.surface = surface
        return true
    }

    /** At most 1280 on the long side: enough to read, small enough to send many times a second. */
    private fun scaled(w: Int, h: Int): Pair<Int, Int> {
        val factor = minOf(1f, 1280f / maxOf(w, h, 1))
        return (((w * factor).toInt() / 2) * 2).coerceAtLeast(2) to (((h * factor).toInt() / 2) * 2).coerceAtLeast(2)
    }

    // ---- Video ----

    /** The input surface of an H.264 encoder as big as this phone's encoder allows (up to 1920), or null when there is none. */
    private fun openEncoder(realW: Int, realH: Int): Surface? {
        val cable = wired()
        var side = if (cable) 2560 else 1280   // by cable the phone's own size, up to this; by Wi-Fi smaller, so it flows
        while (side >= 640) {
            val factor = minOf(1f, side.toFloat() / maxOf(realW, realH, 1))
            val w = ((realW * factor).toInt() / 16 * 16).coerceAtLeast(16)
            val h = ((realH * factor).toInt() / 16 * 16).coerceAtLeast(16)
            for (baseline in if (cable) listOf(false, true) else listOf(true, false)) {
                var codec: MediaCodec? = null
                try {
                    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, if (cable) (w * h * 16).coerceIn(12_000_000, 30_000_000) else (w * h * 4).coerceIn(1_800_000, 5_000_000))
                        setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                        setInteger(MediaFormat.KEY_OPERATING_RATE, 60)   // the encoder keeps its clock up for this rate
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, if (cable) 2 else 4)
                        setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 500_000)
                        setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                        if (Build.VERSION.SDK_INT >= 23) setInteger(MediaFormat.KEY_PRIORITY, 0)   // as fast as it can, not as cheap
                        if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LATENCY, 1)
                        if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)   // a later picture never has to be waited for
                        if (Build.VERSION.SDK_INT >= 24) {
                            // The computer converts the colours as BT.709, limited range.
                            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                        }
                        if (baseline) {
                            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                        }
                    }
                    val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format) ?: continue
                    codec = MediaCodec.createByCodecName(name)
                    codec.setCallback(object : MediaCodec.Callback() {
                        override fun onInputBufferAvailable(c: MediaCodec, index: Int) { }
                        override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) { }
                        override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                            try {
                                if (c === encoder) c.getOutputBuffer(index)?.let { output(it, info) }
                            } catch (_: Exception) { }
                            try { c.releaseOutputBuffer(index, false) } catch (_: Exception) { }
                        }
                        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
                            Log.w("Mirror", "The encoder failed: ${e.message} (recoverable ${e.isRecoverable}, transient ${e.isTransient})")
                            if (c === encoder) { wantVideo = false; val (rw, rh, d) = screenSize(); begin(rw, rh, d) }
                        }
                    }, handler)
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    val surface = codec.createInputSurface()
                    encoder = codec
                    codec.start()
                    width = w; height = h
                    Log.i("Mirror", "Video ${w}x$h with $name${if (cable) " (cable)" else ""}")
                    return surface
                } catch (e: Exception) {
                    Log.w("Mirror", "No encoder at ${w}x$h: ${e.message}")
                    encoder = null
                    runCatching { codec?.release() }
                }
            }
            side = side * 3 / 4 / 16 * 16
        }
        return null
    }

    private fun stopEncoder(codec: MediaCodec?) {
        if (codec == null) return
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    private fun askKey() {
        val now = SystemClock.elapsedRealtime()
        if (now - keyAskedAt < 300) return
        keyAskedAt = now
        runCatching { encoder?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    /** A piece of video from the encoder. */
    private fun output(buffer: java.nio.ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size <= 0 || projection == null) return
        buffer.position(info.offset); buffer.limit(info.offset + info.size)
        val piece = ByteArray(info.size)
        buffer.get(piece)
        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) { config = piece; return }
        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        val now = SystemClock.elapsedRealtime()
        val pending = sentId - ackedId
        made++
        if (pending > maxPending) maxPending = pending.toInt()
        // What the computer cannot keep up with is dropped up to the next key frame (a later piece needs the ones before it).
        // By cable the answers take a moment too, and a fast scroll makes sixty pieces a second: more may be on their way before it counts as behind.
        if (!skipping && pending >= (if (cableLink) 24 else 5)) { skipping = true; skips++; askKey() }
        if (skipping) {
            if (!key || pending > (if (cableLink) 8 else 3)) { dropped++; if (key) askKey(); return }
            skipping = false
        }
        val head = if (key) config else null
        val whole = if (head != null) head + piece else piece
        if (whole.size > 480_000) { skipping = true; big++; askKey(); return }   // a message over the computer's limit would close the connection
        val data = android.util.Base64.encodeToString(whole, android.util.Base64.NO_WRAP)
        if (sentId == ackedId) ackAt = now
        val message = JSONObject().put("type", "mirrorVideo").put("session", session).put("id", ++sentId).put("key", key)
            .put("w", width).put("h", height).put("full", fullLong).put("control", MirrorControl.enabled && control.value).put("model", model).put("link", if (cableLink) "usb" else "wifi").put("data", data)
        if (!Remote.sendToTarget(message, target)) { skipping = true; unsent++; askKey(); return }
        if (firstSentAt == 0L) firstSentAt = now
        counted++; bytes += whole.size
        if (countedFrom == 0L) countedFrom = now
        if (now - countedFrom >= 5000) {
            Log.i("Mirror", "video ${counted * 1000 / (now - countedFrom)} fps, ${bytes * 8 / (now - countedFrom)} kbit/s, ${width}x$height")
            counted = 0; bytes = 0; countedFrom = now
        }
    }

    // ---- JPEG pictures ----

    private fun newReader(w: Int, h: Int): ImageReader {
        val images = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        images.setOnImageAvailableListener({ source -> runCatching { take(source) } }, handler)
        return images
    }

    private fun take(source: ImageReader) {
        val image = source.acquireLatestImage() ?: return
        image.use {
            if (source !== reader) return
            val plane = it.planes[0]
            val rowPixels = plane.rowStride / plane.pixelStride   // rows may be wider than the picture
            var whole = padded
            if (whole == null || whole.width != rowPixels || whole.height != it.height) {
                whole = Bitmap.createBitmap(rowPixels, it.height, Bitmap.Config.ARGB_8888)
                padded = whole
                frame = null
            }
            plane.buffer.rewind()
            whole.copyPixelsFromBuffer(plane.buffer)
            frame = if (rowPixels == it.width) whole else Bitmap.createBitmap(whole, 0, 0, it.width, it.height)
            dirty = true
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (now - linkCheckedAt >= 700) { linkCheckedAt = now; watchLink(now) }
            if (video && now - statAt >= 5000) {
                if (statAt != 0L) Log.i("Mirror", "encoder made $made pieces, dropped $dropped ($skips times behind, $big too big, $unsent not sent), most waiting for an answer $maxPending, queued ${Remote.queuedBytes(target) / 1024} KB")
                statAt = now; made = 0; dropped = 0; skips = 0; big = 0; unsent = 0; maxPending = 0
            }
            if (video) {
                // The computer does not play video (an old version, or no decoder): pictures instead.
                if (ackedId == 0L && sentId > 0 && now - firstSentAt > 3000) { Log.i("Mirror", "No answer to the video: pictures instead"); useJpeg() }
                else if (sentId > ackedId && now - ackAt > 30_000) { Remote.notice("The computer stopped answering."); finish(); return }
                else if (skipping) {
                    // Answers that never came (the computer was restarted, the connection changed under the video) must not hold the video back for ever.
                    if (sentId > ackedId && now - ackAt > 2000) { ackedId = sentId; ackAt = now }
                    askKey()
                }
            } else {
                if (waiting != 0L && now - sentAt > 2000) { waiting = 0; dirty = true }   // no answer: send the picture again
                if (unansweredSince != 0L && now - unansweredSince > 30_000) { Remote.notice("The computer stopped answering."); finish(); return }
                if (dirty && waiting == 0L) send(now)
            }
            handler?.postDelayed(this, 50)
        }
    }

    private fun useJpeg() {
        if (!wantVideo && !video) return
        wantVideo = false
        val (w, h, d) = screenSize()
        begin(w, h, d)
    }

    private fun send(now: Long) {
        if (projection == null) return   // stopped: a late picture would open the window again
        val picture = frame ?: return
        val out = ByteArrayOutputStream()
        picture.compress(Bitmap.CompressFormat.JPEG, quality, out)
        // One message must stay well under the computer's limit, or it closes the whole connection.
        if (out.size() > 400_000) { quality = (quality - 10).coerceAtLeast(20); if (quality > 20) return; dirty = false; return }
        val data = android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        val sent = Remote.sendToTarget(JSONObject().put("type", "mirrorFrame").put("session", session).put("id", ++number).put("control", MirrorControl.enabled && control.value).put("model", model).put("link", if (cableLink) "usb" else "wifi").put("data", data), target)
        if (unansweredSince == 0L) unansweredSince = now
        sentAt = now
        waiting = number
        if (!sent) return   // not connected: tried again in two seconds
        dirty = false
        counted++; bytes += out.size()
        if (countedFrom == 0L) countedFrom = now
        if (now - countedFrom >= 5000) {
            Log.i("Mirror", "${counted * 1000 / (now - countedFrom)} fps, ${bytes / counted / 1024} KB per picture")
            counted = 0; bytes = 0; countedFrom = now
        }
    }

    private fun answered(id: Long) {
        handler?.post {
            if (video) { if (id > ackedId) { ackedId = id; ackAt = SystemClock.elapsedRealtime() } }
            else { if (id == waiting) waiting = 0; unansweredSince = 0 }
        }
    }

    private fun resize(w: Int, h: Int) {
        handler?.post {
            if (display == null) return@post
            if (!video && scaled(w, h).let { it.first == width && it.second == height }) return@post
            begin(w, h)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Before Android 14 nothing else says the phone was turned.
        if (Build.VERSION.SDK_INT < 34 && projection != null) screenSize().let { resize(it.first, it.second) }
    }

    private fun finish() {
        stopSelf()
    }

    override fun onDestroy() {
        val wasOn = projection != null
        val running = projection
        projection = null
        instance = null
        active.value = false
        link.value = ""
        handler?.removeCallbacksAndMessages(null)
        handler?.post {
            display?.release(); display = null
            reader?.close(); reader = null
            stopEncoder(encoder); encoder = null
            thread?.quitSafely()
        }
        handler = null
        val rec = recorder
        recorder = null
        runCatching { rec?.stop() }
        runCatching { rec?.release() }
        if (mutedByUs) { mutedByUs = false; runCatching { getSystemService(android.media.AudioManager::class.java).adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0) } }
        runCatching { running?.stop() }
        if (wasOn) {
            MirrorControl.release()
            Discovery.avoidCable = false
            ShareSafety.ended(this, startedAt)
            // It was locked when the computer asked for it: it is left locked.
            if (lockAfter) MirrorControl.lock()
            Remote.sendToTarget(JSONObject().put("type", "mirror").put("on", false), target)
            Remote.release("mirror")
        }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "mirror"
        private const val ID = 4702
        private const val ACTION_STOP = "stop"
        private const val AUDIO_RATE = 24000
        private const val AUDIO_CHUNK = 4800   // 100 ms of mono 16-bit
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val EXTRA_DEVICE = "device"
        private const val EXTRA_NAME = "name"

        /** The phone as people know it ("Redmi 14C"), not its model code ("2409BRN2CL"). */
        /** What this phone says of itself on connecting, so the computer's menu can name it. */
        fun modelMessage() = JSONObject().put("type", "mirrorModel").put("model", market)

        private val market by lazy { modelName() }

        private fun modelName(): String {
            for (key in listOf("ro.product.marketname", "ro.product.odm.marketname", "ro.product.vendor.marketname", "ro.vendor.oplus.market.name", "ro.config.marketing_name")) {
                val value = runCatching {
                    Runtime.getRuntime().exec(arrayOf("getprop", key)).inputStream.bufferedReader().use { it.readText().trim() }
                }.getOrDefault("")
                if (value.isNotEmpty()) return value.take(48)
            }
            val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
            return (if (Build.MODEL.orEmpty().startsWith(maker, ignoreCase = true)) Build.MODEL else "$maker ${Build.MODEL}").trim().take(48)
        }

        /** Whether this phone's screen is being shown to a computer now. */
        val active = MutableStateFlow(false)

        /** How the screen reaches the computer now: "usb", "wifi", or "" when it is not being shown. */
        val link = MutableStateFlow("")

        @Volatile private var instance: MirrorService? = null
        @Volatile private var target = ""

        /** [code] and [data] are Android's answer to "start recording?". */
        fun start(context: Context, code: Int, data: Intent, device: String, name: String) {
            val intent = Intent(context, MirrorService::class.java)
                .putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, data).putExtra(EXTRA_DEVICE, device).putExtra(EXTRA_NAME, name)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) { runCatching { context.stopService(Intent(context, MirrorService::class.java)) } }

        /** The computer this screen is being shown on ("" = the one this phone aims at). */
        fun targetDevice() = target

        /** Whether [device] is the computer this screen is being shown on. */
        /** Whether what this screen is shown on may touch it (false: only watch). It also says how another screen is asked for. */
        val control = kotlinx.coroutines.flow.MutableStateFlow(true)

        fun isTarget(device: String) = target.isEmpty() || device == target

        /** The computer showed a picture, or played a piece of video. */
        fun ack(device: String, id: Long) { if (isTarget(device)) instance?.answered(id) }

        /** The computer closed the window. */
        fun stopFrom(device: String) { if (isTarget(device)) instance?.finish() }

        /** The connection to [owner] was just opened again: a new video from its first picture, not waiting for the screen to move. */
        fun reconnected(owner: String) {
            val service = instance ?: return
            if (isTarget(owner)) service.handler?.post { service.fresh() }
        }

        fun tellSwitch(to: String) { instance?.let { Remote.sendToTarget(JSONObject().put("type", "mirrorSwitch").put("to", to), target) } }

        /** The computer cannot play video: pictures from now on. */
        fun useJpegFrom(device: String) { if (isTarget(device)) instance?.let { s -> s.handler?.post { s.useJpeg() } } }

        /** The computer lost the thread of the video and needs a key frame. */
        fun keyFrom(device: String) { if (isTarget(device)) instance?.let { s -> s.handler?.post { s.askKey() } } }
    }
}
