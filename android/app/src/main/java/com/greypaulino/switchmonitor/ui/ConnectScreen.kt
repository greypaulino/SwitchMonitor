package com.greypaulino.switchmonitor.ui

import com.greypaulino.switchmonitor.ui.theme.Corner
import com.greypaulino.switchmonitor.ui.theme.TextSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greypaulino.switchmonitor.data.Phase
import com.greypaulino.switchmonitor.data.Remote
import com.greypaulino.switchmonitor.data.RemoteUi
import com.greypaulino.switchmonitor.ui.theme.Card
import com.greypaulino.switchmonitor.ui.theme.Green
import com.greypaulino.switchmonitor.ui.theme.Track
import com.greypaulino.switchmonitor.ui.theme.Warn
import com.greypaulino.switchmonitor.ui.theme.Ground
import com.greypaulino.switchmonitor.ui.theme.Ink
import com.greypaulino.switchmonitor.ui.theme.Line
import com.greypaulino.switchmonitor.ui.theme.Muted
import com.greypaulino.switchmonitor.ui.theme.Raised
import com.greypaulino.switchmonitor.ui.theme.Soft
import com.greypaulino.switchmonitor.ui.theme.Text

private val Pad = androidx.compose.foundation.layout.PaddingValues(14.dp)

// ---- The start: the two ways to connect ----

/** What the phone asks first: join the group of the person's computers, or connect to one computer. */
@Composable
fun StartScreen(ui: RemoteUi) {
    Box(Modifier.fillMaxSize().background(Ground)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DeviceArt(Modifier.padding(top = 28.dp).fillMaxWidth().height(172.dp))
            Text("SwitchMonitor", Modifier.padding(top = 28.dp), fontSize = TextSize.Display, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp, color = Text)
            Text("How do you want to connect?", Modifier.padding(top = 6.dp, bottom = 36.dp), fontSize = TextSize.Title, color = Muted)
            // The group is the way the app is meant to be used: it is the one that stands out.
            val joined = ui.inGroup
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(Corner.Large)).background(Text).clickable { Remote.chooseMode("group") }.padding(20.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Glyphs.Link, null, Modifier.size(24.dp), tint = Ink)
                    Text(
                        if (joined) "Open ${ui.groupName.ifBlank { "my group" }}" else "Join a group",
                        Modifier.weight(1f).padding(start = 14.dp), fontSize = TextSize.Large, fontWeight = FontWeight.Bold, color = Ink,
                    )
                    Icon(Glyphs.ChevronRight, null, Modifier.size(20.dp), tint = Ink)
                }
                Text(
                    if (joined) "This phone is already in it." else "All your computers at once. You type one code, once.",
                    Modifier.padding(top = 8.dp, start = 38.dp), fontSize = TextSize.Body, lineHeight = 20.sp, color = Color(0xFF454545),
                )
            }
            Row(
                Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(Corner.Large)).border(1.dp, Line, RoundedCornerShape(Corner.Large))
                    .clickable { Remote.chooseMode("computer") }.padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Glyphs.Monitor, null, Modifier.size(24.dp), tint = Soft)
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text("Connect to one computer", fontSize = TextSize.Title, fontWeight = FontWeight.SemiBold, color = Text)
                    Text("Without a group, with its own code.", Modifier.padding(top = 4.dp), fontSize = TextSize.Body, color = Muted)
                }
                Icon(Glyphs.ChevronRight, null, Modifier.size(18.dp), tint = Muted)
            }
            Box(Modifier.padding(top = 20.dp)) { UpdateButton() }
        }
        ui.message?.let { Toast(it, Modifier.align(Alignment.BottomCenter)) }
    }
}

/** A desktop, a laptop and this phone, joined: light travels along the links. */
@Composable
private fun DeviceArt(modifier: Modifier) {
    val travel by rememberInfiniteTransition(label = "links").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "travel",
    )
    BoxWithConstraints(modifier) {
        val w = maxWidth
        Canvas(Modifier.fillMaxSize()) {
            val desktop = Offset(size.width * 0.18f, size.height * 0.28f)
            val laptop = Offset(size.width * 0.82f, size.height * 0.28f)
            val phone = Offset(size.width * 0.50f, size.height * 0.80f)
            for ((i, link) in listOf(desktop to laptop, desktop to phone, laptop to phone).withIndex()) {
                drawLine(Track, link.first, link.second, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                val t = (travel + i / 3f) % 1f
                drawCircle(Green, 3.dp.toPx(), Offset(link.first.x + (link.second.x - link.first.x) * t, link.first.y + (link.second.y - link.first.y) * t))
            }
        }
        @Composable
        fun node(icon: androidx.compose.ui.graphics.vector.ImageVector, x: Float, y: Float, size: Int) {
            Box(
                Modifier.offset(x = w * x - (size / 2).dp, y = maxHeight * y - (size / 2).dp).size(size.dp)
                    .clip(RoundedCornerShape((size / 3).dp)).background(Raised).border(1.dp, Line, RoundedCornerShape((size / 3).dp)),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, Modifier.size((size / 2).dp), tint = Text) }
        }
        node(Glyphs.Monitor, 0.18f, 0.28f, 68)
        node(Glyphs.Laptop, 0.82f, 0.28f, 68)
        node(Glyphs.Phone, 0.50f, 0.80f, 56)
    }
}

/** Looking around: rings leave the icon while the search runs. */
@Composable
private fun Radar(searching: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector = Glyphs.Wifi) {
    val wave by rememberInfiniteTransition(label = "radar").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2200, easing = LinearOutSlowInEasing)), label = "wave",
    )
    Box(Modifier.size(132.dp), contentAlignment = Alignment.Center) {
        if (searching) Canvas(Modifier.fillMaxSize()) {
            for (i in 0 until 2) {
                val t = (wave + i / 2f) % 1f
                drawCircle(Text.copy(alpha = 0.22f * (1f - t)), size.minDimension / 2 * (0.45f + 0.55f * t), style = Stroke(1.5.dp.toPx()))
            }
        }
        Box(Modifier.size(64.dp).clip(CircleShape).background(Raised).border(1.dp, Line, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(28.dp), tint = Text)
        }
    }
}

/** Back, then what this screen is for, centred: one thing per screen. */
@Composable
private fun ScreenTitle(title: String, text: String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = TextSize.Display, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp, color = Text, textAlign = TextAlign.Center)
        Text(text, Modifier.padding(top = 8.dp, start = 8.dp, end = 8.dp), fontSize = TextSize.Body, lineHeight = 21.sp, color = Muted, textAlign = TextAlign.Center)
    }
}

@Composable
private fun BackButton() {
    Box(Modifier.fillMaxWidth()) {
        Text("‹ Back", Modifier.clip(RoundedCornerShape(Corner.Small)).clickable { Remote.forget() }.padding(horizontal = 8.dp, vertical = 12.dp), fontSize = TextSize.Body, color = Soft)
    }
}

/** A group (or a computer) that can be chosen: its name large, what is in it below. */
@Composable
private fun PickRow(name: String, computers: List<String>, chosen: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Corner.Large)).background(if (chosen) Raised else Card)
            .border(1.dp, if (chosen) Text else Line, RoundedCornerShape(Corner.Large)).clickable(onClick = onClick).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = TextSize.Title, fontWeight = FontWeight.SemiBold, color = Text)
            Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                for (pc in computers) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Glyphs.Monitor, null, Modifier.size(14.dp), tint = Muted)
                    Text(pc, Modifier.padding(start = 6.dp), fontSize = TextSize.Body, color = Muted)
                }
            }
        }
        if (chosen) Icon(Glyphs.Check, "Chosen", Modifier.size(20.dp), tint = Green)
    }
}

@Composable
private fun UpdateButton() {
    // A small outlined pill: an action to see, apart from the screen's own ones.
    val update by com.greypaulino.switchmonitor.data.Updates.state.collectAsState()
    val available = update.step == com.greypaulino.switchmonitor.data.Updates.Step.Available
    Row(
        Modifier.clip(CircleShape).border(1.dp, if (available) Green else Line, CircleShape)
            .clickable { com.greypaulino.switchmonitor.data.Updates.openDialog() }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Glyphs.Refresh, null, Modifier.size(14.dp), tint = if (available) Green else Muted)
        Text(
            if (available) "Update to ${update.latest}" else "Check for updates · ${update.current}",
            Modifier.padding(start = 8.dp), fontSize = TextSize.Body, color = if (available) Green else Soft,
        )
    }
}

/** A full-width action: the main one filled, the others outlined. */
@Composable
private fun ActionButton(
    text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, filled: Boolean = false, enabled: Boolean = true,
    tint: Color = com.greypaulino.switchmonitor.ui.theme.Text, onClick: () -> Unit,
) {
    val color = if (filled) Ink else tint
    Row(
        Modifier.fillMaxWidth().height(54.dp).graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .clip(RoundedCornerShape(Corner.Medium))
            .background(if (filled) com.greypaulino.switchmonitor.ui.theme.Text else Color.Transparent)
            .border(1.dp, if (filled) Color.Transparent else Line, RoundedCornerShape(Corner.Medium))
            .clickable(enabled = enabled, onClick = onClick),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = color)
        Text(text, Modifier.padding(start = 10.dp), fontSize = TextSize.Title, fontWeight = FontWeight.SemiBold, color = color)
    }
}

// ---- Joining the group: only the code, whatever the connection does meanwhile ----

/**
 * The phone chose the group and is not in it: it asks for the code of a computer of the group and nothing else. The computer is
 * connected to behind the scenes (the only one found, or the one picked); after the code and the approval on that computer the app
 * goes to the discovery screen until it is connected to the whole group.
 */
@Composable
fun JoinGroupScreen(ui: RemoteUi) {
    var code by rememberSaveable { mutableStateOf("") }
    // Only groups are listed: a computer that says no group name is not one.
    val groups = ui.found.filter { it.group.isNotBlank() }.groupBy { it.group }
    // One group on the Wi-Fi: no need to pick it.
    LaunchedEffect(ui.found, ui.host) {
        if (ui.host == null && groups.size == 1) groups.values.first().first().let { Remote.choose(it.host, it.port, it.name, viaGroup = true) }
    }
    val picked = ui.found.firstOrNull { it.host == ui.host }
    Box(Modifier.fillMaxSize().background(Ground)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BackButton()
            if (ui.host == null) {
                Radar(ui.searching)
                ScreenTitle(
                    if (groups.isEmpty()) (if (ui.searching) "Looking for groups" else "No group found") else "Choose your group",
                    if (groups.isEmpty()) "On a computer, name your group in SwitchMonitor › Settings › Devices. Same Wi-Fi as this phone." else "These answer on this Wi-Fi.",
                )
            } else {
                ScreenTitle(
                    picked?.group?.ifBlank { null } ?: picked?.name ?: ui.computer ?: "Join a group",
                    "On a computer of the group open Settings › Devices › My devices and type its 6-digit code here.",
                )
            }
            for ((name, computers) in groups) PickRow(name, computers.map { it.name }, chosen = computers.any { it.host == ui.host }) {
                code = ""
                computers.first().let { Remote.choose(it.host, it.port, it.name, viaGroup = true) }
            }
            if (ui.host == null) ActionButton("Search again", Glyphs.Refresh, enabled = !ui.searching) { Remote.search() }
            if (ui.host != null) Panel {
                val ready = ui.ready
                CodeEntry(code, enabled = ready && !ui.enrolling, onCode = { typed ->
                    code = typed
                    if (typed.length == 6 && ready && !ui.enrolling) Remote.enroll(typed)
                })
                if (!ready) Waiting("Connecting to ${picked?.name ?: ui.computer ?: ui.host}…")
                if (ui.verification.isNotEmpty() && ready) Verification(ui.verification)
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = { if (code.length == 6) Remote.enroll(code) }, enabled = code.length == 6 && ready && !ui.enrolling,
                    colors = ButtonDefaults.buttonColors(containerColor = Text, contentColor = Ink),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text("Add this phone", fontSize = TextSize.Title, fontWeight = FontWeight.SemiBold) }
                if (ui.enrolling) Waiting("Allow this phone on the computer…")
            }
        }
        ui.message?.let { Toast(it, Modifier.align(Alignment.BottomCenter)) }
    }
}

@Composable
private fun Waiting(text: String) {
    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(16.dp), color = Muted, strokeWidth = 2.dp)
        Text(text, Modifier.padding(start = 10.dp), fontSize = TextSize.Body, color = Muted)
    }
}

/** The computer shows this same number when it asks to allow this phone: if it differs, somebody is in between. */
@Composable
private fun Verification(number: String) {
    Text("Verification number", Modifier.padding(top = 16.dp), fontSize = TextSize.Small, color = Muted)
    Text(number, fontSize = TextSize.Display, fontWeight = FontWeight.SemiBold, color = Text)
    Text("The computer shows the same number. If it differs, do not allow it.", fontSize = TextSize.Small, color = Muted)
}

// ---- One computer, paired by code ----

@Composable
fun ConnectScreen(ui: RemoteUi) {
    Box(Modifier.fillMaxSize().background(Ground)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BackButton()
            val finding = ui.phase != Phase.NeedCode && ui.phase != Phase.Connecting && ui.phase != Phase.Offline
            if (ui.phase != Phase.NeedCode) Radar(ui.searching || ui.phase == Phase.Connecting || ui.phase == Phase.Offline, Glyphs.Monitor)
            ScreenTitle(
                when (ui.phase) {
                    Phase.NeedCode -> "Pair with ${ui.computer ?: "the computer"}"
                    Phase.Connecting, Phase.Offline -> ui.computer ?: ui.host ?: "Connecting"
                    else -> "Choose a computer"
                },
                when (ui.phase) {
                    Phase.NeedCode -> "On the computer: Settings › Devices › Phone › Pair a phone. Type the code it shows; it lasts 2 minutes."
                    Phase.Connecting -> "Connecting…"
                    Phase.Offline -> "It does not answer. Check it is on, SwitchMonitor is open with Phone turned on, and both are on this Wi-Fi."
                    else -> "Same Wi-Fi, with Phone turned on in SwitchMonitor › Settings."
                },
            )
            when {
                ui.phase == Phase.NeedCode -> CodePanel(ui)
                !finding -> TextButton(onClick = { Remote.chooseMode("computer") }) { Text("Choose another computer", color = Soft) }
                else -> FindPanel(ui)
            }
        }
        ui.message?.let { Toast(it, Modifier.align(Alignment.BottomCenter)) }
    }
}

/**
 * The group's screen while none of its computers answers (or while the phone has just joined and is looking for them): nothing is
 * chosen here, the app looks by itself and the control screen appears as soon as one is found.
 */
@Composable
fun GroupOfflineScreen(ui: RemoteUi) {
    var confirmLeave by remember { mutableStateOf(false) }
    if (confirmLeave) LeaveGroupDialog(onDismiss = { confirmLeave = false })
    Box(Modifier.fillMaxSize().background(Ground)) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Radar(true)
                Box(Modifier.padding(top = 10.dp)) {
                    ScreenTitle(ui.groupName.ifBlank { "Your group" }, "No computer is connected. The controls open by themselves when one appears.")
                }
            }
            if (ui.group.isNotEmpty()) {
                Panel(padding = Pad) {
                    Text("Computers in your group", Modifier.padding(start = 4.dp, bottom = 10.dp), fontSize = TextSize.Body, color = Muted)
                    for (pc in ui.group) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Muted))
                            Text(pc.name, Modifier.weight(1f).padding(start = 12.dp), fontSize = TextSize.Title, color = Text)
                            Text("Not connected", fontSize = TextSize.Body, color = Muted)
                        }
                    }
                }
            }
            Panel(padding = Pad) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Others control this device", Modifier.weight(1f), fontSize = TextSize.Body, color = Text)
                    androidx.compose.material3.Switch(checked = ui.others, onCheckedChange = { Remote.setOthers(it) })
                }
            }
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton(if (ui.searching) "Searching…" else "Search again", Glyphs.Refresh, filled = true, enabled = !ui.searching) { Remote.search() }
                ActionButton("Change how I connect", Glyphs.Swap) { Remote.forget() }
                ActionButton("Leave the group", Glyphs.Close, tint = Warn) { confirmLeave = true }
            }
            Box(Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) { UpdateButton() }
        }
        ui.message?.let { Toast(it, Modifier.align(Alignment.BottomCenter)) }
    }
}

/** Leaving the group: the other devices are told, and each one takes this phone out of its list. */
@Composable
fun LeaveGroupDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Raised,
        title = { Text("Leave the group?", color = Text) },
        text = { Text("Your computers will take this phone out of their lists. To come back you type the code of one of them again.", color = Soft) },
        confirmButton = { TextButton(onClick = { onDismiss(); Remote.leaveGroup() }) { Text("Leave", color = Text) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Soft) } },
    )
}

@Composable
private fun FindPanel(ui: RemoteUi) {
    var typing by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    // Paired computers (no code needed), with the address the search found now when it differs.
    if (ui.paired.isNotEmpty()) {
        Panel(padding = Pad) {
            Text("Your computers", Modifier.padding(start = 4.dp, bottom = 10.dp), fontSize = TextSize.Body, color = Muted)
            for (pc in ui.paired) {
                val here = ui.found.firstOrNull { it.name.equals(pc.name, ignoreCase = true) }
                ComputerRow(pc.name, here?.host ?: pc.host, if (here != null) "Paired · on this Wi-Fi" else "Paired", here != null) {
                    Remote.choose(here?.host ?: pc.host, here?.port ?: pc.port, pc.name)
                }
            }
        }
    }
    val others = ui.found.filter { f -> ui.paired.none { it.name.equals(f.name, ignoreCase = true) } }
    Panel(padding = Pad) {
        Row(Modifier.padding(start = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Wifi, null, Modifier.size(16.dp), tint = Muted)
            Text("Found on this Wi-Fi", Modifier.weight(1f).padding(start = 8.dp), fontSize = TextSize.Body, color = Muted)
            if (ui.searching) CircularProgressIndicator(Modifier.size(16.dp), color = Muted, strokeWidth = 2.dp)
            else Icon(Glyphs.Refresh, "Search again", Modifier.size(32.dp).clip(RoundedCornerShape(Corner.Medium)).clickable { Remote.search() }.padding(7.dp), tint = Soft)
        }
        if (others.isEmpty()) {
            Text(
                when {
                    ui.searching -> "Searching…"
                    ui.found.isNotEmpty() -> "No other computer found."
                    else -> "No computer answered. Is SwitchMonitor open with Phone turned on?"
                },
                Modifier.padding(horizontal = 4.dp, vertical = 6.dp), fontSize = TextSize.Body, color = Soft,
            )
        }
        for (pc in others) ComputerRow(pc.name, pc.host, null, false) { Remote.choose(pc.host, pc.port, pc.name) }
        if (!typing) {
            TextButton(onClick = { typing = true }) { Text("Not listed? Type its address", color = Soft) }
        } else {
            Text("The address is in SwitchMonitor › Settings › Phone.", Modifier.padding(4.dp), fontSize = TextSize.Body, color = Muted)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = address, onValueChange = { address = it.trim() },
                    placeholder = { Text("10.0.0.45") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (address.isNotBlank()) Remote.choose(address) }),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Text, unfocusedBorderColor = Line, cursorColor = Text),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { Remote.choose(address) }, enabled = address.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = Text, contentColor = Ink),
                    modifier = Modifier.padding(start = 8.dp).height(52.dp),
                ) { Text("Connect") }
            }
        }
    }
}

/** The six boxes of a code; the real text field is kept invisible behind them. */
@Composable
private fun CodeEntry(code: String, enabled: Boolean, onCode: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(enabled) { if (enabled) try { focus.requestFocus() } catch (_: Exception) { } }
    BasicTextField(
        value = code,
        onValueChange = { typed -> if (enabled) onCode(typed.filter { it.isDigit() }.take(6)) },
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (code.length == 6) onCode(code) }),
        textStyle = TextStyle(color = Ground),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(Ground),
        modifier = Modifier.padding(top = 16.dp).fillMaxWidth().focusRequester(focus),
        decorationBox = { field ->
            Box(Modifier.size(1.dp).alpha(0f)) { field() }
            Row(Modifier.alpha(if (enabled) 1f else 0.45f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (i in 0 until 6) {
                    val ch = code.getOrNull(i)?.toString() ?: ""
                    val current = enabled && i == code.length
                    Box(
                        Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(Corner.Small)).background(Raised)
                            .border(1.dp, if (current) Text else Line, RoundedCornerShape(Corner.Small)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(ch, fontSize = TextSize.Large, fontWeight = FontWeight.SemiBold, color = Text, textAlign = TextAlign.Center)
                    }
                }
            }
        },
    )
}

/** The pairing code of one computer (Settings › Devices › Phone › Pair a phone): afterwards the controls open. */
@Composable
private fun CodePanel(ui: RemoteUi) {
    var code by rememberSaveable { mutableStateOf("") }
    fun submit() { if (code.length == 6 && !ui.enrolling) Remote.pair(code) }
    Panel {
        Text("Pairing code", fontSize = TextSize.Title, fontWeight = FontWeight.SemiBold, color = Text)
        CodeEntry(code, enabled = !ui.enrolling, onCode = { typed -> code = typed; if (typed.length == 6) submit() })
        if (ui.verification.isNotEmpty()) {
            // The computer shows this same number when it asks its owner to allow this phone: if it differs, somebody is in between.
            Text("Verification number", Modifier.padding(top = 16.dp), fontSize = TextSize.Small, color = Muted)
            Text(ui.verification, fontSize = TextSize.Display, fontWeight = FontWeight.SemiBold, color = Text)
            Text("The computer shows the same number when it asks to allow this phone. If it differs, do not allow it.", fontSize = TextSize.Small, color = Muted)
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { submit() }, enabled = code.length == 6 && !ui.enrolling,
            colors = ButtonDefaults.buttonColors(containerColor = Text, contentColor = Ink),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text("Pair", fontSize = TextSize.Title, fontWeight = FontWeight.SemiBold) }
        if (ui.enrolling) {
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), color = Muted, strokeWidth = 2.dp)
                Text("Waiting for the computer to allow it…", Modifier.padding(start = 10.dp), fontSize = TextSize.Body, color = Muted)
            }
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Check, null, Modifier.size(14.dp), tint = Green)
            Text("Only phones paired with a code can control the displays.", Modifier.padding(start = 6.dp), fontSize = TextSize.Small, color = Muted)
        }
        TextButton(onClick = { Remote.chooseMode("computer") }) { Text("Choose another computer", color = Soft) }
    }
}

@Composable
private fun ComputerRow(name: String, host: String, note: String?, online: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(Corner.Medium))
            .background(Raised)
            .border(1.dp, Line, RoundedCornerShape(Corner.Medium))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = TextSize.Title, fontWeight = FontWeight.SemiBold, color = Text)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (note != null) {
                    Box(Modifier.size(7.dp).clip(androidx.compose.foundation.shape.CircleShape).background(if (online) Green else Muted))
                    Text(note, Modifier.padding(start = 6.dp, end = 8.dp), fontSize = TextSize.Body, color = Soft)
                }
                Text(host, fontSize = TextSize.Body, color = Muted)
            }
        }
        Icon(Glyphs.ChevronRight, null, Modifier.size(18.dp), tint = Muted)
    }
}
