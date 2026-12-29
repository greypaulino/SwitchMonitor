package com.greypaulino.switchmonitor.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.FaceDetector
import android.media.Image
import android.media.ImageReader
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Surface
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Presence with the camera: every few seconds the front camera is opened for a moment and the pictures are searched for a
 * person close enough to be sitting at the desk, facing any way. The pictures never leave this device and are kept nowhere; the computers are only told "someone is here" or not.
 */
object CameraWatch {
    private const val SEATED_MS = 4_000L   // someone there: looked at again after this
    private const val DOUBT_MS = 500L      // one look without anybody: checked again at once, so leaving is told soon
    private const val AWAY_MS = 2_000L     // nobody: looked at often, so coming back is told soon
    private const val LOOK_MS = 2_500L
    private const val MISSES = 2   // one look without a face is a head turned away, not a person gone

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile var lent = false   // Air brightness has the camera: it feeds the pictures here
    private var fedMissed = 0
    private var fedSeen = 0L
    private const val NEAR = 0.12f   // of the picture a person fills when sitting at the desk; someone across the room fills less
    private var job: Job? = null
    private var detector: ObjectDetector? = null
    private var rightTurn = 0        // which extra turn found the person last: tried first next time
    private var awake: PowerManager.WakeLock? = null

    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on
    private val _status = MutableStateFlow("")
    private val _here = MutableStateFlow<Boolean?>(null)
    /** Someone at the desk, nobody, or not known (not watching, or the camera gave nothing). */
    val here: StateFlow<Boolean?> = _here
    private val _fills = MutableStateFlow(0)
    /** How much of the picture the person fills (per cent), from the last look: from 12 on it counts. */
    val fills: StateFlow<Int> = _fills
    val status: StateFlow<String> = _status

    private fun prefs(context: Context) = context.getSharedPreferences("switchmonitor", Context.MODE_PRIVATE)

    fun allowed(context: Context) = ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun wanted(context: Context) = prefs(context).getBoolean("cameraWatch", false) && allowed(context)

    fun set(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("cameraWatch", value).apply()
        if (value) resume(context.applicationContext) else stop()
        Remote.refreshService()
    }

    @Synchronized
    fun resume(context: Context) {
        // It looks for Presence, and also for Air brightness alone, which only reads the hand while somebody is there.
        if (!wanted(context) && !AirBrightness.wanted(context)) return
        if (wanted(context)) _on.value = true
        if (job?.isActive == true) return
        val app = context.applicationContext
        awake = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SwitchMonitor:camera").apply { acquire() }
        job = scope.launch {
            var missed = 0
            var seenAt = android.os.SystemClock.elapsedRealtime()
            while (isActive) {
                if (lent) { delay(500); seenAt = android.os.SystemClock.elapsedRealtime(); continue }
                // Only for the hand, which is read on the charger alone.
                if (!_on.value && !AirBrightness.powered(app)) { delay(5000); continue }
                when (look(app)) {
                    true -> {
                        missed = 0; seenAt = android.os.SystemClock.elapsedRealtime()
                        if (_on.value) { tell(true); _status.value = "Someone is at the desk."; _here.value = true }
                        AirBrightness.seen(app, true)
                    }
                    false -> if (++missed >= MISSES) {
                        if (_on.value) {
                            tell(false, ((android.os.SystemClock.elapsedRealtime() - seenAt) / 1000).toInt())
                            _status.value = "Nobody near the desk."
                            _here.value = false
                        }
                        AirBrightness.seen(app, false)
                    }
                    null -> if (_on.value) _status.value = "The camera could not be used just now (another app may have it)."
                }
                delay(if (missed == 0) SEATED_MS else if (missed < MISSES) DOUBT_MS else AWAY_MS)
            }
        }
    }

    /** A picture from whoever has the camera, taken as one look. */
    internal fun fed(context: Context, picture: Bitmap) {
        if (Build.VERSION.SDK_INT < 28) return
        val now = android.os.SystemClock.elapsedRealtime()
        val largest = runCatching { person(context, picture, 0) }.getOrNull() ?: return
        _fills.value = largest
        if (largest >= NEAR * 100) {
            fedMissed = 0; fedSeen = now
            if (_on.value) { tell(true); _status.value = "Someone is at the desk."; _here.value = true }
        } else if (++fedMissed >= MISSES) {
            if (fedSeen == 0L) fedSeen = now
            if (_on.value) {
                tell(false, ((now - fedSeen) / 1000).toInt())
                _status.value = "Nobody near the desk."
                _here.value = false
            }
            fedMissed = 0
            AirBrightness.seen(context, false)
        }
    }

    /** Stops the looking when neither Presence nor Air brightness needs it. */
    @Synchronized
    internal fun halt() {
        if (_on.value) return
        job?.cancel(); job = null
        awake?.let { if (it.isHeld) it.release() }
        awake = null
    }

    @Synchronized
    private fun stop() {
        _on.value = false
        if (!AirBrightness.on.value) halt()
        _status.value = ""
        _here.value = null
        _fills.value = 0
        Remote.tellAll(JSONObject().put("type", "presence").put("on", false).toString())
    }

    /** [away]: seconds since a face was last seen. */
    private fun tell(here: Boolean, away: Int = 0) = Remote.tellAll(JSONObject().put("type", "presence").put("on", true).put("here", here).put("away", away).put("fills", _fills.value).toString())

    /** One look through the front camera: true a face, false none, null the camera gave no pictures. */
    @SuppressLint("MissingPermission")
    private suspend fun look(context: Context): Boolean? {
        val manager = context.getSystemService(CameraManager::class.java)
        val id = runCatching {
            manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT }
        }.getOrNull() ?: return null
        val thread = HandlerThread("camera-watch").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
        val found = CompletableDeferred<Boolean>()
        var seen = 0
        var failed = false   // a detector that does not work must not read as "nobody there"
        var turn = 0
        val upright = upright(context, manager.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0)
        var largest = 0
        var device: CameraDevice? = null
        try {
            reader.setOnImageAvailableListener({ source ->
                val image = runCatching { source.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    seen++
                    if (seen < 4 || found.isCompleted) return@setOnImageAvailableListener   // the exposure settles first
                    // The screen's turn says which way is up, but not with the rotation locked: the other turns are tried too.
                    val extra = (rightTurn + turn++) % 4
                    val there = if (Build.VERSION.SDK_INT >= 28) person(context, colour(image), (upright + extra * 90) % 360).let { largest = maxOf(largest, it); it >= NEAR * 100 }
                        else face(grey(image), image.width, image.height, extra * 90)
                    if (there) { rightTurn = extra; found.complete(true) }
                } catch (e: Throwable) {
                    android.util.Log.w("CameraWatch", "the picture could not be searched", e)
                    failed = true
                    found.complete(false)
                } finally { image.close() }
            }, handler)
            val opened = CompletableDeferred<CameraDevice?>()
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) { if (!opened.complete(camera)) camera.close() }
                override fun onDisconnected(camera: CameraDevice) { opened.complete(null); camera.close() }
                override fun onError(camera: CameraDevice, error: Int) { opened.complete(null); camera.close() }
            }, handler)
            val camera = withTimeoutOrNull(3_000) { opened.await() } ?: return null
            device = camera
            @Suppress("DEPRECATION")
            camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    runCatching { session.setRepeatingRequest(camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(reader.surface) }.build(), null, handler) }
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {}
            }, handler)
            val face = withTimeoutOrNull(LOOK_MS) { found.await() }
            _fills.value = largest
            return if (failed) null else face ?: if (seen >= 4) false else null
        } catch (_: Exception) {
            return null
        } finally {
            found.complete(false)
            runCatching { device?.close() }
            handler.post { reader.close(); thread.quitSafely() }
        }
    }

    /** Degrees the sensor's picture must be turned so that up is up, for a front camera. */
    internal fun upright(context: Context, sensor: Int): Int {
        val screen = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        return (sensor + screen * 90) % 360
    }

    /** How much of the picture (per cent) the largest person fills, turned [degrees]. */
    private fun person(context: Context, picture: Bitmap, degrees: Int): Int {
        val turned = if (degrees == 0) picture else Bitmap.createBitmap(picture, 0, 0, picture.width, picture.height, Matrix().apply { postRotate(degrees.toFloat()) }, false)
        val looker = detector ?: ObjectDetector.createFromOptions(context, ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("efficientdet_lite0.tflite").build())
            .setScoreThreshold(0.4f).setCategoryAllowlist(listOf("person")).setMaxResults(3).build()).also { detector = it }
        val largest = looker.detect(BitmapImageBuilder(turned).build()).detections()
            .maxOfOrNull { it.boundingBox().width() * it.boundingBox().height() / (turned.width * turned.height) } ?: 0f
        return (largest * 100).toInt().coerceAtMost(100)
    }

    /** Where the person is: the face says where the chest starts, the whole figure how wide they are. No face, no gesture. */
    internal fun measure(context: Context, picture: Bitmap): Body? {
        // The face detector wants RGB_565 and an even width.
        val even = picture.copy(Bitmap.Config.RGB_565, false).let { if (it.width % 2 == 0) it else Bitmap.createBitmap(it, 0, 0, it.width - 1, it.height) }
        val faces = arrayOfNulls<FaceDetector.Face>(1)
        if (FaceDetector(even.width, even.height, 1).findFaces(even, faces) == 0) return null
        val face = faces[0] ?: return null
        val eyes = android.graphics.PointF().also { face.getMidPoint(it) }
        val wide = face.eyesDistance() / 0.42f
        val person = runCatching { personBox(context, picture) }.getOrNull()
        val left = person?.left ?: (eyes.x - 1.5f * wide)
        val right = person?.right ?: (eyes.x + 1.5f * wide)
        return Body(left.coerceAtLeast(0f), right.coerceAtMost(picture.width.toFloat()), picture.width.toFloat(), eyes.x, eyes.y + 0.6f * wide, wide, wide, picture.height.toFloat())
    }

    @Synchronized
    private fun personBox(context: Context, picture: Bitmap): android.graphics.RectF? {
        val looker = detector ?: ObjectDetector.createFromOptions(context, ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("efficientdet_lite0.tflite").build())
            .setScoreThreshold(0.4f).setCategoryAllowlist(listOf("person")).setMaxResults(3).build()).also { detector = it }
        return looker.detect(BitmapImageBuilder(picture).build()).detections().maxByOrNull { it.boundingBox().width() * it.boundingBox().height() }?.boundingBox()
    }

    private fun grey(image: Image): IntArray {
        val plane = image.planes[0]
        val bytes = plane.buffer
        return IntArray(image.width * image.height) { i ->
            val v = bytes.get(i / image.width * plane.rowStride + i % image.width * plane.pixelStride).toInt() and 0xFF
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
    }

    internal fun colour(image: Image): Bitmap {
        val (luma, blue, red) = image.planes
        val pixels = IntArray(image.width * image.height)
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val l = luma.buffer.get(y * luma.rowStride + x * luma.pixelStride).toInt() and 0xFF
            val at = (y / 2) * blue.rowStride + (x / 2) * blue.pixelStride
            val u = (blue.buffer.get(at).toInt() and 0xFF) - 128
            val v = (red.buffer.get((y / 2) * red.rowStride + (x / 2) * red.pixelStride).toInt() and 0xFF) - 128
            val r = (l + 1.402f * v).toInt().coerceIn(0, 255)
            val g = (l - 0.344f * u - 0.714f * v).toInt().coerceIn(0, 255)
            val b = (l + 1.772f * u).toInt().coerceIn(0, 255)
            pixels[y * image.width + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(pixels, image.width, image.height, Bitmap.Config.ARGB_8888)
    }

    private fun face(pixels: IntArray, width: Int, height: Int, degrees: Int): Boolean {
        val upright = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.RGB_565)
        val turned = if (degrees == 0) upright else Bitmap.createBitmap(upright, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, false)
        // The detector wants an even width.
        val even = if (turned.config == Bitmap.Config.RGB_565) turned else turned.copy(Bitmap.Config.RGB_565, false)
        val faces = arrayOfNulls<FaceDetector.Face>(1)
        return FaceDetector(even.width, even.height, 1).findFaces(even, faces) > 0
    }
}
