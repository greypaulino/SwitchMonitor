package com.greypaulino.switchmonitor.data

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.hypot

/**
 * The front camera watched while Air brightness or Air sound is on and the device is on its charger: a gesture
 * sets the brightness or the volume of the computer. The pictures
 * are looked at here and thrown away. Presence, when on, is fed from these pictures, since the camera is taken.
 */
object AirBrightness {
    val on = MutableStateFlow(false)       // the camera is wanted for a gesture
    val bright = MutableStateFlow(false)
    val sound = MutableStateFlow(false)
    private var thread: HandlerThread? = null
    private var device: CameraDevice? = null
    private var reader: ImageReader? = null
    private var looker: HandLandmarker? = null
    private var searcher: HandlerThread? = null
    private var awake: android.os.PowerManager.WakeLock? = null
    private val searching = java.util.concurrent.atomic.AtomicBoolean()
    private val main = Handler(android.os.Looper.getMainLooper())
    private var watchingPower = false
    @Volatile private var desk = false   // someone is at the desk, as the camera's looks say

    /** Told by the looks for a person: the hand is only read while somebody is there. */
    fun seen(context: Context, here: Boolean) {
        if (here == desk) return
        desk = here
        if (here) resume(context) else stop()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("switchmonitor", Context.MODE_PRIVATE)

    fun powered(context: Context): Boolean = (context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        ?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

    fun wanted(context: Context) = android.os.Build.VERSION.SDK_INT >= 28 && CameraWatch.allowed(context) &&
        (prefs(context).getBoolean("airBrightness", false) || prefs(context).getBoolean("airSound", false))

    fun set(context: Context, value: Boolean) = switch(context, "airBrightness", value)
    fun setSound(context: Context, value: Boolean) = switch(context, "airSound", value)

    private fun switch(context: Context, name: String, value: Boolean) {
        prefs(context).edit().putBoolean(name, value).apply()
        read(context)
        if (value) resume(context) else if (!wanted(context)) { on.value = false; desk = false; stop(); CameraWatch.halt() }
        Remote.refreshService()
    }

    private fun read(context: Context) {
        bright.value = prefs(context).getBoolean("airBrightness", false)
        sound.value = prefs(context).getBoolean("airSound", false)
    }

    /** Starts it if it is wanted and on the charger; follows the charger from then on. */
    @Synchronized
    fun resume(context: Context) {
        read(context)
        if (!wanted(context)) return
        on.value = true
        val app = context.applicationContext
        if (!watchingPower) {
            watchingPower = true
            app.registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context, intent: android.content.Intent) {
                    if (intent.action == android.content.Intent.ACTION_POWER_CONNECTED) resume(app) else { desk = false; stop() }
                }
            }, android.content.IntentFilter().apply { addAction(android.content.Intent.ACTION_POWER_CONNECTED); addAction(android.content.Intent.ACTION_POWER_DISCONNECTED) })
        }
        if (desk && powered(app)) start(app)
        else CameraWatch.resume(app)
    }

    @SuppressLint("MissingPermission")
    private fun start(app: Context) {
        if (thread != null) return
        CameraWatch.lent = true
        awake = app.getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SwitchMonitor:air").apply { acquire() }
        val t = HandlerThread("air-brightness").apply { start() }
        thread = t
        val handler = Handler(t.looper)
        // Hands and face are searched on a thread of their own, so the camera is never held up.
        val s = HandlerThread("air-search").apply { start() }
        searcher = s
        val search = Handler(s.looper)
        searching.set(false)
        // The camera taken by another app, or not to be had yet: tried again in a while.
        fun again() { handler.postDelayed({ stop(); main.postDelayed({ resume(app) }, 5000) }, 100) }
        handler.postDelayed({
            runCatching {
                val manager = app.getSystemService(CameraManager::class.java)
                val id = manager.cameraIdList.first { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT }
                val sensor = manager.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                val finder = HandLandmarker.createFromOptions(app, HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
                    .setRunningMode(RunningMode.VIDEO).setNumHands(2)
                    .setMinHandDetectionConfidence(0.4f).setMinTrackingConfidence(0.4f).build())
                looker = finder
                val gesture = AirGesture()
                var searchedAt = 0L
                var fastAt = -10_000L
                var presenceAt = 0L
                var body: Body? = null
                var bodyAt = 0L
                val source = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
                reader = source
                source.setOnImageAvailableListener({ r ->
                    val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                    try {
                        val now = SystemClock.uptimeMillis()
                        // Four looks a second are enough to see the gesture begin; only then does it go as fast as it can.
                        if (now - searchedAt < (if (now - fastAt < 2000) 0L else 250L) || !searching.compareAndSet(false, true)) return@setOnImageAvailableListener
                        searchedAt = now
                        val turn = CameraWatch.upright(app, sensor)
                        val raw = CameraWatch.colour(image)
                        val up = if (turn == 0) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(turn.toFloat()) }, false)
                        search.post {
                            try {
                                if (now - presenceAt > 4000) { presenceAt = now; CameraWatch.fed(app, up) }
                                val at = SystemClock.uptimeMillis()
                                val hands = finder.detectForVideo(BitmapImageBuilder(up).build(), at).landmarks().map { marks ->
                                    hand(marks.map { it.x() * up.width to it.y() * up.height })
                                }
                                gesture.brightnessOn = bright.value
                                gesture.soundOn = sound.value
                                // The body is measured while a gesture is being begun, and kept for as long as it lasts.
                                if (gesture.phase != AirGesture.Phase.ADJUSTING) {
                                    if (hands.size < 2) body = null
                                    else if (body == null || at - bodyAt > 3000) { body = CameraWatch.measure(app, up); bodyAt = at }
                                }
                                val before = gesture.phase
                                gesture.see(hands, at, body) { if (it == AirGesture.Kind.SOUND) Remote.volumeLevel() else Remote.gestureLevel() }
                                // The start of a gesture, or the number being moved: a hand merely in view does not count.
                                if (gesture.phase == AirGesture.Phase.ADJUSTING || gesture.pose(hands, body) != null) fastAt = at
                                val value = gesture.value
                                val isSound = gesture.kind == AirGesture.Kind.SOUND
                                when {
                                    gesture.phase == AirGesture.Phase.ADJUSTING -> main.post { Remote.air(value, isSound) }
                                    gesture.phase == AirGesture.Phase.KEPT && before != AirGesture.Phase.KEPT -> main.post {
                                        if (isSound) {
                                            Remote.volume(value)
                                            if (Remote.hasVolume()) Remote.air(value, true, set = true)
                                        } else {
                                            val where = Remote.brightnessFromGesture(value)
                                            if (where != null) Remote.air(value, false, set = true, where = where)
                                        }
                                    }
                                    before == AirGesture.Phase.ADJUSTING && gesture.phase == AirGesture.Phase.WAITING -> main.post { Remote.air(null, isSound) }
                                }
                            } catch (e: Throwable) {
                                android.util.Log.w("AirBrightness", "the picture could not be searched", e)
                            } finally { searching.set(false) }
                        }
                    } catch (e: Throwable) {
                        android.util.Log.w("AirBrightness", "the picture could not be read", e)
                        searching.set(false)
                    } finally { image.close() }
                }, handler)
                manager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        device = camera
                        runCatching {
                            @Suppress("DEPRECATION")
                            camera.createCaptureSession(listOf(source.surface), object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    runCatching {
                                        // A steady 15 or so a second is enough to follow a hand, and costs half of what 30 would.
                                        val rate = manager.getCameraCharacteristics(id).get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                                            ?.filter { it.upper in 14..20 }?.maxWithOrNull(compareBy({ it.upper }, { it.lower }))
                                        session.setRepeatingRequest(camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                            addTarget(source.surface)
                                            if (rate != null) set(android.hardware.camera2.CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, rate)
                                        }.build(), null, handler)
                                    }
                                }
                                override fun onConfigureFailed(session: CameraCaptureSession) = again()
                            }, handler)
                        }.onFailure { again() }
                    }
                    override fun onDisconnected(camera: CameraDevice) { camera.close(); again() }
                    override fun onError(camera: CameraDevice, error: Int) { camera.close(); again() }
                }, handler)
            }.onFailure { android.util.Log.w("AirBrightness", "could not start", it); again() }
        }, 700)   // a look of Presence already under way ends first
    }

    @Synchronized
    fun stop() {
        val t = thread ?: return
        thread = null
        main.post { Remote.air(null, false) }
        val s = searcher
        searcher = null
        awake?.let { if (it.isHeld) it.release() }
        awake = null
        Handler(t.looper).post {
            runCatching { device?.close() }
            runCatching { reader?.close() }
            // The finder is closed on the thread that uses it, after the search under way.
            val finder = looker
            if (s != null) { Handler(s.looper).post { runCatching { finder?.close() } }; s.quitSafely() }
            device = null; reader = null; looker = null
            CameraWatch.lent = false
            t.quitSafely()
        }
    }

    private fun hand(p: List<Pair<Float, Float>>): Hand {
        fun far(a: Int, b: Int) = hypot(p[a].first - p[b].first, p[a].second - p[b].second)
        // A finger is out when its tip is clearly farther from the wrist than its middle joint.
        val out = listOf(8 to 6, 12 to 10, 16 to 14, 20 to 18).count { (tip, joint) -> far(0, tip) > far(0, joint) * 1.15f }
        val palm = listOf(0, 5, 9, 13, 17)
        return Hand(palm.map { p[it].first }.average().toFloat(), palm.map { p[it].second }.average().toFloat(),
            far(0, 9).coerceAtLeast(1f), out >= 3, out <= 1, p[8].first, p[8].second, p[4].first, p[4].second)
    }
}
