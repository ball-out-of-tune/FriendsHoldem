package com.friendholdem.lan.ui.table

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val CyberBackground = Color(0xFF020712)
internal val CyberSurface = Color(0xF20A1324)
internal val CyberSurfaceRaised = Color(0xF2111C31)
internal val CyberCyan = Color(0xFF36E4FF)
internal val CyberCyanMuted = Color(0xFF65AFC0)
internal val CyberMagenta = Color(0xFFFF3CAC)
internal val CyberPurple = Color(0xFF8B5CFF)
internal val CyberGold = Color(0xFFFFC857)
internal val CyberText = Color(0xFFF1F7FF)
internal val CyberTextMuted = Color(0xFF91A4BC)
internal val CyberDanger = Color(0xFFFF5577)
internal val CardPaper = Color(0xFFFFFCF5)
internal val CardRed = Color(0xFFD3263F)
internal val CardBlack = Color(0xFF111827)

@Composable
internal fun CyberPanel(
    modifier: Modifier = Modifier,
    accent: Color = CyberCyan,
    cornerRadius: Dp = 14.dp,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        color = CyberSurface,
        shape = RoundedCornerShape(cornerRadius),
        border = BorderStroke(1.dp, accent.copy(alpha = .55f)),
        shadowElevation = 3.dp,
        content = content,
    )
}

internal fun Modifier.cyberPanelStyle(accent: Color = CyberCyan): Modifier =
    background(CyberSurface, RoundedCornerShape(14.dp))
        .border(1.dp, accent.copy(alpha = .55f), RoundedCornerShape(14.dp))

/** Static HUD grid and horizon cached until the viewport changes. */
internal fun Modifier.cyberTableBackdrop(): Modifier = drawWithCache {
    val grid = Path()
    val columns = 8
    val rows = 12
    for (column in 0..columns) {
        val x = size.width * column / columns
        grid.moveTo(x, 0f)
        grid.lineTo(x, size.height)
    }
    for (row in 0..rows) {
        val y = size.height * row / rows
        grid.moveTo(0f, y)
        grid.lineTo(size.width, y)
    }
    val glow = Brush.radialGradient(
        colors = listOf(CyberCyan.copy(alpha = .10f), Color.Transparent),
        center = Offset(size.width * .5f, size.height * .42f),
        radius = size.minDimension * .7f,
    )
    onDrawBehind {
        drawRect(glow)
        drawPath(grid, CyberCyan.copy(alpha = .035f), style = Stroke(1.dp.toPx()))
        drawLine(
            CyberMagenta.copy(alpha = .18f),
            Offset(0f, size.height * .72f),
            Offset(size.width, size.height * .72f),
            strokeWidth = 1.dp.toPx(),
        )
    }
}
