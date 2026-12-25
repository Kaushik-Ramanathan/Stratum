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
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.stratum.navigation.Routes
import com.stratum.ui.theme.*

enum class NavTab(val route: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    HOME(Routes.HOME, "Home", Icons.Outlined.Home, Icons.Filled.Home),
    LOGS(Routes.CORRECTION_HISTORY, "Corrections", Icons.Outlined.Tune, Icons.Filled.Tune),
    CAMERA(Routes.CAMERA, "Inspect", Icons.Outlined.PhotoCamera, Icons.Filled.PhotoCamera),
    SYNC(Routes.SYNC, "Sync", Icons.Outlined.Sync, Icons.Filled.Sync),
    CHAT(Routes.CHAT, "Team chat", Icons.Outlined.People, Icons.Filled.People)
}

@Composable
fun StratumBottomNav(
    current: NavTab, pending: Int, alert: Boolean, staged: Int, onSelect: (NavTab) -> Unit
) {
    val position = animateFloatAsState(current.ordinal.toFloat(), tween(290), label = "Selected tab")
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 28.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = 428.dp).fillMaxWidth().height(66.dp).clip(CircleShape)
            .background(Dock).border(1.dp, Line, CircleShape)
            .selectableGroup().padding(horizontal = 4.dp)
            .drawBehind {
                val step = size.width / NavTab.entries.size
                val offset = (position.value + .5f) * step
                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - offset else offset
                drawCircle(Action, minOf(29.dp.toPx(), step / 2), Offset(x, size.height / 2))
            }, verticalAlignment = Alignment.CenterVertically) {
            NavTab.entries.forEach { tab ->
                val selected = tab == current
                val tint by animateColorAsState(if (selected) Workspace else Steel, tween(Motion.Quick), label = tab.label)
                val count = when (tab) {
                    NavTab.LOGS -> staged
                    NavTab.CHAT -> if (alert) 1 else 0
                    NavTab.SYNC -> pending
                    else -> 0
                }
                val touches = remember { MutableInteractionSource() }
                Box(Modifier.weight(1f).height(60.dp).pressScale(touches).clip(CircleShape)
                    .selectable(selected, interactionSource = touches, indication = LocalIndication.current,
                        role = Role.Tab) { onSelect(tab) }, contentAlignment = Alignment.Center) {
                    BadgedBox(badge = {
                        if (count > 0 && (!selected || tab == NavTab.CHAT)) {
                            Badge(containerColor = if (tab == NavTab.CHAT) Danger else Signal,
                                contentColor = Workspace) { Text(if (count > 99) "99+" else count.toString()) }
                        }
                    }) { Icon(if (selected) tab.selectedIcon else tab.icon, tab.label, Modifier.size(24.dp), tint = tint) }
                }
            }
        }
    }
}
