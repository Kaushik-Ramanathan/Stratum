package com.stratum.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.stratum.navigation.Routes
import com.stratum.ui.theme.*

enum class NavTab(val route: String, val label: String, val icon: ImageVector) {
    HOME(Routes.HOME, "Home", Icons.Outlined.Home),
    LOGS(Routes.CORRECTION_HISTORY, "Corrections", Icons.AutoMirrored.Outlined.FactCheck),
    CHAT(Routes.CHAT, "Chat", Icons.Outlined.ChatBubbleOutline),
    SYNC(Routes.SYNC, "Sync", Icons.Outlined.Wifi)
}

@Composable
fun StratumBottomNav(
    current: NavTab, pending: Int, alert: Boolean, staged: Int, onSelect: (NavTab) -> Unit, onInspect: () -> Unit
) {
    val touches = remember { MutableInteractionSource() }
    val position = animateFloatAsState(current.ordinal.toFloat(), tween(Motion.Shift), label = "Selected tab")
    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.weight(1f).height(64.dp).clip(CircleShape)
            .background(Brush.verticalGradient(listOf(Panel, Workspace)))
            .border(1.dp, Line, CircleShape).selectableGroup().padding(horizontal = 6.dp)
            .drawBehind {
                val offset = (position.value + .5f) * size.width / NavTab.entries.size
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - offset else offset
                val center = Offset(x, size.height / 2)
                drawCircle(Selection, 23.dp.toPx(), center)
                drawCircle(Signal.copy(alpha = .42f), 23.dp.toPx(), center, style = Stroke(1.dp.toPx()))
            },
            verticalAlignment = Alignment.CenterVertically) {
            NavTab.entries.forEach { tab ->
                val selected = tab == current
                val tint by animateColorAsState(if (selected) Action else Steel, tween(Motion.Quick), label = tab.label)
                val count = when (tab) {
                    NavTab.LOGS -> staged
                    NavTab.CHAT -> if (alert) 1 else 0
                    NavTab.SYNC -> pending
                    else -> 0
                }
                Box(Modifier.weight(1f).height(56.dp).clip(CircleShape)
                    .selectable(selected, role = Role.Tab) { if (!selected) onSelect(tab) },
                    contentAlignment = Alignment.Center) {
                    BadgedBox(badge = {
                        if (count > 0) Badge(containerColor = if (tab == NavTab.CHAT) Danger else Signal,
                            contentColor = Workspace) { Text(if (count > 99) "99+" else count.toString()) }
                    }) { Icon(tab.icon, tab.label, Modifier.size(24.dp), tint = tint) }
                }
            }
        }
        Box(Modifier.size(62.dp).pressScale(touches).clip(CircleShape)
            .background(Brush.linearGradient(listOf(Action, Signal)))
            .clickable(interactionSource = touches, indication = LocalIndication.current,
                role = Role.Button, onClick = onInspect), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.PhotoCamera, "Open camera", Modifier.size(26.dp), tint = Workspace)
        }
    }
}
