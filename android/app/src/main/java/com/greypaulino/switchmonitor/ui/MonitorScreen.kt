package com.greypaulino.switchmonitor.ui

import kotlinx.coroutines.delay
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.greypaulino.switchmonitor.data.ExternalMonitor
import com.greypaulino.switchmonitor.data.Remote
import com.greypaulino.switchmonitor.data.RemoteUi
import com.greypaulino.switchmonitor.ui.theme.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import org.json.JSONObject
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.imePadding

/** Touches on the picture of another device become touches there: a tap, a long press, a swipe. */
private fun Modifier.touches(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val first = awaitFirstDown()
        val began = first.uptimeMillis
        var last = first.position
        var until = began
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
            last = change.position
            until = change.uptimeMillis
            if (!change.pressed) break
        }
        // The picture is fitted in the middle: places are counted on it, not on the whole screen.
        val picture = ExternalMonitor.state.value.picture ?: return@awaitEachGesture
        val scale = minOf(size.width.toFloat() / picture.width, size.height.toFloat() / picture.height)
        val origin = Offset((size.width - picture.width * scale) / 2f, (size.height - picture.height * scale) / 2f)
        fun on(at: Offset) = Offset((at.x - origin.x) / (picture.width * scale), (at.y - origin.y) / (picture.height * scale))
        val from = on(first.position)
        val to = on(last)
        if (from.x !in 0f..1f || from.y !in 0f..1f) return@awaitEachGesture
        val message = JSONObject().put("x", from.x.toDouble()).put("y", from.y.toDouble())
        if ((last - first.position).getDistance() < viewConfiguration.touchSlop) message.put("op", if (until - began > 500) "hold" else "tap")
        else message.put("op", "swipe").put("x2", to.x.coerceIn(0f, 1f).toDouble()).put("y2", to.y.coerceIn(0f, 1f).toDouble()).put("ms", until - began)
        ExternalMonitor.touch(message)
    }
}

/** The monitor itself, over the whole screen: pinch to zoom, drag to move, double tap to zoom in and back; Back or the cross leaves it. */
@Composable
fun MonitorView() {
    val monitor by ExternalMonitor.state.collectAsState()
    val view = LocalView.current
    val context = LocalContext.current
    BackHandler { ExternalMonitor.stop() }
    DisposableEffect(Unit) {
        val window = (context as? android.app.Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            bars?.show(WindowInsetsCompat.Type.systemBars())
            view.keepScreenOn = false
        }
    }
    var zoom by remember { mutableFloatStateOf(1f) }
    var shift by remember { mutableStateOf(Offset.Zero) }
    var named by remember { mutableStateOf(true) }   // which monitor this is, for a moment
    LaunchedEffect(monitor.showing) { named = true; delay(3000); named = false }
    // Zooms keeping what is under the fingers where it is, never past the edges of the picture.
    fun move(at: Offset, pan: Offset, by: Float, size: IntSize) {
        val next = (zoom * by).coerceIn(1f, 6f)
        val from = at - Offset(size.width / 2f, size.height / 2f)
        val moved = from - (from - shift) * (next / zoom) + pan
        val x = size.width * (next - 1) / 2f
        val y = size.height * (next - 1) / 2f
        shift = Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y))
        zoom = next
    }
    val pictured: @Composable (Modifier) -> Unit = { place -> Box(
        place.background(Color.Black).clipToBounds()
            .then(if (monitor.device && monitor.control) Modifier.touches() else Modifier
                .pointerInput(Unit) { detectTransformGestures { at, pan, by, _ -> move(at, pan, by, size) } }
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { at -> if (zoom > 1f) { zoom = 1f; shift = Offset.Zero } else move(at, Offset.Zero, 2.5f, size) }) }),
        contentAlignment = Alignment.Center,
    ) {
        val picture = monitor.picture
        if (picture == null) Text("Waiting for the picture…", color = Color.White, fontSize = TextSize.Body)
        else Image(remember(monitor.frame, picture) { picture.asImageBitmap() }, monitor.showing, Modifier.fillMaxSize().graphicsLayer {
            scaleX = zoom; scaleY = zoom; translationX = shift.x; translationY = shift.y
        }, contentScale = ContentScale.Fit)
        if (monitor.device && monitor.control) Row(Modifier.align(Alignment.BottomCenter).padding(10.dp).clip(RoundedCornerShape(Corner.Large)).background(Color(0x99000000))) {
            for ((label, key) in listOf("Back" to "back", "Home" to "home", "Recents" to "recents"))
                Text(label, Modifier.clickable { ExternalMonitor.touch(JSONObject().put("op", "key").put("key", key)) }.padding(horizontal = 16.dp, vertical = 9.dp), color = Color.White, fontSize = TextSize.Body)
        }
        // Asked to control it, and it only shows: said here, or the touches seem to be lost.
        if (monitor.device && monitor.wanted && !monitor.control && picture != null) Text(
            "It can't be touched: on that device, turn on SwitchMonitor in Android's Accessibility settings.",
            Modifier.align(Alignment.BottomCenter).padding(10.dp).clip(RoundedCornerShape(Corner.Small)).background(Color(0xCC000000)).padding(horizontal = 12.dp, vertical = 8.dp), color = Color.White, fontSize = TextSize.Body)
        if (named) Text(monitor.showing, Modifier.align(Alignment.TopCenter).padding(12.dp).clip(RoundedCornerShape(Corner.Small)).background(Color(0xCC000000)).padding(horizontal = 12.dp, vertical = 6.dp), color = Color.White, fontSize = TextSize.Body)
        Text("✕", Modifier.align(Alignment.TopEnd).padding(10.dp).clip(RoundedCornerShape(Corner.Large)).background(Color(0x99000000))
            .clickable(onClickLabel = "Leave") { ExternalMonitor.stop() }.padding(horizontal = 13.dp, vertical = 8.dp), color = Color.White, fontSize = TextSize.Body)
    } }
    // A computer: its picture, under it the way to its other display, and when it is being controlled the mouse under that.
    val mouse = !monitor.device && monitor.control
    var hidden by remember { mutableStateOf(false) }
    val other = monitor.screens.takeIf { !monitor.device && it.size > 1 }
        ?.let { it[(it.indexOfFirst { screen -> screen.id == monitor.screenId } + 1) % it.size] }
    val goTo: @Composable () -> Unit = { if (other != null) Chip("Go to " + other.name, icon = Glyphs.Monitor) { ExternalMonitor.next() } }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).imePadding()) {
        // The picture reaches both sides when it can: the pad takes what is left under it, never less than a thumb needs nor more than a fifth.
        val shape = monitor.picture?.let { it.height.toFloat() / it.width } ?: (9f / 16f)
        val pad = (maxHeight - maxWidth * shape - 70.dp).coerceIn(90.dp, maxOf(90.dp, maxHeight * 0.2f))
        Column(Modifier.fillMaxSize()) {
            pictured(Modifier.weight(1f).fillMaxWidth())
            if (mouse && !hidden) MousePanel(Modifier.fillMaxWidth(), pad, goTo) { hidden = true }
            else if (other != null || mouse) Row(Modifier.fillMaxWidth().background(Color(0xFF161616)).padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                goTo()
                if (mouse) Chip("Mouse", icon = Glyphs.Mouse) { hidden = false }
            }
        }
    }
}
