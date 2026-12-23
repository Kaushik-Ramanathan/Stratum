package com.stratum.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Stratum Visual Design System Specification — Google Stitch Single Source of Truth
 *
 * Swiss Minimalist / Rugged Industrial Telemetry
 * 1. Palette: Pure black (#000000), dark panels (#0C0C0C, #121212), hairline borders (#222222, #262626)
 * 2. Corner radius: 0dp (sharp technical frames), 2-4dp (badges/buttons)
 * 3. Typography: Inter (display/headings) + JetBrains Mono (telemetry, tags, status, scores)
 * 4. High-contrast tactile touch targets (min 48-56dp)
 */
object AppTokens {
    // Fonts
    val FontSans = FontFamily.SansSerif
    val FontMono = FontFamily.Monospace

    // Corner Radii (Stitch precision: 0dp sharp / 2-4dp subtle)
    val RadiusZero = 0.dp
    val RadiusBadge = 2.dp
    val RadiusCard = 0.dp
    val RadiusButton = 2.dp
    val RadiusPill = 999.dp

    val ShapeSharp = RectangleShape
    val ShapeBadge = RoundedCornerShape(RadiusBadge)
    val ShapeCard = RectangleShape
    val ShapeButton = RoundedCornerShape(RadiusButton)
    val ShapePill = RoundedCornerShape(RadiusPill)

    // Spacing Scale (Stitch: 4, 8, 12, 16, 24dp)
    val Spacing4 = 4.dp
    val Spacing8 = 8.dp
    val Spacing12 = 12.dp
    val Spacing16 = 16.dp
    val Spacing24 = 24.dp

    // Touch Targets
    val TargetPrimary = 52.dp
    val TargetSecondary = 44.dp
    val TargetMinGap = 8.dp
}

enum class DefectBadgeStatus {
    CRITICAL,
    REVIEW,
    CONFIRMED,
    REJECTED
}

/**
 * Stitch Minimalist Monospace Status Tag / Badge
 */
@Composable
fun StatusBadge(
    status: DefectBadgeStatus,
    modifier: Modifier = Modifier,
    label: String? = null,
    customLabel: String? = null
) {
    StatusBadgeImpl(status = status, modifier = modifier, label = label ?: customLabel)
}

@Composable
fun StatusBadge(
    label: String,
    status: DefectBadgeStatus,
    modifier: Modifier = Modifier
) {
    StatusBadgeImpl(status = status, modifier = modifier, label = label)
}

@Composable
private fun StatusBadgeImpl(
    status: DefectBadgeStatus,
    modifier: Modifier = Modifier,
    label: String? = null
) {
    val (bgColor, textColor, defaultLabel, borderColor) = when (status) {
        DefectBadgeStatus.CRITICAL -> Quadruple(
            StitchPanel,
            StitchRed,
            "CRITICAL",
            StitchRed.copy(alpha = 0.6f)
        )
        DefectBadgeStatus.REVIEW -> Quadruple(
            StitchPanel,
            StitchAmber,
            "REVIEW",
            StitchAmber.copy(alpha = 0.6f)
        )
        DefectBadgeStatus.CONFIRMED -> Quadruple(
            StitchPanel,
            StitchEmerald,
            "CONFIRMED",
            StitchEmerald.copy(alpha = 0.6f)
        )
        DefectBadgeStatus.REJECTED -> Quadruple(
            StitchBlack,
            StitchTextMuted,
            "REJECTED",
            StitchBorder
        )
    }

    Surface(
        color = bgColor,
        shape = AppTokens.ShapeBadge,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
    ) {
        Text(
            text = (label ?: defaultLabel).uppercase(),
            color = textColor,
            fontFamily = AppTokens.FontMono,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

