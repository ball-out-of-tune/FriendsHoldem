package com.friendholdem.lan.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

object CyberColors {
    val Void = Color(0xFF050711)
    val DeepSpace = Color(0xFF090D1D)
    val Panel = Color(0xFF10172B)
    val PanelRaised = Color(0xFF17213A)
    val Cyan = Color(0xFF53E7FF)
    val CyanDim = Color(0xFF173E50)
    val Magenta = Color(0xFFFF4FA3)
    val MagentaDim = Color(0xFF4B1838)
    val Violet = Color(0xFFA78BFA)
    val TextPrimary = Color(0xFFF3F5FF)
    val TextSecondary = Color(0xFFAEB8D4)
    val Outline = Color(0xFF354363)
    val Success = Color(0xFF55E6B3)
    val Error = Color(0xFFFF6B86)
}

object CyberSpacing {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 24.dp
    val xl = 32.dp
    val xxl = 48.dp
}

object CyberDimensions {
    val touchTarget = 48.dp
    val buttonHeight = 54.dp
    val compactContentMax = 620.dp
    val expandedContentMax = 1040.dp
    val formMax = 680.dp
    val iconBox = 52.dp
    val avatar = 38.dp
}

object CyberMotion {
    const val quick = 120
    const val standard = 240
    const val deliberate = 360
    val expressiveEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
}
