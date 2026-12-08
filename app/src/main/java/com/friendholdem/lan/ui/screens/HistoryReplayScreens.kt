package com.friendholdem.lan.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.friendholdem.data.HandEntity
import com.friendholdem.lan.R
import com.friendholdem.lan.ui.components.CyberCard
import com.friendholdem.lan.ui.components.CyberScaffold
import com.friendholdem.lan.ui.components.CyberScrollContent
import com.friendholdem.lan.ui.components.isExpandedWindow
import com.friendholdem.lan.ui.theme.CyberDimensions
import com.friendholdem.lan.ui.theme.CyberSpacing
import com.lanholdem.core.history.ReplayFrame
import com.lanholdem.core.model.Card
import com.lanholdem.core.model.Rank
import com.lanholdem.core.model.Suit

@Composable
fun HistoryScreen(hands: List<HandEntity>, onBack: () -> Unit, onOpen: (HandEntity) -> Unit) {
    CyberScaffold(
        title = stringResource(R.string.hand_history),
        onBack = onBack,
        backLabel = stringResource(R.string.back),
    ) { insets ->
        if (hands.isEmpty()) {
            CyberScrollContent(contentPadding = insets, maxWidth = CyberDimensions.formMax) {
                CyberCard(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.no_hand_history), Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                    Text(
                        stringResource(R.string.history_recording_hint),
                        Modifier.fillMaxWidth().padding(top = CyberSpacing.xs),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().consumeWindowInsets(insets),
                contentPadding = insets,
                verticalArrangement = Arrangement.spacedBy(CyberSpacing.sm),
            ) {
                items(
                    items = hands,
                    key = { it.handId },
                    contentType = { "hand" },
                ) { hand ->
                    Box(Modifier.fillMaxWidth().padding(horizontal = if (isExpandedWindow()) CyberSpacing.xl else CyberSpacing.md), contentAlignment = Alignment.Center) {
                        CyberCard(
                            Modifier.fillMaxWidth().widthIn(max = CyberDimensions.formMax).clickable { onOpen(hand) },
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(R.string.hand_number, hand.handNumber), fontWeight = FontWeight.Bold)
                                    Text(
                                        stringResource(R.string.hand_event_count, hand.lastSequence + 1),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                Text(hand.status, color = MaterialTheme.colorScheme.primary)
                                Text("  ›", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.secondary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ReplayScreen(frames: List<ReplayFrame>, index: Int, onIndex: (Int) -> Unit, onBack: () -> Unit) {
    val frame = frames.getOrNull(index)
    CyberScaffold(
        title = stringResource(R.string.replay_title),
        onBack = onBack,
        backLabel = stringResource(R.string.back),
    ) { insets ->
        CyberScrollContent(contentPadding = insets, maxWidth = if (isExpandedWindow()) CyberDimensions.expandedContentMax else CyberDimensions.formMax) {
            if (frame == null) {
                CyberCard(Modifier.fillMaxWidth()) { Text(stringResource(R.string.replay_unavailable)) }
            } else {
                CyberCard(Modifier.fillMaxWidth(), accent = MaterialTheme.colorScheme.secondary) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.replay_step, index + 1, frames.size), fontWeight = FontWeight.Bold)
                        Text(frame.eventType.name, color = MaterialTheme.colorScheme.secondary)
                    }
                    Spacer(Modifier.height(CyberSpacing.sm))
                    Text("${frame.street.name} · ${stringResource(R.string.pot_label, frame.pot)}")
                    Text(
                        frame.board.joinToString("  ") { replayCardCode(it) }.ifBlank { "—" },
                        Modifier.fillMaxWidth().padding(vertical = CyberSpacing.md),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                    )
                    frame.players.forEach { player ->
                        Row(Modifier.fillMaxWidth().padding(vertical = CyberSpacing.xs), verticalAlignment = Alignment.CenterVertically) {
                            Text("${player.seat + 1}", Modifier.width(28.dp), color = MaterialTheme.colorScheme.secondary)
                            Column(Modifier.weight(1f)) {
                                Text(player.nickname, fontWeight = FontWeight.Medium)
                                Text(player.holeCards.joinToString(" ") { replayCardCode(it) }.ifBlank { "🂠 🂠" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text("${player.stack} / +${player.committed}")
                        }
                    }
                    Spacer(Modifier.height(CyberSpacing.md))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CyberSpacing.sm)) {
                        OutlinedButton(
                            onClick = { onIndex((index - 1).coerceAtLeast(0)) },
                            enabled = index > 0,
                            modifier = Modifier.weight(1f).height(CyberDimensions.touchTarget),
                        ) { Text(stringResource(R.string.previous_step)) }
                        Button(
                            onClick = { onIndex((index + 1).coerceAtMost(frames.lastIndex)) },
                            enabled = index < frames.lastIndex,
                            modifier = Modifier.weight(1f).height(CyberDimensions.touchTarget),
                        ) { Text(stringResource(R.string.next_step)) }
                    }
                    Text(
                        stringResource(R.string.host_full_replay),
                        Modifier.fillMaxWidth().padding(top = CyberSpacing.sm),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

private fun replayCardCode(card: Card): String {
    val rank = when (card.rank) {
        Rank.TEN -> "10"
        Rank.JACK -> "J"
        Rank.QUEEN -> "Q"
        Rank.KING -> "K"
        Rank.ACE -> "A"
        else -> card.rank.value.toString()
    }
    val suit = when (card.suit) {
        Suit.CLUBS -> "♣"
        Suit.DIAMONDS -> "♦"
        Suit.HEARTS -> "♥"
        Suit.SPADES -> "♠"
    }
    return rank + suit
}
