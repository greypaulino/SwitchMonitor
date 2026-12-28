package com.greypaulino.switchmonitor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.greypaulino.switchmonitor.ui.theme.*

/** A tablet held sideways: the devices stand in a column of their own, on the left of every tab. */
@Composable
internal fun isRail(): Boolean = LocalConfiguration.current.let { it.screenWidthDp >= 840 && it.screenHeightDp >= 500 && it.screenWidthDp > it.screenHeightDp }

/** One entry of the device column. [off]: this tab does nothing with it. */
internal class RailItem(val name: String, val detail: String, val icon: ImageVector, val selected: Boolean, val off: Boolean = false,
    val edge: Color? = null, val hold: (() -> Unit)? = null, val pick: () -> Unit)

@Composable
internal fun DeviceRail(dot: Color, status: String, items: List<RailItem>, settingsOpen: Boolean, openSettings: () -> Unit) {
    Row(Modifier.fillMaxHeight()) {
        Column(Modifier.width(232.dp).fillMaxHeight().padding(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.padding(start = 4.dp, bottom = 8.dp)) {
                Text("SwitchMonitor", fontSize = TextSize.Title, fontWeight = FontWeight.Bold, color = Text)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.padding(end = 6.dp).size(8.dp).clip(CircleShape).background(dot))
                    Text(status, fontSize = TextSize.Small, color = Muted)
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (item in items) Entry(item)
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(Corner.Small))
                    .background(if (settingsOpen) Text else Color.Transparent).clickable(onClick = openSettings).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Glyphs.Gear, null, Modifier.size(22.dp), tint = if (settingsOpen) Ink else Text)
                Text("Settings", fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold, color = if (settingsOpen) Ink else Text)
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(Line))
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Entry(item: RailItem) = SlowHold {
    // With two devices being linked, their edge says which is which and the fill stays dark.
    val on = item.selected && !item.off && item.edge == null
    Row(
        Modifier.fillMaxWidth().alpha(if (item.off) 0.45f else 1f).heightIn(min = 64.dp).clip(RoundedCornerShape(Corner.Medium))
            .background(if (on) Text else Card).border(if (item.edge != null) 2.dp else 1.dp, item.edge ?: if (on) Text else Line, RoundedCornerShape(Corner.Medium))
            .combinedClickable(enabled = !item.off, onLongClick = item.hold, onClick = item.pick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(item.icon, null, Modifier.size(24.dp), tint = if (on) Ink else Text)
        Column(Modifier.weight(1f)) {
            Text(item.name, fontSize = TextSize.Body, fontWeight = FontWeight.SemiBold, color = if (on) Ink else Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (item.off) "Not used here" else item.detail, fontSize = TextSize.Small, color = if (on) Ink else Muted, maxLines = 1)
        }
    }
}
