package com.stratum.ui.theme

import androidx.compose.ui.graphics.Color

// Stitch Swiss Dark Minimalist Color Palette (Stitch Single Source of Truth)
val StitchBlack = Color(0xFF000000)
val StitchSurface = Color(0xFF0C0C0C)
val StitchSurfaceSubtle = Color(0xFF141414)
val StitchPanel = Color(0xFF121212)
val StitchPanelElevated = Color(0xFF181818)
val StitchCard = Color(0xFF151D2A)
val StitchBorder = Color(0xFF222222)
val StitchBorderSubtle = Color(0xFF1A1A1E)
val StitchBorderLight = Color(0xFF262626)
val StitchBorderBright = Color(0xFF333333)
val StitchWhite = Color(0xFFFFFFFF)
val StitchTextWhite = Color(0xFFF3F5F8)
val StitchTextMuted = Color(0xFF8E8E93)
val StitchTextSubtle = Color(0xFF9BA8BA)
val StitchTextDim = Color(0xFF555555)
val StitchTextGray = Color(0xFF7B828E)
val StitchEmerald = Color(0xFF34D399)
val StitchGreen = Color(0xFF10B981)
val StitchCyan = Color(0xFF06B6D4)
val StitchAmber = Color(0xFFF59E0B)
val StitchWarmAmber = Color(0xFFFFC174)
val StitchRed = Color(0xFFEF4444)

// Functional Design System Colors (Mapped to Stitch High-Contrast Aesthetic)
val DangerRed = StitchRed
val DangerBg = Color(0x26EF4444)
val SuccessGreen = StitchGreen
val SuccessBg = Color(0x2610B981)
val WarningAmber = StitchAmber
val WarningBg = Color(0x26F59E0B)

// Neutral Grayscale & Scrims (Stitch Pure Black Foundation)
val NeutralBg = StitchBlack
val NeutralScrim = Color(0xEB000000) // 92% pure black scrim
val NeutralCard = StitchPanel
val NeutralBorder = StitchBorder
val NeutralText = StitchWhite
val NeutralMuted = StitchTextMuted
val NeutralBadgeBg = StitchPanelElevated

// Legacy alias mappings for backward compatibility
val Blue80 = Color(0xFFBAE6FD)
val Blue60 = Color(0xFF38BDF8)
val Blue40 = Color(0xFF0284C7)
val Blue20 = Color(0xFF0369A1)
val Orange80 = Color(0xFFFDE68A)
val Orange60 = WarningAmber
val Orange40 = Color(0xFFD97706)
val Green80 = Color(0xFFA7F3D0)
val Green60 = SuccessGreen
val Green40 = Color(0xFF059669)
val Red80 = Color(0xFFFECACA)
val Red60 = DangerRed
val Red40 = Color(0xFFDC2626)

val DarkBg = StitchBlack
val DarkSurface = StitchSurface
val DarkSurfaceCard = StitchPanel
val DarkSurfaceBorder = StitchBorder
val DarkSurfaceElevated = StitchPanelElevated

val Gray95 = StitchWhite
val Gray90 = StitchTextWhite
val Gray70 = StitchTextMuted
val Gray30 = StitchBorderBright
val Gray10 = StitchSurfaceSubtle

val StatusGreen = SuccessGreen
val StatusAmber = WarningAmber
val StatusRed = DangerRed
val StatusPurple = Color(0xFFA855F7)
val StatusCyan = StitchCyan

// Detection overlay colors (Crisp Stitch White/Cyan/Amber vectors)
val DetectionBoxColor = StitchWhite
val CorrectionFPColor = StitchRed
val CorrectionFNColor = StitchEmerald
val SaliencyHotColor = Color(0xCCEF4444)
val SaliencyColdColor = Color(0x3310B981)

