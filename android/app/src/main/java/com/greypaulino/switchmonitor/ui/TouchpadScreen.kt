package com.greypaulino.switchmonitor.ui

import com.greypaulino.switchmonitor.ui.theme.Corner
import com.greypaulino.switchmonitor.ui.theme.TextSize
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greypaulino.switchmonitor.data.AirTune
import com.greypaulino.switchmonitor.data.Macro
import com.greypaulino.switchmonitor.data.MacroState
import com.greypaulino.switchmonitor.data.Remote
import com.greypaulino.switchmonitor.data.RemoteUi
import com.greypaulino.switchmonitor.ui.theme.Card
import com.greypaulino.switchmonitor.ui.theme.Ground
import com.greypaulino.switchmonitor.ui.theme.Line
import com.greypaulino.switchmonitor.ui.theme.Muted
import com.greypaulino.switchmonitor.ui.theme.Raised
import com.greypaulino.switchmonitor.ui.theme.Soft
import com.greypaulino.switchmonitor.ui.theme.Text
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The phone as the computer's mouse and keyboard: a touchpad (one finger moves, a tap clicks, two fingers scroll or, with a
 * tap, right-click), the three buttons, the system keyboard for text and a row of the keys a keyboard needs most.
 * The computer must allow it (SwitchMonitor > Settings > Devices > Phone as mouse and keyboard).
 */
@Composable
fun TouchpadScreen(ui: RemoteUi) {
    var keyboard by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var settings by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var tuning by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var repeating by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }   // the panel of the recorded movement
    val macro by Macro.state.collectAsState()
    var keys by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    var air by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }   // a finger resting on the pad stops the air mouse
    // While the touchpad is open the Wi-Fi radio stays awake (no power-save naps between messages) and the screen stays on.
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        val wifi = context.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        @Suppress("DEPRECATION")
        val mode = if (android.os.Build.VERSION.SDK_INT >= 29) android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY else android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
        val lock = try { wifi?.createWifiLock(mode, "SwitchMonitor:touchpad")?.apply { setReferenceCounted(false); acquire() } } catch (_: Exception) { null }
        val window = (context as? android.app.Activity)?.window
        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            try { if (lock?.isHeld == true) lock.release() } catch (_: Exception) { }
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    val short = isShort()
    val rail = isRail()
    val upright = !isWide()   // a phone or tablet held upright: the tools are a row under the pad
    val hasGyro = remember { (context.getSystemService(android.content.Context.SENSOR_SERVICE) as android.hardware.SensorManager).getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE) != null }
    // One button, three taps: free (a feather), holding on to things (a magnet), off.
    val tapAir = {
        when {
            !air -> { Remote.setAir(ui.air.copy(snap = false)); Remote.pairAir(); air = true }
            !ui.air.snap -> Remote.setAir(ui.air.copy(snap = true))
            else -> { air = false; Remote.snapOff() }
        }
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = if (rail) 24.dp else 16.dp, vertical = if (short) 8.dp else if (rail) 16.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (short) 8.dp else 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // A phone held sideways has no height to spare: the computers take the title's place.
            if (short && ui.liveGroup().size > 1) Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (pc in ui.liveGroup()) Chip(pc.name, selected = pc.deviceId == ui.target.ifEmpty { ui.gateway }, icon = kindIcon(ui, pc.deviceId)) { Remote.aim(pc.deviceId) }
            } else ScreenHeader("Mouse", "On " + (ui.liveGroup().firstOrNull { it.deviceId == ui.target.ifEmpty { ui.gateway } }?.name ?: "this computer"), modifier = Modifier.weight(1f))
            // On a tablet these are tools beside the pad, and upright a row under it: here only for a phone held sideways.
            if (!rail && !upright) {
            // Record mouse: opens its controls next to the computers. It shows that it is working while they are hidden.
            IconChip(Glyphs.MouseBody, "Record mouse", recordDot = true, selected = repeating, label = if (!repeating && macro.repeating && !macro.playing) countdown(macro) else if (!repeating && macro.recording) "REC" else null) { repeating = !repeating }
            Box(Modifier.size(8.dp))
            if (hasGyro) {
                Chip("Air", selected = air, icon = if (!air) null else if (ui.air.snap) Glyphs.Magnet else Glyphs.Feather) { tapAir() }
                Box(Modifier.size(8.dp))
            }
            // Options (three dots): speed, the phone's keyboard and the special keys.
            Box {
                androidx.compose.material3.IconButton(onClick = { options = true }) { androidx.compose.material3.Icon(Glyphs.More, "Options", tint = Text) }
                androidx.compose.material3.DropdownMenu(expanded = options, onDismissRequest = { options = false }, containerColor = Raised) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(if (settings) "Hide speed" else "Speed") }, onClick = { options = false; settings = !settings },
                        leadingIcon = { androidx.compose.material3.Icon(Glyphs.Mouse, null, Modifier.size(20.dp), tint = Text) },
                    )
                    if (hasGyro) androidx.compose.material3.DropdownMenuItem(
                        text = { Text(if (tuning) "Hide Air calibration" else "Air calibration") }, onClick = { options = false; tuning = !tuning; settings = false },
                        leadingIcon = { androidx.compose.material3.Icon(Glyphs.Mouse, null, Modifier.size(20.dp), tint = Text) },
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(if (keyboard) "Hide keyboard" else "Keyboard") }, onClick = { options = false; keyboard = !keyboard },
                        leadingIcon = { androidx.compose.material3.Icon(Glyphs.Remote, null, Modifier.size(20.dp), tint = Text) },
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(if (keys) "Hide special keys" else "Special keys") }, onClick = { options = false; keys = !keys },
                        leadingIcon = { androidx.compose.material3.Icon(Glyphs.Next, null, Modifier.size(20.dp), tint = Text) },
                    )
                }
            }
            }
        }
        if (settings) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(Corner.Medium)).background(Raised).border(1.dp, Line, RoundedCornerShape(Corner.Medium)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SpeedRow("Pointer speed", ui.pointerSpeed) { Remote.setPointerSpeed(it) }
                SpeedRow("Scroll speed", ui.scrollSpeed) { Remote.setScrollSpeed(it) }
                if ((rail || upright) && hasGyro) Chip(if (tuning) "Hide Air calibration" else "Air calibration", selected = tuning) { tuning = !tuning }
            }
        }
        if (tuning) AirPanel(ui.air)
        // Every computer of the group can be the one the mouse and keyboard act on.
        // Only the computers that answer right now.
        val live = ui.liveGroup()
        val computers: @Composable () -> Unit = {
            val aimed = ui.target.ifEmpty { ui.gateway }
            if (!rail && live.size > 1) for (pc in live) Chip(pc.name, selected = pc.deviceId == aimed, icon = kindIcon(ui, pc.deviceId)) { Remote.aim(pc.deviceId) }
        }
        // The computers on the left and, when asked for, the recorded mouse as one group on the right. A narrow screen puts it below.
        if (live.size > 1 && !short && !rail || repeating) androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wide = maxWidth >= 700.dp && !short
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!short) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { computers() }
                    if (repeating && wide) MacroControls(macro, live.firstOrNull { it.deviceId == ui.target.ifEmpty { ui.gateway } }?.name ?: "")
                }
                if (repeating && !wide) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { MacroControls(macro, live.firstOrNull { it.deviceId == ui.target.ifEmpty { ui.gateway } }?.name ?: "") }
            }
        }
        macro.naming?.let { NameDialog(it, macro.clips.getOrNull(it)?.name ?: "") }

        AirMouse(air, paused)
        // While a finger is on the pad it grows (the wheel shrinks to a thread and the sides give a little room); it goes back to
        // its width a moment after the finger leaves, so a quick tap does not make it flicker.
        var padDown by remember { mutableStateOf(false) }
        var using by remember { mutableStateOf(false) }
        LaunchedEffect(padDown) { if (padDown) using = true else { kotlinx.coroutines.delay(280); using = false } }
        val wheelWidth by androidx.compose.animation.core.animateDpAsState(if (using) 6.dp else 54.dp, androidx.compose.animation.core.tween(160), label = "wheel")
        val grow by androidx.compose.animation.core.animateDpAsState(if (using) 10.dp else 0.dp, androidx.compose.animation.core.tween(160), label = "grow")
        Row(
            Modifier.weight(1f).fillMaxWidth().layout { measurable, constraints ->
                val extra = grow.roundToPx()
                val wide = constraints.maxWidth + 2 * extra
                val placeable = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
                layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
            },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // One surface: the pad above and, along its bottom, the three buttons (left, middle, right) as plain zones, no text.
            Column(
                Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(Corner.Large)).background(Card).border(1.dp, Line, RoundedCornerShape(Corner.Large)),
            ) {
                Pad(Modifier.weight(1f).fillMaxWidth(), air, onUse = { padDown = it }) { paused = it }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
                Row(Modifier.fillMaxWidth().height(if (short) 52.dp else 84.dp)) {
                    MouseZone("l", Modifier.weight(1f))
                    Box(Modifier.width(1.dp).fillMaxSize().background(Line))
                    MouseZone("m", Modifier.weight(0.45f))
                    Box(Modifier.width(1.dp).fillMaxSize().background(Line))
                    MouseZone("r", Modifier.weight(1f))
                }
            }
            // The wheel, outside the pad on its right and as tall as the whole mouse.
            ScrollWheel(Modifier.width(wheelWidth).fillMaxHeight())
            if (rail) Column(Modifier.width(92.dp).fillMaxHeight().padding(start = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val tool = Modifier.weight(1f).fillMaxWidth()
                if (hasGyro) Tool(if (!air) Glyphs.Feather else if (ui.air.snap) Glyphs.Magnet else Glyphs.Feather, "Air", air, tool) { tapAir() }
                Tool(Glyphs.MouseBody, if (macro.recording) "REC" else if (macro.repeating && !macro.playing) countdown(macro) else "Record", repeating, tool) { repeating = !repeating }
                Tool(Glyphs.Keyboard, "Keyboard", keyboard, tool) { keyboard = !keyboard }
                Tool(Glyphs.Command, "Keys", keys, tool) { keys = !keys }
                Tool(Glyphs.Gauge, "Speed", settings, tool) { settings = !settings; if (!settings) tuning = false }
            }
        }

        if (upright && !rail) Row(Modifier.fillMaxWidth().height(60.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val tool = Modifier.weight(1f).fillMaxHeight()
            if (hasGyro) Tool(if (air && ui.air.snap) Glyphs.Magnet else Glyphs.Feather, "Air", air, tool) { tapAir() }
            Tool(Glyphs.MouseBody, if (macro.recording) "REC" else if (macro.repeating && !macro.playing) countdown(macro) else "Record", repeating, tool) { repeating = !repeating }
            Tool(Glyphs.Keyboard, "Keyboard", keyboard, tool) { keyboard = !keyboard }
            Tool(Glyphs.Command, "Keys", keys, tool) { keys = !keys }
            Tool(Glyphs.Gauge, "Speed", settings, tool) { settings = !settings; if (!settings) tuning = false }
        }
        if (keys) KeysRow()
        if (keyboard) TypeBox()
    }
}

/** One tool of the column beside the pad on a tablet. */
@Composable
private fun Tool(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, on: Boolean, modifier: Modifier, press: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(Corner.Medium)).background(if (on) Text else Card).clickable(onClickLabel = label) { press() },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        androidx.compose.material3.Icon(icon, null, Modifier.size(22.dp), tint = if (on) Ground else Text)
        Text(label, fontSize = TextSize.Small, color = if (on) Ground else Text, maxLines = 1)
    }
}

/** Set by "Center here": where the device points now is remembered as the middle of the monitor. */
private var recenter = false

/**
 * The air mouse points: the top edge of the device is the beam, and every pose has one place on the screen. Flat (level) is the
 * middle from top to bottom; the compass direction kept with "Center here" is the middle from side to side. How the device was
 * held when Air was turned on changes nothing: the computer's pairing circle shows where it points, to be brought to the pointer.
 */
@Composable
private fun AirMouse(active: Boolean, paused: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val turned = androidx.compose.ui.platform.LocalConfiguration.current   // a half turn of the screen is read again
    val resting by androidx.compose.runtime.rememberUpdatedState(paused)
    androidx.compose.runtime.DisposableEffect(active, turned) {
        val manager = context.getSystemService(android.content.Context.SENSOR_SERVICE) as android.hardware.SensorManager
        // With the compass, so a direction means the same every time.
        val sensor = manager.getDefaultSensor(android.hardware.Sensor.TYPE_ROTATION_VECTOR)
            ?: manager.getDefaultSensor(android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR)
        val prefs = context.getSharedPreferences("switchmonitor", android.content.Context.MODE_PRIVATE)
        // One middle for each computer: each monitor is in its own direction.
        val key = "aimHeading:" + Remote.ui.value.let { it.target.ifEmpty { it.gateway } }
        // The screen's top edge in the device's own axes (a tablet, or a turned screen, has it elsewhere).
        @Suppress("DEPRECATION") val rotation = (context as? android.app.Activity)?.windowManager?.defaultDisplay?.rotation ?: android.view.Surface.ROTATION_0
        val (topX, topY) = when (rotation) {
            android.view.Surface.ROTATION_90 -> -1f to 0f
            android.view.Surface.ROTATION_180 -> 0f to -1f
            android.view.Surface.ROTATION_270 -> 1f to 0f
            else -> 0f to 1f
        }
        var started = false
        var across = 0f        // degrees from the middle, smoothed
        var height = 0f
        var fresh = false      // the computer has to take the monitor the pointer is on
        val matrix = FloatArray(9)
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                android.hardware.SensorManager.getRotationMatrixFromVector(matrix, e.values)
                val east = matrix[0] * topX + matrix[1] * topY
                val north = matrix[3] * topX + matrix[4] * topY
                val above = matrix[6] * topX + matrix[7] * topY
                val heading = Math.toDegrees(kotlin.math.atan2(east, north).toDouble()).toFloat()
                val tilt = Math.toDegrees(kotlin.math.asin(above.coerceIn(-1f, 1f).toDouble())).toFloat()
                val tune = Remote.air
                var middle = prefs.getFloat(key, Float.NaN)
                // The first time ever, or "Center here": this direction is the middle from now on.
                val centred = recenter || middle.isNaN()
                if (centred) { recenter = false; middle = heading; prefs.edit().putFloat(key, heading).apply() }
                val starting = !started || centred
                if (!started) { started = true; fresh = true }
                val turn = ((heading - middle + 540f) % 360f) - 180f
                val lift = tilt
                val dx = turn - across
                val dy = lift - height
                val far = kotlin.math.sqrt(dx * dx + dy * dy)
                if (starting) { across = turn; height = lift }
                else if (far > tune.still) {
                    // Smoothed much when slow (a steady hand) and hardly when fast (no lag).
                    val follow = (1f - tune.smooth * (1f - (far / 4f).coerceAtMost(1f)) * 0.9f) * (far - tune.still) / far
                    across += dx * follow
                    height += dy * follow
                } else return
                if (resting) return
                // 25 degrees to a side and 15 up or down reach a border.
                val x = (across * tune.side / 25f * (if (tune.flipSide) -1f else 1f)).coerceIn(-1f, 1f)
                val y = (-height * tune.up / 15f * (if (tune.flipUp) -1f else 1f)).coerceIn(-1f, 1f)
                Remote.pointerAt(0.5f + x / 2f, 0.5f + y / 2f, fresh)
                fresh = false
            }
            override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}
        }
        if (active && sensor != null) manager.registerListener(listener, sensor, android.hardware.SensorManager.SENSOR_DELAY_GAME)
        onDispose {
            manager.unregisterListener(listener)
            if (active) Remote.snapOff()
        }
    }
}

/** The air mouse's calibration: where the middle is and how it feels. */
@Composable
private fun AirPanel(tune: AirTune) {
    Column(
        Modifier.fillMaxWidth().height(330.dp).clip(RoundedCornerShape(Corner.Medium)).background(Raised).border(1.dp, Line, RoundedCornerShape(Corner.Medium))
            .verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Center here") { recenter = true }
            Chip("Reset") { Remote.setAir(AirTune()) }
        }
        Text("Once: lay the device flat, pointing at the middle of the monitor, and tap Center here.", color = Muted, fontSize = TextSize.Body)
        SpeedRow("Side to side", tune.side, 0.5f..3f) { Remote.setAir(tune.copy(side = it)) }
        SpeedRow("Up and down", tune.up, 0.5f..3f) { Remote.setAir(tune.copy(up = it)) }
        SpeedRow("Smoothing", tune.smooth, 0f..1f) { Remote.setAir(tune.copy(smooth = it)) }
        SpeedRow("Ignore tremor", tune.still, 0f..1.5f) { Remote.setAir(tune.copy(still = it)) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Magnet colour", Modifier.weight(1f), color = Text, fontSize = TextSize.Body)
            for (hex in com.greypaulino.switchmonitor.data.SNAP_COLORS) Box(
                Modifier.size(30.dp).clip(CircleShape).background(Color(android.graphics.Color.parseColor(hex)))
                    .border(if (tune.color == hex) 3.dp else 1.dp, if (tune.color == hex) Text else Line, CircleShape)
                    .clickable(onClickLabel = "Colour $hex") { Remote.setAir(tune.copy(color = hex)) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Invert sides", selected = tune.flipSide) { Remote.setAir(tune.copy(flipSide = !tune.flipSide)) }
            Chip("Invert up/down", selected = tune.flipUp) { Remote.setAir(tune.copy(flipUp = !tune.flipUp)) }
        }
    }
}

/** The recorded mouse, one group: record and save, play every so often, the interval and the playlist. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MacroControls(macro: MacroState, computer: String) {
    var list by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Int?>(null) }
    var deleting by remember { mutableStateOf<Int?>(null) }
    renaming?.let { i -> macro.clips.getOrNull(i)?.let { RenameDialog(i, it.name) { renaming = null } } }
    deleting?.let { i -> macro.clips.getOrNull(i)?.let { clip ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = Raised,
            title = { Text("Delete this recording?", color = Text) },
            text = { Text("\"${clip.name}\" cannot be brought back.", color = Muted) },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { deleting = null; Macro.delete(i) }) { Text("Delete", color = RecordRed) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { deleting = null }) { Text("Cancel", color = Text) } },
        )
    } }
    Row(
        Modifier.clip(RoundedCornerShape(Corner.Medium)).background(Card).border(1.dp, Line, RoundedCornerShape(Corner.Medium)).horizontalScroll(rememberScrollState()).padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        // Messages grow to the left, so no button moves under the finger.
        val note = when {
            macro.waiting -> "Receiving the recording…"
            macro.recording && macro.fromComputer -> "Recording the computer's mouse"
            else -> macro.note
        }
        if (note.isNotEmpty()) Text(note, Modifier.padding(start = 6.dp), color = Soft, fontSize = TextSize.Body)
        Box {
            var sources by remember { mutableStateOf(false) }
            RecordButton(macro.recording) { if (macro.recording) Macro.stopRecording() else sources = true }
            androidx.compose.material3.DropdownMenu(sources, { sources = false }, containerColor = Raised) {
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text("This app's mouse", color = Text, fontSize = TextSize.Body) },
                    onClick = { sources = false; Macro.record() },
                )
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(if (computer.isEmpty()) "The computer's mouse" else "Mouse of $computer", color = Text, fontSize = TextSize.Body) },
                    onClick = { sources = false; Macro.record(fromComputer = true) },
                )
            }
        }
        // Playing, it is a pause button that blinks.
        val running = macro.repeating || macro.playing
        IconChip(if (running) Glyphs.Pause else Glyphs.PlayRecord, if (running) "Pause" else "Play Record", selected = running, blinking = running) { Macro.setRepeating(!running) }
        // The interval as one pill; while repeating it counts down to the next turn.
        Row(Modifier.clip(RoundedCornerShape(Corner.Small)).background(Raised).border(1.dp, Line, RoundedCornerShape(Corner.Small)), verticalAlignment = Alignment.CenterVertically) {
            PillArrow(Glyphs.ChevronLeft, "30 seconds less") { Macro.setEvery(macro.every - 30) }
            Text(if (macro.repeating && !macro.playing) countdown(macro) else interval(macro.every), Modifier.width(48.dp), color = Text, fontSize = TextSize.Body, textAlign = TextAlign.Center)
            PillArrow(Glyphs.ChevronRight, "30 seconds more") { Macro.setEvery(macro.every + 30) }
        }
        // The time varies a few seconds from one turn to the next.
        Chip("± s", selected = macro.jitter) { Macro.setJitter(!macro.jitter) }
        IconChip(Glyphs.Shuffle, if (macro.shuffle) "Random order on" else "Random order off", selected = macro.shuffle) { Macro.setShuffle(!macro.shuffle) }
        Box {
            val next = macro.clips.getOrNull(macro.next)
            IconChip(Glyphs.ChevronDown, "Playlist", label = next?.let { if (it.name.length > 14) it.name.take(13) + "…" else it.name } ?: "Empty") { list = macro.clips.isNotEmpty() }
            // Apart from the bar, with its round corners.
            androidx.compose.material3.DropdownMenu(
                expanded = list && macro.clips.isNotEmpty(), onDismissRequest = { list = false }, containerColor = Card,
                offset = androidx.compose.ui.unit.DpOffset(0.dp, 12.dp), shape = RoundedCornerShape(Corner.Medium),
                border = androidx.compose.foundation.BorderStroke(1.dp, Line),
            ) {
                macro.clips.forEachIndexed { i, clip ->
                    if (i > 0) Box(Modifier.padding(horizontal = 12.dp).width(330.dp).height(1.dp).background(Line))
                    // Its own row, not a menu item: those are too narrow. A tap picks it; holding it renames it.
                    Row(
                        Modifier.combinedClickable(
                            onClick = { if (clip.on) { list = false; Macro.select(i) } else Macro.include(i, true) },
                            onLongClickLabel = "Rename", onLongClick = { list = false; renaming = i },
                        ).padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Checked: it takes its turns. A tap takes it out or puts it back.
                        androidx.compose.material3.IconButton(onClick = { Macro.include(i, !clip.on) }) {
                            Box(Modifier.size(22.dp).border(1.dp, if (clip.on) Text else Muted, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
                                if (clip.on) androidx.compose.material3.Icon(Glyphs.Check, "In the playlist", Modifier.size(16.dp), tint = Text)
                            }
                        }
                        // The recording whose turn is next is the one in bold.
                        Text(
                            "${clip.name} · ${clip.seconds} s", Modifier.padding(horizontal = 8.dp).width(190.dp),
                            color = if (!clip.on) Muted else Text, fontSize = TextSize.Body, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            fontWeight = if (i == macro.next && clip.on) androidx.compose.ui.text.font.FontWeight.Bold else null,
                        )
                        RoundAction(Glyphs.PlayRecord, "Play now", Text) { list = false; Macro.play(i) }
                        RoundAction(Glyphs.Close, "Delete", Muted) { list = false; deleting = i }
                    }
                }
            }
        }
    }
}

/** A button of a row of the playlist: its icon inside a circle. */
@Composable
private fun RoundAction(icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, tint: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    androidx.compose.material3.IconButton(onClick = onClick) {
        Box(Modifier.size(34.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Raised).border(1.dp, Line, androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(icon, name, Modifier.size(17.dp), tint = tint)
        }
    }
}

/** Another name for a saved recording. */
@Composable
private fun RenameDialog(index: Int, current: String, close: () -> Unit) {
    var name by remember(index) { mutableStateOf(current) }
    val save = { Macro.rename(index, name); close() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = close,
        containerColor = Raised,
        title = { Text("Rename recording", color = Text) },
        text = {
            androidx.compose.material3.OutlinedTextField(
                value = name, onValueChange = { name = it.take(30) }, singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(focusedTextColor = Text, unfocusedTextColor = Text, focusedBorderColor = Text, unfocusedBorderColor = Line, cursorColor = Text),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
            )
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = save) { Text("Save", color = Text) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = close) { Text("Cancel", color = Muted) } },
    )
}

/** The same button starts and saves a recording: while it records it is red and blinks. */
@Composable
private fun RecordButton(recording: Boolean, onClick: () -> Unit) {
    val blink by androidx.compose.animation.core.rememberInfiniteTransition(label = "record").animateFloat(
        1f, 0.3f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(600), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "blink",
    )
    val red = RecordRed
    Box(
        Modifier.graphicsLayer { alpha = if (recording) blink else 1f }
            .clip(RoundedCornerShape(Corner.Small)).background(if (recording) red else Raised).border(1.dp, if (recording) red else Line, RoundedCornerShape(Corner.Small))
            .clickable { onClick() }.padding(horizontal = 11.dp, vertical = 10.dp),
    ) {
        androidx.compose.material3.Icon(Glyphs.Record, if (recording) "Stop and save" else "Record", Modifier.size(20.dp), tint = if (recording) androidx.compose.ui.graphics.Color.White else Text)
    }
}

/** An arrow inside the interval pill. */
@Composable
private fun PillArrow(icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, onClick: () -> Unit) {
    Box(Modifier.clickable(onClickLabel = name) { onClick() }.padding(horizontal = 9.dp, vertical = 10.dp)) {
        androidx.compose.material3.Icon(icon, name, Modifier.size(20.dp), tint = Text)
    }
}

/** Asks what to call a recording just made; closing it keeps the name it has. */
@Composable
private fun NameDialog(index: Int, current: String) {
    var name by remember(index) { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(index) { focus.requestFocus() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { Macro.rename(index, name) },
        containerColor = Raised,
        title = { Text("Name this recording", color = Text) },
        text = {
            androidx.compose.material3.OutlinedTextField(
                value = name, onValueChange = { name = it.take(30) }, singleLine = true,
                placeholder = { Text(current, color = Muted) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(focusedTextColor = Text, unfocusedTextColor = Text, focusedBorderColor = Text, unfocusedBorderColor = Line, cursorColor = Text),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { Macro.rename(index, name) }),
            )
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { Macro.rename(index, name) }) { Text("Save", color = Text) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { Macro.delete(index) }) { Text("Discard", color = Muted) } },
    )
}

/** 30 s, 1m, 1m30… */
private fun interval(seconds: Int): String = when {
    seconds < 60 -> "${seconds}s"
    seconds % 60 == 0 -> "${seconds / 60}m"
    else -> "${seconds / 60}m${seconds % 60}"
}

private val RecordRed = androidx.compose.ui.graphics.Color(0xFFE5484D)

/** The time left to the next turn, as minutes:seconds, renewed every second. */
@Composable
private fun countdown(macro: MacroState): String {
    val left by androidx.compose.runtime.produceState(0L, macro.nextAt) {
        while (true) {
            value = ((macro.nextAt - android.os.SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0)
            kotlinx.coroutines.delay(250)
        }
    }
    return "%d:%02d".format(left / 60, left % 60)
}

/** A chip that is an icon, with a short text only where it says something the icon cannot. */
@Composable
private fun IconChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, selected: Boolean = false, label: String? = null,
    recordDot: Boolean = false, blinking: Boolean = false, onClick: () -> Unit,
) {
    val blink by androidx.compose.animation.core.rememberInfiniteTransition(label = "chip").animateFloat(
        1f, 0.35f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(600), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "blink",
    )
    Row(
        Modifier.graphicsLayer { alpha = if (blinking) blink else 1f }.clip(RoundedCornerShape(Corner.Small)).background(if (selected) Text else Raised).border(1.dp, if (selected) Text else Line, RoundedCornerShape(Corner.Small))
            .clickable(onClickLabel = name) { onClick() }.padding(horizontal = 11.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (selected) Ground else Text
        Box(Modifier.size(20.dp)) {
            androidx.compose.material3.Icon(icon, name, Modifier.fillMaxSize(), tint = tint)
            // The record sign on top of the mouse.
            if (recordDot) androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val at = androidx.compose.ui.geometry.Offset(size.width * 0.72f, size.height * 0.72f)
                drawCircle(if (selected) Text else Raised, size.width * 0.34f, at)
                drawCircle(RecordRed, size.width * 0.28f, at, style = androidx.compose.ui.graphics.drawscope.Stroke(size.width * 0.08f))
                drawCircle(RecordRed, size.width * 0.14f, at)
            }
        }
        if (label != null) Text(label, Modifier.padding(start = 6.dp), color = if (selected) Ground else Text, fontSize = TextSize.Body)
    }
}

@Composable
private fun SpeedRow(label: String, value: Float, range: ClosedFloatingPointRange<Float> = 0.4f..3f, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = Text, fontSize = TextSize.Body)
        Text("%.1f".format(value), color = Muted, fontSize = TextSize.Body)
    }
    androidx.compose.material3.Slider(
        value = value, onValueChange = onChange, valueRange = range,
        colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = Text, activeTrackColor = Text, inactiveTrackColor = Line),
    )
}

@Composable
internal fun Chip(label: String, selected: Boolean = false, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(Corner.Small)).background(if (selected) Text else Raised).border(1.dp, if (selected) Text else Line, RoundedCornerShape(Corner.Small))
            .clickable { onClick() }.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) androidx.compose.material3.Icon(icon, null, Modifier.padding(end = 8.dp).size(18.dp), tint = if (selected) Ground else Muted)
        Text(label, color = if (selected) Ground else Text, fontSize = TextSize.Body)
    }
}

/** The computer's kind next to its name: a laptop (it has a battery) or a desktop PC. */
internal fun kindIcon(ui: RemoteUi, deviceId: String) = if (deviceId in ui.devices) Glyphs.Phone else if (ui.available[deviceId] == true) Glyphs.Laptop else Glyphs.Monitor

/**
 * A mouse wheel outside the pad, as tall as it: drag a finger along it and the page scrolls (the ridges move with the finger).
 */
@Composable
private fun ScrollWheel(modifier: Modifier) {
    var phase by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    Box(
        modifier
            .clip(RoundedCornerShape(Corner.Large)).background(Card).border(1.dp, Line, RoundedCornerShape(Corner.Large))
            .pointerInput(Unit) {
                var carry = 0f
                detectVerticalDragGestures(onDragStart = { carry = 0f }) { change, dy ->
                    change.consume()
                    phase += dy
                    carry += dy
                    val step = 14f / Remote.scrollSpeed
                    val notches = (carry / step).toInt()
                    if (notches != 0) { carry -= notches * step; Remote.wheel(notches * 120) }
                }
            },
    ) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val gap = 18.dp.toPx()
            val inset = minOf(12.dp.toPx(), size.width * 0.25f)
            var y = ((phase % gap) + gap) % gap - gap
            while (y < size.height) {
                // Fainter toward both ends, like the wheel turning away from you.
                val middle = 1f - (kotlin.math.abs(y - size.height / 2f) / (size.height / 2f)).coerceIn(0f, 1f)
                drawLine(Soft.copy(alpha = 0.25f + 0.65f * middle), androidx.compose.ui.geometry.Offset(inset, y), androidx.compose.ui.geometry.Offset(size.width - inset, y),
                    2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                y += gap
            }
        }
    }
}

/** The mouse as a panel to lay beside a computer's picture: the pad with its three buttons, the wheel, and keys when asked for. */
@Composable
internal fun MousePanel(modifier: Modifier, padHeight: androidx.compose.ui.unit.Dp, lead: @Composable () -> Unit, hide: () -> Unit) {
    var keys by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    Column(modifier.background(androidx.compose.ui.graphics.Color(0xFF161616)).padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { lead() }
            Chip("Keys", selected = keys) { keys = !keys }
            Chip("Keyboard", selected = typing) { typing = !typing }
            Chip("Hide", onClick = hide)
        }
        Row(Modifier.height(padHeight).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(Corner.Large)).background(Card).border(1.dp, Line, RoundedCornerShape(Corner.Large))) {
                Pad(Modifier.weight(1f).fillMaxWidth(), air = false, onUse = {}) { }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
                Row(Modifier.fillMaxWidth().height(38.dp)) {
                    MouseZone("l", Modifier.weight(1f))
                    Box(Modifier.width(1.dp).fillMaxSize().background(Line))
                    MouseZone("m", Modifier.weight(0.45f))
                    Box(Modifier.width(1.dp).fillMaxSize().background(Line))
                    MouseZone("r", Modifier.weight(1f))
                }
            }
            ScrollWheel(Modifier.width(40.dp).fillMaxHeight())
        }
        if (keys) KeysRow()
        if (typing) TypeBox()
    }
}

/** The touchpad itself. */
@Composable
private fun Pad(modifier: Modifier, air: Boolean, onUse: (Boolean) -> Unit, onHold: (Boolean) -> Unit) {
    val haptic = LocalHapticFeedback.current
    Box(
        modifier
            .pointerInput(air) {
                var lastTapAt = 0L
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    onUse(true)
                    if (air) onHold(true)
                    // A tap and, at once, a touch that stays and moves: drag with the left button held (a quick second tap is a double click).
                    val dragging = !air && System.currentTimeMillis() - lastTapAt < 280
                    if (dragging) Remote.button("l", true)
                    var moved = 0f
                    var fingers = 1
                    var carryX = 0f
                    var carryY = 0f
                    var scrollCarry = 0f
                    var sideCarry = 0f
                    var pinchCarry = 0f
                    var ctrlHeld = false
                    var mode = 0                       // two fingers: 0 undecided, 1 scroll, 2 side scroll, 3 pinch (zoom)
                    var accScroll = 0f
                    var accSide = 0f
                    var accPinch = 0f
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val down = event.changes.filter { it.pressed }
                        if (down.size > fingers) fingers = down.size
                        if (down.isEmpty()) break
                        if (down.size >= 2) {
                            val avgY = down.map { it.positionChange().y }.average().toFloat()
                            val avgX = down.map { it.positionChange().x }.average().toFloat()
                            val a = down[0]
                            val b = down[1]
                            val now = (a.position - b.position).getDistance()
                            val before = ((a.position - a.positionChange()) - (b.position - b.positionChange())).getDistance()
                            val spread = now - before
                            moved += abs(avgY) + abs(avgX) + abs(spread)
                            if (mode == 0) {
                                accScroll += abs(avgY); accSide += abs(avgX); accPinch += abs(spread)
                                if (accScroll + accSide + accPinch > 22f) mode = when {
                                    accPinch > accScroll * 1.3f && accPinch > accSide * 1.3f -> 3
                                    accSide > accScroll * 1.5f -> 2
                                    else -> 1
                                }
                            }
                            when (mode) {
                                1 -> {
                                    scrollCarry += avgY
                                    val step = 14f / Remote.scrollSpeed
                                    val notches = (scrollCarry / step).toInt()
                                    if (notches != 0) { scrollCarry -= notches * step; Remote.wheel(notches * 120) }
                                }
                                2 -> {
                                    sideCarry += avgX
                                    val step = 14f / Remote.scrollSpeed
                                    val notches = (sideCarry / step).toInt()
                                    if (notches != 0) { sideCarry -= notches * step; Remote.hwheel(notches * 120) }
                                }
                                3 -> {
                                    // Pinch: Ctrl and the wheel, which zooms in most programs.
                                    if (!ctrlHeld) { Remote.key(0x11, false); ctrlHeld = true }
                                    pinchCarry += spread
                                    val notches = (pinchCarry / 36f).toInt()
                                    if (notches != 0) { pinchCarry -= notches * 36f; Remote.wheel(notches * 120) }
                                }
                            }
                        } else {
                            val change = down[0]
                            val delta = change.positionChange()
                            moved += abs(delta.x) + abs(delta.y)
                            // Air mouse: the phone's turning moves the pointer; the finger here only taps, or rests to stop it.
                            if (air) { event.changes.forEach { it.consume() }; continue }
                            // A touchpad speeds up with the finger, smoothly: the gain follows the speed in px per millisecond.
                            val elapsed = (change.uptimeMillis - change.previousUptimeMillis).coerceAtLeast(1L)
                            val pace = kotlin.math.sqrt(delta.x * delta.x + delta.y * delta.y) / elapsed
                            val gain = (1.25f + 0.55f * pace).coerceAtMost(3.6f) * Remote.pointerSpeed
                            carryX += delta.x * gain
                            carryY += delta.y * gain
                            val dx = carryX.roundToInt()
                            val dy = carryY.roundToInt()
                            if (dx != 0 || dy != 0) {
                                carryX -= dx; carryY -= dy
                                Remote.pointer(dx, dy)
                            }
                        }
                        event.changes.forEach { it.consume() }
                    }
                    onHold(false)
                    onUse(false)
                    if (ctrlHeld) Remote.key(0x11, true)
                    if (dragging) {
                        Remote.button("l", false)
                        lastTapAt = 0L
                    } else if (moved < 24f) {
                        // A short touch that hardly moved is a click: one finger left, two fingers right, three fingers middle.
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        Remote.click(if (fingers >= 3) "m" else if (fingers == 2) "r" else "l")
                        lastTapAt = if (fingers == 1 && !air) System.currentTimeMillis() else 0L
                    } else lastTapAt = 0L
                }
            },
        contentAlignment = Alignment.Center,
    ) { }
}

/** A mouse button as a zone of the pad: it lights while it is pressed. */
@Composable
private fun MouseZone(button: String, modifier: Modifier) {
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier.fillMaxSize().background(if (pressed) Raised else androidx.compose.ui.graphics.Color.Transparent)
            .pointerInput(button) {
                detectTapGestures(onPress = {
                    pressed = true
                    Remote.button(button, true)
                    tryAwaitRelease()
                    pressed = false
                    Remote.button(button, false)
                })
            },
    )
}

/** Keys a keyboard needs that the phone's keyboard lacks (Windows virtual-key codes). */
@Composable
private fun KeysRow() {
    val keys = listOf(
        "Esc" to 0x1B, "Tab" to 0x09, "⌫" to 0x08, "Del" to 0x2E, "↵" to 0x0D,
        "←" to 0x25, "↑" to 0x26, "↓" to 0x28, "→" to 0x27, "Win" to 0x5B,
    )
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, code) in keys)
            Box(
                Modifier.width(54.dp).height(44.dp).clip(RoundedCornerShape(Corner.Small)).background(Raised).border(1.dp, Line, RoundedCornerShape(Corner.Small))
                    .pointerInput(code) {
                        detectTapGestures(onPress = {
                            Remote.key(code, false)
                            tryAwaitRelease()
                            Remote.key(code, true)
                        })
                    },
                contentAlignment = Alignment.Center,
            ) { Text(label, color = Text, fontSize = TextSize.Body) }
    }
}

/** What is typed here goes to the computer at once; the box stays empty. */
@Composable
private fun TypeBox() {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var value by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { focus.requestFocus(); keyboard?.show() }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(Corner.Small)).background(Raised).border(1.dp, Line, RoundedCornerShape(Corner.Small)).padding(14.dp)) {
        BasicTextField(
            value = value,
            onValueChange = { new ->
                if (new.isNotEmpty()) Remote.text(new)
                value = ""
            },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { event ->
                if (event.key == Key.Backspace) {
                    if (event.type == KeyEventType.KeyDown) { Remote.key(0x08, false); Remote.key(0x08, true) }
                    true
                } else false
            },
            textStyle = androidx.compose.ui.text.TextStyle(color = Text, fontSize = TextSize.Title),
            cursorBrush = SolidColor(Text),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { Remote.key(0x0D, false); Remote.key(0x0D, true) }),
            decorationBox = { inner ->
                if (value.isEmpty()) Text("Type here: it goes to the computer", color = Soft, fontSize = TextSize.Body)
                inner()
            },
        )
    }
}
