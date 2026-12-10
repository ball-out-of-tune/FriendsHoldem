package com.friendholdem.lan.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.friendholdem.lan.R
import com.friendholdem.lan.network.RoomRuntime
import com.friendholdem.lan.ui.components.CyberCard
import com.friendholdem.lan.ui.components.CyberPrimaryButton
import com.friendholdem.lan.ui.components.CyberScaffold
import com.friendholdem.lan.ui.components.CyberScrollContent
import com.friendholdem.lan.ui.components.CyberStatusBadge
import com.friendholdem.lan.ui.components.isExpandedWindow
import com.friendholdem.lan.ui.theme.CyberDimensions
import com.friendholdem.lan.ui.theme.CyberSpacing
import com.friendholdem.protocol.RoomConfig
import com.friendholdem.protocol.RoomGameMode
import com.friendholdem.tournament.SmallTournamentPreset
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class HostingMode { LAN, PUBLIC }

@Composable
private fun RoomPage(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    CyberScaffold(title = title, onBack = onBack, backLabel = stringResource(R.string.back)) { insets ->
        CyberScrollContent(contentPadding = insets, maxWidth = CyberDimensions.formMax) { content() }
    }
}

@Composable
fun CreateRoomScreen(nickname: String, onBack: () -> Unit, onCreate: suspend (String, HostingMode, RoomConfig) -> Boolean) {
    var roomName by rememberSaveable { mutableStateOf("") }
    var hostingName by rememberSaveable { mutableStateOf(HostingMode.PUBLIC.name) }
    var modeName by rememberSaveable { mutableStateOf(RoomGameMode.CASUAL.name) }
    var tournamentPreset by rememberSaveable { mutableStateOf(false) }
    var stack by rememberSaveable { mutableStateOf("1000") }
    var creating by remember { mutableStateOf(false) }
    var createFailed by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val mode = runCatching { RoomGameMode.valueOf(modeName) }.getOrDefault(RoomGameMode.CASUAL)
    val hosting = runCatching { HostingMode.valueOf(hostingName) }.getOrDefault(HostingMode.PUBLIC)
    val expanded = isExpandedWindow()
    RoomPage(stringResource(R.string.create_room), onBack) {
        CyberCard(Modifier.fillMaxWidth()) {
            FieldLabel(stringResource(R.string.hosting_mode))
            if (expanded) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CyberSpacing.sm)) {
                    HostingOption(hosting == HostingMode.LAN, stringResource(R.string.hosting_lan), stringResource(R.string.hosting_lan_desc), Modifier.weight(1f)) { hostingName = HostingMode.LAN.name }
                    HostingOption(hosting == HostingMode.PUBLIC, stringResource(R.string.hosting_public), stringResource(R.string.hosting_public_desc), Modifier.weight(1f)) { hostingName = HostingMode.PUBLIC.name }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(CyberSpacing.sm)) {
                    HostingOption(hosting == HostingMode.LAN, stringResource(R.string.hosting_lan), stringResource(R.string.hosting_lan_desc), Modifier.fillMaxWidth()) { hostingName = HostingMode.LAN.name }
                    HostingOption(hosting == HostingMode.PUBLIC, stringResource(R.string.hosting_public), stringResource(R.string.hosting_public_desc), Modifier.fillMaxWidth()) { hostingName = HostingMode.PUBLIC.name }
                }
            }
            Spacer(Modifier.height(CyberSpacing.lg))
            OutlinedTextField(
                roomName,
                { roomName = it.take(28) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.room_name)) },
                placeholder = { Text(stringResource(R.string.room_name_hint, nickname)) },
                singleLine = true,
            )
            Spacer(Modifier.height(CyberSpacing.lg))
            FieldLabel(stringResource(R.string.game_mode))
            ModeOption(RoomGameMode.CASUAL, mode, stringResource(R.string.casual_mode), stringResource(R.string.casual_desc)) {
                modeName = it.name; tournamentPreset = false
            }
            ModeOption(RoomGameMode.KNOCKOUT, mode, stringResource(R.string.knockout_mode), stringResource(R.string.knockout_desc)) {
                modeName = it.name; tournamentPreset = false
            }
            HostingOption(
                selected = tournamentPreset,
                title = stringResource(R.string.small_tournament_mode),
                detail = stringResource(R.string.small_tournament_desc),
                modifier = Modifier.fillMaxWidth(),
            ) {
                focusManager.clearFocus(force = true)
                tournamentPreset = true
                modeName = RoomGameMode.KNOCKOUT.name
            }
            AnimatedVisibility(
                visible = tournamentPreset,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Column {
                    Spacer(Modifier.height(CyberSpacing.sm))
                    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                        Text(
                            stringResource(R.string.small_tournament_schedule),
                            Modifier.padding(CyberSpacing.sm),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            Spacer(Modifier.height(CyberSpacing.md))
            OutlinedTextField(
                if (tournamentPreset) "10000" else stack,
                { if (!tournamentPreset) stack = it.filter(Char::isDigit).take(6) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.starting_chips)) },
                suffix = { Text(stringResource(R.string.chips)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                readOnly = tournamentPreset,
            )
            Spacer(Modifier.height(CyberSpacing.sm))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CyberSpacing.sm)) {
                InfoPill(
                    if (tournamentPreset) stringResource(R.string.tournament_opening_blinds)
                    else stringResource(R.string.blinds_value),
                    Modifier.weight(1f),
                )
                InfoPill(
                    if (tournamentPreset) stringResource(R.string.tournament_max_players)
                    else stringResource(R.string.players_value),
                    Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(CyberSpacing.lg))
            CyberPrimaryButton(
                if (creating) stringResource(R.string.creating_room) else stringResource(R.string.create_and_wait),
                {
                    if (!creating) scope.launch {
                        creating = true
                        try {
                            val initialStack = stack.toLongOrNull() ?: 1_000L
                            val config = if (tournamentPreset) SmallTournamentPreset.roomConfig()
                            else RoomConfig(gameMode = mode, initialStack = initialStack)
                            createFailed = !onCreate(
                                roomName.ifBlank { nickname },
                                hosting,
                                config,
                            )
                        } catch (_: Exception) {
                            createFailed = true
                        } finally {
                            creating = false
                        }
                    }
                },
                tournamentPreset || stack.toIntOrNull()?.let { it >= 100 } == true,
                loading = creating,
            )
            if (createFailed) {
                Text(
                    stringResource(R.string.create_room_failed),
                    Modifier.fillMaxWidth().padding(top = CyberSpacing.sm),
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun HostingOption(selected: Boolean, title: String, detail: String, modifier: Modifier, onSelect: () -> Unit) {
    Card(
        modifier.clickable(onClick = onSelect).border(
            if (selected) 2.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
            MaterialTheme.shapes.small,
        ),
        colors = CardDefaults.cardColors(containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.fillMaxWidth().padding(CyberSpacing.sm), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (selected) "✓" else "○", color = MaterialTheme.colorScheme.primary, fontSize = 20.sp)
            Text(title, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(detail, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun ModeOption(value: RoomGameMode, selected: RoomGameMode, title: String, detail: String, onSelect: (RoomGameMode) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { onSelect(value) }.padding(vertical = CyberSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = value == selected, onClick = { onSelect(value) })
        Column {
            Text(title, fontWeight = FontWeight.Medium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun JoinRoomScreen(
    initialAddress: String = "",
    initialRoomId: String? = null,
    initialAdmissionToken: String? = null,
    onBack: () -> Unit,
    onResolveInvite: suspend (String) -> Boolean,
    onJoin: suspend (String, String?, String?) -> Boolean,
) {
    var inviteCode by rememberSaveable { mutableStateOf("") }
    var resolvingPublic by remember { mutableStateOf(false) }
    var publicLookupFailed by rememberSaveable { mutableStateOf(false) }
    var joining by remember { mutableStateOf(false) }
    var joinFailed by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable(initialAddress) { mutableStateOf(initialAddress) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun join(target: String, roomId: String?, token: String?) {
        if (joining) return
        scope.launch {
            joining = true
            joinFailed = !onJoin(target, roomId, token)
            joining = false
        }
    }
    val discoveredRooms by produceState(initialValue = emptyList<com.friendholdem.network.DiscoveredRoom>(), context) {
        RoomRuntime.discover(context).collect { rooms -> value = rooms.takeLast(16) }
    }
    val matches = if (inviteCode.length == 6) discoveredRooms.filter { it.inviteCode == inviteCode } else discoveredRooms
    LaunchedEffect(inviteCode, matches.size) {
        publicLookupFailed = false
        resolvingPublic = false
        if (inviteCode.length == 6 && matches.isEmpty()) {
            delay(5_000)
            if (matches.isEmpty()) {
                resolvingPublic = true
                publicLookupFailed = !onResolveInvite(inviteCode)
                resolvingPublic = false
            }
        }
    }
    RoomPage(stringResource(R.string.join_room), onBack) {
        CyberCard(Modifier.fillMaxWidth()) {
            FieldLabel(stringResource(R.string.invite_code))
            Text(stringResource(R.string.invite_auto_lookup), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(CyberSpacing.sm))
            OutlinedTextField(
                inviteCode,
                { inviteCode = it.filter(Char::isDigit).take(6) },
                Modifier.fillMaxWidth(),
                placeholder = { Text("123456") },
                supportingText = { Text(stringResource(R.string.invite_code_help)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Spacer(Modifier.height(CyberSpacing.md))
            when {
                resolvingPublic -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CyberSpacing.sm)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.secondary)
                    Text(stringResource(R.string.resolving_public_invite), color = MaterialTheme.colorScheme.secondary)
                }
                publicLookupFailed -> Text(stringResource(R.string.invite_not_found), color = MaterialTheme.colorScheme.error)
                matches.isEmpty() -> Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                    Column(Modifier.padding(CyberSpacing.lg), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("⌁", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.discovering), fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                    }
                }
                else -> matches.forEach { room ->
                    Card(
                        Modifier.fillMaxWidth().padding(bottom = CyberSpacing.xs).clickable(
                            enabled = !joining && room.authorityFingerprint != null,
                        ) {
                            join("${room.host}:${room.port}#${room.authorityFingerprint}", room.roomId, null)
                        },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Row(Modifier.fillMaxWidth().padding(CyberSpacing.sm), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text(room.displayName, fontWeight = FontWeight.SemiBold)
                                Text(room.inviteCode?.chunked(3)?.joinToString(" ") ?: stringResource(R.string.legacy_room))
                            }
                            Text(room.runState ?: "LAN", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = CyberSpacing.lg), verticalAlignment = Alignment.CenterVertically) {
                HorizontalDivider(Modifier.weight(1f))
                Text(stringResource(R.string.advanced_connection), Modifier.padding(horizontal = CyberSpacing.sm), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                HorizontalDivider(Modifier.weight(1f))
            }
            OutlinedTextField(
                address,
                { address = it.take(256) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.server_address)) },
                placeholder = { Text("192.168.1.12:8787  /  wss://…/game") },
                supportingText = { Text(stringResource(R.string.ip_help)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            Spacer(Modifier.height(CyberSpacing.lg))
            CyberPrimaryButton(
                if (joining) stringResource(R.string.connecting) else stringResource(R.string.connect),
                {
                    val fromLink = address == initialAddress && initialAddress.isNotBlank()
                    join(address, initialRoomId.takeIf { fromLink }, initialAdmissionToken.takeIf { fromLink })
                },
                address.isNotBlank(),
                loading = joining,
            )
            if (joinFailed) {
                Text(
                    stringResource(R.string.lan_connection_help),
                    Modifier.fillMaxWidth().padding(top = CyberSpacing.sm),
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
fun WaitingRoomScreen(
    nickname: String,
    roomName: String,
    roomState: RoomRuntime.UiState,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onAddAi: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    RoomPage(stringResource(R.string.waiting_room), onBack) {
        CyberCard(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        roomState.roomName.ifBlank { roomName.ifBlank { stringResource(R.string.demo_room) } },
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(roomState.address ?: stringResource(R.string.hosting_local), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (roomState.isHost) Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                    Text(stringResource(R.string.host_badge), Modifier.padding(horizontal = CyberSpacing.sm, vertical = CyberSpacing.xs), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                }
            }
            if (roomState.inviteCode.isNotBlank()) {
                Spacer(Modifier.height(CyberSpacing.lg))
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(CyberSpacing.md), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.invite_code), style = MaterialTheme.typography.labelMedium)
                            Text(roomState.inviteCode.chunked(3).joinToString(" "), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
                            Text(
                                stringResource(if (roomState.roomKind == RoomRuntime.RoomKind.PUBLIC) R.string.invite_public_access else R.string.invite_lan_only),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        OutlinedButton(onClick = { clipboard.setText(AnnotatedString(roomState.inviteCode)) }) { Text(stringResource(R.string.copy)) }
                    }
                }
            }
            if (roomState.roomKind == RoomRuntime.RoomKind.LAN && !roomState.address.isNullOrBlank()) {
                Spacer(Modifier.height(CyberSpacing.sm))
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.fillMaxWidth().padding(CyberSpacing.sm)) {
                        Text(roomState.address.orEmpty(), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.manual_address_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(CyberSpacing.xs))
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(roomState.address.orEmpty())) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.copy_address)) }
                    }
                }
            }
            Spacer(Modifier.height(CyberSpacing.lg))
            val lobbyPlayers = roomState.players.ifEmpty { listOf(RoomRuntime.LobbyPlayer("local", nickname, roomState.isHost, seat = 0)) }
            FieldLabel(stringResource(R.string.players_joined, lobbyPlayers.size, roomState.roomConfig.maxPlayers))
            lobbyPlayers.forEach { player ->
                PlayerRow(player.nickname, if (player.isHost) stringResource(R.string.host_badge) else stringResource(R.string.ready), player.nickname.take(1).uppercase().ifBlank { "?" }, player.connected)
            }
            repeat((roomState.roomConfig.maxPlayers - lobbyPlayers.size).coerceIn(0, 3)) { EmptySeat() }
            if (roomState.roomConfig.tournament != null) {
                Spacer(Modifier.height(CyberSpacing.sm))
                Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                    Text(
                        stringResource(
                            R.string.small_tournament_waiting_summary,
                            lobbyPlayers.size,
                            roomState.roomConfig.maxPlayers,
                        ),
                        Modifier.padding(CyberSpacing.sm),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            Spacer(Modifier.height(CyberSpacing.lg))
            CyberStatusBadge(stringResource(R.string.local_network_ready))
            if (roomState.isHost && lobbyPlayers.none { it.id.startsWith("bot-") }) {
                Spacer(Modifier.height(CyberSpacing.md))
                OutlinedButton(onClick = onAddAi, modifier = Modifier.fillMaxWidth().height(CyberDimensions.buttonHeight), shape = MaterialTheme.shapes.small) {
                    Text("♠  ${stringResource(R.string.add_ai_test_player)}", fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(CyberSpacing.md))
            CyberPrimaryButton(stringResource(R.string.enter_table), onStart, roomState.connected)
            Text(
                when {
                    lobbyPlayers.size < 2 -> stringResource(R.string.enter_table_wait_hint)
                    !roomState.isHost -> stringResource(R.string.waiting_for_host)
                    else -> stringResource(R.string.ready_to_start)
                },
                Modifier.fillMaxWidth().padding(top = CyberSpacing.sm),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PlayerRow(name: String, status: String, initial: String, ready: Boolean) {
    Row(Modifier.fillMaxWidth().height(58.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(CyberDimensions.avatar).background(if (ready) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text(initial, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.size(CyberSpacing.sm))
        Text(name, Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Text(status, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun EmptySeat() {
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape), contentAlignment = Alignment.Center) { Text("+") }
        Spacer(Modifier.size(CyberSpacing.sm))
        Text(stringResource(R.string.open_seat), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FieldLabel(label: String) {
    Text(label, Modifier.fillMaxWidth().padding(bottom = CyberSpacing.xs), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun InfoPill(text: String, modifier: Modifier = Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceVariant) {
        Text(text, Modifier.padding(CyberSpacing.sm), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
    }
}
