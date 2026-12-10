package com.friendholdem.lan.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.friendholdem.lan.ui.theme.CyberColors
import com.friendholdem.lan.ui.theme.CyberDimensions
import com.friendholdem.lan.ui.theme.CyberSpacing

@Composable
fun isExpandedWindow(): Boolean {
    val width = LocalWindowInfo.current.containerSize.width
    return with(LocalDensity.current) { width.toDp() >= 600.dp }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CyberScaffold(
    title: String? = null,
    onBack: (() -> Unit)? = null,
    backLabel: String = "Back",
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing.union(WindowInsets.ime),
        topBar = {
            if (title != null) {
                TopAppBar(
                    title = {
                        Text(
                            text = title,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    navigationIcon = {
                        if (onBack != null) {
                            TextButton(onClick = onBack) { Text("‹  $backLabel") }
                        }
                    },
                    actions = { Spacer(Modifier.width(if (onBack == null) 0.dp else 72.dp)) },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = CyberColors.DeepSpace.copy(alpha = 0.94f)),
                )
            }
        },
        content = content,
    )
}

@Composable
fun CyberBackground(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(CyberColors.Void)
            .drawWithCache {
                val cyanGlow = Brush.radialGradient(
                    colors = listOf(CyberColors.Cyan.copy(alpha = 0.16f), Color.Transparent),
                    center = Offset(size.width * 0.82f, size.height * 0.12f),
                    radius = size.maxDimension * 0.62f,
                )
                val magentaGlow = Brush.radialGradient(
                    colors = listOf(CyberColors.Magenta.copy(alpha = 0.10f), Color.Transparent),
                    center = Offset(size.width * 0.08f, size.height * 0.88f),
                    radius = size.maxDimension * 0.55f,
                )
                onDrawBehind {
                    drawRect(cyanGlow)
                    drawRect(magentaGlow)
                }
            },
    ) { content() }
}

@Composable
fun CyberScrollContent(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    maxWidth: Dp = if (isExpandedWindow()) CyberDimensions.expandedContentMax else CyberDimensions.compactContentMax,
    horizontalAlignment: Alignment.Horizontal = Alignment.CenterHorizontally,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (isExpandedWindow()) CyberSpacing.xl else CyberSpacing.md),
        horizontalAlignment = horizontalAlignment,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().widthIn(max = maxWidth).padding(vertical = CyberSpacing.md),
            horizontalAlignment = horizontalAlignment,
            content = content,
        )
    }
}

@Composable
fun CyberCard(
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.primary,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.border(1.dp, accent.copy(alpha = 0.34f), MaterialTheme.shapes.medium),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)),
        shape = MaterialTheme.shapes.medium,
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
    ) {
        Column(Modifier.padding(if (isExpandedWindow()) CyberSpacing.lg else CyberSpacing.md), content = content)
    }
}

@Composable
fun CyberPrimaryButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.fillMaxWidth().height(CyberDimensions.buttonHeight),
        shape = MaterialTheme.shapes.small,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            disabledContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f),
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.82f),
        ),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(CyberSpacing.sm))
        }
        Text(label, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun CyberChoiceCard(symbol: String, title: String, detail: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(Modifier.padding(CyberSpacing.md), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                modifier = Modifier.size(CyberDimensions.iconBox),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.primaryContainer,
            ) { Box(contentAlignment = Alignment.Center) { Text(symbol, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary) } }
            Spacer(Modifier.width(CyberSpacing.md))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            Text("›", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.secondary)
        }
    }
}

@Composable
fun CyberStatusBadge(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().background(CyberColors.CyanDim.copy(alpha = 0.72f), MaterialTheme.shapes.small).padding(CyberSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(8.dp).background(CyberColors.Success, CircleShape))
        Spacer(Modifier.width(CyberSpacing.xs))
        Text(text, color = CyberColors.TextPrimary, style = MaterialTheme.typography.bodySmall)
    }
}
