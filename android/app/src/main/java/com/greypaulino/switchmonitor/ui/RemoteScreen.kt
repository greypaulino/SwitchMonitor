package com.greypaulino.switchmonitor.ui

import com.greypaulino.switchmonitor.ui.theme.Corner
import com.greypaulino.switchmonitor.ui.theme.TextSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greypaulino.switchmonitor.data.AppItem
import com.greypaulino.switchmonitor.data.Remote
import com.greypaulino.switchmonitor.data.RemoteUi
import com.greypaulino.switchmonitor.ui.theme.Card
import com.greypaulino.switchmonitor.ui.theme.Green
import com.greypaulino.switchmonitor.ui.theme.Ground
import com.greypaulino.switchmonitor.ui.theme.Line
import com.greypaulino.switchmonitor.ui.theme.Muted
import com.greypaulino.switchmonitor.ui.theme.Raised
import com.greypaulino.switchmonitor.ui.theme.Soft
import com.greypaulino.switchmonitor.ui.theme.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The phone as a remote for any computer of the group: power at the top right, the control wheel (a media remote's) in the middle
 * of the screen with mute on its right, and the favorite programs of that computer below as labels with their icon.
 */
/** A round key with only an icon. */
@Composable
private fun RoundKey(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape).background(Raised).border(1.dp, Line, CircleShape).clickable(onClickLabel = label) { onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(24.dp), tint = Text) }
}

@Composable
fun RemoteScreen(ui: RemoteUi) {
    val target = ui.target.ifEmpty { ui.gateway }
    val name = ui.group.firstOrNull { it.deviceId == target }?.name ?: ui.computer ?: "this computer"
    var confirmOff by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(0) }
    LaunchedEffect(target) { Remote.requestApps() }
    LaunchedEffect(countdown) { if (countdown > 0) { delay(1000); countdown -= 1 } }
    val rail = isRail()

    Column(Modifier.fillMaxSize().padding(horizontal = if (rail) 24.dp else 16.dp, vertical = if (rail) 16.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ScreenHeader("Remote", if (countdown > 0) "Turning $name off in $countdown s" else "On $name") {
            if (!rail) {
            if (countdown > 0) { Chip("Cancel") { Remote.power("cancel"); countdown = 0 }; Box(Modifier.size(8.dp)) }
            // Power: top right.
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Raised).border(1.dp, Line, CircleShape).clickable(onClickLabel = "Turn off the computer") { confirmOff = true },
                contentAlignment = Alignment.Center,
            ) { Icon(Glyphs.Power, "Turn off", Modifier.size(22.dp), tint = Text) }
            }
        }
        // Only the computers that answer right now.
        val live = ui.liveGroup().filter { it.deviceId !in ui.devices }
        if (!rail && live.size > 1) DeviceBar(ui, live, target, Modifier.fillMaxWidth()) { Remote.aim(it) }

        // Previous, mute and next, only icons. Mute shows whether it is on: filled and crossed out while the sound is off, and the
        // speaker with waves (bright while sound comes out) when it is not.
        val media = ui.media[target]
        val transport: @Composable () -> Unit = {
            RoundKey(Glyphs.SkipBack, "Previous") { Remote.media("prev") }
            val muted = media?.muted == true
            Box(
                Modifier.size(60.dp).clip(CircleShape).background(if (muted) Text else Raised)
                    .border(1.dp, if (muted) Text else Line, CircleShape).clickable(onClickLabel = if (muted) "Turn the sound on" else "Mute") { Remote.media("mute") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (muted) Glyphs.SpeakerOff else Glyphs.Speaker, if (muted) "Muted" else "Sound on", Modifier.size(26.dp),
                    tint = if (muted) Ground else if (media?.audible == true) Text else Muted,
                )
            }
            RoundKey(Glyphs.SkipForward, "Next") { Remote.media("next") }
        }

        if (rail) {
            // A tablet: the wheel and its keys under it in the middle; the programs and the power on the right.
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    val wheel = minOf(maxHeight - 100.dp, maxWidth, 360.dp)
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        ControlWheel(wheel) { Remote.media(it) }
                        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) { transport() }
                    }
                }
                Column(Modifier.width(380.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
                    Favorites(ui, target, grid = true)
                    Panel {
                        Text("Power", fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold, color = Text)
                        Text(if (countdown > 0) "Turning $name off in $countdown s." else "Turns $name off after a 10 s countdown.", Modifier.padding(top = 4.dp, bottom = 12.dp), fontSize = TextSize.Body, color = Muted)
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(Corner.Medium)).background(Raised).border(1.dp, Line, RoundedCornerShape(Corner.Medium))
                                .clickable { if (countdown > 0) { Remote.power("cancel"); countdown = 0 } else confirmOff = true },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        ) {
                            Icon(Glyphs.Power, null, Modifier.size(20.dp), tint = Text)
                            Text(if (countdown > 0) "Cancel" else "Turn off this computer", fontSize = TextSize.Body, color = Text)
                        }
                    }
                }
            }
        } else if (isWide()) {
            // Sideways: the wheel with its keys standing beside it, the programs on the right.
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    val wheel = minOf(maxHeight, maxWidth - 80.dp, 340.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        ControlWheel(wheel) { Remote.media(it) }
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) { transport() }
                    }
                }
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
                    Favorites(ui, target, grid = true)
                }
            }
        } else {
            // The wheel in the middle of what is left of the screen; the track buttons under it.
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { ControlWheel(270.dp) { Remote.media(it) } }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) { transport() }
            Favorites(ui, target, grid = false)
        }
    }

    if (confirmOff) {
        AlertDialog(
            onDismissRequest = { confirmOff = false },
            containerColor = Raised,
            title = { Text("Turn off $name?", color = Text) },
            text = { Text("It goes off in 10 seconds; you can cancel until then.", color = Muted) },
            confirmButton = { TextButton(onClick = { confirmOff = false; Remote.power("shutdown"); countdown = 10 }) { Text("Turn off", color = Text) } },
            dismissButton = { TextButton(onClick = { confirmOff = false }) { Text("Cancel", color = Soft) } },
        )
    }
}

/**
 * The wheel: the middle plays or pauses; up and down are volume; left and right jump 10 s back and forward. Volume repeats while held.
 * It acts on the program that is playing (a browser on YouTube, Spotify…), and on Windows itself when nothing is.
 */
@Composable
private fun ControlWheel(diameter: androidx.compose.ui.unit.Dp, onKey: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    Box(
        Modifier
            .size(diameter)
            .clip(CircleShape)
            .pointerInput(Unit) {
                detectTapGestures(onPress = { at ->
                    val centre = Offset(size.width / 2f, size.height / 2f)
                    val dx = at.x - centre.x
                    val dy = at.y - centre.y
                    val radius = size.width / 2f
                    val distance = hypot(dx, dy)
                    val key = when {
                        distance > radius -> null
                        distance < radius * 0.36f -> "playpause"
                        abs(dx) > abs(dy) -> if (dx > 0) "seekfwd" else "seekback"
                        else -> if (dy < 0) "volup" else "voldown"
                    }
                    if (key != null) {
                        onKey(key)
                        if (key == "volup" || key == "voldown") {
                            val repeat = scope.launch { delay(400); while (true) { onKey(key); delay(120) } }
                            tryAwaitRelease()
                            repeat.cancel()
                        }
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(diameter)) {
            val centre = Offset(size.width / 2f, size.height / 2f)
            val r = size.minDimension / 2f
            val inner = r * 0.36f
            drawCircle(Raised, r, centre)
            drawCircle(Line, r - 0.5.dp.toPx(), centre, style = Stroke(1.dp.toPx()))
            for (degrees in listOf(45.0, 135.0, 225.0, 315.0)) {
                val a = Math.toRadians(degrees)
                drawLine(
                    Line, centre + Offset((cos(a) * inner).toFloat(), (sin(a) * inner).toFloat()),
                    centre + Offset((cos(a) * r).toFloat(), (sin(a) * r).toFloat()), 1.dp.toPx(),
                )
            }
            drawCircle(Card, inner, centre)
            drawCircle(Line, inner, centre, style = Stroke(1.dp.toPx()))
        }
        Text("+", Modifier.align(Alignment.TopCenter).padding(top = 26.dp), fontSize = TextSize.Display, color = Text)
        Text("−", Modifier.align(Alignment.BottomCenter).padding(bottom = 22.dp), fontSize = TextSize.Display, color = Text)
        Text("−10 s", Modifier.align(Alignment.CenterStart).padding(start = 18.dp), fontSize = TextSize.Body, fontWeight = FontWeight.Medium, color = Text)
        Text("+10 s", Modifier.align(Alignment.CenterEnd).padding(end = 18.dp), fontSize = TextSize.Body, fontWeight = FontWeight.Medium, color = Text)
        Text("▶ ❚❚", fontSize = TextSize.Title, color = Text, textAlign = TextAlign.Center)
    }
}

/** The favorite programs as labels: icon and name; a tap opens, a long press closes or removes. A green dot says it is open. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun Favorites(ui: RemoteUi, target: String, grid: Boolean) {
    val favorites = ui.favorites[target].orEmpty()
    val offered = ui.apps[target]
    var picking by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf<AppItem?>(null) }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Favorite apps", Modifier.weight(1f), fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold, color = Text)
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(Raised).border(1.dp, Line, CircleShape)
                    .clickable(onClickLabel = "Add a favorite program") { Remote.requestApps(); picking = true },
                contentAlignment = Alignment.Center,
            ) { Icon(Glyphs.Plus, "Add a favorite program", Modifier.size(20.dp), tint = Text) }
        }
        if (offered != null && !offered.allowed) {
            Text("Turn on \"Phone as remote\" in SwitchMonitor > Settings > Devices on that computer to open and close programs.", fontSize = TextSize.Body, color = Muted)
        } else if (favorites.isEmpty()) {
            Text("No favorites yet. Add the programs you start most.", fontSize = TextSize.Body, color = Muted)
        } else {
            // A carousel: icons you drag sideways, the name under each.
            // Sideways there is height and no width to drag across: all of them, in rows.
            val carousel = rememberScrollState()
            val shelf: @Composable (@Composable () -> Unit) -> Unit = { icons ->
                if (grid) FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { icons() }
                else Row(Modifier.fillMaxWidth().horizontalScroll(carousel).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { icons() }
            }
            shelf {
                for (app in favorites) {
                    val running = offered?.items?.firstOrNull { it.id == app.id }?.running == true
                    Column(
                        Modifier.width(78.dp).clip(RoundedCornerShape(Corner.Small))
                            .combinedClickable(onClick = { Remote.launch(app.id) }, onLongClick = { options = app })
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(58.dp).clip(RoundedCornerShape(Corner.Medium)).background(Raised).border(1.dp, Line, RoundedCornerShape(Corner.Medium)),
                            contentAlignment = Alignment.Center,
                        ) {
                            val icon = ui.icons["$target|${app.id}"]
                            if (icon != null) Image(icon.asImageBitmap(), null, Modifier.size(36.dp))
                            else Icon(Glyphs.Monitor, null, Modifier.size(28.dp), tint = Muted)
                            if (running) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(8.dp).clip(CircleShape).background(Green))
                        }
                        Text(app.name, Modifier.padding(top = 5.dp), fontSize = TextSize.Small, color = Text, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Text("Tap to open · hold to close or remove", Modifier.padding(top = 4.dp), fontSize = TextSize.Small, color = Muted)
        }
    }
    options?.let { app ->
        AlertDialog(
            onDismissRequest = { options = null },
            containerColor = Raised,
            title = { Text(app.name, color = Text) },
            text = { Text("Close it on the computer, or take it out of the favorites?", color = Muted) },
            confirmButton = { TextButton(onClick = { options = null; Remote.closeApp(app.id) }) { Text("Close it", color = Text) } },
            dismissButton = { TextButton(onClick = { options = null; Remote.removeFavorite(app.id) }) { Text("Remove", color = Soft) } },
        )
    }
    if (picking) AppPicker(offered?.items.orEmpty(), ui, target, allowed = offered?.allowed != false, taken = favorites.map { it.id }.toSet()) { picking = false }
}

/** Every program of that computer's Start menu: tap one to make it a favorite. */
@Composable
private fun AppPicker(apps: List<AppItem>, ui: RemoteUi, target: String, allowed: Boolean, taken: Set<String>, onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }
    // The icons of what is listed (the first ones) are asked for, as the Apps tab on the computer shows them.
    val listed = apps.filter { it.name.contains(query, ignoreCase = true) }.take(40).map { it.id }
    LaunchedEffect(listed) {
        delay(250)
        Remote.requestIcons(listed.filter { ui.icons["$target|$it"] == null })
    }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Raised,
        title = { Text("Add a favorite", color = Text) },
        text = {
            Column {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true, placeholder = { Text("Search programs") },
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Text, unfocusedBorderColor = Line, cursorColor = Text),
                    modifier = Modifier.fillMaxWidth(),
                )
                val shown = apps.filter { it.name.contains(query, ignoreCase = true) }
                if (!allowed) Text("That computer has not allowed it: turn on \"Phone as remote\" there.", Modifier.padding(top = 12.dp), color = Muted, fontSize = TextSize.Body)
                else if (apps.isEmpty()) Text("Asking the computer for its programs…", Modifier.padding(top = 12.dp), color = Muted, fontSize = TextSize.Body)
                LazyColumn(Modifier.height(320.dp).padding(top = 8.dp)) {
                    items(shown, key = { it.id }) { app ->
                        val added = app.id in taken
                        // A pill: the program's icon and name on a color of its own.
                        val tint = androidx.compose.ui.graphics.Color.hsv((app.name.lowercase().hashCode() and 0x7fffffff) % 360f, 0.40f, if (added) 0.20f else 0.30f)
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(Corner.Large)).background(tint).border(1.dp, Line, RoundedCornerShape(Corner.Large))
                                .clickable(enabled = !added) { Remote.addFavorite(app) }.padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val icon = ui.icons["$target|${app.id}"]
                            Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                                if (icon != null) Image(icon.asImageBitmap(), null, Modifier.size(26.dp))
                                else Icon(Glyphs.Monitor, null, Modifier.size(20.dp), tint = Muted)
                            }
                            Text(app.name, Modifier.weight(1f).padding(start = 10.dp), color = if (added) Muted else Text, fontSize = TextSize.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (added) Text("Added", color = Muted, fontSize = TextSize.Small)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done", color = Text) } },
    )
}
