package com.greypaulino.switchmonitor.ui

import com.greypaulino.switchmonitor.ui.theme.Corner
import com.greypaulino.switchmonitor.ui.theme.TextSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greypaulino.switchmonitor.data.Display
import com.greypaulino.switchmonitor.data.InputPort
import com.greypaulino.switchmonitor.data.PcState
import com.greypaulino.switchmonitor.data.Profile
import com.greypaulino.switchmonitor.data.Remote
import com.greypaulino.switchmonitor.data.RemoteUi
import com.greypaulino.switchmonitor.ui.theme.Card
import com.greypaulino.switchmonitor.ui.theme.Green
import com.greypaulino.switchmonitor.ui.theme.Ground
import com.greypaulino.switchmonitor.ui.theme.Ink
import com.greypaulino.switchmonitor.ui.theme.Line
import com.greypaulino.switchmonitor.ui.theme.Muted
import com.greypaulino.switchmonitor.ui.theme.Raised
import com.greypaulino.switchmonitor.ui.theme.Soft
import com.greypaulino.switchmonitor.ui.theme.Text
import com.greypaulino.switchmonitor.ui.theme.Track
import com.greypaulino.switchmonitor.ui.theme.Warn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The control screen. While (re)connecting it is already shown: with the last state the computer sent (dimmed) or, the
 * very first time, with placeholders the size of the panels, so nothing jumps when the computer answers.
 */
@Composable
fun ControlScreen(ui: RemoteUi, state: PcState?, live: Boolean = true) {
    val dim by androidx.compose.animation.core.animateFloatAsState(if (live) 1f else 0.55f, label = "dim")
    // The app is the whole group's, not one computer's: its name is "My devices", and the mouse has its own tab.
    val title = if (ui.groupMode) "SwitchMonitor" else state?.computer?.ifBlank { null } ?: ui.computer ?: ui.host ?: "Computer"
    // Picking a computer shows only what is its own; left alone for a while, the whole group comes back.
    var picked by remember { mutableStateOf<String?>(null) }
    val touched = remember { LongArray(1) }
    val filter = picked?.takeIf { ui.groupMode && (it in ui.available || it in ui.devices) }
    // A phone or tablet (or only those are there): its brightness, without what belongs to a computer.
    val onlyDevices = ui.available.isEmpty() && ui.devices.isNotEmpty()
    val deviceView = onlyDevices || filter in ui.devices
    val focused = focusedDisplay.value
    LaunchedEffect(picked, focused) {
        touched[0] = android.os.SystemClock.elapsedRealtime()
        while (picked != null || focusedDisplay.value != null) {
            delay(200)
            val idle = android.os.SystemClock.elapsedRealtime() - touched[0]
            if (idle > FILTER_IDLE) picked = null
            if (idle > FOCUS_IDLE) focusedDisplay.value = null
        }
    }
    // Filtered: what that computer sees. The picture modes wait for a display of its own, or one touched here.
    // The main-display button belongs to one computer: in the view of all of them it says nothing, so it is not there.
    val everyone = ui.groupMode && ui.available.size + ui.devices.size > 1
    val shownState = if (state == null) null else if (filter == null) {
        if (!everyone) state else state.copy(displays = state.displays.map { it.copy(main = false, canBeMain = false) })
    } else {
        val selected = state.displays.firstOrNull { it.selected }
        val modesFit = selected != null && (selected.owner == filter || selected.id == tappedRow.value)
        // That computer's own displays on top, the other computers' below.
        state.copy(displays = state.displays.filter { filter in it.seenBy }.sortedBy { it.owner != filter }.map { d ->
            // Another computer's display: this one cannot make it its main display.
            if (d.owner == filter || d.key.startsWith("phone:")) d else d.copy(remoteOf = ui.group.firstOrNull { it.deviceId == d.owner }?.name ?: "another computer", main = false, canBeMain = false)
        }, modes = state.modes.takeIf { modesFit })
    }
    // A monitor of a computer is being shown: it has the whole screen to itself.
    if (com.greypaulino.switchmonitor.data.ExternalMonitor.state.collectAsState().value.viewing) { MonitorView(); return }
    val wide = isWide()
    val rail = isRail()
    val content: @Composable (Modifier) -> Unit = { area ->
        Box(area) {
            if (controlTab == 0) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        // A tap on nothing in particular (no button or slider takes it) goes back to every computer.
                        .pointerInput(Unit) { detectTapGestures { picked = null; focusedDisplay.value = null } }
                        .padding(horizontal = if (rail) 24.dp else 16.dp, vertical = if (rail) 16.dp else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (rail) {
                        val screens = state?.displays?.count { it.on && (filter == null || filter in it.seenBy) } ?: 0
                        val of = if (filter == null) "All devices" else ui.liveGroup().firstOrNull { it.deviceId == filter }?.name ?: ""
                        ScreenHeader("Controls", "$of · " + if (screens == 1) "1 screen" else "$screens screens")
                    } else Header(title, ui)
                    if (!rail && ui.groupMode && (ui.available.isNotEmpty() || ui.devices.isNotEmpty())) DeviceFilter(ui, filter) { id ->
                        picked = if (picked == id) null else id
                        focusedDisplay.value = null
                        tappedRow.value = null
                    }
                    if (state == null) SkeletonPanels()
                    else Column(Modifier.graphicsLayer { alpha = dim }, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        val all = shownState ?: state
                        val state = if (all.displays.none { it.id == focused }) all else all.copy(displays = all.displays.filter { it.id == focused })
                        val sliders: @Composable () -> Unit = {
                            BrightnessPanel(state)
                            // Brightness alone, apart from the mouse and the screen.
                            SwitchCard("Others set this brightness", "Your group can change this device's brightness.", ui.screen) { com.greypaulino.switchmonitor.data.Remote.setScreenShare(it) }
                            // Volume follows the selected display, like the picture modes do. While (re)connecting: a placeholder the
                            // same height so nothing below moves.
                            if (!deviceView) { if (state.volume != null) VolumePanel(state.volume, state.volumeFor) else if (!live) VolumeBone() }
                        }
                        val choices: @Composable () -> Unit = {
                            if (!deviceView) ProfilesPanel(state)
                            for (display in state.displays.filter { it.on && it.inputs.isNotEmpty() && (filter == null || it.owner == filter) }) InputsPanel(display)
                        }
                        // Sideways: what slides on the left, what is picked on the right.
                        if (wide) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) { sliders() }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) { choices() }
                        } else {
                            sliders()
                            choices()
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            } else if (controlTab == 1) {
                TouchpadScreen(ui)
            } else if (controlTab == 2) {
                RemoteScreen(ui)
            } else if (controlTab == 3) {
                ScreenTab(ui)
            } else {
                PresenceScreen(ui)
            }
            ui.message?.let { Toast(it, Modifier.align(Alignment.BottomCenter)) }
        }
    }
    SettingsHost(ui, title, if (ui.groupMode) null else ui.host, inline = rail)
    val root = Modifier.fillMaxSize().background(Ground).safeDrawingPadding().pointerInput(Unit) {
        awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); touched[0] = android.os.SystemClock.elapsedRealtime() } }
    }
    // Remote and Presence belong to a computer: with only devices they are not there, and they never act on a device.
    val shownTabs = if (onlyDevices) listOf(0, 1, 3) else tabs.indices.toList()
    if (controlTab !in shownTabs) controlTab = 0
    LaunchedEffect(controlTab, ui.target) { if ((controlTab == 2 || controlTab == 4) && ui.target in ui.devices) com.greypaulino.switchmonitor.data.Remote.aim("") }
    if (wide) Row(root) {
        if (rail) {
            val (dot, status) = linkStatus(ui.phase, ui)
            DeviceRail(dot, status, railItems(ui, state, filter) { id ->
                picked = if (picked == id) null else id
                focusedDisplay.value = null
                tappedRow.value = null
            }, settingsOpen) { settingsOpen = true }
        }
        if (rail && settingsOpen) Box(Modifier.weight(1f).fillMaxHeight()) {
            SettingsPane(ui, if (ui.groupMode) null else ui.host)
        } else content(Modifier.weight(1f).fillMaxHeight())
        SideBar(shownTabs)
    } else Column(root) {
        content(Modifier.weight(1f).fillMaxWidth())
        TabBar(shownTabs)
    }
}

/** 0 = the controls, 1 = the mouse and keyboard, 2 = Remote, 3 = Screen (this phone's screen on a computer), 4 = Monitor (a computer's monitor here). Kept outside the screen so it survives a reconnection. */
private var controlTab by mutableIntStateOf(0)

/** Opens the Screen tab with [device] picked as where to show this phone (a computer asked for it). */
internal fun showShareScreen(device: String) {
    pickShareTarget(device)
    controlTab = 3
}

private val tabs get() = listOf("Controls" to Glyphs.Sun, "Mouse" to Glyphs.Mouse, "Remote" to Glyphs.Remote, "Screen" to Glyphs.Display, "Presence" to Glyphs.Eye)

@Composable
private fun TabButton(index: Int, modifier: Modifier) {
    val tab = tabs[index]
    val on = controlTab == index && !(settingsOpen && isRail())
    Column(
        modifier.clip(RoundedCornerShape(Corner.Small)).background(if (on) Raised else Color.Transparent).clickable { controlTab = index; settingsOpen = false },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(tab.second, null, Modifier.size(22.dp), tint = if (on) Text else Muted)
        Text(tab.first, Modifier.padding(top = 2.dp), fontSize = TextSize.Small, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, color = if (on) Text else Muted)
    }
}

@Composable
private fun TabBar(shown: List<Int>) {
    Row(
        Modifier.fillMaxWidth().background(Ground).border(1.dp, Line).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (i in shown) TabButton(i, Modifier.weight(1f).height(56.dp))
    }
}

/** The tabs sideways: a column on the right, under the thumb. */
@Composable
private fun SideBar(shown: List<Int>) {
    val short = isShort()
    Row(Modifier.fillMaxHeight().background(Ground)) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(Line))
        Column(
            Modifier.width(if (short) 76.dp else 96.dp).fillMaxHeight().padding(horizontal = 8.dp, vertical = if (short) 4.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(if (short) 2.dp else 8.dp, Alignment.CenterVertically),
        ) {
            // A phone held sideways: the tabs share the height there is.
            for (i in shown) TabButton(i, if (short) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().height(72.dp))
        }
    }
}

/** Settings is open: a page of its own on a tablet, a full-screen dialog elsewhere. */
private var settingsOpen by mutableStateOf(false)

/** What the Settings page asks of the screen that holds it (file and permission pickers, the dialogs). */
private class SettingsActions(val sendFiles: () -> Unit, val addWidget: () -> Unit, val leave: () -> Unit)
private var settingsActions: SettingsActions? = null

@Composable
private fun SettingsPane(ui: RemoteUi, host: String?) {
    val actions = settingsActions ?: return
    SettingsContent(ui, host, close = { settingsOpen = false }, actions.sendFiles, actions.addWidget, actions.leave, page = true)
}

/** How the connection is, in a dot and a few words. */
private fun linkStatus(phase: com.greypaulino.switchmonitor.data.Phase, ui: RemoteUi): Pair<Color, String> = if (ui.groupMode) {
    // The group's own line: how many of its computers and devices are answering, not the state of one connection.
    val parts = listOfNotNull(
        ui.available.size.takeIf { it > 0 }?.let { if (it == 1) "1 computer" else "$it computers" },
        ui.devices.size.takeIf { it > 0 }?.let { if (it == 1) "1 device" else "$it devices" })
    if (parts.isNotEmpty()) Green to parts.joinToString(" · ") else Warn to "Nothing connected"
} else when (phase) {
    com.greypaulino.switchmonitor.data.Phase.Connected -> Green to "Connected over Wi-Fi"
    com.greypaulino.switchmonitor.data.Phase.Offline -> Warn to "Can't reach it"
    else -> Muted to "Connecting…"
}

/** The device column of a tablet: what picking one means depends on the tab. */
@Composable
private fun railItems(ui: RemoteUi, state: PcState?, filter: String?, onFilter: (String) -> Unit): List<RailItem> {
    val tab = controlTab
    val live = ui.liveGroup()
    val aimed = ui.target.ifEmpty { ui.gateway }
    val sharing by com.greypaulino.switchmonitor.data.MirrorService.active.collectAsState()
    fun screens(id: String) = state?.displays?.count { it.owner == id && !it.key.startsWith("phone:") } ?: 0
    fun pick(action: () -> Unit) = { settingsOpen = false; action() }
    val items = live.map { pc ->
        val device = pc.deviceId in ui.devices
        val count = screens(pc.deviceId)
        RailItem(
            pc.name, if (device) "Connected" else if (count == 1) "1 screen" else if (count > 1) "$count screens" else "Connected", kindIcon(ui, pc.deviceId),
            edge = if (tab == 3 && !settingsOpen) shareEdge(pc.deviceId) else null,
            hold = if (tab == 3) pick { if (!sharing) holdShare(pc.deviceId) } else null,
            selected = !settingsOpen && when (tab) {
                0 -> pc.deviceId == filter
                3 -> shareSelected(pc.deviceId)
                else -> pc.deviceId == aimed
            },
            off = (tab == 2 || tab == 4) && device,
            pick = pick {
                when (tab) {
                    0 -> onFilter(pc.deviceId)
                    3 -> if (!sharing) tapShare(pc.deviceId)
                    else -> Remote.aim(pc.deviceId)
                }
            },
        )
    }
    // A single computer without a group has no list of its own: it stands alone in the column.
    val all = items.ifEmpty { listOf(RailItem(ui.computer ?: "Computer", "Connected", Glyphs.Monitor, selected = !settingsOpen) {}) }
    return if (tab != 3 || live.isEmpty()) all
    else all + RailItem("This device", "This one", Glyphs.Phone, selected = !settingsOpen && (shareSelected(SELF) || sharing), edge = if (settingsOpen) null else shareEdge(SELF), pick = pick { if (!sharing) tapShare(SELF) })
}

@Composable
private fun Header(computer: String, ui: RemoteUi) {
    val (dot, status) = linkStatus(ui.phase, ui)
    ScreenHeader(computer, if (ui.groupMode && dot == Green) "$status connected" else status, dot) {
        IconButton(onClick = { settingsOpen = true }) { Icon(Glyphs.Gear, "Settings", tint = Text) }
    }
}

/** The pickers and dialogs behind Settings, kept while the app is on screen so a picker's answer always arrives. */
@Composable
private fun SettingsHost(ui: RemoteUi, computer: String, host: String?, inline: Boolean) {
    var pickWidget by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    // Files for the computer this phone is controlling.
    var sendDevice by remember { mutableStateOf("") }
    var chooseDevice by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    if (confirmLeave) LeaveGroupDialog(onDismiss = { confirmLeave = false })
    val pickFiles = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) com.greypaulino.switchmonitor.data.Transfers.sendFiles(context, uris, sendDevice)
    }
    val aimed = ui.target.ifEmpty { ui.gateway }
    val aimedName = ui.group.firstOrNull { it.deviceId == aimed }?.name ?: computer
    if (chooseDevice) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { chooseDevice = false },
            containerColor = Raised,
            title = { Text("Send files to…", color = Text) },
            text = {
                Column {
                    for (pc in ui.group) Row(
                        Modifier.fillMaxWidth().clickable { chooseDevice = false; sendDevice = pc.deviceId; pickFiles.launch(arrayOf("*/*")) }.padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Glyphs.Monitor, null, Modifier.size(20.dp), tint = Text)
                        Text(pc.name, Modifier.padding(start = 12.dp), color = Text, fontSize = TextSize.Title)
                    }
                    if (ui.group.size > 1) Row(
                        Modifier.fillMaxWidth().clickable { chooseDevice = false; sendDevice = "*"; pickFiles.launch(arrayOf("*/*")) }.padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Glyphs.Link, null, Modifier.size(20.dp), tint = Text)
                        Text("All computers", Modifier.padding(start = 12.dp), color = Text, fontSize = TextSize.Title)
                    }
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { chooseDevice = false }) { Text("Cancel", color = Soft) } },
        )
    }
    if (pickWidget) {
        val kinds = com.greypaulino.switchmonitor.surfaces.Widgets.Kind.entries
        val names = mapOf(
            com.greypaulino.switchmonitor.surfaces.Widgets.Kind.Large to "Brightness and profiles (4×2)",
            com.greypaulino.switchmonitor.surfaces.Widgets.Kind.Small to "Brightness with − and + (2×2)",
            com.greypaulino.switchmonitor.surfaces.Widgets.Kind.Profiles to "Profiles (2×2)",
        )
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pickWidget = false },
            containerColor = Raised,
            title = { Text("Add a widget", color = Text) },
            text = {
                // Each widget drawn for real (same views the home screen gets); tap one to add it.
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    for (k in kinds) {
                        val square = k == com.greypaulino.switchmonitor.surfaces.Widgets.Kind.Small ||
                            k == com.greypaulino.switchmonitor.surfaces.Widgets.Kind.Profiles
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(Corner.Small))
                                .clickable { pickWidget = false; com.greypaulino.switchmonitor.surfaces.Widgets.pin(context, k) }
                                .padding(6.dp),
                        ) {
                            Text(names[k] ?: k.name, Modifier.padding(bottom = 8.dp), color = Soft, fontSize = TextSize.Body)
                            Box(
                                if (square) Modifier.size(150.dp)
                                else Modifier.fillMaxWidth().height(170.dp),
                            ) {
                                androidx.compose.ui.viewinterop.AndroidView(
                                    factory = { ctx ->
                                        android.widget.FrameLayout(ctx).also { frame ->
                                            frame.addView(com.greypaulino.switchmonitor.surfaces.Widgets.build(ctx, k).apply(ctx, frame))
                                        }
                                    },
                                    modifier = Modifier.matchParentSize(),
                                )
                                // Covers the widget so a tap adds it instead of pressing its buttons.
                                Box(Modifier.matchParentSize().clickable { pickWidget = false; com.greypaulino.switchmonitor.surfaces.Widgets.pin(context, k) })
                            }
                        }
                    }
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { pickWidget = false }) { Text("Cancel", color = Soft) } },
        )
    }
    // With several computers in the group, the person picks which one (or all); with one, it goes there.
    val actions = SettingsActions(
        sendFiles = { if (!inline) settingsOpen = false; if (ui.group.size > 1) chooseDevice = true else { sendDevice = ""; pickFiles.launch(arrayOf("*/*")) } },
        addWidget = { if (!inline) settingsOpen = false; pickWidget = true },
        leave = { if (!inline) settingsOpen = false; confirmLeave = true },
    )
    settingsActions = actions
    if (settingsOpen && !inline) SettingsScreen(ui, host, { settingsOpen = false }, actions.sendFiles, actions.addWidget, actions.leave)
}

// ---- Brightness ----

@Composable
private fun BrightnessPanel(state: PcState) {
    Panel(padding = androidx.compose.foundation.layout.PaddingValues(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Sun, null, Modifier.size(20.dp), tint = Text)
            PanelTitle("Brightness", Modifier.weight(1f).padding(start = 10.dp))
            if (state.canLink) LinkButton(state.linked)
        }
        val shown = state.displays.filter { it.on }
        if (shown.isEmpty()) Text("No display can be controlled right now.", Modifier.padding(8.dp), color = Muted, fontSize = TextSize.Body)
        // Linking works within a computer: its displays share one slider, the other computers' displays keep their own.
        val together = if (state.linkOwner.isEmpty()) shown else shown.filter { it.owner == state.linkOwner }
        if (state.linked && together.size > 1) {
            // A shared slider of another computer's displays goes below the ones that are not another's.
            val others = shown.filter { it !in together }
            val above = if (together.all { it.remoteOf != null }) others.filter { it.remoteOf == null } else emptyList()
            for (display in above) key(display.owner, display.key) { DisplayRow(display) }
            LinkedBox(together)
            for (display in others.filter { it !in above }) key(display.owner, display.key) { DisplayRow(display) }
        } else for (display in shown) key(display.owner, display.key) { Folding(display.arrival != null && !display.away, display.leaving) { DisplayRow(display) } }
    }
}

@Composable
internal fun LinkButton(linked: Boolean) {
    // Icon only (filled when the displays move together).
    Box(
        Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(if (linked) Text else Raised)
            .border(1.dp, if (linked) Text else Line, CircleShape)
            .clickable(onClickLabel = if (linked) "Unlink brightness" else "Link brightness") { Remote.link(!linked) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Glyphs.Link, if (linked) "Linked" else "Not linked", Modifier.size(18.dp), tint = if (linked) Ink else Text)
    }
}

private const val FILTER_IDLE = 12_000L
/** A display picked in the list lets go sooner than a computer picked above. */
private const val FOCUS_IDLE = 5_000L

/** A display tapped in Brightness: only what is its own is shown. Tapping it again, or leaving it alone, brings all back. */
private val focusedDisplay = mutableStateOf<String?>(null)

private fun tapDisplay(id: String) {
    focusedDisplay.value = if (focusedDisplay.value == id) null else id
    tappedRow.value = id
    Remote.select(id)
}

/** The display last touched: while filtering by computer, only that one (or the computer's own) brings its picture modes. */
private val tappedRow = mutableStateOf<String?>(null)

/** The computers of the group under the app's name: picking one shows only what is its own. */
@Composable
private fun DeviceFilter(ui: RemoteUi, chosen: String?, onPick: (String) -> Unit) = DeviceBar(ui, ui.liveGroup(), chosen, Modifier.fillMaxWidth(), onPick)

/** A row of a computer that arrives makes its room smoothly; one that leaves folds it away; any other is simply there. */
@Composable
private fun Folding(arriving: Boolean, leaving: Boolean, row: @Composable () -> Unit) {
    val shown = remember { MutableTransitionState(!arriving) }
    shown.targetState = !leaving
    AnimatedVisibility(
        shown, enter = expandVertically(tween(520)) + fadeIn(tween(520, delayMillis = 120)),
        exit = fadeOut(tween(280)) + shrinkVertically(tween(360, delayMillis = 60)),
    ) { row() }
}

/** One display with its own slider (not linked). */
@Composable
private fun DisplayRow(display: Display) {
    val level = remember(display.id) { mutableFloatStateOf((display.brightness ?: 0).toFloat()) }
    val strength by animateFloatAsState(if (display.away) 0.45f else 1f, tween(450), label = "away")
    Column(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = strength }
            .clip(RoundedCornerShape(Corner.Medium))
            .background(if (display.selected) Raised else Color.Transparent)
            .clickable(enabled = !display.away) { tapDisplay(display.id) }
            .padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
    ) {
        DisplayLine(display, lit = display.selected, value = if (display.ready) "${level.floatValue.roundToInt()}%" else "…")
        if (display.ready) BrightnessSlider(display, level)
        else SliderBone()
    }
}

/** Linked, like the desktop panel: every display's name (green) in one box and a single slider they all follow. */
@Composable
private fun LinkedBox(displays: List<Display>) {
    val lead = displays.firstOrNull { it.ready && !it.away } ?: displays.first()
    val level = remember(lead.id) { mutableFloatStateOf((lead.brightness ?: 0).toFloat()) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Corner.Medium))
            .background(Raised)
            .padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        displays.forEachIndexed { i, d ->
            key(d.owner, d.key) {
                Folding(d.arrival != null && !d.away, d.leaving) {
                    val strength by animateFloatAsState(if (d.away) 0.45f else 1f, tween(450), label = "away")
                    Box(Modifier.graphicsLayer { alpha = strength }.clickable(enabled = !d.away) { tapDisplay(d.id) }) {
                        DisplayLine(d, lit = !d.away, value = if (i == 0) (if (lead.ready) "${level.floatValue.roundToInt()}%" else "…") else "")
                    }
                }
            }
        }
        if (lead.ready) BrightnessSlider(lead, level) else SliderBone()
    }
}

/** The first connection ever (nothing kept yet): the panels drawn as placeholders. */
@Composable
private fun SkeletonPanels() {
    Panel(padding = androidx.compose.foundation.layout.PaddingValues(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Sun, null, Modifier.size(20.dp), tint = Text)
            PanelTitle("Brightness", Modifier.weight(1f).padding(start = 10.dp))
            Bone(Modifier.size(38.dp), CircleShape)
        }
        repeat(2) {
            Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Bone(Modifier.size(8.dp), CircleShape)
                    Bone(Modifier.padding(start = 10.dp).size(18.dp))
                    Bone(Modifier.padding(start = 10.dp).width(if (it == 0) 170.dp else 130.dp).height(14.dp))
                    Spacer(Modifier.weight(1f))
                    Bone(Modifier.width(36.dp).height(14.dp))
                }
                SliderBone()
            }
        }
    }
    Panel {
        PanelTitle("Profiles", Modifier.padding(bottom = 12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(5) {
                Column(Modifier.width(56.dp).padding(vertical = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Bone(Modifier.size(46.dp).padding(4.dp), CircleShape)
                    Bone(Modifier.padding(top = 7.dp).width(36.dp).height(11.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DisplayLine(display: Display, lit: Boolean, value: String) {
    val haptics = LocalHapticFeedback.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (lit) Green else Color(0xFF5A5A5A)))
        Icon(if (display.key == "screen" || display.key.startsWith("phone:")) Glyphs.Phone else if (display.isLaptop) Glyphs.Laptop else Glyphs.Monitor, null, Modifier.padding(start = 10.dp).size(18.dp), tint = Muted)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Crossfade(display.arrival, animationSpec = tween(700), label = "name") { arrival ->
                Text(arrival ?: display.name, fontSize = TextSize.Body, fontWeight = FontWeight.Medium, color = if (arrival != null && !display.away) Green else Text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            display.remoteOf?.let { Text("Remote · $it", fontSize = TextSize.Small, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (display.main || display.canBeMain) {
            val on = display.main
            Box(
                Modifier
                    .height(30.dp)
                    .widthIn(min = 34.dp)
                    .clip(RoundedCornerShape(Corner.Medium))
                    .background(if (on) Text else Color.Transparent)
                    .border(1.dp, if (on) Text else Color(0x33FFFFFF), RoundedCornerShape(Corner.Medium))
                    .combinedClickable(
                        onClick = { if (!on) Remote.main(display.id) },
                        onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); Remote.preferred(display.id) },
                        onClickLabel = "Make main display", onLongClickLabel = "Preferred main display",
                    )
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (display.preferred) "M ★" else "M", fontSize = TextSize.Small, fontWeight = FontWeight.Bold, color = if (on) Ink else Muted)
            }
        }
        Text(value, Modifier.width(48.dp), textAlign = TextAlign.End, fontSize = TextSize.Body, color = Soft)
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun BrightnessSlider(display: Display, level: androidx.compose.runtime.MutableFloatState) {
    val scope = rememberCoroutineScope()
    // While a finger is on the slider the computer's echoes don't move it; it follows them again shortly after release.
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(display.brightness, dragging) { if (!dragging) display.brightness?.let { level.floatValue = it.toFloat() } }
    Slider(
        value = level.floatValue,
        onValueChange = {
            dragging = true
            level.floatValue = it
            Remote.brightness(display.id, it.roundToInt())
        },
        onValueChangeFinished = { scope.launch { delay(600); dragging = false } },
        valueRange = 0f..100f,
        // The desktop panel's slider: a thin white fill on a grey track and a small round white thumb.
        thumb = { Box(Modifier.size(16.dp).shadow(2.dp, CircleShape).background(Text, CircleShape)) },
        track = { slider ->
            val fraction = (slider.value / 100f).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Track)) {
                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Text))
            }
        },
        modifier = Modifier.fillMaxWidth().height(36.dp),
    )
}

// ---- Windows volume (folded away until opened) ----

@Composable
private fun VolumeBone() {
    Panel(padding = androidx.compose.foundation.layout.PaddingValues(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Bone(Modifier.size(20.dp))
            Bone(Modifier.padding(start = 10.dp).width(70.dp).height(16.dp))
            Spacer(Modifier.weight(1f))
            Bone(Modifier.width(36.dp).height(14.dp))
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun VolumePanel(volume: com.greypaulino.switchmonitor.data.Volume, forDisplay: String? = null) {
    val level = remember { mutableFloatStateOf(volume.percent.toFloat()) }
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(volume.percent, dragging) { if (!dragging) level.floatValue = volume.percent.toFloat() }
    Panel(padding = androidx.compose.foundation.layout.PaddingValues(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (volume.muted) Glyphs.SpeakerOff else Glyphs.Speaker, null, Modifier.size(20.dp), tint = Text)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                PanelTitle("Volume")
                if (forDisplay != null) Text(forDisplay, fontSize = TextSize.Small, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(if (volume.muted) "Muted" else "${level.floatValue.roundToInt()}%", Modifier.padding(end = 8.dp), fontSize = TextSize.Body, color = Soft)
        }
        androidx.compose.animation.AnimatedVisibility(true) {
            Row(Modifier.fillMaxWidth().padding(start = 2.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(if (volume.muted) Text else Raised)
                        .border(1.dp, if (volume.muted) Text else Line, CircleShape)
                        .clickable(onClickLabel = if (volume.muted) "Turn the sound on" else "Mute") { Remote.mute(!volume.muted) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (volume.muted) Glyphs.SpeakerOff else Glyphs.Speaker, if (volume.muted) "Muted" else "Sound on",
                        Modifier.size(18.dp), tint = if (volume.muted) Ink else Text)
                }
                Slider(
                    value = level.floatValue,
                    onValueChange = {
                        dragging = true
                        level.floatValue = it
                        Remote.volume(it.roundToInt())
                    },
                    onValueChangeFinished = { scope.launch { delay(600); dragging = false } },
                    valueRange = 0f..100f,
                    thumb = { Box(Modifier.size(16.dp).shadow(2.dp, CircleShape).background(Text, CircleShape)) },
                    track = { slider ->
                        val fraction = (slider.value / 100f).coerceIn(0f, 1f)
                        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Track)) {
                            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(if (volume.muted) Muted else Text))
                        }
                    },
                    modifier = Modifier.weight(1f).padding(start = 12.dp).height(36.dp),
                )
            }
        }
    }
}

// ---- Profiles and picture modes ----

@Composable
private fun ProfilesPanel(state: PcState) {
    if (state.profiles.isEmpty() && state.modes == null) return
    Panel {
        PanelTitle("Profiles", Modifier.padding(bottom = 12.dp))
        FadingRow(spacing = 6.dp, selected = state.profiles.indexOfFirst { it.active }) {
            items(state.profiles, key = { it.name }) { ProfileBadge(it) }
        }
        state.modes?.let { modes ->
            HorizontalDivider(Modifier.padding(top = 16.dp, bottom = 14.dp), color = Color(0x1AFFFFFF))
            Text("Picture mode · ${modes.display}", Modifier.padding(bottom = 10.dp), fontSize = TextSize.Body, color = Muted)
            FadingRow(spacing = 8.dp, selected = modes.options.indexOfFirst { it.value == modes.current }) {
                items(modes.options, key = { it.value }) { option ->
                    val on = option.value == modes.current
                    Box(
                        Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(Corner.Large))
                            .background(if (on) Text else Raised)
                            .border(1.dp, if (on) Text else Line, RoundedCornerShape(Corner.Large))
                            .clickable(enabled = !on) { Remote.mode(option.value) }
                            .padding(start = 12.dp, end = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Glyphs.pictureMode(option.label), null, Modifier.size(16.dp), tint = if (on) Ink else Soft)
                            Text(option.label, Modifier.padding(start = 6.dp), fontSize = TextSize.Body, color = if (on) Ink else Text,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ProfileBadge(profile: Profile) {
    Column(
        Modifier
            .width(56.dp)
            .clip(RoundedCornerShape(Corner.Small))
            .clickable { Remote.profile(profile.name) }
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(46.dp)
                .then(if (profile.active) Modifier.border(2.dp, Text, CircleShape) else Modifier)
                .padding(4.dp)
                .clip(CircleShape)
                .background(Color(profile.color)),
            contentAlignment = Alignment.Center,
        ) {
            val glyph = Glyphs.profile(profile.icon, profile.custom)
            if (glyph != null) Icon(glyph, null, Modifier.size(18.dp), tint = Ink)
            else Text(profile.name.take(1).uppercase(), fontSize = TextSize.Title, fontWeight = FontWeight.Bold, color = Ink)
        }
        Text(profile.name, Modifier.padding(top = 5.dp), fontSize = TextSize.Small, color = Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // Changed by hand since it was applied: it stays chosen, marked "custom" (the computer offers to save it).
        if (profile.modified) Text("custom", fontSize = TextSize.Small, color = Muted, maxLines = 1)
    }
}

// ---- Inputs ----

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InputsPanel(display: Display) {
    val haptics = LocalHapticFeedback.current
    var armed by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(armed) { if (armed != null) { delay(3000); armed = null } }
    Panel {
        PanelTitle("Input · ${display.name}", Modifier.padding(bottom = 12.dp))
        for (row in display.inputs.chunked(3)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (port in row) InputTile(port, armed == port.code, Modifier.weight(1f),
                    onTap = {
                        if (!port.current) {
                            if (armed == port.code) { armed = null; Remote.input(display.id, port.code) } else armed = port.code
                        }
                    },
                    onHold = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); Remote.cycle(display.id, port.code, !port.inCycle) })
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Text("Tap twice to switch · hold to add or skip it in Next input", fontSize = TextSize.Small, color = Muted)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InputTile(port: InputPort, armed: Boolean, modifier: Modifier, onTap: () -> Unit, onHold: () -> Unit) {
    val back = when { port.current -> Text; armed -> Warn; else -> Raised }
    val fore = if (port.current || armed) Ink else Text
    Box(
        modifier
            .heightIn(min = 96.dp)
            .clip(RoundedCornerShape(Corner.Medium))
            .background(back)
            .border(1.dp, if (port.current || armed) back else Line, RoundedCornerShape(Corner.Medium))
            .combinedClickable(onClick = onTap, onLongClick = onHold),
    ) {
        // Next input: a green badge when * stops at this input, a hollow one when it skips it (hold the tile to change).
        Box(
            Modifier
                .padding(7.dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(if (port.inCycle) Green else Color.Transparent)
                .border(1.5.dp, if (port.inCycle) Green else fore.copy(alpha = 0.35f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Glyphs.Next, if (port.inCycle) "In Next input" else "Skipped by Next input", Modifier.size(12.dp),
                tint = if (port.inCycle) Ink else fore.copy(alpha = 0.45f))
        }
        Column(
            Modifier.matchParentSize().padding(start = 6.dp, end = 6.dp, top = 14.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(Glyphs.Port, null, Modifier.size(24.dp), tint = fore)
            Text(port.label, Modifier.padding(top = 4.dp), fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold, color = fore,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (port.current || armed) Text(if (port.current) "In use" else "Tap again", fontSize = TextSize.Small, color = fore.copy(alpha = 0.8f))
        }
    }
}

@Composable
fun Toast(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .safeDrawingPadding()
            .padding(16.dp)
            .clip(RoundedCornerShape(Corner.Small))
            .background(Card)
            .border(1.dp, Warn.copy(alpha = 0.5f), RoundedCornerShape(Corner.Small))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(text, color = Warn, fontSize = TextSize.Body)
    }
}
