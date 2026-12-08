package com.friendholdem.lan.ui.table

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private data class FlipState(val from: String?, val to: String, val generation: Int)

@Composable
fun AnimatedBoard(handId: Long?, board: List<String>, compact: Boolean) {
    val visible = remember { mutableStateListOf<String?>().apply { repeat(5) { add(board.getOrNull(it)) } } }
    val flips = remember { mutableStateMapOf<Int, FlipState>() }
    var observedHand by remember { mutableStateOf<Long?>(null) }
    var previous by remember { mutableStateOf(board) }
    var generation by remember { mutableIntStateOf(0) }

    LaunchedEffect(handId, board) {
        val first = observedHand == null
        val newHand = observedHand != null && observedHand != handId
        // An empty board is a real state transition at the start of every hand, not "no diff".
        if (board.isEmpty()) {
            repeat(5) { visible[it] = null }
            flips.clear()
            observedHand = handId
            previous = emptyList()
            return@LaunchedEffect
        }
        if (first || newHand || previous.size > board.size || previous != board.take(previous.size)) {
            repeat(5) { visible[it] = board.getOrNull(it) }
            flips.clear()
            observedHand = handId
            previous = board
            return@LaunchedEffect
        }
        val transitions = boardCardTransitions(previous, board)
        previous = board
        if (!ValueAnimator.areAnimatorsEnabled()) {
            transitions.forEach { visible[it.index] = it.to }
            flips.clear()
            return@LaunchedEffect
        }
        transitions.forEach { transition ->
            generation += 1
            visible[transition.index] = transition.from
            flips[transition.index] = FlipState(transition.from, transition.to, generation)
            delay(260)
            visible[transition.index] = transition.to
            flips.remove(transition.index)
            delay(55)
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(5) { index ->
            val flip = flips[index]
            when {
                flip != null -> FlippingBoardCard(flip, compact)
                visible[index] != null -> PlayingCardFace(checkNotNull(visible[index]), compact)
                else -> EmptyPlayingCard(compact)
            }
        }
    }
}

/** Both card sides stay composed; animation state is read only by graphics layers. */
@Composable
private fun FlippingBoardCard(state: FlipState, compact: Boolean) {
    val rotation = remember(state.generation) { Animatable(0f) }
    LaunchedEffect(state.generation) { rotation.animateTo(180f, tween(240)) }
    val cardModifier = Modifier.graphicsLayer {
        rotationY = rotation.value
        cameraDistance = 12f * density
    }
    Box(cardModifier) {
        Box(Modifier.graphicsLayer { alpha = if (rotation.value < 90f) 1f else 0f }) {
            state.from?.let { PlayingCardFace(it, compact) } ?: PlayingCardBack(compact)
        }
        Box(Modifier.graphicsLayer {
            rotationY = 180f
            alpha = if (rotation.value >= 90f) 1f else 0f
        }) { PlayingCardFace(state.to, compact) }
    }
}

@Composable
fun AnimatedOpponentHoleCards(cards: List<String?>, revealed: Boolean, compact: Boolean) {
    Box(Modifier.size(if (compact) 43.dp else 51.dp, if (compact) 36.dp else 44.dp)) {
        repeat(2) { index ->
            val code = cards.getOrNull(index)
            AnimatedOpponentCard(
                code = code,
                revealed = revealed && code != null,
                compact = compact,
                modifier = Modifier.offset(
                    x = if (index == 0) 1.dp else if (compact) 16.dp else 20.dp,
                    y = if (index == 0) 0.dp else 1.dp,
                ),
            )
        }
    }
}

@Composable
private fun AnimatedOpponentCard(code: String?, revealed: Boolean, compact: Boolean, modifier: Modifier) {
    var initialized by remember { mutableStateOf(false) }
    val rotation = remember { Animatable(if (revealed) 180f else 0f) }
    LaunchedEffect(revealed, code) {
        if (!initialized) {
            rotation.snapTo(if (revealed) 180f else 0f)
            initialized = true
        } else if (ValueAnimator.areAnimatorsEnabled()) {
            rotation.animateTo(if (revealed) 180f else 0f, tween(300))
        } else {
            rotation.snapTo(if (revealed) 180f else 0f)
        }
    }
    Box(modifier.graphicsLayer {
        rotationY = rotation.value
        cameraDistance = 12f * density
    }) {
        Box(Modifier.graphicsLayer { alpha = if (rotation.value < 90f) 1f else 0f }) {
            HoleCardBack(compact = compact, mini = true)
        }
        if (code != null) {
            Box(Modifier.graphicsLayer {
                rotationY = 180f
                alpha = if (rotation.value >= 90f) 1f else 0f
            }) { MiniHoleCardFace(code, compact) }
        }
    }
}

@Composable
private fun MiniHoleCardFace(code: String, compact: Boolean) {
    Surface(
        Modifier.size(if (compact) 25.dp else 31.dp, if (compact) 36.dp else 44.dp),
        shape = RoundedCornerShape(6.dp), color = CardPaper, shadowElevation = 2.dp,
    ) { CardMarks(code, isRedSuit(code), large = false) }
}

@Composable
fun HoleCardFace(code: String, modifier: Modifier = Modifier) {
    Surface(modifier.size(48.dp, 68.dp), shape = RoundedCornerShape(8.dp), color = CardPaper, shadowElevation = 4.dp) {
        CardMarks(code, isRedSuit(code), large = true)
    }
}

@Composable
fun HoleCardBack(modifier: Modifier = Modifier, compact: Boolean = false, mini: Boolean = false) {
    val width = if (mini) { if (compact) 25.dp else 31.dp } else 48.dp
    val height = if (mini) { if (compact) 36.dp else 44.dp } else 68.dp
    Box(
        modifier.size(width, height).clip(RoundedCornerShape(7.dp)).background(ColorNavy)
            .border(1.5.dp, CyberCyan, RoundedCornerShape(7.dp)),
        contentAlignment = Alignment.Center,
    ) { Text("◇", color = CyberMagenta, fontSize = if (compact) 13.sp else 17.sp, fontWeight = FontWeight.Black) }
}

@Composable
fun PlayingCardFace(code: String, compact: Boolean) {
    Surface(
        shape = RoundedCornerShape(5.dp), color = CardPaper, shadowElevation = 2.dp,
        modifier = Modifier.size(if (compact) 30.dp else 38.dp, if (compact) 41.dp else 52.dp),
    ) { CardMarks(code, isRedSuit(code), large = false) }
}

@Composable
private fun CardMarks(code: String, red: Boolean, large: Boolean) {
    val color = if (red) CardRed else CardBlack
    Column(Modifier.padding(if (large) 5.dp else 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(code.dropLast(1).replace("T", "10"), color = color, fontWeight = FontWeight.Black, fontSize = if (large) 17.sp else 12.sp, lineHeight = 15.sp)
        Text(suitSymbol(code.lastOrNull()), color = color, fontSize = if (large) 23.sp else 15.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun PlayingCardBack(compact: Boolean) {
    Box(
        Modifier.size(if (compact) 30.dp else 38.dp, if (compact) 41.dp else 52.dp)
            .clip(RoundedCornerShape(5.dp)).background(ColorNavy)
            .border(1.5.dp, CyberCyan, RoundedCornerShape(5.dp)),
        contentAlignment = Alignment.Center,
    ) { Text("◇", color = CyberMagenta, fontSize = if (compact) 13.sp else 16.sp, fontWeight = FontWeight.Black) }
}

@Composable
private fun EmptyPlayingCard(compact: Boolean) {
    Box(
        Modifier.size(if (compact) 30.dp else 38.dp, if (compact) 41.dp else 52.dp)
            .border(1.dp, CyberCyan.copy(alpha = .22f), RoundedCornerShape(5.dp)),
    )
}

private val ColorNavy = androidx.compose.ui.graphics.Color(0xFF07152D)
private fun isRedSuit(code: String): Boolean = code.lastOrNull()?.lowercaseChar() == 'h' || code.lastOrNull()?.lowercaseChar() == 'd'

fun suitSymbol(suit: Char?): String = when (suit?.lowercaseChar()) {
    'h' -> "♥"; 'd' -> "♦"; 'c' -> "♣"; 's' -> "♠"; else -> ""
}
