package com.greypaulino.switchmonitor

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.greypaulino.switchmonitor.data.Phase
import com.greypaulino.switchmonitor.data.Remote
import com.greypaulino.switchmonitor.data.Transfers
import com.greypaulino.switchmonitor.data.Updates
import com.greypaulino.switchmonitor.ui.UpdateDialog
import com.greypaulino.switchmonitor.ui.ConnectScreen
import com.greypaulino.switchmonitor.ui.ControlScreen
import com.greypaulino.switchmonitor.ui.GroupOfflineScreen
import com.greypaulino.switchmonitor.ui.JoinGroupScreen
import com.greypaulino.switchmonitor.ui.StartScreen
import com.greypaulino.switchmonitor.ui.theme.SwitchMonitorTheme

class MainActivity : ComponentActivity() {
    companion object {
        private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        /** The screen in front, when there is one. */
        @Volatile var current: MainActivity? = null
    }

    // ---- Showing this phone's screen on a computer: Android's own question (and the sound permission before it, once) ----

    private var screenDevice = ""
    private var screenName = ""

    private val projection = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            com.greypaulino.switchmonitor.data.MirrorService.start(this, result.resultCode, data, screenDevice, screenName)
            // The computer shows the phone's apps, not this app: out to the home screen.
            runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    private val microphone = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { capture() }

    private fun capture() {
        val projector = getSystemService(android.media.projection.MediaProjectionManager::class.java)
        projection.launch(
            if (android.os.Build.VERSION.SDK_INT >= 34) projector.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
            else projector.createScreenCaptureIntent(),
        )
    }

    /** Starts showing this screen on [device]. Android asks the person to confirm (the sound permission first, the very first time). */
    fun shareScreen(device: String, name: String) {
        screenDevice = device
        screenName = name
        val prefs = getSharedPreferences("switchmonitor", MODE_PRIVATE)
        if (android.os.Build.VERSION.SDK_INT >= 29 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("soundAsked", false)) {
            prefs.edit().putBoolean("soundAsked", true).apply()
            microphone.launch(android.Manifest.permission.RECORD_AUDIO)
        } else capture()
    }

    private var askingPin = false
    private val pin = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        askingPin = false
        if (result.resultCode == RESULT_OK) Updates.installTest(this) else Updates.dropTest()
    }

    private var afterProof: (() -> Unit)? = null
    private val proof = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        val next = afterProof
        afterProof = null
        if (result.resultCode == RESULT_OK) next?.invoke()
    }

    /** Runs [next] after this device's own PIN, pattern or fingerprint (at once when it has no lock). */
    @Suppress("DEPRECATION")
    fun proveOwner(what: String, next: () -> Unit) {
        val confirm = getSystemService(android.app.KeyguardManager::class.java).createConfirmDeviceCredentialIntent("SwitchMonitor", what)
        if (confirm == null) { next(); return }
        afterProof = next
        proof.launch(confirm)
    }

    /** A computer sent a test version: it is installed only after this phone's own PIN (or pattern, or fingerprint). */
    @Suppress("DEPRECATION")
    fun askTestUpdate() {
        val from = Updates.test?.second ?: return
        if (askingPin) return
        val keyguard = getSystemService(android.app.KeyguardManager::class.java)
        val confirm = keyguard.createConfirmDeviceCredentialIntent("Install a test version", "$from sent a new version of SwitchMonitor.")
        // A phone with no lock has no PIN to ask; Android's installer still asks before installing.
        if (confirm == null) { Updates.installTest(this); return }
        askingPin = true
        pin.launch(confirm)
    }

    override fun onResume() {
        super.onResume()
        askTestUpdate()
        // A computer asked for this screen while the app was not on top.
        answerScreenRequest()
    }

    /** Shows the Screen tab for a computer's request; with the capture permission already given over adb, starts without any tap. */
    fun answerScreenRequest() {
        val (device, name) = com.greypaulino.switchmonitor.data.MirrorRequest.take() ?: return
        com.greypaulino.switchmonitor.ui.showShareScreen(device)
        if (com.greypaulino.switchmonitor.data.MirrorRequest.mayStartAlone(this, device)) shareScreen(device, name)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Remote.init(this)
        // Android 13+ asks once before showing notifications (files received, the clipboard service).
        // Newer Android also asks before the app may talk to the local network (finding computers, connecting by IP): without it nothing connects.
        val missing = mutableListOf<String>()
        fun lacks(permission: String) = checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED
        val prefs = getSharedPreferences("switchmonitor", MODE_PRIVATE)
        if (android.os.Build.VERSION.SDK_INT >= 33 && lacks(android.Manifest.permission.POST_NOTIFICATIONS) && !prefs.getBoolean("askedNotifications", false)) {
            prefs.edit().putBoolean("askedNotifications", true).apply()
            missing += android.Manifest.permission.POST_NOTIFICATIONS
        }
        if (android.os.Build.VERSION.SDK_INT >= 36 && lacks(LOCAL_NETWORK)) missing += LOCAL_NETWORK
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 7)
        Updates.init(this)
        if (intent?.getBooleanExtra("openUpdates", false) == true) Updates.openDialog()
        if (intent?.getBooleanExtra("tether", false) == true) { intent.removeExtra("tether"); com.greypaulino.switchmonitor.data.UsbTether.open(this) }
        setContent {
            SwitchMonitorTheme {
                val ui by Remote.ui.collectAsState()
                val state = ui.state
                UpdateDialog()
                val viewed by com.greypaulino.switchmonitor.data.ExternalMonitor.state.collectAsState()
                when {
                    // Another device sent its screen here.
                    viewed.viewing && viewed.device -> com.greypaulino.switchmonitor.ui.MonitorView()
                    // Nothing chosen yet: the two ways to connect.
                    ui.mode == "none" -> StartScreen(ui)
                    // The group, not joined yet: only the code is asked for, whatever the connection does meanwhile.
                    ui.joiningGroup -> JoinGroupScreen(ui)
                    // In the group no computer is chosen: nothing answering = the discovery screen; the first that answers brings the controls.
                    ui.groupMode -> if (state != null && (ui.available.isNotEmpty() || ui.devices.isNotEmpty() || state.displays.any { it.away })) ControlScreen(ui, state) else GroupOfflineScreen(ui)
                    // One computer, paired by code: the code, then the controls.
                    ui.phase == Phase.Connected && state != null -> ControlScreen(ui, state)
                    // A computer already paired: the control screen right away (last state kept, or placeholders), live once it answers.
                    ui.host != null && ui.phase in setOf(Phase.Connecting, Phase.Offline) &&
                        ui.paired.any { it.host == ui.host || it.name.equals(ui.computer, ignoreCase = true) } ->
                        ControlScreen(ui, state ?: Remote.latest, live = false)
                    else -> ConnectScreen(ui)
                }
            }
        }
    }

    // What is copied while the app is open goes to the group (when Shared clipboard is on).
    private val clipListener = android.content.ClipboardManager.OnPrimaryClipChangedListener { shareClipboard() }

    private fun shareClipboard() {
        val manager = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clip = try { manager.primaryClip?.takeIf { it.itemCount > 0 } } catch (_: Exception) { null }
        // What an app marks as sensitive (a password manager's copy) is never shared.
        if (clip?.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return
        val uri = clip?.getItemAt(0)?.uri
        if (clip != null && uri != null && (0 until clip.description.mimeTypeCount).any { clip.description.getMimeType(it).startsWith("image/") }) {
            // An image: it goes as an image, never as the text of its address.
            Transfers.sendImage(this, uri)
            return
        }
        val text = try { clip?.getItemAt(0)?.coerceToText(this)?.toString() } catch (_: Exception) { null }
        if (!text.isNullOrEmpty() && uri == null) Remote.clipboardChanged(text)
    }

    // Android only lets the app in front read the clipboard: what was copied in another app is sent when this one gets the focus back.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) shareClipboard()
    }

    // Tapping the "update available" notification while the app is open.
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("openUpdates", false)) Updates.openDialog()
        if (intent.getBooleanExtra("tether", false)) { intent.removeExtra("tether"); com.greypaulino.switchmonitor.data.UsbTether.open(this) }
    }

    override fun onStart() {
        super.onStart()
        current = this
        Updates.checkIfDue(this)
        Remote.start()
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).addPrimaryClipChangedListener(clipListener)
    }

    override fun onStop() {
        super.onStop()
        if (current === this) current = null
        // Nobody looks at it: the computer stops sending its monitor.
        if (!isChangingConfigurations) com.greypaulino.switchmonitor.data.ExternalMonitor.stop()
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).removePrimaryClipChangedListener(clipListener)
        Remote.stop()
    }
}
