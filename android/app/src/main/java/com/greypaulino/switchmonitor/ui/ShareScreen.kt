package com.greypaulino.switchmonitor.ui

import com.greypaulino.switchmonitor.ui.theme.Corner
import com.greypaulino.switchmonitor.ui.theme.TextSize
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
import androidx.compose.foundation.layout.width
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.LaunchedEffect
import com.greypaulino.switchmonitor.data.ExternalMonitor
import com.greypaulino.switchmonitor.data.Remote
import com.greypaulino.switchmonitor.data.Found
import kotlinx.coroutines.delay

/** The computer or device chosen on this tab; empty = the one this phone aims at. Kept outside the screen so it survives a reconnection. */
private var shownOn by mutableStateOf("")

/** Who asked for this screen. */
private var askedBy by mutableStateOf("")
/** "This device" is marked: Start sends this screen to the chosen one instead of bringing its display here. */
private var mine by mutableStateOf(false)
/** The display marked in the chosen one's box. */
private var picked by mutableStateOf("")

/** Picking two other devices (long press): the one that drives and the one driven; "" when not. [SELF] stands for this device. */
private var master by mutableStateOf("")
private var slave by mutableStateOf("")
/** The device asked from here to show another one; kept to tell it to stop. */
private var driving by mutableStateOf("")
internal const val SELF = "self"

/** For the device column of a tablet and the chips of a phone: the same choices. */
internal fun shareSelected(id: String) = if (master.isNotEmpty()) id == master || id == slave else if (id == SELF) mine else id == shownOn
/** The blue of the one that drives, the red of the one driven; null outside that mode. */
internal fun shareEdge(id: String) = when {
    master.isEmpty() -> null
    id == master -> DriverEdge
    id == slave -> DrivenEdge
    else -> null
}
internal val DriverEdge = androidx.compose.ui.graphics.Color(0xFF4C9BFF)
internal val DrivenEdge = androidx.compose.ui.graphics.Color(0xFFFF5C5C)

internal fun tapShare(id: String) {
    askedBy = ""
    when {
        // Two others: a tap says which one is driven; the driver again leaves the mode.
        master.isNotEmpty() -> if (id == master) { master = ""; slave = "" } else slave = if (slave == id) "" else id
        id == SELF -> { mine = !mine; shownOn = "" }
        else -> shownOn = if (shownOn == id) "" else id
    }
}

/** A long press on another device starts choosing the two. */
internal fun holdShare(id: String) {
    if (id == SELF) return
    master = id; slave = ""; mine = false; shownOn = ""; askedBy = ""
}

internal fun pickShareTarget(device: String) {
    shownOn = device
    askedBy = device
    mine = true
}

/** The "Screen" tab: pick a computer or device and whether to control or only watch; then see its screen here, or show this one there. */
@Composable
fun ScreenTab(ui: RemoteUi) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val sharing by MirrorService.active.collectAsState()
    val control by MirrorService.control.collectAsState()
    val monitor by ExternalMonitor.state.collectAsState()
    val live = ui.liveGroup()
    // Nothing is chosen until the person chooses; with two others picked, what matters is the driven one.
    val pairing = master.isNotEmpty() && live.any { it.deviceId == master }
    val chosen = (if (pairing) slave else shownOn).takeIf { id -> live.any { it.deviceId == id } } ?: ""
    fun nameOf(id: String) = if (id == SELF) "this device" else live.firstOrNull { it.deviceId == id }?.name ?: "that device"
    val rail = isRail()
    val chosenName = nameOf(chosen)
    val isDevice = chosen in ui.devices
    // The real state in Android's settings, not only whether the service is running right now.
    val allowed by produceState(MirrorControl.allowed(context)) {
        while (true) { value = MirrorControl.allowed(context); delay(1000) }
    }
    var options by remember { mutableStateOf(false) }
    val all by ExternalMonitor.all.collectAsState()
    // Every computer and device is asked for its displays; again while one has not answered (a sleeping phone misses the first question).
    LaunchedEffect(ui.phase, ui.available.keys, ui.devices.keys) {
        while (true) {
            live.forEach { ExternalMonitor.ask(it.deviceId) }
            delay(3000)
            if (live.all { it.deviceId in ExternalMonitor.all.value }) break
        }
    }
    val screens = all[chosen].orEmpty()
    val selected = screens.firstOrNull { it.id == picked } ?: screens.firstOrNull { it.main } ?: screens.firstOrNull()

    Column(
        Modifier.fillMaxSize().padding(horizontal = if (rail) 24.dp else 16.dp, vertical = if (rail) 16.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader("Screen", if (pairing) "Between two devices" else null) {
            // Control or only watch.
            Row(Modifier.clip(RoundedCornerShape(Corner.Small)).background(Raised).border(1.dp, Line, RoundedCornerShape(Corner.Small)).padding(3.dp)) {
                for ((label, value) in listOf("Control" to true, "Mirror" to false)) androidx.compose.foundation.layout.Box(
                    Modifier.height(30.dp).clip(RoundedCornerShape(Corner.Small))
                        .background(if (control == value) Text else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable(enabled = !sharing) { MirrorService.control.value = value }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(label, fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold, color = if (control == value) Ink else Muted) }
            }
        }

        // Upright, the devices are a row under the name, this one last.
        if (!rail && live.isNotEmpty()) @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class) androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (pc in live) HoldChip(pc.name, kindIcon(ui, pc.deviceId), shareSelected(pc.deviceId), shareEdge(pc.deviceId), { if (!sharing) tapShare(pc.deviceId) }) { if (!sharing) holdShare(pc.deviceId) }
            HoldChip("This device", Glyphs.Phone, shareSelected(SELF) || sharing, shareEdge(SELF), { if (!sharing) tapShare(SELF) }) {}
        }

        // Who does what to whom, said in words, with Start right under it.
        val verb = if (control) "will control" else "will mirror"
        val (lead, object_) = when {
            live.isEmpty() -> "Nothing is connected right now." to ""
            pairing && slave.isEmpty() -> "${nameOf(master)} $verb" to "Select the device to " + if (control) "be controlled" else "mirror"
            pairing -> "${nameOf(master)} $verb" to nameOf(slave)
            sharing -> "${nameOf(chosen)} is seeing" to "this device"
            mine && chosen.isEmpty() -> "This device" to if (control) "Select a controller" else "Select where to show it"
            mine && control -> "$chosenName will control" to "this device"
            mine -> "This device will show on" to chosenName
            chosen.isEmpty() -> "This device $verb" to "Select a device to " + if (control) "control" else "mirror"
            else -> "This device $verb" to chosenName
        }
        // A computer cannot yet be told to take over another device.
        val computerDrives = pairing && master !in ui.devices && slave != SELF && slave.isNotEmpty()
        val ready = sharing || driving.isNotEmpty() || when {
            pairing -> slave.isNotEmpty() && !computerDrives && (slave == SELF || slave in ui.devices || selected != null)
            else -> chosen.isNotEmpty() && (mine || selected != null)
        }
        // Another phone or tablet is shown or driven only after this device's own lock: nothing is asked over there.
        fun proven(what: String, next: () -> Unit) {
            val activity = context as? com.greypaulino.switchmonitor.MainActivity
            if (activity == null) next() else activity.proveOwner(what, next)
        }
        fun go() {
            when {
                sharing -> MirrorService.stop(context)
                driving.isNotEmpty() -> { ExternalMonitor.drive(driving, null, null, control); driving = "" }
                pairing && slave == SELF -> (context as? com.greypaulino.switchmonitor.MainActivity)?.shareScreen(master, nameOf(master))
                pairing && master !in ui.devices -> Unit
                pairing -> {
                    val screen = if (slave in ui.devices) null else selected
                    val from = master
                    val to = slave
                    fun ask() {
                        ExternalMonitor.drive(from, to, screen, control)
                        driving = from
                        Remote.notice("Asked ${nameOf(from)} to " + (if (control) "control " else "mirror ") + nameOf(to) + ".")
                    }
                    proven("${nameOf(from)} on ${nameOf(to)}", ::ask)
                }
                mine -> { askedBy = ""; (context as? com.greypaulino.switchmonitor.MainActivity)?.shareScreen(chosen, chosenName) }
                else -> selected?.let {
                    if (control && !isDevice) Remote.aim(chosen)   // the mouse under the picture acts on this computer
                    // Asked at full size, not the size of this screen: zooming in has to stay sharp.
                    if (isDevice) { val target = chosen; proven("Show ${nameOf(target)} here") { ExternalMonitor.start(target, it, 2560) } }
                    else ExternalMonitor.start(chosen, it, 2560)
                }
            }
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(Corner.Large)).background(com.greypaulino.switchmonitor.ui.theme.Card).border(1.dp, Line, RoundedCornerShape(Corner.Large))
                .verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        ) {
            androidx.compose.material3.Icon(if (mine || sharing) Glyphs.Display else if (chosen.isEmpty()) Glyphs.Display else if (isDevice) Glyphs.Phone else Glyphs.Monitor, null, Modifier.size(56.dp), tint = if (chosen.isEmpty()) Muted else Text)
            Text(lead, fontSize = TextSize.Title, color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (object_.isNotEmpty()) Text(object_, fontSize = TextSize.Large, fontWeight = FontWeight.SemiBold, color = Text, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            // A computer with several displays: which one.
            if (!mine && !isDevice && chosen.isNotEmpty() && screens.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (screen in screens) Chip(screen.name, selected = screen.id == selected?.id, icon = Glyphs.Monitor) { if (!sharing) picked = screen.id }
            }
            if (!mine && chosen.isNotEmpty() && selected == null) Text(
                if (Remote.outdated(chosen)) "Update SwitchMonitor on it to see its displays." else "Looking for its displays…", fontSize = TextSize.Body, color = Muted)
            val running = sharing || driving.isNotEmpty()
            androidx.compose.material3.Button(
                onClick = { go() }, enabled = ready, modifier = Modifier.padding(top = 8.dp).height(64.dp).width(220.dp), shape = RoundedCornerShape(Corner.Medium),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = if (running) Raised else Green, contentColor = if (running) Text else Ink),
            ) { Text(if (running) "Stop" else "Start", fontSize = TextSize.Large, fontWeight = FontWeight.SemiBold) }
            val hint = when {
                computerDrives -> "A computer can't take over another device yet."
                mine && control && !allowed -> "To let it touch this screen, turn that on in Options."
                mine && askedBy == chosen && chosen.isNotEmpty() -> "$chosenName asked for this screen."
                !pairing && !mine && chosen.isEmpty() && live.isNotEmpty() -> "Hold a device for a second to link two others."
                else -> ""
            }
            if (hint.isNotEmpty()) Text(hint, fontSize = TextSize.Small, color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (monitor.computer == chosen && monitor.note.isNotEmpty()) Text(monitor.note, fontSize = TextSize.Body, color = Muted)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Chip("Options", selected = false, icon = Glyphs.More) { options = true }
        }
    }

    if (options) androidx.compose.ui.window.Dialog(onDismissRequest = { options = false }) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Corner.Large)).background(Ink).border(1.dp, Line, RoundedCornerShape(Corner.Large))
                .verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Options", Modifier.padding(start = 4.dp), fontSize = TextSize.Title, fontWeight = FontWeight.SemiBold, color = Text)
            SwitchCard(
                title = "Others control this device",
                text = "Your group can use the mouse on it and ask to see its screen.",
                checked = ui.others, enabled = !sharing,
            ) { Remote.setOthers(it) }
            SwitchCard(
                title = "Let it be touched from there",
                text = if (allowed) "Allowed. To turn it off, use Android's Accessibility settings."
                else "Off. Turn on SwitchMonitor in Android's Accessibility settings (if Android says it is restricted: App info, the three dots, Allow restricted settings).",
                checked = allowed,
            ) { MirrorControl.setAllowed(context, it) }
            // Only meaningful when Android itself asks nothing (allowed once over adb). Not changeable while shown: the computer could tap it.
            val preApproved = com.greypaulino.switchmonitor.data.MirrorRequest.preApproved(context)
            if (chosen.isNotEmpty() && android.os.Build.VERSION.SDK_INT >= 29) {
                var trusted by remember(chosen) { mutableStateOf(com.greypaulino.switchmonitor.data.ShareSafety.trusted(context, chosen)) }
                SwitchCard(
                    title = "Let $chosenName start it",
                    text = if (!preApproved) "Not available yet: Android asks before sharing. It has to be allowed once from a computer."
                    else if (trusted) "$chosenName can wake this device and show its screen without you touching it." else "Off. $chosenName can ask, and you press Start here.",
                    checked = trusted && preApproved, enabled = !sharing && preApproved,
                ) { trusted = it; com.greypaulino.switchmonitor.data.ShareSafety.trust(context, chosen, it) }
            }
            if (!isDevice && chosen.isNotEmpty()) {
                // The computer chosen is reached by the cable when the search found it there.
                val wired = ui.cable && ui.found.any { it.deviceId == chosen && it.wired }
                val way by MirrorService.link.collectAsState()
                val sign = if (sharing && way.isNotEmpty()) way == "usb" else wired
                Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    androidx.compose.material3.Icon(if (sign) Glyphs.Usb else Glyphs.Wifi, null, Modifier.size(20.dp), tint = if (sign) Green else Muted)
                    Text(
                        if (sign) "$chosenName is reached by the USB cable."
                        else "For a smoother screen: plug this device into the computer and turn on USB tethering.",
                        fontSize = TextSize.Small, color = if (sign) Green else Muted,
                    )
                }
            }
            val past = remember(sharing) { com.greypaulino.switchmonitor.data.ShareSafety.history(context).take(6) }
            if (past.isNotEmpty()) Column(Modifier.padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Recently shown on", fontSize = TextSize.Body, color = Muted)
                for (entry in past) {
                    val at = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(entry.at))
                    val long = when { entry.seconds < 0 -> ""; entry.seconds < 60 -> " · ${entry.seconds} s"; else -> " · ${entry.seconds / 60} min" }
                    Text("${entry.computer} · $at$long", fontSize = TextSize.Small, color = Muted)
                }
            }
        }
    }
}

/** A device to tap, or to hold for a second. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun HoldChip(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, on: Boolean, edge: androidx.compose.ui.graphics.Color?, tap: () -> Unit, hold: () -> Unit) {
    SlowHold {
        Row(
            Modifier.clip(RoundedCornerShape(Corner.Small)).background(if (on && edge == null) Text else Raised)
                .border(if (edge != null) 2.dp else 1.dp, edge ?: if (on) Text else Line, RoundedCornerShape(Corner.Small))
                .combinedClickable(onLongClick = hold, onClick = tap).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.Icon(icon, null, Modifier.padding(end = 8.dp).size(18.dp), tint = if (on && edge == null) Ink else edge ?: Muted)
            Text(label, color = if (on && edge == null) Ink else Text, fontSize = TextSize.Body)
        }
    }
}

/** A long press that takes a whole second. */
@Composable
internal fun SlowHold(content: @Composable () -> Unit) {
    val usual = androidx.compose.ui.platform.LocalViewConfiguration.current
    val slow = remember(usual) { object : androidx.compose.ui.platform.ViewConfiguration by usual { override val longPressTimeoutMillis get() = 1000L } }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalViewConfiguration provides slow, content = content)
}

@Composable
internal fun SwitchCard(title: String, text: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Corner.Medium)).background(Raised).border(1.dp, Line, RoundedCornerShape(Corner.Medium)).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = TextSize.Title, fontWeight = FontWeight.SemiBold, color = Text)
            Text(text, fontSize = TextSize.Body, lineHeight = 18.sp, color = Muted)
        }
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(uncheckedTrackColor = Track),
        )
    }
}
