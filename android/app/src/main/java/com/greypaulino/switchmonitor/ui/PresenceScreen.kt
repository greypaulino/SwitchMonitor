package com.greypaulino.switchmonitor.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greypaulino.switchmonitor.data.CameraWatch
import com.greypaulino.switchmonitor.data.Remote
import com.greypaulino.switchmonitor.data.RemoteUi
import com.greypaulino.switchmonitor.ui.theme.*
import kotlinx.coroutines.delay
import org.json.JSONObject

/** "Presence": this device's camera says whether someone is at the desk, and each computer does with that what is set here. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun PresenceScreen(ui: RemoteUi) {
    val context = LocalContext.current
    val on by CameraWatch.on.collectAsState()
    val status by CameraWatch.status.collectAsState()
    val here by CameraWatch.here.collectAsState()
    val fills by CameraWatch.fills.collectAsState()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) CameraWatch.set(context, true) }
    val computer = Remote.aimedComputer(ui)
    val settings = Remote.presenceSettings(computer)
    fun watch(wanted: Boolean) {
        if (!wanted) CameraWatch.set(context, false)
        else if (CameraWatch.allowed(context)) CameraWatch.set(context, true)
        else ask.launch(android.Manifest.permission.CAMERA)
    }
    fun send(change: JSONObject) {
        val to = if (computer.startsWith("name:") || computer == ui.gateway) "" else computer
        Remote.tellComputer(change.put("type", "presence").put("set", true), to)
    }
    val air by com.greypaulino.switchmonitor.data.AirBrightness.bright.collectAsState()
    val airSound by com.greypaulino.switchmonitor.data.AirBrightness.sound.collectAsState()
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) com.greypaulino.switchmonitor.data.AirBrightness.set(context, true) }
    fun setAir(wanted: Boolean) {
        if (!wanted || CameraWatch.allowed(context)) com.greypaulino.switchmonitor.data.AirBrightness.set(context, wanted)
        else camera.launch(android.Manifest.permission.CAMERA)
    }
    val cameraForSound = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) com.greypaulino.switchmonitor.data.AirBrightness.setSound(context, true) }
    fun setAirSound(wanted: Boolean) {
        if (!wanted || CameraWatch.allowed(context)) com.greypaulino.switchmonitor.data.AirBrightness.setSound(context, wanted)
        else cameraForSound.launch(android.Manifest.permission.CAMERA)
    }

    // What the camera sees, and what happens when you leave: side by side on a tablet, one under the other upright.
    val scene: @Composable (Modifier, Boolean) -> Unit = { modifier, fill ->
                Panel(modifier) {
                    Column(if (fill) Modifier.fillMaxSize() else Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                        DeskScene(if (on) here else null, Modifier.fillMaxWidth().height(180.dp))
                        Text(if (on) status.ifEmpty { "Looking…" } else "Presence is off", color = Text, fontSize = TextSize.Large, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                        Text(if (on && here != null) "Presence $fills%" else "Stand this device on the desk, where it can see you.", color = Muted, fontSize = TextSize.Body, textAlign = TextAlign.Center)
                        Switch(checked = on, onCheckedChange = ::watch)
                    }
                }
    }
    val cards: @Composable () -> Unit = {
                    Panel {
                        PanelTitle("When you leave")
                        if (settings == null) Text("Connect to a computer with a current SwitchMonitor to set what it does.", Modifier.padding(top = 8.dp), color = Soft, fontSize = TextSize.Body)
                        else {
                            val (dim, level, pause) = settings
                            var chosen by remember(computer, level) { mutableIntStateOf(level) }
                            fun step(by: Int) {
                                chosen = ((chosen + by) / 10 * 10).coerceIn(0, 100)
                                send(JSONObject().put("level", chosen))
                            }
                            Line(Glyphs.Sun, "Dim the screens", "Lowers to $chosen%") {
                                Step(Glyphs.ChevronLeft, "Darker") { step(-10) }
                                Step(Glyphs.ChevronRight, "Brighter") { step(10) }
                                Switch(checked = dim, onCheckedChange = { send(JSONObject().put("dim", it)) })
                            }
                            if (pause != null) Line(Glyphs.Pause, "Pause playback", "Rewinds on return") {
                                Switch(checked = pause, onCheckedChange = { send(JSONObject().put("pause", it)) })
                            }
                        }
                    }
                    Panel {
                        PanelTitle("Also here")
                        if (android.os.Build.VERSION.SDK_INT >= 28) Line(Glyphs.Sun, "Air brightness", "Fist on palm, then move the open hand across your body. Only while charging.") { Switch(checked = air, onCheckedChange = ::setAir) }
                        if (android.os.Build.VERSION.SDK_INT >= 28) Line(Glyphs.Speaker, "Air sound", "Triangle with both hands, lower one, move the other up or down.") { Switch(checked = airSound, onCheckedChange = ::setAirSound) }
                        Locator(computer, computer.startsWith("name:") || computer == ui.gateway)
                    }
    }
    if (isRail()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ScreenHeader("Presence", "This device is the sensor")
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                scene(Modifier.weight(1f).fillMaxHeight(), true)
                Column(Modifier.width(420.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) { cards() }
            }
        }
        return
    }
    if (!isWide()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ScreenHeader("Presence", "This device is the sensor")
            val computers = ui.liveGroup().filter { it.deviceId !in ui.devices }
            if (computers.size > 1) DeviceBar(ui, computers, ui.target.ifEmpty { ui.gateway }) { Remote.aim(it) }
            scene(Modifier.fillMaxWidth(), false)
            cards()
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ScreenHeader("Presence", "Stand this device on the desk, where it can see you", beside = { Switch(checked = on, onCheckedChange = ::watch) })
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            DeskScene(if (on) here else null, Modifier.fillMaxWidth().height(150.dp))
            Text(if (on) status.ifEmpty { "Looking…" } else "Presence is off.", color = if (on) Text else Muted, fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
            if (on && here != null) Text("Presence $fills%", color = Soft, fontSize = TextSize.Body, modifier = Modifier.padding(top = 2.dp))
        }
        val live = ui.liveGroup().filter { it.deviceId !in ui.devices }
        if (live.size > 1) DeviceBar(ui, live, ui.target.ifEmpty { ui.gateway }) { Remote.aim(it) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (settings != null) {
                val (dim, level, pause) = settings
                // What was just pressed shows at once; the computer's answer takes over after.
                var chosen by remember(computer, level) { mutableIntStateOf(level) }
                fun step(by: Int) {
                    chosen = ((chosen + by) / 10 * 10).coerceIn(0, 100)
                    send(JSONObject().put("level", chosen))
                }
                Tile(Glyphs.Sun, "Dim", "Lowers the screens when you leave", dim, live = on, extra = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Step(Glyphs.ChevronLeft, "Darker") { step(-10) }
                        Text("$chosen%", color = Text, fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.width(48.dp))
                        Step(Glyphs.ChevronRight, "Brighter") { step(10) }
                    }
                }) { send(JSONObject().put("dim", it)) }
                if (pause != null) Tile(Glyphs.Pause, "Pause", "Stops playback, rewinds on return", pause, live = on) { send(JSONObject().put("pause", it)) }
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 28) Line(Glyphs.Sun, "Air brightness", "By hand, while charging") { Switch(checked = air, onCheckedChange = ::setAir) }
        if (android.os.Build.VERSION.SDK_INT >= 28) Line(Glyphs.Speaker, "Air sound", "By hand, while charging") { Switch(checked = airSound, onCheckedChange = ::setAirSound) }
        if (settings == null) Text("Connect to a computer with a current SwitchMonitor to set what it does.", color = Soft, fontSize = TextSize.Body)
        Locator(computer, computer.startsWith("name:") || computer == ui.gateway)
    }
}

/** A row of a card: what it is on the left, its controls on the right. */
@Composable
private fun Line(icon: ImageVector, title: String, detail: String, end: @Composable () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    Icon(icon, null, Modifier.size(22.dp), tint = Text)
    Column(Modifier.weight(1f).padding(start = 8.dp)) {
        Text(title, color = Text, fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold)
        Text(detail, color = Muted, fontSize = TextSize.Small)
    }
    end()
}

/** Makes any other device with the app ring, to find it: asked of the computer, which sees them all. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Locator(computer: String, gateway: Boolean) {
    val devices by Remote.ringable.collectAsState()
    fun ask(message: JSONObject) = Remote.tellComputer(message.put("type", "presence"), if (gateway) "" else computer)
    LaunchedEffect(computer) {
        while (true) { ask(JSONObject().put("ring", "")); delay(3000) }
    }
    Column(Modifier.padding(start = 4.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Bell, null, Modifier.size(20.dp), tint = Text)
            Text("Locator", color = Text, fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp))
        }
        Text(if (devices.isEmpty()) "No other device is connected." else "Tap a device to make it ring; tap again to stop.", color = Muted, fontSize = TextSize.Body)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (device in devices) Chip(if (device.ringing) "Stop ${device.name}" else device.name, selected = device.ringing, icon = Glyphs.Bell) {
                ask(JSONObject().put("ring", device.id).put("on", !device.ringing))
            }
        }
    }
}

/** One thing Presence does: a small square with its icon, name, a few words and its switch underneath. */
@Composable
private fun Tile(icon: ImageVector, title: String, detail: String, checked: Boolean, live: Boolean, extra: (@Composable () -> Unit)? = null, set: (Boolean) -> Unit) = Column(
    Modifier.size(172.dp).clip(RoundedCornerShape(Corner.Medium)).background(Raised).border(1.dp, if (checked && live) Soft else Line, RoundedCornerShape(Corner.Medium))
        .clickable { set(!checked) }.padding(14.dp).alpha(if (live) 1f else 0.5f),
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (checked) Text else Muted)
        Text(title, color = Text, fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp))
    }
    Text(detail, color = Muted, fontSize = TextSize.Small, lineHeight = 16.sp, modifier = Modifier.padding(top = 4.dp).weight(1f))
    extra?.invoke()
    Switch(checked = checked, onCheckedChange = set)
}

@Composable
private fun Step(icon: ImageVector, label: String, press: () -> Unit) = Box(
    Modifier.size(32.dp).clip(RoundedCornerShape(Corner.Small)).border(1.dp, Line, RoundedCornerShape(Corner.Small)).clickable(onClick = press),
    contentAlignment = Alignment.Center,
) { Icon(icon, label, Modifier.size(16.dp), tint = Text) }
