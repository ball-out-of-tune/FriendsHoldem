package com.friendholdem.lan.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.friendholdem.data.HandEntity
import com.friendholdem.network.DiscoveredRoom
import com.lanholdem.core.history.EngineHistoryAdapter
import com.lanholdem.core.history.HandEventChainBuilder
import com.lanholdem.core.history.ReplayFrame
import com.lanholdem.core.history.ReplayVisibility
import com.lanholdem.core.rules.BettingOptionsCalculator
import com.lanholdem.core.rules.EngineAction
import com.lanholdem.core.rules.EngineState
import com.lanholdem.core.rules.HandPhase
import com.lanholdem.core.rules.PokerEngine
import com.lanholdem.core.rules.TablePlayer
import com.lanholdem.core.rules.TestBotPolicy
import com.lanholdem.core.rules.TimeoutPolicy
import com.lanholdem.core.rules.actionAmountToBeforeAdvance
import com.friendholdem.network.GameConnection
import com.friendholdem.network.LanGameClient
import com.friendholdem.network.WebSocketGameClient
import com.friendholdem.network.LanHostServer
import com.friendholdem.network.NsdAdvertiser
import com.friendholdem.network.NsdRoomDiscovery
import com.friendholdem.protocol.BettingOptionsPayload
import com.friendholdem.protocol.CardVisibility
import com.friendholdem.protocol.ChatMessage
import com.friendholdem.protocol.ClientCommand
import com.friendholdem.protocol.CommandKind
import com.friendholdem.protocol.CommandResult
import com.friendholdem.protocol.CreateRoomRequest
import com.friendholdem.protocol.CreateRoomResponse
import com.friendholdem.protocol.DirectoryError
import com.friendholdem.protocol.Hello
import com.friendholdem.protocol.Ping
import com.friendholdem.protocol.PlayerParticipationStatus
import com.friendholdem.protocol.Pong
import com.friendholdem.protocol.Protocol
import com.friendholdem.protocol.ProtocolCardCodec
import com.friendholdem.protocol.ProtocolError
import com.friendholdem.protocol.ResolveInviteRequest
import com.friendholdem.protocol.ResolveInviteResponse
import com.friendholdem.protocol.RoomRunState
import com.friendholdem.protocol.PublicPlayer
import com.friendholdem.protocol.StateSnapshot
import com.friendholdem.protocol.TableEvent
import com.friendholdem.protocol.TableEventKind
import com.friendholdem.protocol.Welcome
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val TURN_TIMEOUT_MILLIS = 20_000L
private const val BOT_PLAYBACK_DELAY_MILLIS = 2_500L

internal fun turnDeadlineEpochMillis(nowEpochMillis: Long, botActed: Boolean): Long =
    nowEpochMillis + TURN_TIMEOUT_MILLIS + if (botActed) BOT_PLAYBACK_DELAY_MILLIS else 0L

/** Process-local coordinator. HostGameService keeps this process alive while a room is open. */
object RoomRuntime {
    data class LobbyPlayer(
        val id: String,
        val nickname: String,
        val isHost: Boolean,
        val seat: Int,
        val connected: Boolean = true,
        val chips: Long = 10_000,
        val participation: PlayerParticipationStatus = PlayerParticipationStatus.PLAYING,
    )
    data class LobbyChat(val sender: String, val text: String, val sentAt: Long)
    data class UiState(
        val role: Role = Role.NONE,
        val roomKind: RoomKind = RoomKind.LAN,
        val roomId: String? = null,
        val roomName: String = "",
        val inviteCode: String = "",
        val address: String? = null,
        val localPlayerId: String? = null,
        val players: List<LobbyPlayer> = emptyList(),
        val chat: List<LobbyChat> = emptyList(),
        val connected: Boolean = false,
        val roomRunState: RoomRunState = RoomRunState.ACTIVE,
        val game: StateSnapshot? = null,
        val error: String? = null,
    ) {
        val isHost: Boolean get() = role == Role.HOST || role == Role.REMOTE_HOST
    }
    enum class Role { NONE, HOST, REMOTE_HOST, CLIENT }
    enum class RoomKind { LAN, PUBLIC }

    private var scope = newScope()
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    private var server: LanHostServer? = null
    private var advertiser: NsdAdvertiser? = null
    private var client: GameConnection? = null
    private var readJob: Job? = null
    private val peers = ConcurrentHashMap<String, LobbyPlayer>()
    private val peerSessions = ConcurrentHashMap<String, String>()
    private var revision = 0L
    private var hostNickname = ""
    private var gameState: EngineState? = null
    private var clientPlayerId: String? = null
    private var clientSessionId: String? = null
    private var publicHostCredential: String? = null
    private var historyBuilder: HandEventChainBuilder? = null
    private var historyStore: AndroidHistoryStore? = null
    private val voluntaryRevealed = linkedSetOf<String>()
    private val recentTableEvents = ArrayDeque<TableEvent>()
    private var tableEventCursor = 0L
    private var turnTimerGeneration = 0L
    private var turnTimerHand: Long? = null
    private var turnTimerActor: String? = null
    private var turnTimerDeadlineEpochMillis: Long? = null
    private var turnTimerJob: Job? = null
    private var nextHandAtEpochMillis: Long? = null
    private var nextHandJob: Job? = null
    private var lastDealerSeat: Int? = null
    private var lastHandNumber = 0L

    private const val NEXT_HAND_DELAY_MILLIS = 8_000L

    fun discover(context: Context): Flow<List<DiscoveredRoom>> = NsdRoomDiscovery(context.applicationContext).rooms()

    fun observeHostHands(): Flow<List<HandEntity>> {
        val roomId = _state.value.roomId ?: return flowOf(emptyList())
        return historyStore?.observeHands(roomId) ?: flowOf(emptyList())
    }

    suspend fun replayFrames(handId: String): List<ReplayFrame> =
        historyStore?.replayFrames(handId, ReplayVisibility.FULL, "host").orEmpty()

    fun host(context: Context, roomName: String, nickname: String): Int {
        closeConnections()
        hostNickname = nickname.trim().take(18)
        val roomId = randomToken(8)
        val inviteCode = SecureRandom().nextInt(1_000_000).toString().padStart(6, '0')
        val host = LanHostServer().also { it.start() }
        server = host
        advertiser = runCatching {
            NsdAdvertiser(context.applicationContext).also {
                it.register(
                    displayName = roomName.ifBlank { "$hostNickname's table" },
                    port = host.port,
                    inviteCode = inviteCode,
                    roomId = roomId,
                    protocolVersion = Protocol.MAJOR,
                    runState = RoomRunState.ACTIVE.name,
                )
            }
        }.getOrNull()
        val hostPlayer = LobbyPlayer("host", hostNickname, isHost = true, seat = 0)
        _state.value = UiState(
            role = Role.HOST,
            roomId = roomId,
            roomName = roomName.ifBlank { "$hostNickname's table" },
            inviteCode = inviteCode,
            address = localEndpoint(context, host.port),
            localPlayerId = "host",
            players = listOf(hostPlayer),
            connected = true,
        )
        historyStore = runCatching { AndroidHistoryStore(context.applicationContext) }.getOrNull()?.also { store ->
            scope.launch {
                runCatching { store.recordRoom(roomId, _state.value.roomName, revision) }
            }
        }
        readJob = scope.launch {
            host.incoming.collect { incoming ->
                when (val message = incoming.message) {
                    is Hello -> handleHello(incoming.connectionId, message)
                    is ClientCommand -> handleCommand(incoming.connectionId, message)
                    is Ping -> host.send(incoming.connectionId, Pong(message.nonce, revision))
                    else -> Unit
                }
            }
        }
        return host.port
    }

    suspend fun join(
        address: String,
        nickname: String,
        installationId: String,
        expectedRoomId: String? = null,
        admissionToken: String? = null,
        appVersion: String = "0.3.0",
    ) {
        closeConnections()
        val isWebSocket = address.trim().startsWith("ws://") || address.trim().startsWith("wss://")
        _state.value = UiState(
            role = Role.CLIENT,
            roomKind = if (isWebSocket) RoomKind.PUBLIC else RoomKind.LAN,
            connected = false,
        )
        runCatching {
            val connection: GameConnection = if (isWebSocket) {
                WebSocketGameClient.connect(address.trim())
            } else {
                val (host, port) = parseAddress(address)
                LanGameClient.connect(host, port)
            }
            client = connection
            connection.send(
                Hello(
                    appVersion = appVersion,
                    roomId = expectedRoomId,
                    nickname = nickname.trim().take(18),
                    installationId = installationId,
                    admissionToken = admissionToken,
                ),
            )
            val welcome = withTimeout(10_000L) {
                when (val response = connection.read()) {
                    is Welcome -> response
                    is ProtocolError -> error(response.code)
                    else -> error("EXPECTED_WELCOME")
                }
            }
            handleServerMessage(welcome)
            startClientReadLoop(connection)
        }.onFailure { error ->
            runCatching { client?.close() }
            client = null
            _state.update { it.copy(error = error.message ?: "Could not connect", connected = false) }
            throw error
        }
    }

    suspend fun createPublicRoom(
        address: String,
        nickname: String,
        installationId: String,
        roomName: String,
    ): Boolean {
        closeConnections()
        _state.value = UiState(role = Role.CLIENT, roomKind = RoomKind.PUBLIC, roomName = roomName, connected = false)
        return runCatching {
            val connection = WebSocketGameClient.connect(address)
            val requestId = UUID.randomUUID().toString()
            connection.send(CreateRoomRequest(requestId))
            val created = when (val response = connection.read()) {
                is CreateRoomResponse -> response
                is DirectoryError -> error(response.code)
                else -> error("UNEXPECTED_DIRECTORY_RESPONSE")
            }
            publicHostCredential = created.hostCredential
            _state.update {
                it.copy(
                    roomId = created.roomId,
                    inviteCode = created.inviteCode,
                    address = address,
                    roomName = roomName,
                )
            }
            connection.send(
                Hello(
                    appVersion = "0.4.0",
                    roomId = created.roomId,
                    nickname = nickname.trim().take(18),
                    installationId = installationId,
                    admissionToken = created.admissionToken,
                    hostCredential = created.hostCredential,
                ),
            )
            val welcome = connection.read() as? Welcome ?: error("EXPECTED_WELCOME")
            client = connection
            handleServerMessage(welcome)
            startClientReadLoop(connection)
            true
        }.getOrElse { error ->
            _state.update { it.copy(error = error.message ?: "CREATE_PUBLIC_ROOM_FAILED", connected = false) }
            false
        }
    }

    suspend fun resolvePublicInvite(
        address: String,
        inviteCode: String,
        nickname: String,
        installationId: String,
    ): Boolean {
        closeConnections()
        _state.value = UiState(role = Role.CLIENT, roomKind = RoomKind.PUBLIC, inviteCode = inviteCode, address = address)
        return runCatching {
            val connection = WebSocketGameClient.connect(address)
            val requestId = UUID.randomUUID().toString()
            connection.send(ResolveInviteRequest(requestId, inviteCode))
            val resolved = when (val response = connection.read()) {
                is ResolveInviteResponse -> response
                is DirectoryError -> error(response.code)
                else -> error("UNEXPECTED_DIRECTORY_RESPONSE")
            }
            connection.send(
                Hello(
                    appVersion = "0.4.0",
                    roomId = resolved.roomId,
                    nickname = nickname.trim().take(18),
                    installationId = installationId,
                    admissionToken = resolved.admissionToken,
                ),
            )
            val welcome = connection.read() as? Welcome ?: error("EXPECTED_WELCOME")
            client = connection
            handleServerMessage(welcome)
            startClientReadLoop(connection)
            true
        }.getOrElse { error ->
            _state.update { it.copy(error = error.message ?: "INVITE_NOT_FOUND", connected = false) }
            false
        }
    }

    private fun startClientReadLoop(connection: GameConnection) {
        readJob = scope.launch {
            try {
                while (true) handleServerMessage(connection.read())
            } catch (error: Exception) {
                _state.update { it.copy(connected = false, error = error.message ?: "Connection closed") }
            }
        }
    }

    fun addTestBot(): Boolean {
        if (_state.value.role == Role.REMOTE_HOST) {
            if (_state.value.game != null || _state.value.players.any { it.id.startsWith("bot-") }) return false
            scope.launch { sendRemoteCommand(CommandKind.ADD_TEST_BOT) }
            return true
        }
        if (_state.value.role != Role.HOST || gameState != null || _state.value.players.any { it.id.startsWith("bot-") }) return false
        val usedSeats = _state.value.players.mapTo(mutableSetOf()) { it.seat }
        val seat = (0..8).firstOrNull { it !in usedSeats } ?: return false
        val bot = LobbyPlayer("bot-1", "AI Tester", isHost = false, seat = seat)
        _state.update { it.copy(players = (it.players + bot).sortedBy(LobbyPlayer::seat)) }
        revision++
        scope.launch { broadcastSnapshot() }
        return true
    }

    fun startGame(): Boolean {
        if (_state.value.role == Role.REMOTE_HOST) {
            scope.launch { sendRemoteCommand(CommandKind.START_GAME) }
            return true
        }
        if (_state.value.role != Role.HOST) return false
        if (_state.value.roomRunState != RoomRunState.ACTIVE) return false
        if (gameState?.phase == HandPhase.BETTING) return false
        val tablePlayers = _state.value.players
            .filter { it.participation == PlayerParticipationStatus.PLAYING && it.chips > 0 }
            .map { TablePlayer(it.id, it.nickname, it.seat, it.chips) }
        if (tablePlayers.size < 2) {
            cancelNextHand()
            return false
        }
        cancelNextHand()
        voluntaryRevealed.clear()
        recentTableEvents.clear()
        gameState = PokerEngine.startHand(
            tablePlayers, smallBlind = 50, bigBlind = 100,
            previousDealerSeat = lastDealerSeat,
            handNumber = lastHandNumber + 1,
        )
        revision++
        val currentGame = gameState ?: return false
        appendTableEvent(kind = TableEventKind.HAND_STARTED)
        syncLobbyChips(currentGame)
        // Publish the empty board/new-hand boundary before any bot actions can advance the state.
        _state.update { it.copy(game = snapshotFor(currentGame, "host")) }
        val boundarySnapshots = peers.map { (connectionId, player) ->
            connectionId to snapshotFor(currentGame, player.id)
        }
        scope.launch {
            boundarySnapshots.forEach { (connectionId, boundary) -> server?.send(connectionId, boundary) }
        }
        val builder = HandEventChainBuilder(_state.value.roomId.orEmpty(), 1, currentGame.handNumber.toString())
        historyBuilder = builder
        val startEvents = EngineHistoryAdapter.appendHandStart(builder, currentGame)
        historyStore?.let { store ->
            scope.launch {
                store.append(
                    _state.value.roomId.orEmpty(), _state.value.roomName, revision,
                    currentGame, startEvents,
                )
            }
        }
        val firstActorIsBot = currentGame.players
            .firstOrNull { it.seat == currentGame.actingSeat }
            ?.id?.startsWith("bot-") == true
        if (firstActorIsBot) {
            // Give clients a visible new-hand boundary before the bot produces follow-up events.
            scope.launch {
                delay(300)
                synchronized(this@RoomRuntime) {
                    val botActed = runBotTurns()
                    armTurnTimer(botActed)
                }
                publishGame()
            }
        } else {
            armTurnTimer()
            scope.launch { publishGame() }
        }
        return true
    }

    fun leaveSeat(): Boolean = changeLocalParticipation(leaving = true)

    fun returnToSeat(): Boolean = changeLocalParticipation(leaving = false)

    private fun changeLocalParticipation(leaving: Boolean): Boolean {
        return when (_state.value.role) {
            Role.HOST -> setParticipation("host", leaving)
            Role.CLIENT, Role.REMOTE_HOST -> {
                scope.launch { sendRemoteCommand(if (leaving) CommandKind.LEAVE_SEAT else CommandKind.RETURN_TO_SEAT) }
                true
            }
            Role.NONE -> false
        }
    }

    @Synchronized
    private fun setParticipation(playerId: String, leaving: Boolean): Boolean {
        val player = _state.value.players.firstOrNull { it.id == playerId } ?: return false
        val inHand = gameState?.phase == HandPhase.BETTING
        val target = when {
            leaving -> PlayerParticipationStatus.SITTING_OUT
            inHand -> PlayerParticipationStatus.WAITING_NEXT_HAND
            else -> PlayerParticipationStatus.PLAYING
        }
        if (player.participation == target) return true
        if (leaving && inHand) {
            val current = gameState
            val handPlayer = current?.players?.firstOrNull { it.id == playerId }
            if (current != null && handPlayer != null && !handPlayer.folded) {
                clearTurnTimer()
                gameState = PokerEngine.forceFold(current, handPlayer.seat)
            }
        }
        _state.update { ui ->
            ui.copy(players = ui.players.map { if (it.id == playerId) it.copy(participation = target) else it })
        }
        revision++
        gameState?.let(::syncLobbyChips)
        handleCompletedHandIfNeeded()
        val botActed = runBotTurns()
        armTurnTimer(botActed)
        rescheduleNextHandIfPossible()
        scope.launch { if (gameState == null) broadcastSnapshot() else publishGame() }
        return true
    }

    /** Persists a between-hand checkpoint and leaves the recovered room paused. */
    fun saveAndPause(): Boolean {
        if (_state.value.role == Role.REMOTE_HOST) {
            scope.launch { sendRemoteCommand(CommandKind.PAUSE_AFTER_HAND) }
            return true
        }
        if (_state.value.role != Role.HOST) return false
        val pending = gameState?.phase == HandPhase.BETTING
        _state.update { it.copy(roomRunState = if (pending) RoomRunState.PAUSE_PENDING else RoomRunState.PAUSED) }
        cancelNextHand()
        if (!pending) clearTurnTimer()
        revision++
        if (!pending) scope.launch { persistCheckpoint() }
        scope.launch { publishRoomState() }
        return true
    }

    /** Recovers the newest encrypted between-hand checkpoint. Recovery always starts paused. */
    suspend fun recover(context: Context): Boolean {
        closeConnections()
        val store = runCatching { AndroidHistoryStore(context.applicationContext) }.getOrNull() ?: return false
        val checkpoint = store.recoverCheckpoint() ?: return false
        val restoredPlayers = checkpoint.players.mapNotNull { saved ->
            val participation = runCatching { PlayerParticipationStatus.valueOf(saved.participation) }.getOrNull()
                ?: return@mapNotNull null
            LobbyPlayer(saved.id, saved.nickname, saved.isHost, saved.seat, saved.connected, saved.chips, participation)
        }
        if (restoredPlayers.none { it.isHost } || restoredPlayers.map { it.seat }.distinct().size != restoredPlayers.size) return false
        val host = LanHostServer().also { it.start() }
        server = host
        historyStore = store
        hostNickname = restoredPlayers.first { it.isHost }.nickname
        lastDealerSeat = checkpoint.dealerSeat
        lastHandNumber = checkpoint.handNumber
        val inviteCode = SecureRandom().nextInt(1_000_000).toString().padStart(6, '0')
        _state.value = UiState(
            role = Role.HOST,
            roomId = checkpoint.roomId,
            roomName = checkpoint.roomName,
            inviteCode = inviteCode,
            address = localEndpoint(context, host.port),
            localPlayerId = restoredPlayers.first { it.isHost }.id,
            players = restoredPlayers.sortedBy(LobbyPlayer::seat),
            connected = true,
            roomRunState = RoomRunState.PAUSED,
        )
        advertiser = runCatching {
            NsdAdvertiser(context.applicationContext).also {
                it.register(checkpoint.roomName, host.port, inviteCode, checkpoint.roomId, Protocol.MAJOR, RoomRunState.PAUSED.name)
            }
        }.getOrNull()
        readJob = scope.launch {
            host.incoming.collect { incoming ->
                when (val message = incoming.message) {
                    is Hello -> handleHello(incoming.connectionId, message)
                    is ClientCommand -> handleCommand(incoming.connectionId, message)
                    is Ping -> host.send(incoming.connectionId, Pong(message.nonce, revision))
                    else -> Unit
                }
            }
        }
        return true
    }

    fun pauseAfterHand() {
        when (_state.value.role) {
            Role.REMOTE_HOST -> scope.launch { sendRemoteCommand(CommandKind.PAUSE_AFTER_HAND) }
            Role.HOST -> {
                val pending = gameState?.phase == HandPhase.BETTING
                _state.update { it.copy(roomRunState = if (pending) RoomRunState.PAUSE_PENDING else RoomRunState.PAUSED) }
                if (!pending) clearTurnTimer()
                cancelNextHand()
                revision++
                scope.launch { publishRoomState() }
            }
            else -> Unit
        }
    }

    fun cancelPause() {
        when (_state.value.role) {
            Role.REMOTE_HOST -> scope.launch { sendRemoteCommand(CommandKind.CANCEL_PAUSE) }
            Role.HOST -> {
                if (_state.value.roomRunState == RoomRunState.PAUSE_PENDING) {
                    _state.update { it.copy(roomRunState = RoomRunState.ACTIVE) }
                    revision++
                    scope.launch { publishRoomState() }
                }
            }
            else -> Unit
        }
    }

    fun resumeRoom() {
        when (_state.value.role) {
            Role.REMOTE_HOST -> scope.launch { sendRemoteCommand(CommandKind.RESUME_ROOM) }
            Role.HOST -> {
                if (_state.value.roomRunState == RoomRunState.PAUSED) {
                    _state.update { it.copy(roomRunState = RoomRunState.ACTIVE) }
                    revision++
                    rescheduleNextHandIfPossible()
                    scope.launch { publishRoomState() }
                }
            }
            else -> Unit
        }
    }

    private suspend fun publishRoomState() {
        refreshNsdAdvertisement()
        if (gameState == null) broadcastSnapshot() else publishGame()
    }

    private fun refreshNsdAdvertisement() {
        val ui = _state.value
        val port = server?.port ?: return
        advertiser?.register(
            displayName = ui.roomName,
            port = port,
            inviteCode = ui.inviteCode,
            roomId = ui.roomId.orEmpty(),
            protocolVersion = Protocol.MAJOR,
            runState = ui.roomRunState.name,
        )
    }

    private suspend fun sendRemoteCommand(kind: CommandKind) {
        val session = clientSessionId ?: return
        client?.send(
            ClientCommand(
                commandId = UUID.randomUUID().toString(),
                expectedRevision = revision,
                sessionId = session,
                kind = kind,
            ),
        )
    }

    fun sendAction(action: String, amountTo: Long? = null) {
        when (_state.value.role) {
            Role.HOST -> {
                if (applyGameAction("host", action, amountTo)) {
                    val botActed = runBotTurns()
                    armTurnTimer(botActed)
                    scope.launch { publishGame() }
                }
            }
            Role.CLIENT, Role.REMOTE_HOST -> scope.launch {
                val session = clientSessionId ?: return@launch
                client?.send(
                    ClientCommand(
                        commandId = UUID.randomUUID().toString(),
                        expectedRevision = revision,
                        sessionId = session,
                        kind = CommandKind.PLAYER_ACTION,
                        action = com.friendholdem.protocol.PlayerActionPayload(action, amountTo),
                    ),
                )
            }
            Role.NONE -> Unit
        }
    }

    /** Voluntarily exposes the local player's cards after the hand has completed. */
    fun showCards(): Boolean {
        return when (_state.value.role) {
            Role.HOST -> {
                when (revealCards("host")) {
                    RevealResult.REJECTED -> false
                    RevealResult.ALREADY_REVEALED -> true
                    RevealResult.REVEALED -> {
                        scope.launch { publishGame() }
                        true
                    }
                }
            }
            Role.CLIENT, Role.REMOTE_HOST -> {
                scope.launch { sendRemoteCommand(CommandKind.SHOW_CARDS) }
                true
            }
            Role.NONE -> false
        }
    }

    fun sendChat(text: String, nickname: String) {
        val clean = text.trim().filter { it >= ' ' || it == '\n' || it == '\t' }
        if (clean.isBlank() || clean.toByteArray().size > Protocol.MAX_CHAT_BYTES) return
        val message = ChatMessage(UUID.randomUUID().toString(), "host", nickname, clean, System.currentTimeMillis())
        when (_state.value.role) {
            Role.HOST -> {
                appendChat(message)
                scope.launch { server?.broadcast(message) }
            }
            Role.CLIENT, Role.REMOTE_HOST -> scope.launch {
                client?.send(
                    ClientCommand(
                        commandId = UUID.randomUUID().toString(),
                        expectedRevision = revision,
                        sessionId = clientSessionId ?: return@launch,
                        kind = CommandKind.SEND_CHAT,
                        text = clean,
                    ),
                )
            }
            Role.NONE -> Unit
        }
    }

    private suspend fun handleHello(connectionId: String, hello: Hello) {
        val host = server ?: return
        if (hello.protocolMajor != Protocol.MAJOR) {
            host.send(connectionId, ProtocolError("INCOMPATIBLE_VERSION"))
            return
        }
        if (hello.roomId != null && hello.roomId != _state.value.roomId) {
            host.send(connectionId, ProtocolError("ROOM_MISMATCH"))
            return
        }
        val nickname = hello.nickname.trim().take(18)
        if (nickname.isBlank() || _state.value.players.any { it.nickname.equals(nickname, ignoreCase = true) }) {
            host.send(connectionId, ProtocolError("INVALID_OR_DUPLICATE_NICKNAME"))
            return
        }
        if (_state.value.players.size >= 9) {
            host.send(connectionId, ProtocolError("ROOM_FULL"))
            return
        }
        val usedSeats = _state.value.players.mapTo(mutableSetOf()) { it.seat }
        val seat = (0..8).first { it !in usedSeats }
        val participation = if (gameState?.phase == HandPhase.BETTING) {
            PlayerParticipationStatus.WAITING_NEXT_HAND
        } else {
            PlayerParticipationStatus.PLAYING
        }
        val player = LobbyPlayer(UUID.randomUUID().toString(), nickname, isHost = false, seat = seat, participation = participation)
        peers[connectionId] = player
        val session = randomToken(16)
        peerSessions[connectionId] = session
        revision++
        _state.update { ui ->
            ui.copy(players = (ui.players + player).distinctBy(LobbyPlayer::id).sortedBy(LobbyPlayer::seat))
        }
        host.send(
            connectionId,
            Welcome(player.id, session, randomToken(24), _state.value.roomId.orEmpty(), 1, revision),
        )
        broadcastSnapshot()
    }

    private suspend fun handleCommand(connectionId: String, command: ClientCommand) {
        val host = server ?: return
        val player = peers[connectionId] ?: return
        if (peerSessions[connectionId] != command.sessionId) {
            host.send(connectionId, CommandResult(command.commandId, false, revision, "INVALID_SESSION"))
            return
        }
        if (command.expectedRevision != revision) {
            if (command.kind == CommandKind.SHOW_CARDS && cardsAlreadyPublic(player.id)) {
                host.send(connectionId, CommandResult(command.commandId, true, revision))
            } else {
                host.send(connectionId, CommandResult(command.commandId, false, revision, "STALE_REVISION"))
            }
            return
        }
        when (command.kind) {
            CommandKind.SEND_CHAT -> {
                val text = command.text.orEmpty().trim()
                if (text.isBlank() || text.toByteArray().size > Protocol.MAX_CHAT_BYTES) {
                    host.send(connectionId, CommandResult(command.commandId, false, revision, "INVALID_CHAT"))
                    return
                }
                val message = ChatMessage(UUID.randomUUID().toString(), player.id, player.nickname, text, System.currentTimeMillis())
                appendChat(message)
                host.broadcast(message)
                host.send(connectionId, CommandResult(command.commandId, true, revision))
            }
            CommandKind.PLAYER_ACTION -> {
                val payload = command.action
                if (payload == null || gameState?.actingSeat != gameState?.players?.firstOrNull { it.id == player.id }?.seat) {
                    host.send(connectionId, CommandResult(command.commandId, false, revision, "ILLEGAL_ACTION"))
                    return
                }
                if (!applyGameAction(player.id, payload.action, payload.amountTo)) {
                    host.send(connectionId, CommandResult(command.commandId, false, revision, "ILLEGAL_ACTION"))
                    return
                }
                val botActed = runBotTurns()
                armTurnTimer(botActed)
                host.send(connectionId, CommandResult(command.commandId, true, revision))
                publishGame()
            }
            CommandKind.LEAVE_SEAT, CommandKind.RETURN_TO_SEAT -> {
                val changed = setParticipation(player.id, command.kind == CommandKind.LEAVE_SEAT)
                host.send(
                    connectionId,
                    CommandResult(command.commandId, changed, revision, if (changed) null else "INVALID_PARTICIPATION"),
                )
            }
            CommandKind.SHOW_CARDS -> {
                when (revealCards(player.id)) {
                    RevealResult.REJECTED -> host.send(
                        connectionId,
                        CommandResult(command.commandId, false, revision, "CANNOT_SHOW_CARDS"),
                    )
                    RevealResult.ALREADY_REVEALED -> host.send(
                        connectionId,
                        CommandResult(command.commandId, true, revision),
                    )
                    RevealResult.REVEALED -> {
                        host.send(connectionId, CommandResult(command.commandId, true, revision))
                        publishGame()
                    }
                }
            }
            else -> host.send(connectionId, CommandResult(command.commandId, false, revision, "NOT_HOST"))
        }
    }

    private fun applyGameAction(playerId: String, action: String, amountTo: Long?): Boolean {
        val engineAction = when (action.uppercase()) {
            "FOLD" -> EngineAction.Fold
            "CHECK" -> EngineAction.Check
            "CALL" -> EngineAction.Call
            "RAISE", "BET" -> EngineAction.RaiseTo(amountTo ?: return false)
            "ALL_IN", "ALLIN" -> EngineAction.AllIn
            else -> return false
        }
        return applyGameAction(playerId, engineAction)
    }

    @Synchronized
    private fun applyGameAction(playerId: String, engineAction: EngineAction): Boolean {
        val current = gameState ?: return false
        val player = current.players.firstOrNull { it.id == playerId } ?: return false
        val next = runCatching { PokerEngine.act(current, player.seat, engineAction) }.getOrNull() ?: return false
        clearTurnTimer()
        val events = historyBuilder?.let { builder ->
            EngineHistoryAdapter.appendActionTransition(builder, current, engineAction, next)
        }.orEmpty()
        gameState = next
        syncLobbyChips(next)
        revision++
        appendActionTableEvents(current, next, engineAction)
        handleCompletedHandIfNeeded()
        historyStore?.let { store ->
            scope.launch {
                store.append(
                    _state.value.roomId.orEmpty(), _state.value.roomName, revision,
                    next, events,
                )
            }
        }
        return true
    }

    private enum class RevealResult { REJECTED, ALREADY_REVEALED, REVEALED }

    @Synchronized
    private fun revealCards(playerId: String): RevealResult {
        val game = gameState ?: return RevealResult.REJECTED
        if (game.phase != HandPhase.COMPLETE || game.players.none { it.id == playerId }) {
            return RevealResult.REJECTED
        }
        if (cardsAlreadyPublic(playerId)) return RevealResult.ALREADY_REVEALED
        voluntaryRevealed += playerId
        revision++
        val player = game.players.first { it.id == playerId }
        appendTableEvent(
            kind = TableEventKind.CARDS_REVEALED,
            playerId = playerId,
            action = "SHOW_CARDS",
            street = "SHOWDOWN",
            cards = player.cards.map(ProtocolCardCodec::encode),
            revealReason = CardVisibility.VOLUNTARY,
        )
        return RevealResult.REVEALED
    }

    private fun cardsAlreadyPublic(playerId: String): Boolean {
        val game = gameState ?: return false
        if (game.phase != HandPhase.COMPLETE) return false
        if (playerId in voluntaryRevealed) return true
        return isNormalShowdown(game) && game.players.any { it.id == playerId && !it.folded }
    }

    private fun isNormalShowdown(game: EngineState): Boolean =
        game.phase == HandPhase.COMPLETE && game.board.size == 5 && game.players.count { !it.folded } >= 2

    private fun appendActionTableEvents(before: EngineState, after: EngineState, action: EngineAction) {
        val actorSeat = checkNotNull(before.actingSeat)
        val actorBefore = before.players.first { it.seat == actorSeat }
        appendTableEvent(
            kind = TableEventKind.PLAYER_ACTED,
            playerId = actorBefore.id,
            action = when (action) {
                EngineAction.Fold -> "FOLD"
                EngineAction.Check -> "CHECK"
                EngineAction.Call -> "CALL"
                EngineAction.AllIn -> "ALL_IN"
                is EngineAction.RaiseTo -> if (before.currentBet == 0L) "BET" else "RAISE"
            },
            amount = actionAmountToBeforeAdvance(before, actorSeat, action),
            street = before.street.name,
        )

        val dealt = after.board.drop(before.board.size)
        var offset = 0
        fun appendStreet(street: String, count: Int) {
            appendTableEvent(
                kind = TableEventKind.STREET_DEALT,
                street = street,
                cards = dealt.subList(offset, offset + count).map(ProtocolCardCodec::encode),
            )
            offset += count
        }
        if (before.board.size < 3 && after.board.size >= 3) appendStreet("FLOP", 3)
        if (before.board.size < 4 && after.board.size >= 4) appendStreet("TURN", 1)
        if (before.board.size < 5 && after.board.size >= 5) appendStreet("RIVER", 1)

        if (isNormalShowdown(after)) {
            after.players.filterNot { it.folded }.forEach { player ->
                appendTableEvent(
                    kind = TableEventKind.CARDS_REVEALED,
                    playerId = player.id,
                    street = "SHOWDOWN",
                    cards = player.cards.map(ProtocolCardCodec::encode),
                    revealReason = CardVisibility.SHOWDOWN,
                )
            }
        }
    }

    private fun appendTableEvent(
        kind: TableEventKind,
        playerId: String? = null,
        action: String? = null,
        amount: Long? = null,
        street: String? = null,
        cards: List<String> = emptyList(),
        revealReason: CardVisibility? = null,
    ) {
        val event = TableEvent(
            eventId = UUID.randomUUID().toString(),
            sequence = ++tableEventCursor,
            handId = gameState?.handNumber,
            resultingRevision = revision,
            kind = kind,
            playerId = playerId,
            action = action,
            amount = amount,
            street = street,
            cards = cards,
            revealReason = revealReason,
        )
        recentTableEvents.addLast(event)
        while (recentTableEvents.size > Protocol.MAX_RECENT_TABLE_EVENTS) recentTableEvents.removeFirst()
    }

    private fun syncLobbyChips(game: EngineState) {
        val chipsById = game.players.associate { it.id to it.stack }
        _state.update { ui ->
            ui.copy(players = ui.players.map { player ->
                chipsById[player.id]?.let { player.copy(chips = it) } ?: player
            })
        }
    }

    @Synchronized
    private fun handleCompletedHandIfNeeded() {
        val game = gameState ?: return
        if (game.phase != HandPhase.COMPLETE || game.handNumber <= lastHandNumber) return
        clearTurnTimer()
        lastDealerSeat = game.dealerSeat
        lastHandNumber = game.handNumber
        syncLobbyChips(game)
        _state.update { ui ->
            ui.copy(
                roomRunState = if (ui.roomRunState == RoomRunState.PAUSE_PENDING) RoomRunState.PAUSED else ui.roomRunState,
                players = ui.players.map { player ->
                    if (player.participation == PlayerParticipationStatus.WAITING_NEXT_HAND) {
                        player.copy(participation = PlayerParticipationStatus.PLAYING)
                    } else player
                },
            )
        }
        if (_state.value.roomRunState == RoomRunState.PAUSED) {
            cancelNextHand()
            scope.launch { persistCheckpoint() }
        } else {
            rescheduleNextHandIfPossible()
        }
    }

    private fun rescheduleNextHandIfPossible() {
        val game = gameState ?: return
        if (game.phase != HandPhase.COMPLETE || _state.value.role != Role.HOST ||
            _state.value.roomRunState != RoomRunState.ACTIVE
        ) {
            cancelNextHand()
            return
        }
        val eligible = _state.value.players.count {
            it.participation == PlayerParticipationStatus.PLAYING && it.chips > 0
        }
        if (eligible < 2) {
            cancelNextHand()
            return
        }
        cancelNextHand()
        val deadline = System.currentTimeMillis() + NEXT_HAND_DELAY_MILLIS
        nextHandAtEpochMillis = deadline
        nextHandJob = scope.launch {
            delay((deadline - System.currentTimeMillis()).coerceAtLeast(0L))
            val shouldStart = synchronized(this@RoomRuntime) {
                deadline == nextHandAtEpochMillis && _state.value.role == Role.HOST &&
                    _state.value.roomRunState == RoomRunState.ACTIVE && gameState?.phase == HandPhase.COMPLETE
            }
            if (shouldStart) startGame()
        }
    }

    @Synchronized
    private fun cancelNextHand() {
        nextHandJob?.cancel()
        nextHandJob = null
        nextHandAtEpochMillis = null
    }

    private suspend fun persistCheckpoint(): Boolean {
        val store = historyStore ?: return false
        if (lastHandNumber <= 0 || gameState?.phase == HandPhase.BETTING) return false
        val ui = _state.value
        val checkpoint = AndroidHistoryStore.Checkpoint(
            roomId = ui.roomId.orEmpty(),
            roomName = ui.roomName,
            handNumber = lastHandNumber,
            dealerSeat = lastDealerSeat,
            runState = ui.roomRunState.name,
            players = ui.players.map { player ->
                AndroidHistoryStore.CheckpointPlayer(
                    player.id, player.nickname, player.isHost, player.seat, player.chips,
                    player.participation.name, player.connected,
                )
            },
        )
        return store.saveCheckpoint(checkpoint)
    }

    private fun runBotTurns(): Boolean {
        var acted = false
        repeat(20) {
            val state = gameState ?: return acted
            if (state.phase != HandPhase.BETTING) return acted
            val actor = state.players.firstOrNull { it.seat == state.actingSeat } ?: return acted
            if (!actor.id.startsWith("bot-")) return acted
            val action = TestBotPolicy.choose(state, actor.id) ?: return acted
            if (!applyGameAction(actor.id, action)) return acted
            acted = true
        }
        return acted
    }

    @Synchronized
    private fun armTurnTimer(botActed: Boolean = false) {
        clearTurnTimer()
        val game = gameState ?: return
        if (_state.value.role != Role.HOST || _state.value.roomRunState == RoomRunState.PAUSED || game.phase != HandPhase.BETTING) return
        val actor = game.players.firstOrNull { it.seat == game.actingSeat } ?: return
        if (actor.id.startsWith("bot-")) return

        val generation = turnTimerGeneration
        val hand = game.handNumber
        val actorId = actor.id
        val deadline = turnDeadlineEpochMillis(System.currentTimeMillis(), botActed)
        turnTimerHand = hand
        turnTimerActor = actorId
        turnTimerDeadlineEpochMillis = deadline
        turnTimerJob = scope.launch {
            delay((deadline - System.currentTimeMillis()).coerceAtLeast(0L))
            onTurnTimeout(generation, hand, actorId, deadline)
        }
    }

    private fun onTurnTimeout(generation: Long, hand: Long, actorId: String, deadline: Long) {
        val didAct = synchronized(this) {
            val game = gameState
            if (generation != turnTimerGeneration || hand != turnTimerHand || actorId != turnTimerActor ||
                deadline != turnTimerDeadlineEpochMillis || game?.handNumber != hand ||
                game.players.firstOrNull { it.seat == game.actingSeat }?.id != actorId
            ) return@synchronized false
            applyGameAction(actorId, TimeoutPolicy.choose(game))
        }
        if (!didAct) return
        val botActed = runBotTurns()
        armTurnTimer(botActed)
        scope.launch { publishGame() }
    }

    @Synchronized
    private fun clearTurnTimer() {
        turnTimerGeneration++
        turnTimerJob?.cancel()
        turnTimerJob = null
        turnTimerHand = null
        turnTimerActor = null
        turnTimerDeadlineEpochMillis = null
    }

    private suspend fun publishGame() {
        val game = gameState ?: return
        _state.update { it.copy(game = snapshotFor(game, "host")) }
        peers.forEach { (connectionId, player) -> server?.send(connectionId, snapshotFor(game, player.id)) }
    }

    private fun snapshotFor(game: EngineState, viewerId: String): StateSnapshot {
        val normalShowdown = isNormalShowdown(game)
        val actingPlayer = game.players.firstOrNull { it.seat == game.actingSeat }
        val bettingOptions = actingPlayer?.takeIf { it.id == viewerId }?.let { player ->
            val options = BettingOptionsCalculator.calculate(game, player.seat)
            BettingOptionsPayload(
                currentBet = options.currentBet,
                callAmount = options.toCall,
                minRaiseTo = options.minRaiseTo,
                maxRaiseTo = options.maxRaiseTo,
                allInTo = options.allInTo,
                pot33AmountTo = BettingOptionsCalculator.pot33AmountTo(game, player.seat),
                pot66AmountTo = BettingOptionsCalculator.pot66AmountTo(game, player.seat),
                pot100AmountTo = BettingOptionsCalculator.pot100AmountTo(game, player.seat),
            )
        }
        val actionDeadline = turnTimerDeadlineEpochMillis.takeIf {
            turnTimerHand == game.handNumber && turnTimerActor == actingPlayer?.id
        }
        return StateSnapshot(
            roomId = _state.value.roomId.orEmpty(), roomEpoch = 1, handId = game.handNumber,
            stateRevision = revision, phase = game.street.name, dealerSeat = game.dealerSeat,
            actingPlayerId = actingPlayer?.id,
            actionDeadlineEpochMillis = actionDeadline,
            board = game.board.map(ProtocolCardCodec::encode), pots = listOf(game.pot),
            players = _state.value.players.map { lobbyPlayer ->
                val player = game.players.firstOrNull { it.id == lobbyPlayer.id }
                val visibility = when {
                    player == null -> CardVisibility.HIDDEN
                    player.id == viewerId -> CardVisibility.PRIVATE
                    player.id in voluntaryRevealed -> CardVisibility.VOLUNTARY
                    normalShowdown && !player.folded -> CardVisibility.SHOWDOWN
                    else -> CardVisibility.HIDDEN
                }
                PublicPlayer(
                    lobbyPlayer.id, lobbyPlayer.nickname, lobbyPlayer.seat,
                    player?.stack ?: lobbyPlayer.chips, player?.streetBet ?: 0,
                    player?.folded ?: false, player?.allIn ?: false, lobbyPlayer.connected,
                    cards = when {
                        player == null -> emptyList()
                        visibility == CardVisibility.HIDDEN -> listOf(null, null)
                        else -> player.cards.map(ProtocolCardCodec::encode)
                    },
                    cardVisibility = visibility,
                    participationStatus = lobbyPlayer.participation,
                )
            },
            legalActions = game.players.firstOrNull { it.id == viewerId }?.seat
                ?.let { PokerEngine.legalActions(game, it).toList() }.orEmpty(),
            roomRunState = _state.value.roomRunState,
            hostPlayerId = "host",
            bettingOptions = bettingOptions,
            tableEventCursor = tableEventCursor,
            recentTableEvents = recentTableEvents.map { event -> projectTableEvent(event, viewerId) },
            nextHandAtEpochMillis = nextHandAtEpochMillis,
            autoNextHand = true,
        )
    }

    private fun projectTableEvent(event: TableEvent, viewerId: String): TableEvent {
        val cardsAreVisible = when (event.kind) {
            TableEventKind.STREET_DEALT -> true
            TableEventKind.CARDS_REVEALED -> event.playerId == viewerId ||
                event.revealReason == CardVisibility.SHOWDOWN ||
                event.revealReason == CardVisibility.VOLUNTARY
            else -> false
        }
        return if (cardsAreVisible || event.cards.isEmpty()) event else event.copy(cards = emptyList())
    }

    private suspend fun broadcastSnapshot() {
        val ui = _state.value
        val snapshot = StateSnapshot(
            roomId = ui.roomId.orEmpty(), roomEpoch = 1, handId = null, stateRevision = revision,
            phase = "LOBBY", dealerSeat = null, actingPlayerId = null, actionDeadlineEpochMillis = null,
            board = emptyList(), pots = emptyList(),
            players = ui.players.map { player ->
                PublicPlayer(
                    player.id, player.nickname, player.seat, player.chips, 0, false, false, player.connected,
                    participationStatus = player.participation,
                )
            },
            legalActions = emptyList(),
            roomRunState = ui.roomRunState,
            hostPlayerId = "host",
        )
        server?.broadcast(snapshot)
    }

    private fun handleServerMessage(message: com.friendholdem.protocol.WireMessage) {
        when (message) {
            is Welcome -> {
                revision = message.stateRevision
                clientPlayerId = message.playerId
                clientSessionId = message.sessionId
                _state.update {
                    it.copy(
                        role = if (message.playerId == message.hostPlayerId) Role.REMOTE_HOST else Role.CLIENT,
                        roomId = message.roomId,
                        localPlayerId = message.playerId,
                        connected = true,
                        error = null,
                    )
                }
            }
            is StateSnapshot -> {
                revision = message.stateRevision
                _state.update { current ->
                    current.copy(
                        connected = true,
                        role = if (current.localPlayerId == message.hostPlayerId) Role.REMOTE_HOST else current.role,
                        roomRunState = message.roomRunState,
                        game = message.takeIf { it.handId != null },
                        players = message.players.map { player ->
                            LobbyPlayer(
                                player.playerId, player.nickname, player.playerId == message.hostPlayerId,
                                player.seat ?: 0, player.connected, player.chips, player.participationStatus,
                            )
                        },
                    )
                }
            }
            is ChatMessage -> appendChat(message)
            is Ping -> scope.launch { client?.send(Pong(message.nonce, revision)) }
            is ProtocolError -> _state.update { it.copy(error = message.code, connected = false) }
            else -> Unit
        }
    }

    private fun appendChat(message: ChatMessage) {
        _state.update { state ->
            state.copy(chat = (state.chat + LobbyChat(message.nickname, message.text, message.sentAtEpochMillis)).takeLast(100))
        }
    }

    fun close() {
        closeConnections()
        _state.value = UiState()
    }

    private fun closeConnections() {
        clearTurnTimer()
        cancelNextHand()
        readJob?.cancel(); readJob = null
        advertiser?.close(); advertiser = null
        server?.close(); server = null
        client?.close(); client = null
        peers.clear(); peerSessions.clear(); revision = 0
        gameState = null; clientPlayerId = null; clientSessionId = null
        historyBuilder = null; historyStore = null; publicHostCredential = null
        voluntaryRevealed.clear(); recentTableEvents.clear(); tableEventCursor = 0
        lastDealerSeat = null; lastHandNumber = 0
        scope.cancel()
        scope = newScope()
    }

    private fun parseAddress(value: String): Pair<String, Int> {
        val trimmed = value.trim()
        val separator = trimmed.lastIndexOf(':')
        require(separator > 0 && separator < trimmed.lastIndex) { "Use host:port" }
        val host = trimmed.substring(0, separator).removePrefix("[").removeSuffix("]")
        val port = trimmed.substring(separator + 1).toInt()
        require(port in 1..65535) { "Invalid port" }
        return host to port
    }

    private fun randomToken(bytes: Int): String = ByteArray(bytes).also(SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }

    private fun localEndpoint(context: Context, port: Int): String {
        val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        val active = connectivity?.activeNetwork
        val capabilities = active?.let(connectivity::getNetworkCapabilities)
        val activeAddresses = active?.let(connectivity::getLinkProperties)?.linkAddresses.orEmpty()
            .map { it.address }
            .filterNot { it.isLoopbackAddress || it.isLinkLocalAddress || it.isMulticastAddress }
        val preferred = if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
            activeAddresses.firstOrNull { it.hostAddress?.contains(':') == false } ?: activeAddresses.firstOrNull()
        } else null
        val fallback = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isMulticastAddress && it.hostAddress?.contains(':') == false }
        val address = (preferred ?: fallback)?.hostAddress?.substringBefore('%') ?: return ""
        return if (address.contains(':')) "[$address]:$port" else "$address:$port"
    }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
