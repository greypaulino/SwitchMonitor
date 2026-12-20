package com.greypaulino.switchmonitor

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.greypaulino.switchmonitor.data.MirrorService

/**
 * Wakes a sleeping or locked phone for the computer that shows its screen, over the lock screen, and goes away at once so the computer
 * sees the lock screen. With a computer named, it also starts the sharing: only used when the capture permission was already given over
 * adb (Android then asks nothing). It never unlocks anything.
 */
class WakeShareActivity : ComponentActivity() {
    private var device = ""
    private var name = ""

    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.takeIf { result.resultCode == RESULT_OK }?.let { MirrorService.start(this, result.resultCode, it, device, name) }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        device = intent.getStringExtra("device").orEmpty()
        name = intent.getStringExtra("name").orEmpty()
        if (savedInstanceState != null) return   // the question was already put
        // A moment in front first, so the screen is on by the time the picture starts (and before this goes away).
        window.decorView.postDelayed({
            if (device.isEmpty()) finish()
            else {
                val projector = getSystemService(android.media.projection.MediaProjectionManager::class.java)
                projection.launch(
                    if (android.os.Build.VERSION.SDK_INT >= 34) projector.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
                    else projector.createScreenCaptureIntent(),
                )
            }
        }, 400)
    }

    companion object {
        /** Whether the screen is off or the lock screen is up. */
        fun asleep(context: Context): Boolean =
            !context.getSystemService(android.os.PowerManager::class.java).isInteractive ||
                context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked

        /** [from] must be allowed to open screens from the background (the accessibility service is). */
        fun open(from: Context, device: String = "", name: String = "") {
            runCatching {
                from.startActivity(Intent(from, WakeShareActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    .putExtra("device", device).putExtra("name", name))
            }
        }
    }
}
