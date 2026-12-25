package com.stratum.ui.theme

import android.app.Activity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

private val scheme = darkColorScheme(
    primary = Action, onPrimary = Workspace, primaryContainer = Selection, onPrimaryContainer = Action,
    secondary = Signal, onSecondary = Workspace, secondaryContainer = Workspace, onSecondaryContainer = Ink,
    tertiary = Action, onTertiary = Workspace,
    background = Workspace, onBackground = Ink, surface = Panel, onSurface = Ink,
    surfaceVariant = Panel, onSurfaceVariant = Steel, surfaceTint = Panel,
    outline = ControlEdge, outlineVariant = Line, error = Danger, onError = Workspace,
    errorContainer = DangerFill, onErrorContainer = Danger
)

private fun type(size: Int, height: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = height.sp, fontWeight = weight, fontFeatureSettings = "tnum")

private val typography = Typography(
    displaySmall = type(35, 41).copy(letterSpacing = (-.7).sp),
    headlineLarge = type(35, 42, FontWeight.Bold).copy(letterSpacing = (-.55).sp),
    headlineMedium = type(28, 34, FontWeight.Bold).copy(letterSpacing = (-0.65).sp),
    headlineSmall = type(22, 28, FontWeight.Bold).copy(letterSpacing = (-0.55).sp),
    titleLarge = type(21, 27, FontWeight.SemiBold).copy(letterSpacing = (-0.45).sp),
    titleMedium = type(17, 23, FontWeight.Medium).copy(letterSpacing = (-0.25).sp),
    titleSmall = type(14, 20, FontWeight.SemiBold),
    bodyLarge = type(16, 23),
    bodyMedium = type(16, 22),
    bodySmall = type(13, 18),
    labelLarge = type(16, 21, FontWeight.Medium),
    labelMedium = type(13, 18, FontWeight.SemiBold),
    labelSmall = type(12, 16, FontWeight.Medium)
)

@Composable
fun StratumTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = androidx.compose.ui.graphics.Color.Transparent.toArgb()
            window.navigationBarColor = Workspace.toArgb()
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = typography,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(9.dp),
            small = RoundedCornerShape(14.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(23.dp),
            extraLarge = RoundedCornerShape(24.dp)
        ),
        content = { CompositionLocalProvider(LocalContentColor provides Ink, content = content) }
    )
}
