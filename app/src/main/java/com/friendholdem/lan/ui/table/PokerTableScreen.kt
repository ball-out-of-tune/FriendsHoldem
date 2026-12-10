package com.friendholdem.lan.ui.table

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.friendholdem.lan.R
import com.friendholdem.lan.audio.TableSoundPlayer
import com.friendholdem.lan.countdownSeconds
import com.friendholdem.lan.formatTournamentDuration
import com.friendholdem.lan.tournamentElapsedMillis
import com.friendholdem.lan.network.RoomRuntime
import com.friendholdem.lan.validRaiseAmount
import com.friendholdem.protocol.BettingOptionsPayload
import com.friendholdem.protocol.CardVisibility
import com.friendholdem.protocol.PublicPlayer
import com.friendholdem.protocol.RefillRequestState
import com.friendholdem.protocol.RefillRequestView
import com.friendholdem.protocol.RoomConfig
import com.friendholdem.protocol.RoomRunState
import com.friendholdem.protocol.SystemNotice
import com.friendholdem.protocol.TournamentSnapshot
import com.friendholdem.protocol.TournamentStatus
import com.lanholdem.core.model.Card
import com.lanholdem.core.model.Rank
import com.lanholdem.core.model.Suit
import com.lanholdem.core.rules.HandCategory
import com.lanholdem.core.rules.HandEvaluator
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

private val TableFelt = Color(0xFF071225)
private val TableFeltLight = CyberCyan
private val TableGold = CyberGold
private val TableNight = CyberBackground
private const val SETTLEMENT_DISPLAY_SECONDS = 8

@Composable
fun PokerTableScreen(
    nickname: String,
    roomState: RoomRuntime.UiState,
    onSendChat: (String) -> Unit,
    onLeave: () -> Unit,
) {
    var chatOpen by rememberSaveable { mutableStateOf(false) }
    var confirmShowCards by rememberSaveable { mutableStateOf(false) }
    var confirmAction by remember { mutableStateOf<String?>(null) }
    var standingsOpen by rememberSaveable { mutableStateOf(false) }
    var observedTournamentLevel by remember { mutableStateOf<Int?>(null) }
    var observedTournamentComplete by remember { mutableStateOf(false) }
    var soundEnabled by rememberSaveable { mutableStateOf(true) }
    val context = LocalContext.current
    val soundPlayer = remember(context) { TableSoundPlayer(context) }
    DisposableEffect(soundPlayer) { onDispose(soundPlayer::release) }
    val snapshot = roomState.game
    val playbackCoordinator = remember {
        TableActionPlaybackCoordinator(
            playbackDelay = { delay(it) },
            motionEnabled = ValueAnimator::areAnimatorsEnabled,
        )
    }
    val playback by playbackCoordinator.state.collectAsState()
    val selfPlayer = snapshot?.players?.firstOrNull { it.playerId == roomState.localPlayerId }
    val authoritativeActions = remember(snapshot?.handId, snapshot?.tableEventCursor) {
        latestPlayerActions(snapshot?.recentTableEvents.orEmpty(), snapshot?.handId)
    }
    val displayedActions = authoritativeActions + playback.actions
    val selfAction = displayedActions[roomState.localPlayerId]
    val actionFeedback = roomState.commandFeedback?.takeIf { it.operation == RoomRuntime.OP_PLAYER_ACTION }
    val actionPending = actionFeedback?.phase == RoomRuntime.CommandPhase.PENDING
    val deadline = snapshot?.actionDeadlineEpochMillis
    val secondsRemaining by produceState(countdownSeconds(deadline, System.currentTimeMillis()), deadline) {
        while (deadline != null) {
            value = countdownSeconds(deadline, System.currentTimeMillis())
            if (value == 0) break
            delay(250)
        }
    }
    val nextHandAt = snapshot?.forwardCompatibleLong("getNextHandAtEpochMillis")
        ?: snapshot?.forwardCompatibleLong("getNextHandAt")
    val nextHandSeconds by produceState(countdownSeconds(nextHandAt, System.currentTimeMillis()), nextHandAt) {
        while (nextHandAt != null) {
            value = countdownSeconds(nextHandAt, System.currentTimeMillis())
            if (value == 0) break
            delay(250)
        }
    }
    val settlementFallbackSeconds by produceState<Int?>(null, playback.settlement?.handId, playback.settlement?.complete) {
        if (playback.settlement?.complete == true && nextHandAt == null) {
            for (remaining in SETTLEMENT_DISPLAY_SECONDS downTo 0) {
                value = remaining
                if (remaining > 0) delay(1_000)
            }
        }
    }
    val displayedNextHandSeconds = nextHandSeconds ?: settlementFallbackSeconds
    val tournament = snapshot?.tournament
    val tournamentElapsed by produceState(tournament?.activeElapsedMillis ?: 0L, tournament) {
        while (tournament != null) {
            value = tournamentElapsedMillis(
                tournament.activeElapsedMillis,
                tournament.clockAsOfEpochMillis,
                tournament.timerRunning,
                System.currentTimeMillis(),
            )
            delay(1_000)
        }
    }
    LaunchedEffect(snapshot?.handId, snapshot?.stateRevision, snapshot?.actingPlayerId, roomState.connected) {
        confirmAction = null
    }
    LaunchedEffect(tournament?.presetId, tournament?.currentLevelIndex, tournament?.status) {
        if (tournament == null) {
            observedTournamentLevel = null
            observedTournamentComplete = false
        } else {
            val previousLevel = observedTournamentLevel
            val nowComplete = tournament.status == TournamentStatus.COMPLETED
            if (soundEnabled && previousLevel != null && tournament.currentLevelIndex > previousLevel) {
                soundPlayer.playAction()
            }
            if (soundEnabled && !observedTournamentComplete && previousLevel != null && nowComplete) {
                soundPlayer.playWin()
            }
            observedTournamentLevel = tournament.currentLevelIndex
            observedTournamentComplete = nowComplete
        }
    }
    LaunchedEffect(playback.checkCueSequence) {
        if (playback.checkCueSequence != null && soundEnabled) soundPlayer.playCheck()
    }
    LaunchedEffect(playback.currentAnnouncement) {
        if (!soundEnabled) return@LaunchedEffect
        when (val announcement = playback.currentAnnouncement) {
            is PlaybackAnnouncement.PlayerActed -> if (!announcement.action.action.equals("CHECK", ignoreCase = true)) soundPlayer.playAction()
            is PlaybackAnnouncement.StreetDealt -> soundPlayer.playDeal()
            is PlaybackAnnouncement.PotAwarded -> soundPlayer.playChips()
            PlaybackAnnouncement.HandCompleted -> soundPlayer.playWin()
            null -> Unit
        }
    }
    LaunchedEffect(snapshot, roomState.localPlayerId, roomState.connected) {
        playbackCoordinator.update(
            snapshot = snapshot,
            localPlayerId = roomState.localPlayerId,
            connected = roomState.connected,
            now = System.currentTimeMillis(),
        )
    }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = TableNight,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { screenInsets ->
        Box(
            Modifier.fillMaxSize()
                .cyberTableBackdrop()
                .padding(screenInsets)
                .consumeWindowInsets(screenInsets),
        ) {
        Column(Modifier.fillMaxSize()) {
            TableHeader(
                roomState = roomState,
                soundEnabled = soundEnabled,
                onToggleSound = { soundEnabled = !soundEnabled },
                onLeave = {
                    if (selfPlayer?.participationStatus?.name == "SITTING_OUT") RoomRuntime.returnToSeat()
                    else RoomRuntime.leaveSeat()
                },
                leaveLabel = if (selfPlayer?.participationStatus?.name == "SITTING_OUT") {
                    stringResource(R.string.return_to_table)
                } else stringResource(R.string.sit_out),
                onChat = { chatOpen = true },
            ) {
                if (roomState.roomRunState == RoomRunState.PAUSE_PENDING) RoomRuntime.cancelPause() else RoomRuntime.pauseAfterHand()
            }
            tournament?.let {
                TournamentHud(
                    tournament = it,
                    elapsedMillis = tournamentElapsed,
                    paused = roomState.roomRunState == RoomRunState.PAUSED,
                    onStandings = { standingsOpen = true },
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                TableScene(roomState, secondsRemaining, playback, displayedActions)
            }
            SelfPanel(
                player = selfPlayer,
                board = playback.presentationBoard,
                streetBet = roomState.localPlayerId?.let(playback.streetBets::get) ?: 0,
                action = selfAction,
                canShow = snapshot?.phase == "COMPLETE" && selfPlayer?.cardVisibility == CardVisibility.PRIVATE,
                onShow = { confirmShowCards = true },
            )
            Spacer(Modifier.height(6.dp))
            when {
                roomState.roomRunState == RoomRunState.PAUSED -> RoomPausedBar(roomState.isHost, RoomRuntime::resumeRoom)
                snapshot == null -> PreGameActionBar(
                    roomState.isHost && roomState.players.size >= 2,
                    roomState.isHost && roomState.players.none { it.id.startsWith("bot-") },
                    RoomRuntime::startGame,
                    RoomRuntime::addTestBot,
                )
                snapshot.phase.equals("COMPLETE", ignoreCase = true) -> SettlementBar(
                    settlement = playback.settlement,
                    players = snapshot.players,
                    nextHandSeconds = displayedNextHandSeconds,
                    canStartNextHand = roomState.isHost && snapshot.tournament?.status != TournamentStatus.COMPLETED &&
                        displayedNextHandSeconds == 0 &&
                        snapshot.players.count {
                            it.chips > 0 && it.participationStatus == com.friendholdem.protocol.PlayerParticipationStatus.PLAYING
                        } >= 2,
                    canSave = roomState.isHost,
                    localPlayerId = roomState.localPlayerId,
                    roomConfig = snapshot.roomConfig,
                    tournament = snapshot.tournament,
                    refillRequests = snapshot.refillRequests,
                    systemNotices = snapshot.systemNotices,
                    isHost = roomState.isHost,
                    commandPending = roomState.commandFeedback?.phase == RoomRuntime.CommandPhase.PENDING,
                    onRequestRefill = RoomRuntime::requestRefill,
                    onDecideRefill = RoomRuntime::decideRefill,
                    onSave = RoomRuntime::saveAndPause,
                    onNextHand = RoomRuntime::startGame,
                )
                shouldRenderActionBar(
                    phase = snapshot.phase,
                    actingPlayerId = snapshot.actingPlayerId,
                    localPlayerId = roomState.localPlayerId,
                    participation = selfPlayer?.participationStatus?.name,
                ) -> ActionBar(
                    legalActions = snapshot.legalActions,
                    bettingOptions = snapshot.bettingOptions,
                    pot = snapshot.pots.sum(),
                    secondsRemaining = secondsRemaining,
                    interactionsEnabled = !playback.isPlaying && roomState.connected && !actionPending,
                    pending = actionPending,
                    rejectionCode = actionFeedback?.errorCode.takeIf {
                        actionFeedback?.phase == RoomRuntime.CommandPhase.REJECTED ||
                            actionFeedback?.phase == RoomRuntime.CommandPhase.TIMED_OUT ||
                            actionFeedback?.phase == RoomRuntime.CommandPhase.DISCONNECTED
                    },
                    onAction = { action, amount ->
                        when {
                            action == "FOLD" && "CHECK" in snapshot.legalActions -> confirmAction = "FOLD"
                            action == "ALL_IN" -> confirmAction = "ALL_IN"
                            else -> RoomRuntime.sendAction(action, amount)
                        }
                    },
                )
                else -> WaitingPlayerBar(
                    actingName = snapshot.players.firstOrNull { it.playerId == snapshot.actingPlayerId }?.nickname,
                    participation = selfPlayer?.participationStatus?.name,
                )
            }
        }
        AnimatedVisibility(chatOpen, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .52f)).clickable { chatOpen = false })
        }
        AnimatedVisibility(chatOpen, modifier = Modifier.align(Alignment.CenterEnd), enter = fadeIn(), exit = fadeOut()) {
            ChatDrawer(roomState.chat, onSendChat) { chatOpen = false }
        }
        if (standingsOpen && tournament != null) {
            TournamentStandingsDialog(tournament, snapshot?.players.orEmpty()) { standingsOpen = false }
        }
        if (confirmShowCards) {
            AlertDialog(
                onDismissRequest = { confirmShowCards = false },
                title = { Text(stringResource(R.string.show_cards_title)) },
                text = { Text(stringResource(R.string.show_cards_warning)) },
                confirmButton = {
                    Button(onClick = {
                        confirmShowCards = false
                        RoomRuntime.showCards()
                    }) { Text(stringResource(R.string.show_cards_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmShowCards = false }) { Text(stringResource(R.string.close)) }
                },
            )
        }
        confirmAction?.let { action ->
            val allIn = action == "ALL_IN"
            AlertDialog(
                onDismissRequest = { if (!actionPending) confirmAction = null },
                title = {
                    Text(stringResource(if (allIn) R.string.all_in_confirm_title else R.string.fold_check_warning_title))
                },
                text = {
                    Text(
                        if (allIn) stringResource(
                            R.string.all_in_confirm_body,
                            snapshot?.bettingOptions?.allInTo ?: 0,
                        ) else stringResource(R.string.fold_check_warning_body),
                    )
                },
                confirmButton = {
                    Button(
                        enabled = !actionPending && roomState.connected,
                        onClick = {
                            confirmAction = null
                            RoomRuntime.sendAction(action, null)
                        },
                    ) {
                        Text(stringResource(if (allIn) R.string.confirm_all_in else R.string.confirm_fold))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmAction = null }, enabled = !actionPending) {
                        Text(stringResource(R.string.close))
                    }
                },
            )
        }
    }
    }
}

@Composable
private fun TournamentHud(
    tournament: TournamentSnapshot,
    elapsedMillis: Long,
    paused: Boolean,
    onStandings: () -> Unit,
) {
    val nextRemaining = tournament.nextLevelAtActiveMillis?.minus(elapsedMillis)?.coerceAtLeast(0)
    val rebuyRemaining = (tournament.rebuyEndsAtActiveMillis - elapsedMillis).coerceAtLeast(0)
    Row(
        Modifier.fillMaxWidth().cyberPanelStyle(CyberPurple).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(
                    R.string.tournament_level_blinds,
                    tournament.currentLevelIndex + 1,
                    tournament.currentSmallBlind,
                    tournament.currentBigBlind,
                ),
                color = CyberCyan,
                fontWeight = FontWeight.Black,
                fontSize = 12.sp,
            )
            Text(
                when {
                    paused -> stringResource(R.string.tournament_clock_paused)
                    tournament.blindLevelPending -> stringResource(R.string.tournament_level_pending)
                    nextRemaining == null -> stringResource(R.string.tournament_final_level)
                    else -> stringResource(R.string.tournament_next_level, formatTournamentDuration(nextRemaining))
                },
                color = CyberTextMuted,
                fontSize = 10.sp,
            )
        }
        Text(
            if (tournament.rebuysOpen) stringResource(
                R.string.tournament_rebuy_remaining,
                formatTournamentDuration(rebuyRemaining),
            ) else stringResource(R.string.tournament_rebuy_closed),
            color = if (tournament.rebuysOpen) CyberGold else CyberTextMuted,
            fontSize = 10.sp,
            textAlign = TextAlign.Center,
        )
        OutlinedButton(
            onClick = onStandings,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = CyberMagenta),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
            modifier = Modifier.height(38.dp),
        ) { Text(stringResource(R.string.tournament_standings), fontSize = 10.sp) }
    }
}

@Composable
private fun TournamentStandingsDialog(
    tournament: TournamentSnapshot,
    players: List<PublicPlayer>,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Text(
                if (tournament.status == TournamentStatus.COMPLETED) stringResource(R.string.tournament_result)
                else stringResource(R.string.tournament_standings),
            )
        },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 430.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                tournament.championPlayerId?.let { championId ->
                    val champion = players.firstOrNull { it.playerId == championId }?.nickname ?: championId
                    Text(stringResource(R.string.tournament_champion, champion), color = CyberGold, fontWeight = FontWeight.Black)
                }
                tournament.standings.forEach { standing ->
                    val name = players.firstOrNull { it.playerId == standing.playerId }?.nickname ?: standing.playerId
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("#${standing.rank ?: "—"}", color = CyberCyan, modifier = Modifier.width(38.dp))
                        Text(name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${standing.chips}", color = CyberTextMuted)
                        standing.placementSharePercent?.let { Text("  $it%", color = CyberGold, fontWeight = FontWeight.Bold) }
                    }
                }
                Text(stringResource(R.string.tournament_virtual_only), color = CyberTextMuted, fontSize = 10.sp)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun TableHeader(
    roomState: RoomRuntime.UiState,
    soundEnabled: Boolean,
    onToggleSound: () -> Unit,
    onLeave: () -> Unit,
    leaveLabel: String,
    onChat: () -> Unit,
    onPause: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compactHeader = maxWidth < 700.dp
        CyberPanel(
            Modifier.fillMaxWidth().height(if (compactHeader) 96.dp else 58.dp),
            accent = CyberCyan,
            cornerRadius = 0.dp,
        ) {
            if (compactHeader) {
                Column(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 3.dp)) {
                    Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onLeave, modifier = Modifier.weight(1f)) {
                            Text("Ⅱ $leaveLabel", color = CyberTextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp)
                        }
                        TableRoomTitle(roomState, Modifier.weight(1.25f))
                        OutlinedButton(
                            onClick = onChat,
                            modifier = Modifier.weight(1f).height(38.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CyberMagenta),
                        ) { Text("▣ ${stringResource(R.string.chat)}", maxLines = 1, fontSize = 11.sp) }
                    }
                    Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        if (roomState.isHost && roomState.roomRunState != RoomRunState.PAUSED) TextButton(onClick = onPause, modifier = Modifier.weight(1f)) {
                            Text("⏸ ${if (roomState.roomRunState == RoomRunState.PAUSE_PENDING) stringResource(R.string.cancel_pause) else stringResource(R.string.pause_after_hand)}", color = CyberPurple, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp)
                        }
                        TextButton(onClick = onToggleSound, modifier = Modifier.weight(1f)) {
                            Text("${if (soundEnabled) "◉" else "○"} ${stringResource(if (soundEnabled) R.string.sound_on else R.string.sound_off)}", color = CyberTextMuted, maxLines = 1, fontSize = 11.sp)
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onLeave) { Text("Ⅱ $leaveLabel", color = CyberTextMuted) }
                    TableRoomTitle(roomState, Modifier.weight(1f))
                    if (roomState.isHost && roomState.roomRunState != RoomRunState.PAUSED) TextButton(onClick = onPause) {
                        Text("⏸ ${if (roomState.roomRunState == RoomRunState.PAUSE_PENDING) stringResource(R.string.cancel_pause) else stringResource(R.string.pause_after_hand)}", color = CyberPurple)
                    }
                    TextButton(onClick = onToggleSound) {
                        Text("${if (soundEnabled) "◉" else "○"} ${stringResource(if (soundEnabled) R.string.sound_on else R.string.sound_off)}", color = CyberTextMuted)
                    }
                    OutlinedButton(onClick = onChat, colors = ButtonDefaults.outlinedButtonColors(contentColor = CyberMagenta)) { Text("▣ ${stringResource(R.string.chat)}") }
                }
            }
        }
    }
}

@Composable
private fun TableRoomTitle(roomState: RoomRuntime.UiState, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            roomState.roomName.ifBlank { stringResource(R.string.demo_room) },
            color = CyberText,
            fontWeight = FontWeight.Black,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            if (roomState.roomRunState == RoomRunState.PAUSE_PENDING) "◈ ${stringResource(R.string.pause_pending)}" else "◆ ${stringResource(R.string.blinds_short)}",
            color = if (roomState.roomRunState == RoomRunState.PAUSE_PENDING) CyberGold else CyberCyanMuted,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun TableScene(
    roomState: RoomRuntime.UiState,
    secondsRemaining: Int?,
    playback: TablePlaybackState = TablePlaybackState(),
    displayedActions: Map<String, PlayerActionUi> = playback.actions,
) {
    val snapshot = roomState.game
    val seats = if (snapshot != null) snapshot.players.map {
        TableSeatUi(it.playerId, it.nickname, it.seat ?: 0, it.chips, playback.streetBets[it.playerId] ?: 0, it.folded, it.allIn, it.connected, it.cards, it.cardVisibility, it.participationStatus.name)
    } else roomState.players.map { TableSeatUi(it.id, it.nickname, it.seat, 10_000, connected = it.connected) }
    val self = seats.firstOrNull { it.id == roomState.localPlayerId } ?: seats.firstOrNull()
    val ordered = remember(seats, self?.id) {
        if (self == null) emptyList() else seats.sortedBy { it.seat }.let { sorted ->
            val start = sorted.indexOfFirst { it.id == self.id }.coerceAtLeast(0)
            List(sorted.size) { sorted[(start + it) % sorted.size] }
        }
    }
    val opponents = ordered.filterNot { it.id == self?.id }
    val markers = blindMarkers(seats.map(TableSeatUi::seat), snapshot?.dealerSeat)

    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 6.dp)) {
        val landscape = maxWidth > maxHeight
        val compact = maxHeight < 560.dp || maxWidth < 380.dp
        val shortScene = maxHeight < 520.dp
        val tableWidth = if (landscape) maxWidth * .69f else maxWidth * if (maxWidth < 380.dp) .76f else .80f
        val tableHeight = if (landscape) maxHeight * .58f else maxHeight * if (shortScene) .56f else .62f
        Box(
            Modifier.align(Alignment.Center)
                .offset(y = if (landscape || shortScene) 0.dp else 10.dp)
                .size(tableWidth, tableHeight)
                .clip(RoundedCornerShape(50))
                .background(TableFelt).border(2.dp, CyberCyan.copy(alpha = .72f), RoundedCornerShape(50))
                .drawWithCache {
                    val inset = 9.dp.toPx()
                    onDrawBehind {
                        drawRoundRect(
                            CyberPurple.copy(alpha = .55f),
                            topLeft = Offset(inset, inset),
                            size = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2),
                            cornerRadius = CornerRadius(size.height * .42f),
                            style = Stroke(width = 1.dp.toPx()),
                        )
                        drawLine(CyberCyan.copy(alpha = .12f), Offset(size.width * .15f, size.height / 2), Offset(size.width * .85f, size.height / 2))
                    }
                },
        ) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("POT · ${snapshot?.pots?.sum() ?: 0}", color = CyberGold, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(5.dp))
                key(snapshot?.handId) {
                    AnimatedBoard(snapshot?.handId, playback.presentationBoard, compact)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        roomState.roomRunState == RoomRunState.PAUSED -> stringResource(R.string.room_paused)
                        snapshot == null && seats.size < 2 -> stringResource(R.string.waiting_for_players)
                        snapshot == null -> stringResource(R.string.ready_for_first_hand)
                        snapshot.actingPlayerId == self?.id -> stringResource(R.string.your_turn)
                        else -> snapshot.phase
                    }, color = Color.White, style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        PlaybackBanner(
            announcement = playback.currentAnnouncement,
            players = seats,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp),
        )
        FlyingBetChips(
            announcement = playback.currentAnnouncement,
            opponents = opponents,
            localPlayerId = self?.id,
            totalPlayerCount = seats.size,
            orientation = if (landscape) TableOrientation.Landscape else TableOrientation.Portrait,
        )
        AnimatedVisibility(playback.collectingPot, modifier = Modifier.align(Alignment.Center)) {
            CollectingPotTokens()
        }
        if (seats.size in 2..9) {
            val anchors = opponentSeatAnchors(seats.size, if (landscape) TableOrientation.Landscape else TableOrientation.Portrait)
            opponents.forEachIndexed { index, player ->
                val anchor = anchors[index]
                val x = ((anchor.x - .5f) * maxWidth.value).dp
                val y = ((anchor.y - .5f) * maxHeight.value).dp
                PlayerSeat(
                    player = player,
                    marker = markers[player.seat],
                    showCardBacks = snapshot != null && player.id != self?.id,
                    modifier = Modifier.align(Alignment.Center).offset(x, y),
                    compact = compact,
                    active = player.id == snapshot?.actingPlayerId,
                    secondsRemaining = secondsRemaining.takeIf { player.id == snapshot?.actingPlayerId },
                    lastAction = null,
                )
                displayedActions[player.id]?.let { action ->
                    val actionX = ((anchor.x - .5f) * maxWidth.value * .43f).dp
                    val actionY = ((anchor.y - .5f) * maxHeight.value * .43f).dp
                    OpponentActionBadge(
                        action = action,
                        modifier = Modifier.align(Alignment.Center).offset(actionX, actionY),
                    )
                }
                if (player.streetBet > 0) {
                    val betX = ((anchor.x - .5f) * maxWidth.value * .62f).dp
                    val betY = ((anchor.y - .5f) * maxHeight.value * .62f).dp
                    StreetBet(player.streetBet, Modifier.align(Alignment.Center).offset(betX, betY))
                }
            }
        }
    }
}

@Composable
private fun OpponentActionBadge(action: PlayerActionUi, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        androidx.compose.animation.AnimatedContent(
            targetState = action,
            contentKey = { it.sequence },
            transitionSpec = {
                (fadeIn(androidx.compose.animation.core.tween(180)) + androidx.compose.animation.scaleIn(initialScale = .82f))
                    .togetherWith(fadeOut(androidx.compose.animation.core.tween(120)))
            },
            label = "persistent-opponent-action",
        ) { current -> PlayerActionLabel(current) }
    }
}

@Composable
private fun PlaybackBanner(announcement: PlaybackAnnouncement?, players: List<TableSeatUi>, modifier: Modifier) {
    AnimatedVisibility(announcement != null, modifier = modifier, enter = fadeIn(), exit = fadeOut()) {
        val text = when (val current = announcement) {
            is PlaybackAnnouncement.PlayerActed -> {
                val name = players.firstOrNull { it.id == current.playerId }?.nickname ?: current.playerId
                val amount = current.action.amount ?: 0
                when (current.action.action.uppercase()) {
                    "CHECK" -> stringResource(R.string.announcement_check, name)
                    "CALL" -> stringResource(R.string.announcement_call, name, amount)
                    "BET" -> stringResource(R.string.announcement_bet, name, amount)
                    "RAISE" -> stringResource(R.string.announcement_raise, name, amount)
                    "FOLD" -> stringResource(R.string.announcement_fold, name)
                    "ALL_IN", "ALLIN" -> stringResource(R.string.announcement_all_in, name)
                    else -> "$name · ${current.action.action}"
                }
            }
            is PlaybackAnnouncement.StreetDealt -> when (current.street.uppercase()) {
                "FLOP" -> stringResource(R.string.announcement_flop)
                "TURN" -> stringResource(R.string.announcement_turn)
                "RIVER" -> stringResource(R.string.announcement_river)
                else -> stringResource(R.string.announcement_next_street)
            }
            is PlaybackAnnouncement.PotAwarded -> {
                val winners = current.awards.entries.joinToString { (id, amount) ->
                    val name = players.firstOrNull { it.id == id }?.nickname ?: id
                    "$name +$amount"
                }
                stringResource(R.string.announcement_pot_awarded, winners)
            }
            PlaybackAnnouncement.HandCompleted -> stringResource(R.string.announcement_hand_completed)
            null -> ""
        }
        Surface(color = Color(0xEE102B23), shape = RoundedCornerShape(50), border = androidx.compose.foundation.BorderStroke(1.dp, TableGold)) {
            Text(text, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = CyberGold, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        }
    }
}

@Composable
private fun FlyingBetChips(
    announcement: PlaybackAnnouncement?,
    opponents: List<TableSeatUi>,
    localPlayerId: String?,
    totalPlayerCount: Int,
    orientation: TableOrientation,
) {
    val acted = announcement as? PlaybackAnnouncement.PlayerActed ?: return
    val action = acted.action.action.uppercase()
    if (action in setOf("CHECK", "FOLD") || (acted.action.amount ?: 0L) <= 0L) return
    val progress = remember(acted.action.sequence) { Animatable(0f) }
    LaunchedEffect(acted.action.sequence) {
        if (ValueAnimator.areAnimatorsEnabled()) progress.animateTo(1f, tween(220))
        else progress.snapTo(1f)
    }
    Box(Modifier.fillMaxSize().drawWithCache {
        val anchors = if (totalPlayerCount in 2..9) opponentSeatAnchors(totalPlayerCount, orientation) else emptyList()
        val opponentIndex = opponents.indexOfFirst { it.id == acted.playerId }
        val start = if (acted.playerId == localPlayerId) {
            Offset(size.width * .5f, size.height * .94f)
        } else {
            val anchor = anchors.getOrNull(opponentIndex)
            anchor?.let { Offset(size.width * it.x, size.height * it.y) }
        }
        val end = start?.let {
            if (acted.playerId == localPlayerId) Offset(size.width * .5f, size.height * .78f)
            else Offset(
                size.width * (.5f + (it.x / size.width - .5f) * .62f),
                size.height * (.5f + (it.y / size.height - .5f) * .62f),
            )
        }
        onDrawBehind {
            if (start != null && end != null) repeat(3) { index ->
                val p = (progress.value - index * .07f).coerceIn(0f, 1f)
                val arc = sin(PI.toFloat() * p) * 12.dp.toPx()
                val point = Offset(start.x + (end.x - start.x) * p, start.y + (end.y - start.y) * p - arc)
                drawCircle(if (index % 2 == 0) CyberGold else CyberMagenta, 6.dp.toPx(), point)
                drawCircle(CyberText.copy(alpha = .78f), 3.dp.toPx(), point, style = Stroke(1.dp.toPx()))
            }
        }
    })
}

@Composable
private fun CollectingPotTokens() {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (ValueAnimator.areAnimatorsEnabled()) progress.animateTo(1f, tween(TableActionPlaybackCoordinator.DEFAULT_COLLECT_POT_DURATION_MILLIS.toInt()))
        else progress.snapTo(1f)
    }
    Box(Modifier.size(150.dp).drawWithCache {
        val center = Offset(size.width / 2f, size.height / 2f)
        val starts = arrayOf(
            Offset(size.width * .12f, size.height * .18f),
            Offset(size.width * .88f, size.height * .18f),
            Offset(size.width * .12f, size.height * .82f),
            Offset(size.width * .88f, size.height * .82f),
        )
        onDrawBehind {
            starts.forEachIndexed { index, start ->
                val p = progress.value
                val point = Offset(start.x + (center.x - start.x) * p, start.y + (center.y - start.y) * p)
                drawCircle(if (index % 2 == 0) CyberGold else CyberMagenta, 6.dp.toPx(), point)
                drawCircle(CyberText.copy(alpha = .75f), 3.dp.toPx(), point, style = Stroke(1.dp.toPx()))
            }
        }
    })
}

@Composable
private fun PlayerSeat(
    player: TableSeatUi,
    marker: String?,
    showCardBacks: Boolean,
    modifier: Modifier,
    compact: Boolean,
    active: Boolean,
    secondsRemaining: Int?,
    lastAction: PlayerActionUi?,
) {
    val width = if (compact) 88.dp else 104.dp
    val height = if (compact) 96.dp else 110.dp
    Column(
        modifier.width(width).height(height).graphicsLayer { alpha = if (player.folded) .42f else 1f }.clip(RoundedCornerShape(13.dp))
            .background(if (active) Color(0xF2142944) else CyberSurface)
            .border(if (active) 2.dp else 1.dp, if (active) CyberCyan else CyberPurple.copy(alpha = .55f), RoundedCornerShape(13.dp))
            .padding(vertical = if (compact) 4.dp else 6.dp, horizontal = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CountdownAvatar(player.nickname.take(1).uppercase().ifBlank { "?" }, active, player.connected, secondsRemaining, compact)
            if (showCardBacks) {
                Spacer(Modifier.width(3.dp))
                AnimatedOpponentHoleCards(
                    cards = player.cards,
                    revealed = player.cardVisibility == CardVisibility.SHOWDOWN || player.cardVisibility == CardVisibility.VOLUNTARY,
                    compact = compact,
                )
            }
        }
        Text(player.nickname, color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("● ${player.chips}", color = if (active) CyberGold else Color(0xFF9FC2B6), fontSize = 10.sp)
        Box(Modifier.fillMaxWidth().height(20.dp), contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedContent(
                targetState = lastAction,
                contentKey = { it?.sequence ?: -1L },
                transitionSpec = {
                    (fadeIn(androidx.compose.animation.core.tween(140)) + androidx.compose.animation.slideInVertically { it / 3 })
                        .togetherWith(fadeOut(androidx.compose.animation.core.tween(100)))
                },
                label = "player-action",
            ) { current -> current?.let { PlayerActionLabel(it) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            marker?.let { SeatTag("◆ $it", CyberGold) }
            when (seatStatus(player)) {
                SeatStatus.Folded -> FoldBar()
                SeatStatus.AllIn -> SeatTag("⚡ ALL IN", CyberMagenta)
                SeatStatus.Offline -> SeatTag("○ OFFLINE", CyberTextMuted)
                SeatStatus.SittingOut -> SeatTag("Ⅱ ${player.participation.orEmpty().replace('_', ' ')}", CyberGold)
                SeatStatus.Ready -> if (active) SeatTag("▶ TURN", CyberCyan)
            }
        }
    }
}

@Composable
private fun CountdownAvatar(initial: String, active: Boolean, connected: Boolean, seconds: Int?, compact: Boolean) {
    val size = if (compact) 27.dp else 32.dp
    Box(
        Modifier.size(size).drawWithCache {
            onDrawBehind {
                drawCircle(if (connected) Color(0xFF10324A) else Color(0xFF30394A))
                if (active && seconds != null) drawArc(
                    CyberCyan, -90f, 360f * (seconds.coerceIn(0, 20) / 20f), false,
                    style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Text(initial, color = CyberText, fontWeight = FontWeight.Bold, fontSize = 12.sp)
    }
}

@Composable
private fun PlayerActionLabel(action: PlayerActionUi) {
    val text = when (action.action.uppercase()) {
        "CHECK" -> stringResource(R.string.action_check)
        "CALL" -> stringResource(R.string.action_call_amount, action.amount ?: 0)
        "BET" -> stringResource(R.string.action_bet_to, action.amount ?: 0)
        "RAISE" -> stringResource(R.string.action_raise_to, action.amount ?: 0)
        "FOLD" -> stringResource(R.string.action_fold)
        "ALL_IN", "ALLIN" -> stringResource(R.string.action_all_in)
        else -> action.action
    }
    Surface(
        color = Color(0xE82A443B),
        shape = RoundedCornerShape(4.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, TableGold.copy(alpha = .6f)),
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            color = CyberGold,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun FoldBar() {
    Text(
        "FOLD",
        Modifier.fillMaxWidth().background(Color(0xFFE9F1EE), RoundedCornerShape(2.dp)).padding(vertical = 1.dp),
        color = Color(0xFF111916),
        fontSize = 8.sp,
        fontWeight = FontWeight.Black,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun SeatTag(text: String, color: Color) {
    Text(text, Modifier.background(color.copy(alpha = .18f), RoundedCornerShape(3.dp)).padding(horizontal = 3.dp), color = color, fontSize = 8.sp, fontWeight = FontWeight.Bold)
}

@Composable
private fun StreetBet(amount: Long, modifier: Modifier) {
    Surface(
        modifier.widthIn(min = 48.dp, max = 68.dp).height(24.dp),
        color = Color(0xE80B211B),
        shape = RoundedCornerShape(50),
        border = androidx.compose.foundation.BorderStroke(1.dp, TableGold.copy(alpha = .7f)),
    ) {
        androidx.compose.animation.AnimatedContent(
            targetState = amount,
            transitionSpec = {
                (fadeIn(androidx.compose.animation.core.tween(140)) + androidx.compose.animation.slideInVertically { it / 2 })
                    .togetherWith(fadeOut(androidx.compose.animation.core.tween(100)))
            },
            contentAlignment = Alignment.Center,
            label = "street-bet",
        ) { value ->
            Text("● $value", color = CyberGold, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun SelfPanel(
    player: PublicPlayer?,
    board: List<String>,
    streetBet: Long,
    action: PlayerActionUi?,
    canShow: Boolean,
    onShow: () -> Unit,
) {
    CyberPanel(
        Modifier.fillMaxWidth().height(112.dp).padding(horizontal = 8.dp),
        accent = CyberPurple,
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SelfHoleCards(
                cards = player?.cards.orEmpty(),
                board = board,
                canShow = canShow,
                onShow = onShow,
                modifier = Modifier.width(108.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Text(player?.nickname ?: "—", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(
                    stringResource(R.string.self_stack, player?.chips ?: 0),
                    color = Color(0xFFB8D3C9), fontSize = 12.sp,
                )
                Text(
                    stringResource(R.string.self_street_bet, streetBet),
                    color = CyberGold, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                )
                Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.CenterStart) {
                    androidx.compose.animation.AnimatedContent(
                        targetState = action,
                        contentKey = { it?.sequence ?: -1L },
                        transitionSpec = {
                            (fadeIn(androidx.compose.animation.core.tween(140)) + androidx.compose.animation.slideInVertically { it / 3 })
                                .togetherWith(fadeOut(androidx.compose.animation.core.tween(100)))
                        },
                        label = "self-action",
                    ) { current -> current?.let { PlayerActionLabel(it) } }
                }
            }
        }
    }
}

@Composable
private fun SelfHoleCards(cards: List<String?>, board: List<String>, canShow: Boolean, onShow: () -> Unit, modifier: Modifier) {
    val parsedHole = cards.filterNotNull().mapNotNull(::parseProtocolCard)
    val parsedBoard = board.mapNotNull(::parseProtocolCard)
    val category = if (parsedHole.size == 2 && parsedBoard.size == board.size) HandEvaluator.visibleCategory(parsedHole + parsedBoard) else null
    Column(
        modifier.then(if (canShow) Modifier.clickable(onClick = onShow) else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        category?.let { Surface(shape = RoundedCornerShape(50), color = Color(0xE6143B31)) { Text(handCategoryLabel(it), Modifier.padding(horizontal = 12.dp, vertical = 3.dp), color = CyberGold, fontWeight = FontWeight.Bold, fontSize = 11.sp) } }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(2) { index -> cards.getOrNull(index)?.let { HoleCardFace(it) } ?: HoleCardBack() }
        }
        if (canShow) Text(
            stringResource(R.string.tap_to_show_cards),
            color = CyberGold, fontSize = 10.sp, fontWeight = FontWeight.Bold,
        )
    }
}

private fun parseProtocolCard(code: String): Card? {
    if (code.length !in 2..3) return null
    val rank = when (code.dropLast(1).uppercase()) {
        "2" -> Rank.TWO; "3" -> Rank.THREE; "4" -> Rank.FOUR; "5" -> Rank.FIVE; "6" -> Rank.SIX; "7" -> Rank.SEVEN
        "8" -> Rank.EIGHT; "9" -> Rank.NINE; "10", "T" -> Rank.TEN; "J" -> Rank.JACK; "Q" -> Rank.QUEEN; "K" -> Rank.KING; "A" -> Rank.ACE
        else -> return null
    }
    val suit = when (code.last().lowercaseChar()) { 'c' -> Suit.CLUBS; 'd' -> Suit.DIAMONDS; 'h' -> Suit.HEARTS; 's' -> Suit.SPADES; else -> return null }
    return Card(rank, suit)
}

@Composable
private fun handCategoryLabel(category: HandCategory) = stringResource(when (category) {
    HandCategory.HIGH_CARD -> R.string.hand_high_card; HandCategory.ONE_PAIR -> R.string.hand_one_pair
    HandCategory.TWO_PAIR -> R.string.hand_two_pair; HandCategory.THREE_OF_A_KIND -> R.string.hand_three_kind
    HandCategory.STRAIGHT -> R.string.hand_straight; HandCategory.FLUSH -> R.string.hand_flush
    HandCategory.FULL_HOUSE -> R.string.hand_full_house; HandCategory.FOUR_OF_A_KIND -> R.string.hand_four_kind
    HandCategory.STRAIGHT_FLUSH -> R.string.hand_straight_flush
})

@Composable
private fun PreGameActionBar(canStart: Boolean, canAddAi: Boolean, onStart: () -> Unit, onAddAi: () -> Unit) {
    Column(Modifier.fillMaxWidth().cyberPanelStyle().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (canStart) Button(onClick = onStart, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.start_first_hand), fontWeight = FontWeight.Bold) }
        else Text(stringResource(R.string.waiting_for_players), color = Color(0xFFB8CBC4), modifier = Modifier.padding(12.dp))
        if (canAddAi) TextButton(onClick = onAddAi) { Text("♠  ${stringResource(R.string.add_ai_test_player)}") }
    }
}

@Composable
private fun RoomPausedBar(isHost: Boolean, onResume: () -> Unit) {
    Column(Modifier.fillMaxWidth().cyberPanelStyle().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.room_paused), color = Color(0xFFFFC766), fontWeight = FontWeight.Bold)
        if (isHost) Button(onClick = onResume, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.resume_room)) }
        else Text(stringResource(R.string.waiting_host_resume), color = Color(0xFFB8CBC4), modifier = Modifier.padding(8.dp))
    }
}

@Composable
private fun WaitingPlayerBar(actingName: String?, participation: String?) {
    Column(
        Modifier.fillMaxWidth().cyberPanelStyle().padding(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            if (!participationAllowsAction(participation)) stringResource(R.string.waiting_next_hand)
            else actingName?.let { stringResource(R.string.waiting_for_player, it) }
                ?: stringResource(R.string.waiting_for_players),
            color = Color(0xFFB8CBC4),
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun SettlementBar(
    settlement: SettlementUi?,
    players: List<PublicPlayer>,
    nextHandSeconds: Int?,
    canStartNextHand: Boolean,
    canSave: Boolean,
    localPlayerId: String?,
    roomConfig: RoomConfig,
    tournament: TournamentSnapshot?,
    refillRequests: List<RefillRequestView>,
    systemNotices: List<SystemNotice>,
    isHost: Boolean,
    commandPending: Boolean,
    onRequestRefill: (Long) -> Boolean,
    onDecideRefill: (String, Boolean) -> Boolean,
    onSave: () -> Boolean,
    onNextHand: () -> Unit,
) {
    val self = players.firstOrNull { it.playerId == localPlayerId }
    val selfRequest = refillRequests.lastOrNull {
        it.playerId == localPlayerId && it.state == RefillRequestState.PENDING
    }
    var refillAmount by rememberSaveable(localPlayerId, roomConfig.initialStack) {
        mutableStateOf((roomConfig.tournament?.rebuyAmount ?: roomConfig.initialStack).toString())
    }
    val refillValue = refillAmount.toLongOrNull()?.takeIf { it in 100..com.friendholdem.protocol.Protocol.MAX_CHIPS }
    Column(
        Modifier.fillMaxWidth().heightIn(max = 340.dp).cyberPanelStyle(CyberGold)
            .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(stringResource(R.string.hand_settlement), color = CyberGold, fontWeight = FontWeight.Black)
        if (settlement?.awards.isNullOrEmpty()) {
            Text(stringResource(R.string.settlement_pending), color = Color(0xFFB8CBC4), fontSize = 12.sp)
        } else {
            Text(
                settlement!!.awards.entries.joinToString("  ·  ") { (id, amount) ->
                    val name = players.firstOrNull { it.playerId == id }?.nickname ?: id
                    "$name +$amount"
                },
                color = CyberGold,
                fontWeight = FontWeight.Bold,
            )
        }
        systemNotices.lastOrNull()?.let { notice ->
            val name = players.firstOrNull { it.playerId == notice.playerId }?.nickname ?: notice.playerId.orEmpty()
            val messageId = when (notice.key) {
                "refill_approved_1" -> R.string.refill_approved_1
                "refill_approved_2" -> R.string.refill_approved_2
                "refill_approved_3" -> R.string.refill_approved_3
                "refill_approved_4" -> R.string.refill_approved_4
                else -> R.string.refill_approved_5
            }
            Text(
                stringResource(messageId, name, notice.amount ?: 0),
                color = CyberCyan,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            )
        }
        if (self?.chips == 0L && (tournament == null || tournament.rebuysOpen)) {
            if (selfRequest != null) {
                Text(
                    stringResource(R.string.refill_waiting_approval),
                    color = CyberGold,
                    fontWeight = FontWeight.Bold,
                )
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = refillAmount,
                        onValueChange = { if (roomConfig.tournament == null) refillAmount = it.filter(Char::isDigit).take(10) },
                        modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.refill_amount)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        enabled = roomConfig.tournament == null,
                    )
                    ActionButton(
                        stringResource(R.string.request_refill),
                        CyberPurple,
                        Modifier.weight(1f),
                        !commandPending && refillValue != null,
                    ) { refillValue?.let(onRequestRefill) }
                }
            }
        }
        val pendingRefills = refillRequests.filter { it.state == RefillRequestState.PENDING }
        if (isHost && pendingRefills.isNotEmpty()) {
            Text(stringResource(R.string.refill_requests_title), color = CyberMagenta, fontWeight = FontWeight.Black)
            pendingRefills.forEach { request ->
                val name = players.firstOrNull { it.playerId == request.playerId }?.nickname ?: request.playerId
                Column(Modifier.fillMaxWidth().cyberPanelStyle(CyberPurple).padding(7.dp)) {
                    Text(stringResource(R.string.refill_request_line, name, request.amount), color = CyberText)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        ActionButton(
                            stringResource(R.string.reject),
                            Color(0xFF354052),
                            Modifier.weight(1f),
                            !commandPending,
                        ) { onDecideRefill(request.requestId, false) }
                        ActionButton(
                            stringResource(R.string.approve),
                            CyberCyan,
                            Modifier.weight(1f),
                            !commandPending,
                        ) { onDecideRefill(request.requestId, true) }
                    }
                }
            }
        }
        if (canSave) {
            OutlinedButton(onClick = { onSave() }, colors = ButtonDefaults.outlinedButtonColors(contentColor = CyberCyan)) {
                Text("▣ ${stringResource(R.string.save_and_pause)}")
            }
        }
        if (nextHandSeconds != null && nextHandSeconds > 0) {
            Text(stringResource(R.string.next_hand_countdown, nextHandSeconds), color = CyberGold)
        } else if (canStartNextHand) {
            ActionButton(stringResource(R.string.next_hand), Color(0xFF087A91), Modifier.fillMaxWidth(), true, onNextHand)
        } else {
            Text(stringResource(R.string.waiting_for_host), color = Color(0xFFB8CBC4), fontSize = 12.sp)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionBar(
    legalActions: List<String>,
    bettingOptions: BettingOptionsPayload?,
    pot: Long,
    secondsRemaining: Int?,
    interactionsEnabled: Boolean,
    pending: Boolean,
    rejectionCode: String?,
    onAction: (String, Long?) -> Unit,
) {
    val legal = legalActions.toSet()
    val aggressive = if ("BET" in legal) "BET" else "RAISE"
    var raiseExpanded by rememberSaveable(bettingOptions?.minRaiseTo, bettingOptions?.maxRaiseTo) { mutableStateOf(false) }
    var amountInput by rememberSaveable(bettingOptions?.minRaiseTo, bettingOptions?.maxRaiseTo) { mutableStateOf(bettingOptions?.minRaiseTo?.toString().orEmpty()) }
    val validAmount = validRaiseAmount(amountInput, bettingOptions?.minRaiseTo, bettingOptions?.maxRaiseTo)
    Column(Modifier.fillMaxWidth().cyberPanelStyle(CyberMagenta).padding(horizontal = 10.dp, vertical = 8.dp)) {
        when {
            pending -> Text(
                stringResource(R.string.action_submitted),
                color = CyberGold,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 6.dp),
            )
            !interactionsEnabled -> Text(
                stringResource(R.string.playing_table_action),
                color = CyberGold,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 6.dp),
            )
            secondsRemaining != null && bettingOptions != null -> Text(
                stringResource(R.string.action_countdown, secondsRemaining),
                color = CyberGold,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 6.dp),
            )
        }
        rejectionCode?.let {
            Text(
                stringResource(R.string.action_rejected, it),
                color = CyberDanger,
                fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth().padding(bottom = 5.dp),
                textAlign = TextAlign.Center,
            )
        }
        if (raiseExpanded && bettingOptions != null) {
            Text(stringResource(R.string.raise_context, pot, bettingOptions.currentBet, bettingOptions.minRaiseTo ?: 0, bettingOptions.maxRaiseTo ?: 0), color = Color(0xFFB8CBC4), style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.height(5.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(amountInput, { amountInput = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text(stringResource(R.string.raise_to)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = amountInput.isNotEmpty() && validAmount == null)
                ActionButton(stringResource(R.string.confirm_raise), CyberMagenta, Modifier.weight(.8f), interactionsEnabled && validAmount != null) { onAction(aggressive, validAmount); raiseExpanded = false }
            }
            Spacer(Modifier.height(7.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("33%" to bettingOptions?.pot33AmountTo, "66%" to bettingOptions?.pot66AmountTo, "100%" to bettingOptions?.pot100AmountTo).forEach { (label, amount) ->
                OutlinedButton(
                    onClick = { amount?.let { onAction(aggressive, it) } },
                    modifier = Modifier.weight(1f).height(48.dp),
                    enabled = interactionsEnabled && aggressive in legal && amount != null,
                    shape = RoundedCornerShape(9.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 3.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(label, fontSize = 12.sp, lineHeight = 13.sp, fontWeight = FontWeight.Black)
                        Text(
                            amount?.toString() ?: "—",
                            fontSize = 10.sp,
                            lineHeight = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            ActionButton(stringResource(R.string.fold), Color(0xFF354052), Modifier.weight(1f), interactionsEnabled && "FOLD" in legal) { onAction("FOLD", null) }
            ActionButton(stringResource(R.string.check), Color(0xFF087A91), Modifier.weight(1f), interactionsEnabled && "CHECK" in legal) { onAction("CHECK", null) }
            ActionButton(stringResource(R.string.call_value, bettingOptions?.callAmount ?: 0), CyberPurple, Modifier.weight(1f), interactionsEnabled && "CALL" in legal) { onAction("CALL", null) }
        }
        Spacer(Modifier.height(7.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            ActionButton(if (aggressive == "BET") stringResource(R.string.bet_exact) else stringResource(R.string.raise_exact), CyberMagenta, Modifier.weight(2f), interactionsEnabled && aggressive in legal && bettingOptions?.minRaiseTo != null) { raiseExpanded = !raiseExpanded }
            ActionButton(
                stringResource(R.string.all_in_value, bettingOptions?.allInTo ?: 0),
                CyberDanger,
                Modifier.weight(1f),
                interactionsEnabled && "ALL_IN" in legal && bettingOptions != null,
            ) { onAction("ALL_IN", null) }
        }
    }
}

@Composable
private fun ActionButton(label: String, color: Color, modifier: Modifier, enabled: Boolean, action: () -> Unit) {
    Button(action, modifier.height(48.dp), enabled = enabled, shape = RoundedCornerShape(10.dp), colors = ButtonDefaults.buttonColors(containerColor = color), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 5.dp)) {
        Text(label, fontWeight = FontWeight.Bold, fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 2)
    }
}

@Composable
private fun ChatDrawer(messages: List<RoomRuntime.LobbyChat>, onSend: (String) -> Unit, onClose: () -> Unit) {
    var draft by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxHeight().fillMaxWidth(.82f).widthIn(max = 370.dp).background(MaterialTheme.colorScheme.surface).imePadding().padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) { Text(stringResource(R.string.table_chat), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } }
        HorizontalDivider()
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            messages.forEach { message -> Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)).padding(10.dp)) { Text(message.sender, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold); Text(message.text) } }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(draft, { draft = it.take(120) }, Modifier.weight(1f), placeholder = { Text(stringResource(R.string.message_hint)) }, singleLine = true)
            Spacer(Modifier.width(8.dp)); Button({ if (draft.isNotBlank()) { onSend(draft.trim()); draft = "" } }, enabled = draft.isNotBlank()) { Text(stringResource(R.string.send)) }
        }
    }
}
