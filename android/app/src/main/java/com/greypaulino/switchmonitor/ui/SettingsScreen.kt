package com.greypaulino.switchmonitor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.greypaulino.switchmonitor.data.Remote
import com.greypaulino.switchmonitor.data.RemoteUi
import com.greypaulino.switchmonitor.data.Transfers
import com.greypaulino.switchmonitor.data.Updates
import com.greypaulino.switchmonitor.ui.theme.*

/** Everything that is set or done once in a while, grouped: this device, sharing with the computers, and the connection. */
@Composable
internal fun SettingsScreen(
    ui: RemoteUi, host: String?, close: () -> Unit, sendFiles: () -> Unit, addWidget: () -> Unit, leave: () -> Unit,
) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Ground).safeDrawingPadding()) {
            SettingsContent(ui, host, close, sendFiles, addWidget, leave, page = false)
        }
    }
}

/** The settings themselves: one column in the dialog, two on a tablet's [page]. */
@Composable
internal fun SettingsContent(
    ui: RemoteUi, host: String?, close: () -> Unit, sendFiles: () -> Unit, addWidget: () -> Unit, leave: () -> Unit,
     page: Boolean,
) {
    val context = LocalContext.current
    val update by Updates.state.collectAsState()
    // Leaving the page or the dialog only makes sense for the dialog; on a tablet the page stays.
    fun done() { if (!page) close() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (page) 24.dp else 16.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val first: @Composable ColumnScope.() -> Unit = {
                Section("This device")
                SwitchCard("Others control this device", "Your group can use the mouse on it and ask to see its screen.", ui.others) { Remote.setOthers(it) }
                SwitchCard("Turn on with spacedesk", "Starts together with spacedesk, for using this device as a monitor.", ui.screenAuto) { Remote.setScreenAuto(it) }

                Section("Sharing")
                SwitchCard("Shared clipboard", "What you copy here is pasted on your computers.", ui.clipboard) { Remote.setClipboardShare(it) }
                if (ui.clipboard) Action(Glyphs.Next, "Send my clipboard now") {
                    done()
                    val manager = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val clip = try { manager.primaryClip?.takeIf { it.itemCount > 0 } } catch (_: Exception) { null }
                    val uri = clip?.getItemAt(0)?.uri
                    if (clip != null && uri != null && (0 until clip.description.mimeTypeCount).any { clip.description.getMimeType(it).startsWith("image/") }) {
                        Transfers.lastImageUri = ""
                        Transfers.sendImage(context, uri)
                        Remote.notice("Image sent.")
                    } else {
                        val text = try { clip?.getItemAt(0)?.coerceToText(context)?.toString() } catch (_: Exception) { null }
                        if (!text.isNullOrEmpty()) Remote.sendClipboardNow(text)
                    }
                }
                Action(Glyphs.Copy, "Send files…", onClick = sendFiles)

        }
        val second: @Composable ColumnScope.() -> Unit = {
                Section("App")
                Action(Glyphs.Widget, "Add a widget…", onClick = addWidget)
                Action(Glyphs.Refresh, if (update.step == Updates.Step.Available) "Update available: ${update.latest}" else "Check for updates…") { done(); Updates.openDialog() }

                Section("Connection")
                Action(Glyphs.Swap, "Change how I connect") { done(); Remote.forget() }
                if (ui.groupMode) Action(Glyphs.Link, "Leave the group…", Warn, leave)
        }
        ScreenHeader("Settings", host?.let { "Address: $it" } ?: "This device and this app") { if (!page) Chip("Done", onClick = close) }
        if (page) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), content = first)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), content = second)
        } else Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { first(); second() }
    }
}

@Composable
private fun Section(title: String) =
    Text(title, Modifier.padding(start = 4.dp, top = 12.dp), fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold, color = Muted)

@Composable
private fun Action(icon: ImageVector, label: String, tint: androidx.compose.ui.graphics.Color = Text, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(Corner.Medium)).background(Raised)
            .border(1.dp, Line, RoundedCornerShape(Corner.Medium)).clickable(onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = tint)
        Text(label, fontSize = TextSize.Title, color = tint)
    }
}
