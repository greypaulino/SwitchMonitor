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
    private companion object { const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK" }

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
        setContent {
            SwitchMonitorTheme {
                val ui by Remote.ui.collectAsState()
                val state = ui.state
                UpdateDialog()
                when {
                    // Nothing chosen yet: the two ways to connect.
                    ui.mode == "none" -> StartScreen(ui)
                    // The group, not joined yet: only the code is asked for, whatever the connection does meanwhile.
                    ui.joiningGroup -> JoinGroupScreen(ui)
                    // In the group no computer is chosen: nothing answering = the discovery screen; the first that answers brings the controls.
                    ui.groupMode -> if (ui.available.isNotEmpty() && state != null) ControlScreen(ui, state) else GroupOfflineScreen(ui)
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
    }

    override fun onStart() {
        super.onStart()
        Updates.checkIfDue(this)
        Remote.start()
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).addPrimaryClipChangedListener(clipListener)
    }

    override fun onStop() {
        super.onStop()
        (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).removePrimaryClipChangedListener(clipListener)
        Remote.stop()
    }
}
