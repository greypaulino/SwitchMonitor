package com.greypaulino.switchmonitor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greypaulino.switchmonitor.data.Discovery
import com.greypaulino.switchmonitor.data.MirrorControl
import com.greypaulino.switchmonitor.data.MirrorService
import com.greypaulino.switchmonitor.data.RemoteUi
import com.greypaulino.switchmonitor.ui.theme.Green
import com.greypaulino.switchmonitor.ui.theme.Ink
import com.greypaulino.switchmonitor.ui.theme.Line
import com.greypaulino.switchmonitor.ui.theme.Muted
import com.greypaulino.switchmonitor.ui.theme.Raised
import com.greypaulino.switchmonitor.ui.theme.Text
import com.greypaulino.switchmonitor.ui.theme.Track
import kotlinx.coroutines.delay

/** The computer chosen to show this screen on; empty = the one this phone aims at. Kept outside the screen so it survives a reconnection. */
private var shownOn by mutableStateOf("")

internal fun pickShareTarget(device: String) { shownOn = device }

/** The "Screen" tab: show this phone's screen on a computer, and let that computer touch it. */
@Composable
fun ShareScreen(ui: RemoteUi) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val sharing by MirrorService.active.collectAsState()
    val live = ui.liveGroup()
    val aimed = ui.target.ifEmpty { ui.gateway }
    val chosen = shownOn.takeIf { id -> live.any { it.deviceId == id } } ?: live.firstOrNull { it.deviceId == aimed }?.deviceId ?: live.firstOrNull()?.deviceId ?: ""
    val chosenName = ui.group.firstOrNull { it.deviceId == chosen }?.name ?: ui.computer ?: "the computer"
    // The real state in Android's settings, not only whether the service is running right now.
    val allowed by produceState(MirrorControl.allowed(context)) {
        while (true) { value = MirrorControl.allowed(context); delay(1000) }
    }


    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.padding(start = 4.dp)) {
            Text("Screen", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Text)
            Text("See this phone on a computer, and use it from there", fontSize = 13.sp, color = Muted)
        }

        // Where the screen goes.
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Show it on", Modifier.padding(start = 4.dp), fontSize = 13.sp, color = Muted)
            if (live.isEmpty()) Text("No computer is connected right now.", Modifier.padding(start = 4.dp), fontSize = 14.sp, color = Muted)
            else Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (pc in live) Chip(pc.name, selected = pc.deviceId == chosen, icon = kindIcon(ui, pc.deviceId)) { if (!sharing) shownOn = pc.deviceId }
            }
            if (sharing) Text("Stop sharing to pick another computer.", Modifier.padding(start = 4.dp), fontSize = 12.sp, color = Muted)
            // The computer chosen above is reached by the cable when the search found it there (the group's other computers keep their own link).
            val wired = ui.cable && ui.found.any { it.deviceId == chosen && it.wired }
            val onCable = ui.found.filter { it.wired }.joinToString(", ") { it.name }
            val way by MirrorService.link.collectAsState()
            val sign = if (sharing && way.isNotEmpty()) way == "usb" else wired
            Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                androidx.compose.material3.Icon(if (sign) Glyphs.Usb else Glyphs.Wifi, null, Modifier.size(20.dp), tint = if (sign) Green else Muted)
            Text(
                when {
                    sharing && way == "usb" -> "The screen goes by the USB cable."
                    sharing && way == "wifi" -> "The screen goes by Wi-Fi."
                    wired -> "$chosenName is connected by the USB cable."
                    ui.cable && onCable.isNotEmpty() -> "The USB cable goes to $onCable, not to $chosenName. $chosenName is reached by Wi-Fi."
                    ui.cable -> "USB tethering is on, but no computer answers through it. Check that the cable is plugged into the computer."
                    else -> "For a faster, smoother screen: plug the phone into the computer and turn on USB tethering (Android Settings, Hotspot and tethering)."
                },
                fontSize = 12.sp, color = if (sign) Green else Muted,
            )
            }
        }

        // Only meaningful when Android itself asks nothing (allowed once over adb). Not changeable while shown: the computer could tap it.
        if (chosen.isNotEmpty() && com.greypaulino.switchmonitor.data.MirrorRequest.preApproved(context)) {
            var trusted by remember(chosen) { mutableStateOf(com.greypaulino.switchmonitor.data.ShareSafety.trusted(context, chosen)) }
            SwitchCard(
                title = "Let $chosenName start it",
                text = if (trusted) "$chosenName can wake this phone and show its screen without you touching it." else "Off. $chosenName can ask, and you press Start here.",
                checked = trusted, enabled = !sharing,
            ) { trusted = it; com.greypaulino.switchmonitor.data.ShareSafety.trust(context, chosen, it) }
        }

        SwitchCard(
            title = "Let the computer touch it",
            text = if (allowed) "Allowed. The computer can tap, swipe and press Back, Home and Recents, only while it shows this screen. To turn it off, use Android's Accessibility settings."
            else "Off. Turn on SwitchMonitor in Android's Accessibility settings (if Android says it is restricted: App info, the three dots, Allow restricted settings). Android turns it off by itself when the app is closed from the recent apps.",
            checked = allowed,
        ) { MirrorControl.setAllowed(context, it) }

        // Below everything: Android asks to confirm, and from Android 14 it offers the whole screen only (no "one app" choice).
        androidx.compose.material3.Button(
            onClick = {
                if (sharing) MirrorService.stop(context) else (context as? com.greypaulino.switchmonitor.MainActivity)?.shareScreen(chosen, chosenName)
            },
            enabled = sharing || chosen.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(16.dp),
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = if (sharing) Raised else Green, contentColor = if (sharing) Text else Ink),
        ) {
            Text(if (sharing) "Stop sharing" else "Start sharing", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(
            if (sharing) "$chosenName is seeing this screen. Android shows a notification with a Stop button." else "Android asks you to confirm every time. The whole screen is shared, with its sound when you allow it.",
            Modifier.padding(start = 4.dp), fontSize = 12.sp, color = Muted,
        )

        val past = remember(sharing) { com.greypaulino.switchmonitor.data.ShareSafety.history(context).take(6) }
        if (past.isNotEmpty()) Column(Modifier.padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Recently shown on", fontSize = 13.sp, color = Muted)
            for (entry in past) {
                val at = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(entry.at))
                val long = when { entry.seconds < 0 -> ""; entry.seconds < 60 -> " · ${entry.seconds} s"; else -> " · ${entry.seconds / 60} min" }
                Text("${entry.computer} · $at$long", fontSize = 12.sp, color = Muted)
            }
        }
    }
}

@Composable
private fun SwitchCard(title: String, text: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Raised).border(1.dp, Line, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Text)
            Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = Muted)
        }
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = Green, checkedThumbColor = Ink, uncheckedTrackColor = Track),
        )
    }
}
