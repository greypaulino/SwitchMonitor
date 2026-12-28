package com.greypaulino.switchmonitor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.heightIn
import com.greypaulino.switchmonitor.ui.theme.Corner
import com.greypaulino.switchmonitor.ui.theme.TextSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.greypaulino.switchmonitor.ui.theme.Card
import com.greypaulino.switchmonitor.ui.theme.Line
import com.greypaulino.switchmonitor.ui.theme.Raised
import com.greypaulino.switchmonitor.ui.theme.Text
import kotlinx.coroutines.launch

/** A rounded card like the desktop app's. */
@Composable
fun Panel(modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(16.dp), content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Corner.Large))
            .background(Card)
            .border(1.dp, Line, RoundedCornerShape(Corner.Large))
            .padding(padding),
        content = content,
    )
}

@Composable
fun PanelTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontSize = TextSize.Title, fontWeight = FontWeight.SemiBold, color = Text)
}

/**
 * A row that scrolls sideways without a scroll bar: when more items wait on the right, the edge fades into the card
 * and a ">" button moves the row along. The fade and button go away at the end.
 */
@Composable
fun FadingRow(spacing: Dp, selected: Int = -1, content: LazyListScope.() -> Unit) {
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Keep the chosen item in sight (not under the fade) when it changes.
    LaunchedEffect(selected) {
        if (selected < 0) return@LaunchedEffect
        val info = state.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == selected }
        val fade = 90
        if (item == null || item.offset < 0 || item.offset + item.size > info.viewportEndOffset - fade) state.animateScrollToItem(selected)
    }
    Box(Modifier.fillMaxWidth()) {
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(spacing),
            contentPadding = PaddingValues(end = if (state.canScrollForward) 28.dp else 0.dp),
            modifier = Modifier.fillMaxWidth(),
            content = content,
        )
        if (state.canScrollForward) {
            Box(
                Modifier
                    .matchParentSize()
                    .padding(start = 0.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    Modifier
                        .width(44.dp)
                        .fillMaxHeight()
                        .background(Brush.horizontalGradient(listOf(Card.copy(alpha = 0f), Card.copy(alpha = 0.75f)))),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    IconButton(
                        onClick = { scope.launch { state.animateScrollBy(220f * 3) } },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(Glyphs.ChevronRight, "More", Modifier.size(16.dp), tint = Text.copy(alpha = 0.8f))
                    }
                }
            }
        }
    }
}

/** Loading placeholder: a grey shape the size of what will come, softly pulsing (nothing jumps when it arrives). */
@Composable
fun Bone(modifier: Modifier, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(6.dp)) {
    val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "bone")
    val alpha by pulse.animateFloat(
        initialValue = 0.35f, targetValue = 0.8f, label = "alpha",
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(850, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            androidx.compose.animation.core.RepeatMode.Reverse,
        ),
    )
    Box(modifier.graphicsLayer { this.alpha = alpha }.clip(shape).background(Raised))
}

/** A slider-sized placeholder (36 dp tall, the 6 dp bar centered), for a display whose brightness is not read yet. */
@Composable
fun SliderBone(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(36.dp), contentAlignment = Alignment.Center) {
        Bone(Modifier.fillMaxWidth().height(6.dp), RoundedCornerShape(3.dp))
    }
}

/** Held sideways: the tabs go to a column on the right and the panels sit side by side. */
@Composable
internal fun isWide(): Boolean = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }

/** A phone held sideways: little height, so everything is tighter. */
@Composable
internal fun isShort(): Boolean = androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp && it.screenHeightDp < 500 }

/** The top of every tab: its name, a line about it (with a status dot when it has one), something beside the name, and its buttons. */
@Composable
internal fun ScreenHeader(
    title: String, subtitle: String? = null, dot: androidx.compose.ui.graphics.Color? = null,
    modifier: Modifier = Modifier, beside: @Composable () -> Unit = {},
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
) {
    androidx.compose.foundation.layout.Row(
        modifier.fillMaxWidth().padding(start = 4.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, fontSize = if (isRail()) TextSize.Display else TextSize.Large, fontWeight = FontWeight.SemiBold, color = Text, maxLines = 1)
                beside()
            }
            if (subtitle != null) androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                if (dot != null) Box(Modifier.padding(end = 6.dp).size(8.dp).clip(CircleShape).background(dot))
                Text(subtitle, fontSize = TextSize.Body, color = com.greypaulino.switchmonitor.ui.theme.Muted)
            }
        }
        actions()
    }
}

/** The computers and devices to choose from: the same row, in the same place, on every tab. */
@Composable
internal fun DeviceBar(ui: com.greypaulino.switchmonitor.data.RemoteUi, items: List<com.greypaulino.switchmonitor.data.Found>, selected: String?, modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    androidx.compose.foundation.layout.Row(modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (pc in items) Chip(pc.name, selected = pc.deviceId == selected, icon = kindIcon(ui, pc.deviceId)) { onPick(pc.deviceId) }
    }
}
