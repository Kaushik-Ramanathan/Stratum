package com.stratum.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stratum.navigation.Routes
import com.stratum.ui.theme.*

enum class NavTab(
    val route: String,
    val label: String,
    val icon: ImageVector
) {
    HOME(Routes.HOME, "HOME", Icons.Outlined.Home),
    INSPECT(Routes.CAMERA, "INSPECT", Icons.Outlined.CropFree),
    LOGS(Routes.CORRECTION_HISTORY, "LOGS", Icons.Outlined.Checklist),
    CHAT(Routes.CHAT, "CHAT", Icons.Outlined.ChatBubbleOutline),
    ADAPT(Routes.TRAINING, "ADAPT", Icons.Outlined.Tune),
    MESH(Routes.SYNC, "SYNC", Icons.Outlined.Wifi)
}

/**
 * Unified Minimal Swiss Navigation Bar matching Stitch exactly:
 * - Equal columns with 1px vertical hairline dividers (#222222)
 * - Pure black background (#000000) with 1px top border (#222222)
 * - Monospace tracked uppercase typography
 * - Active tab highlighted with subtle surface (#121212) and bottom white underline indicator
 * - Fully compatible with HOME, INSPECT, LOGS, CHAT, ADAPT, MESH
 * - Built-in navigationBarsPadding() and Stitch Home Indicator ensuring 100% label and icon visibility across all screens
 */
@Composable
fun StratumBottomNav(
    currentTab: NavTab,
    onTabSelected: (NavTab) -> Unit,
    logsBadgeCount: Int? = null,
    chatBadgeCount: Int? = null,
    meshBadgeCount: Int? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        color = StitchBlack,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            // Top hairline border
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(StitchBorder)
            )

            // Dynamic Equal Columns Tab Bar (56dp height ensures generous clearance for icon, spacing, label, and underline)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
            ) {
                NavTab.values().forEachIndexed { index, tab ->
                    val isActive = currentTab == tab

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(if (isActive) StitchPanel else StitchBlack)
                            .clickable { onTabSelected(tab) },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxHeight()
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.label,
                                    tint = if (isActive) StitchWhite else StitchTextGray,
                                    modifier = Modifier.size(18.dp)
                                )

                                // Optional badge
                                val badgeText = when (tab) {
                                    NavTab.LOGS -> logsBadgeCount?.takeIf { it > 0 }?.toString()
                                    NavTab.CHAT -> chatBadgeCount?.takeIf { it > 0 }?.toString()
                                    NavTab.MESH -> meshBadgeCount?.takeIf { it > 0 }?.toString()
                                    else -> null
                                }

                                if (badgeText != null) {
                                    Box(
                                        modifier = Modifier
                                            .offset(x = 11.dp, y = (-7).dp)
                                            .background(if (tab == NavTab.CHAT) StitchRed else StitchPanelElevated)
                                            .padding(horizontal = 3.dp, vertical = 0.5.dp)
                                    ) {
                                        Text(
                                            text = badgeText,
                                            color = StitchWhite,
                                            fontSize = 7.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            lineHeight = 9.sp
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(3.dp))

                            Text(
                                text = tab.label,
                                color = if (isActive) StitchWhite else StitchTextGray,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 8.sp,
                                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                letterSpacing = 0.5.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        // Bottom active underline indicator
                        if (isActive) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth(0.65f)
                                    .height(2.dp)
                                    .background(StitchWhite)
                            )
                        }
                    }

                    // Vertical 1px divider between tabs
                    if (index < NavTab.values().size - 1) {
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(StitchBorder)
                        )
                    }
                }
            }

            // Bottom Home Indicator Bar (matching Stitch HTML exact styling: w-28 h-1 bg-[#333333] rounded-full)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .background(StitchBlack)
                    .padding(bottom = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .width(112.dp)
                        .height(3.5.dp)
                        .background(Color(0xFF333333), shape = RoundedCornerShape(2.dp))
                )
            }
        }
    }
}
