package com.friendholdem.lan.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.friendholdem.auth.AccountCredentials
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
import com.friendholdem.tournament.TournamentPolicy
import com.friendholdem.tournament.TournamentState
import com.friendholdem.network.GameConnection
import com.friendholdem.network.LanGameClient
import com.friendholdem.network.WebSocketGameClient
import com.friendholdem.network.LanHostServer
import com.friendholdem.network.NsdAdvertiser
import com.friendholdem.network.NsdRoomDiscovery
import com.friendholdem.protocol.AuthIntent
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
import com.friendholdem.protocol.RefillPayload
import com.friendholdem.protocol.RefillRequestState
import com.friendholdem.protocol.RefillRequestView
import com.friendholdem.protocol.RoomConfig
import com.friendholdem.protocol.RoomGameMode
import com.friendholdem.protocol.RoomRunState
import com.friendholdem.protocol.PublicPlayer
import com.friendholdem.protocol.StateSnapshot
import com.friendholdem.protocol.SystemNotice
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
    enum class CommandPhase { PENDING, SUCCEEDED, REJECTED, TIMED_OUT, DISCONNECTED }
    data class CommandFeedback(
        val commandId: String,
        val operation: String,
        val phase: CommandPhase,
        val errorCode: String? = null,
    )

    data class LobbyPlayer(
        val id: String,
        val nickname: String,
        val isHost: Boolean,
        val seat: Int,
        val connected: Boolean = true,
        val chips: Long = 1_000,
        val participation: PlayerParticipationStatus = PlayerParticipationStatus.PLAYING,
        val installationId: String? = null,
        val accountId: String? = null,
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
        val roomConfig: RoomConfig = RoomConfig(),
        val game: StateSnapshot? = null,
        val commandFeedback: CommandFeedback? = null,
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
    private var hostDisconnectJob: Job? = null
    private val peers = ConcurrentHashMap<String, LobbyPlayer>()
    private val peerSessions = ConcurrentHashMap<String, String>()
    private val pendingCommands = ConcurrentHashMap<String, String>()
    private val pendingCommandJobs = ConcurrentHashMap<String, Job>()
    private var revision = 0L
    private var hostNickname = ""
    private var gameState: EngineState? = null
    private var clientPlayerId: String? = null
    private var clientSessionId: String? = null
    private var publicHostCredential: String? = null
    private var historyBuilder: HandEventChainBuilder? = null
    private var historyStore: AndroidHistoryStore? = null
    private var secureAccountStore: SecureAccountStore? = null
    private var lanAccountStore: LanAccountAuthorityStore? = null
    private var currentAuthority: String? = null
    private var currentUsername: String? = null
    private val voluntaryRevealed = linkedSetOf<String>()
    private val recentTableEvents = ArrayDeque<TableEvent>()
    private val refillRequests = linkedMapOf<String, RefillRequestView>()
    private val systemNotices = ArrayDeque<SystemNotice>()
    private var refillNoticeIndex = 0
    private var tableEventCursor = 0L
    private var turnTimerGeneration = 0L
    private var turnTimerHand: Long? = null
    private var turnTimerActor: String? = null
    private var turnTimerDeadlineEpochMillis: Long? = null
    private var turnTimerJob: Job? = null
    private var nextHandAtEpochMillis: Long? = null
    private var nextHandJob: Job? = null
    private var tournamentState: TournamentState? = null
    private var tournamentRunningSinceElapsed: Long? = null
    private var tournamentTimerGeneration = 0L
    private var tournamentJob: Job? = null
    private var lastDealerSeat: Int? = null
    private var lastHandNumber = 0L

    private const val NEXT_HAND_DELAY_MILLIS = 8_000L
    private const val COMMAND_TIMEOUT_MILLIS = 12_000L
    const val OP_PLAYER_ACTION = "PLAYER_ACTION"

    fun discover(context: Context): Flow<List<DiscoveredRoom>> = NsdRoomDiscovery(context.applicationContext).rooms()

    private fun startHostDisconnectCollector(host: LanHostServer) {
        hostDisconnectJob?.cancel()
        hostDisconnectJob = scope.launch {
            host.disconnects.collect { connectionId ->
                val player = peers.remove(connectionId) ?: return@collect
                peerSessions.remove(connectionId)
                revision++
                _state.update { ui ->
                    ui.copy(players = ui.players.map {
                        if (it.id == player.id) it.copy(connected = false) else it
                    })
                }
                broadcastSnapshot()
            }
        }
    }

    fun observeHostHands(): Flow<List<HandEntity>> {
        val roomId = _state.value.roomId ?: return flowOf(emptyList())
        return historyStore?.observeHands(roomId) ?: flowOf(emptyList())
    }

    suspend fun replayFrames(handId: String): List<ReplayFrame> =
        historyStore?.replayFrames(handId, ReplayVisibility.FULL, "host").orEmpty()

    fun host(
        context: Context,
        roomName: String,
        usernameInput: String,
        nickname: String,
        password: String,
        authIntent: AuthIntent,
        config: RoomConfig = RoomConfig(),
    ): Int {
        closeConnections()
        hostNickname = nickname.trim().take(24)
        val username = AccountCredentials.normalizeUsername(usernameInput)
        val authority = "lan:${InstallationIdentity.fingerprint()}"
        secureAccountStore = SecureAccountStore(context.applicationContext)
        lanAccountStore = LanAccountAuthorityStore(context.applicationContext)
        val profile = secureAccountStore?.profile(authority, username)
        val authentication = lanAccountStore?.authenticate(
            Hello(
                appVersion = "3.0.0",
                nickname = hostNickname,
                installationId = InstallationIdentity.id(context),
                username = username,
                password = password.takeIf { authIntent != AuthIntent.TOKEN_LOGIN },
                authToken = profile?.authToken.takeIf { authIntent == AuthIntent.TOKEN_LOGIN },
                devicePublicKey = InstallationIdentity.publicKeyBase64(),
                authIntent = authIntent,
            ),
        ) ?: error("AUTH_STORE_UNAVAILABLE")
        val account = authentication.account ?: error(authentication.errorCode ?: "AUTHENTICATION_FAILED")
        currentAuthority = authority
        currentUsername = username
        secureAccountStore?.save(
            SavedAuthorityProfile(authority, username, account.accountId, account.token),
        )
        val roomId = randomToken(8)
        val inviteCode = SecureRandom().nextInt(1_000_000).toString().padStart(6, '0')
        val fingerprint = InstallationIdentity.fingerprint()
        val host = LanHostServer(sslContext = InstallationIdentity.tlsServerContext()).also { it.start() }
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
                    authorityFingerprint = fingerprint,
                )
            }
        }.getOrNull()
        val hostPlayer = LobbyPlayer(
            "host", hostNickname, isHost = true, seat = 0,
            chips = config.initialStack,
            installationId = InstallationIdentity.id(context),
            accountId = account.accountId,
        )
        _state.value = UiState(
            role = Role.HOST,
            roomId = roomId,
            roomName = roomName.ifBlank { "$hostNickname's table" },
            inviteCode = inviteCode,
            address = localEndpoint(context, host.port).takeIf(String::isNotBlank)?.let { "$it#$fingerprint" },
            localPlayerId = "host",
            players = listOf(hostPlayer),
            connected = true,
            roomConfig = config,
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
        startHostDisconnectCollector(host)
        return host.port
    }

    suspend fun join(
        context: Context,
        address: String,
        usernameInput: String,
        nickname: String,
        password: String,
        authIntent: AuthIntent,
        installationId: String,
        expectedRoomId: String? = null,
        admissionToken: String? = null,
        appVersion: String = "0.3.0",
    ) {
        closeConnections()
        val username = AccountCredentials.normalizeUsername(usernameInput)
        val authority = address.trim().lowercase()
        secureAccountStore = SecureAccountStore(context.applicationContext)
        currentAuthority = authority
        currentUsername = username
        val profile = secureAccountStore?.profile(authority, username)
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
                val (endpoint, fingerprint) = splitLanAddress(address)
                val (host, port) = parseAddress(endpoint)
                LanGameClient.connect(
                    host,
                    port,
                    sslContext = InstallationIdentity.pinnedTlsClientContext(fingerprint),
                )
            }
            client = connection
            connection.setReadTimeoutMillis(10_000)
            connection.send(
                Hello(
                    appVersion = appVersion,
                    roomId = expectedRoomId,
                    nickname = nickname.trim().take(18),
                    installationId = installationId,
                    admissionToken = admissionToken,
                    username = username,
                    password = password.takeIf { authIntent != AuthIntent.TOKEN_LOGIN },
                    authToken = profile?.authToken.takeIf { authIntent == AuthIntent.TOKEN_LOGIN },
                    devicePublicKey = InstallationIdentity.publicKeyBase64(),
                    authIntent = authIntent,
                ),
            )
            val welcome = withTimeout(10_000L) {
                when (val response = connection.read()) {
                    is Welcome -> response
                    is ProtocolError -> error(response.code)
                    else -> error("EXPECTED_WELCOME")
                }
            }
            connection.setReadTimeoutMillis(0)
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
        context: Context,
        address: String,
        usernameInput: String,
        nickname: String,
        password: String,
        authIntent: AuthIntent,
        installationId: String,
        roomName: String,
        config: RoomConfig = RoomConfig(),
    ): Boolean {
        closeConnections()
        val username = AccountCredentials.normalizeUsername(usernameInput)
        val authority = address.trim().lowercase()
        secureAccountStore = SecureAccountStore(context.applicationContext)
        currentAuthority = authority
        currentUsername = username
        val profile = secureAccountStore?.profile(authority, username)
        _state.value = UiState(
            role = Role.CLIENT,
            roomKind = RoomKind.PUBLIC,
            roomName = roomName,
            connected = false,
            roomConfig = config,
        )
        var openingConnection: GameConnection? = null
        return runCatching {
            val connection = withTimeout(10_000L) { WebSocketGameClient.connect(address) }
                .also { openingConnection = it }
            val requestId = UUID.randomUUID().toString()
            connection.send(CreateRoomRequest(requestId, config))
            val created = when (val response = withTimeout(10_000L) { connection.read() }) {
                is CreateRoomResponse -> response
                is DirectoryError -> error(response.code)
                else -> error("UNEXPECTED_DIRECTORY_RESPONSE")
            }
            val requestedTournament = config.tournament
            if (requestedTournament != null && created.config.tournament?.presetId != requestedTournament.presetId) {
                error("TOURNAMENT_SERVER_UPDATE_REQUIRED")
            }
            publicHostCredential = created.hostCredential
            _state.update {
                it.copy(
                    roomId = created.roomId,
                    inviteCode = created.inviteCode,
                    address = address,
                    roomName = roomName,
                    roomConfig = created.config,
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
                    username = username,
                    password = password.takeIf { authIntent != AuthIntent.TOKEN_LOGIN },
                    authToken = profile?.authToken.takeIf { authIntent == AuthIntent.TOKEN_LOGIN },
                    devicePublicKey = InstallationIdentity.publicKeyBase64(),
                    authIntent = authIntent,
                ),
            )
            val welcome = when (val response = withTimeout(10_000L) { connection.read() }) {
                is Welcome -> response
                is ProtocolError -> error(response.code)
                else -> error("EXPECTED_WELCOME")
            }
            client = connection
            openingConnection = null
            handleServerMessage(welcome)
            startClientReadLoop(connection)
            true
        }.getOrElse { error ->
            runCatching { openingConnection?.close() }
            _state.update { it.copy(error = error.message ?: "CREATE_PUBLIC_ROOM_FAILED", connected = false) }
            false
        }
    }

    suspend fun resolvePublicInvite(
        context: Context,
        address: String,
        inviteCode: String,
        usernameInput: String,
        nickname: String,
        password: String,
        authIntent: AuthIntent,
        installationId: String,
    ): Boolean {
        closeConnections()
        val username = AccountCredentials.normalizeUsername(usernameInput)
        val authority = address.trim().lowercase()
        secureAccountStore = SecureAccountStore(context.applicationContext)
        currentAuthority = authority
        currentUsername = username
        val profile = secureAccountStore?.profile(authority, username)
        _state.value = UiState(role = Role.CLIENT, roomKind = RoomKind.PUBLIC, inviteCode = inviteCode, address = address)
        var openingConnection: GameConnection? = null
        return runCatching {
            val connection = withTimeout(10_000L) { WebSocketGameClient.connect(address) }
                .also { openingConnection = it }
            val requestId = UUID.randomUUID().toString()
            connection.send(ResolveInviteRequest(requestId, inviteCode))
            val resolved = when (val response = withTimeout(10_000L) { connection.read() }) {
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
                    username = username,
                    password = password.takeIf { authIntent != AuthIntent.TOKEN_LOGIN },
                    authToken = profile?.authToken.takeIf { authIntent == AuthIntent.TOKEN_LOGIN },
                    devicePublicKey = InstallationIdentity.publicKeyBase64(),
                    authIntent = authIntent,
                ),
            )
            val welcome = when (val response = withTimeout(10_000L) { connection.read() }) {
                is Welcome -> response
                is ProtocolError -> error(response.code)
                else -> error("EXPECTED_WELCOME")
            }
            client = connection
            openingConnection = null
            handleServerMessage(welcome)
            startClientReadLoop(connection)
            true
        }.getOrElse { error ->
            runCatching { openingConnection?.close() }
            _state.update { it.copy(error = error.message ?: "INVITE_NOT_FOUND", connected = false) }
            false
        }
    }

    private fun startClientReadLoop(connection: GameConnection) {
        readJob = scope.launch {
            try {
                while (true) handleServerMessage(connection.read())
            } catch (error: Exception) {
                failAllPending(CommandPhase.DISCONNECTED, error.message ?: "CONNECTION_CLOSED")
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
        val seat = (0 until _state.value.roomConfig.maxPlayers).firstOrNull { it !in usedSeats } ?: return false
        val bot = LobbyPlayer(
            "bot-1", "AI Tester", isHost = false, seat = seat,
            chips = _state.value.roomConfig.initialStack,
        )
        _state.update { it.copy(players = (it.players + bot).sortedBy(LobbyPlayer::seat)) }
        revision++
        scope.launch { broadcastSnapshot() }
        return true
    }

    private fun tournamentElapsedMillis(): Long {
        val state = tournamentState ?: return 0
        val running = tournamentRunningSinceElapsed ?: return state.accumulatedActiveMillis
        return state.accumulatedActiveMillis + (SystemClock.elapsedRealtime() - running).coerceAtLeast(0)
    }

    private fun freezeTournamentClock() {
        val state = tournamentState ?: return
        tournamentState = state.copy(accumulatedActiveMillis = tournamentElapsedMillis())
        tournamentRunningSinceElapsed = null
        scheduleTournamentBoundary()
    }

    private fun resumeTournamentClock() {
        val state = tournamentState ?: return
        if (state.status != com.friendholdem.protocol.TournamentStatus.RUNNING ||
            _state.value.roomRunState != RoomRunState.ACTIVE
        ) return
        if (tournamentRunningSinceElapsed == null) tournamentRunningSinceElapsed = SystemClock.elapsedRealtime()
        scheduleTournamentBoundary()
    }

    private fun scheduleTournamentBoundary() {
        tournamentTimerGeneration++
        tournamentJob?.cancel(); tournamentJob = null
        val state = tournamentState ?: return
        val tournament = _state.value.roomConfig.tournament ?: return
        if (state.status != com.friendholdem.protocol.TournamentStatus.RUNNING ||
            _state.value.roomRunState != RoomRunState.ACTIVE || tournamentRunningSinceElapsed == null
        ) return
        val elapsed = tournamentElapsedMillis()
        val boundary = listOfNotNull(
            TournamentPolicy.nextLevelAt(tournament, elapsed),
            tournament.rebuyDurationMillis.takeIf { elapsed < it },
        ).minOrNull() ?: return
        val generation = tournamentTimerGeneration
        tournamentJob = scope.launch {
            delay((boundary - elapsed).coerceAtLeast(1))
            synchronized(this@RoomRuntime) {
                if (generation != tournamentTimerGeneration) return@synchronized
                reconcileTournamentBoundary()
            }
            publishAuthorityState()
            scheduleTournamentBoundary()
        }
    }

    private fun reconcileTournamentBoundary() {
        val tournament = _state.value.roomConfig.tournament ?: return
        val state = tournamentState ?: return
        val elapsed = tournamentElapsedMillis()
        val level = TournamentPolicy.levelIndex(tournament, elapsed)
        if (level != state.appliedLevelIndex && gameState?.phase != HandPhase.BETTING) {
            tournamentState = state.copy(appliedLevelIndex = level)
            revision++
        }
        if (!TournamentPolicy.rebuysOpen(tournament, elapsed)) {
            val pending = refillRequests.filterValues { it.state == RefillRequestState.PENDING }
            pending.forEach { (id, request) ->
                refillRequests[id] = request.copy(state = RefillRequestState.REJECTED)
                _state.update { ui -> ui.copy(players = ui.players.map {
                    if (it.id == request.playerId) it.copy(participation = PlayerParticipationStatus.ELIMINATED) else it
                }) }
            }
            if (pending.isNotEmpty()) revision++
            if (gameState?.phase != HandPhase.BETTING) finalizeTournamentEliminations(elapsed)
        }
    }

    private fun finalizeTournamentEliminations(elapsed: Long = tournamentElapsedMillis()) {
        val tournament = _state.value.roomConfig.tournament ?: return
        var state = tournamentState ?: return
        val stacks = _state.value.players.associate { it.id to it.chips }
        state = state.copy(
            eliminations = TournamentPolicy.finalEliminations(state, stacks, lastHandNumber),
            accumulatedActiveMillis = elapsed,
        )
        state = TournamentPolicy.maybeComplete(
            state, stacks, elapsed, tournament,
            refillRequests.values.any { it.state == RefillRequestState.PENDING },
        )
        tournamentState = state
        if (state.status == com.friendholdem.protocol.TournamentStatus.COMPLETED) {
            cancelNextHand()
            tournamentRunningSinceElapsed = null
            tournamentJob?.cancel(); tournamentJob = null
        }
    }

    fun startGame(): Boolean {
        if (_state.value.role == Role.REMOTE_HOST) {
            scope.launch { sendRemoteCommand(CommandKind.START_GAME) }
            return true
        }
        if (_state.value.role != Role.HOST) return false
        if (_state.value.roomRunState != RoomRunState.ACTIVE) return false
        if (tournamentState?.status == com.friendholdem.protocol.TournamentStatus.COMPLETED) return false
        if (gameState?.phase == HandPhase.BETTING) return false
        reconcileTournamentBoundary()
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
        val config = _state.value.roomConfig
        val tournament = config.tournament
        val elapsed = tournamentElapsedMillis()
        val blind = tournament?.let { TournamentPolicy.level(it, elapsed) }
        gameState = PokerEngine.startHand(
            tablePlayers,
            smallBlind = blind?.smallBlind ?: config.smallBlind,
            bigBlind = blind?.bigBlind ?: config.bigBlind,
            previousDealerSeat = lastDealerSeat,
            handNumber = lastHandNumber + 1,
        )
        revision++
        val currentGame = gameState ?: return false
        if (tournament != null) {
            val existing = tournamentState
            tournamentState = if (existing == null) TournamentPolicy.lockRoster(
                tablePlayers.map { it.id to it.seat },
                tablePlayers.associate { it.id to it.chips },
                currentGame.dealerSeat,
            ) else TournamentPolicy.beginHand(
                existing,
                tablePlayers.associate { it.id to it.chips },
                currentGame.dealerSeat,
                elapsed,
                tournament,
            )
            if (tournamentRunningSinceElapsed == null) tournamentRunningSinceElapsed = SystemClock.elapsedRealtime()
            scheduleTournamentBoundary()
        }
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
            LobbyPlayer(
                saved.id, saved.nickname, saved.isHost, saved.seat, saved.isHost, saved.chips,
                participation, saved.installationId, saved.accountId,
            )
        }
        if (restoredPlayers.none { it.isHost } || restoredPlayers.map { it.seat }.distinct().size != restoredPlayers.size) return false
        val fingerprint = InstallationIdentity.fingerprint()
        val host = LanHostServer(sslContext = InstallationIdentity.tlsServerContext()).also { it.start() }
        server = host
        historyStore = store
        secureAccountStore = SecureAccountStore(context.applicationContext)
        lanAccountStore = LanAccountAuthorityStore(context.applicationContext)
        currentAuthority = "lan:${InstallationIdentity.fingerprint()}"
        currentUsername = runCatching {
            AccountCredentials.normalizeUsername(restoredPlayers.first { it.isHost }.nickname)
        }.getOrNull()
        hostNickname = restoredPlayers.first { it.isHost }.nickname
        lastDealerSeat = checkpoint.dealerSeat
        lastHandNumber = checkpoint.handNumber
        refillRequests.clear()
        checkpoint.refillRequests.forEach { refillRequests[it.requestId] = it }
        systemNotices.clear()
        systemNotices.addAll(checkpoint.systemNotices.takeLast(Protocol.MAX_SYSTEM_NOTICES))
        tournamentState = checkpoint.tournamentState
        tournamentRunningSinceElapsed = null
        val inviteCode = SecureRandom().nextInt(1_000_000).toString().padStart(6, '0')
        _state.value = UiState(
            role = Role.HOST,
            roomId = checkpoint.roomId,
            roomName = checkpoint.roomName,
            inviteCode = inviteCode,
            address = localEndpoint(context, host.port).takeIf(String::isNotBlank)?.let { "$it#$fingerprint" },
            localPlayerId = restoredPlayers.first { it.isHost }.id,
            players = restoredPlayers.sortedBy(LobbyPlayer::seat),
            connected = true,
            roomRunState = RoomRunState.PAUSED,
            roomConfig = checkpoint.config,
        )
        advertiser = runCatching {
            NsdAdvertiser(context.applicationContext).also {
                it.register(
                    checkpoint.roomName, host.port, inviteCode, checkpoint.roomId, Protocol.MAJOR,
                    RoomRunState.PAUSED.name, fingerprint,
                )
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
        startHostDisconnectCollector(host)
        return true
    }

    fun pauseAfterHand() {
        when (_state.value.role) {
            Role.REMOTE_HOST -> scope.launch { sendRemoteCommand(CommandKind.PAUSE_AFTER_HAND) }
            Role.HOST -> {
                val pending = gameState?.phase == HandPhase.BETTING
                _state.update { it.copy(roomRunState = if (pending) RoomRunState.PAUSE_PENDING else RoomRunState.PAUSED) }
                if (!pending) {
                    clearTurnTimer()
                    freezeTournamentClock()
                }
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
                    resumeTournamentClock()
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
            authorityFingerprint = InstallationIdentity.fingerprint(),
        )
    }

    private suspend fun sendRemoteCommand(
        kind: CommandKind,
        operation: String = kind.name,
        action: com.friendholdem.protocol.PlayerActionPayload? = null,
        refill: com.friendholdem.protocol.RefillPayload? = null,
        text: String? = null,
        targetPlayerId: String? = null,
    ): Boolean {
        val session = clientSessionId ?: return false
        val connection = client ?: return false
        val commandId = UUID.randomUUID().toString()
        val started = synchronized(this) {
            if (pendingCommands.containsValue(operation)) false
            else {
                pendingCommands[commandId] = operation
                true
            }
        }
        if (!started) return false
        _state.update {
            it.copy(commandFeedback = CommandFeedback(commandId, operation, CommandPhase.PENDING), error = null)
        }
        pendingCommandJobs[commandId] = scope.launch {
            delay(COMMAND_TIMEOUT_MILLIS)
            completePendingCommand(commandId, CommandPhase.TIMED_OUT, "COMMAND_TIMEOUT")
        }
        return runCatching {
            connection.send(
                ClientCommand(
                    commandId = commandId,
                    expectedRevision = revision,
                    sessionId = session,
                    kind = kind,
                    action = action,
                    refill = refill,
                    text = text,
                    targetPlayerId = targetPlayerId,
                ),
            )
            true
        }.getOrElse { error ->
            completePendingCommand(commandId, CommandPhase.DISCONNECTED, error.message ?: "SEND_FAILED")
            false
        }
    }

    private fun completePendingCommand(commandId: String, phase: CommandPhase, errorCode: String? = null) {
        val operation = pendingCommands.remove(commandId) ?: return
        pendingCommandJobs.remove(commandId)?.cancel()
        _state.update {
            it.copy(
                commandFeedback = CommandFeedback(commandId, operation, phase, errorCode),
                error = errorCode.takeIf { phase != CommandPhase.SUCCEEDED },
            )
        }
        if (phase == CommandPhase.SUCCEEDED) scope.launch {
            delay(900)
            _state.update { current ->
                if (current.commandFeedback?.commandId == commandId) current.copy(commandFeedback = null) else current
            }
        }
    }

    private fun failAllPending(phase: CommandPhase, errorCode: String) {
        pendingCommands.keys.toList().forEach { completePendingCommand(it, phase, errorCode) }
    }

    private fun beginLocalOperation(operation: String): String? {
        val commandId = UUID.randomUUID().toString()
        val started = synchronized(this) {
            if (pendingCommands.containsValue(operation)) false
            else {
                pendingCommands[commandId] = operation
                true
            }
        }
        if (!started) return null
        _state.update {
            it.copy(commandFeedback = CommandFeedback(commandId, operation, CommandPhase.PENDING), error = null)
        }
        return commandId
    }

    private fun operationPending(operation: String): Boolean = pendingCommands.containsValue(operation)

    fun sendAction(action: String, amountTo: Long? = null) {
        if (operationPending(OP_PLAYER_ACTION)) return
        when (_state.value.role) {
            Role.HOST -> {
                val commandId = beginLocalOperation(OP_PLAYER_ACTION) ?: return
                val accepted = applyGameAction("host", action, amountTo)
                if (accepted) {
                    val botActed = runBotTurns()
                    armTurnTimer(botActed)
                    scope.launch { publishGame() }
                    completePendingCommand(commandId, CommandPhase.SUCCEEDED)
                } else {
                    completePendingCommand(commandId, CommandPhase.REJECTED, "ILLEGAL_ACTION")
                }
            }
            Role.CLIENT, Role.REMOTE_HOST -> scope.launch {
                sendRemoteCommand(
                    kind = CommandKind.PLAYER_ACTION,
                    operation = OP_PLAYER_ACTION,
                    action = com.friendholdem.protocol.PlayerActionPayload(action, amountTo),
                )
            }
            Role.NONE -> Unit
        }
    }

    fun requestRefill(amount: Long): Boolean {
        if (amount !in 100..Protocol.MAX_CHIPS || operationPending(CommandKind.REFILL.name)) return false
        return when (_state.value.role) {
            Role.HOST -> {
                val commandId = beginLocalOperation(CommandKind.REFILL.name) ?: return false
                val accepted = requestRefillAuthority("host", amount)
                completePendingCommand(
                    commandId,
                    if (accepted) CommandPhase.SUCCEEDED else CommandPhase.REJECTED,
                    if (accepted) null else "REFILL_NOT_AVAILABLE",
                )
                accepted
            }
            Role.CLIENT, Role.REMOTE_HOST -> {
                scope.launch {
                    sendRemoteCommand(
                        CommandKind.REFILL,
                        refill = RefillPayload(amount),
                    )
                }
                true
            }
            Role.NONE -> false
        }
    }

    fun decideRefill(requestId: String, approve: Boolean): Boolean {
        val kind = if (approve) CommandKind.APPROVE_REFILL else CommandKind.REJECT_REFILL
        if (!_state.value.isHost || operationPending(kind.name)) return false
        return when (_state.value.role) {
            Role.HOST -> {
                val commandId = beginLocalOperation(kind.name) ?: return false
                val accepted = decideRefillAuthority(requestId, approve)
                completePendingCommand(
                    commandId,
                    if (accepted) CommandPhase.SUCCEEDED else CommandPhase.REJECTED,
                    if (accepted) null else "REFILL_REQUEST_NOT_FOUND",
                )
                accepted
            }
            Role.REMOTE_HOST -> {
                scope.launch {
                    sendRemoteCommand(kind, refill = RefillPayload(_state.value.roomConfig.initialStack, requestId))
                }
                true
            }
            else -> false
        }
    }

    @Synchronized
    private fun requestRefillAuthority(playerId: String, amount: Long): Boolean {
        reconcileTournamentBoundary()
        val tournament = _state.value.roomConfig.tournament
        if (tournament != null && !TournamentPolicy.rebuysOpen(tournament, tournamentElapsedMillis())) return false
        val effectiveAmount = tournament?.rebuyAmount ?: amount
        if (tournament != null && amount != tournament.rebuyAmount) return false
        val player = _state.value.players.firstOrNull { it.id == playerId } ?: return false
        if (player.chips != 0L || effectiveAmount !in 100..Protocol.MAX_CHIPS) return false
        if (gameState?.phase == HandPhase.BETTING && gameState?.players?.any { it.id == playerId } == true) return false
        if (refillRequests.values.any { it.playerId == playerId && it.state == RefillRequestState.PENDING }) return false
        refillRequests.entries.removeIf { it.value.playerId == playerId }
        val request = RefillRequestView(
            requestId = UUID.randomUUID().toString(),
            playerId = playerId,
            amount = effectiveAmount,
            requestedAtEpochMillis = System.currentTimeMillis(),
        )
        refillRequests[request.requestId] = request
        val participation = if (_state.value.roomConfig.gameMode == RoomGameMode.KNOCKOUT) {
            PlayerParticipationStatus.ELIMINATED_AWAITING_APPROVAL
        } else PlayerParticipationStatus.WAITING_REFILL
        _state.update { ui -> ui.copy(players = ui.players.map { if (it.id == playerId) it.copy(participation = participation) else it }) }
        revision++
        publishAuthorityState()
        return true
    }

    @Synchronized
    private fun decideRefillAuthority(requestId: String, approve: Boolean): Boolean {
        reconcileTournamentBoundary()
        val tournament = _state.value.roomConfig.tournament
        if (approve && tournament != null && !TournamentPolicy.rebuysOpen(tournament, tournamentElapsedMillis())) return false
        val request = refillRequests[requestId]?.takeIf { it.state == RefillRequestState.PENDING } ?: return false
        val player = _state.value.players.firstOrNull { it.id == request.playerId } ?: return false
        if (player.chips != 0L) return false
        refillRequests[requestId] = request.copy(
            state = if (approve) RefillRequestState.APPROVED else RefillRequestState.REJECTED,
        )
        val participation = when {
            approve && gameState?.phase == HandPhase.BETTING -> PlayerParticipationStatus.WAITING_NEXT_HAND
            approve -> PlayerParticipationStatus.PLAYING
            tournament != null && TournamentPolicy.rebuysOpen(tournament, tournamentElapsedMillis()) -> {
                PlayerParticipationStatus.WAITING_REFILL
            }
            _state.value.roomConfig.gameMode == RoomGameMode.KNOCKOUT -> PlayerParticipationStatus.ELIMINATED
            else -> PlayerParticipationStatus.WAITING_REFILL
        }
        _state.update { ui ->
            ui.copy(players = ui.players.map {
                if (it.id == player.id) it.copy(chips = if (approve) request.amount else 0, participation = participation) else it
            })
        }
        revision++
        if (approve) {
            systemNotices += SystemNotice(
                noticeId = UUID.randomUUID().toString(),
                key = "refill_approved_${refillNoticeIndex++ % 5 + 1}",
                playerId = player.id,
                amount = request.amount,
                resultingRevision = revision,
            )
            while (systemNotices.size > Protocol.MAX_SYSTEM_NOTICES) systemNotices.removeFirst()
            rescheduleNextHandIfPossible()
        }
        publishAuthorityState()
        return true
    }

    private fun publishAuthorityState() {
        scope.launch {
            if (gameState != null) publishGame() else broadcastSnapshot()
            runCatching { persistCheckpoint() }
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
                sendRemoteCommand(CommandKind.SEND_CHAT, text = clean)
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
        val authentication = lanAccountStore?.authenticate(hello)
        val account = authentication?.account
        if (account == null) {
            host.send(connectionId, ProtocolError(authentication?.errorCode ?: "AUTHENTICATION_FAILED"))
            host.disconnect(connectionId)
            return
        }
        peers.entries.filter { it.value.accountId == account.accountId }.forEach { (oldConnectionId, _) ->
            peers.remove(oldConnectionId)
            peerSessions.remove(oldConnectionId)
            host.send(oldConnectionId, ProtocolError("SESSION_REPLACED"))
            host.disconnect(oldConnectionId)
        }
        val nickname = hello.nickname.trim().take(24)
        val recovered = _state.value.players.firstOrNull { it.accountId == account.accountId }
        if (recovered == null && tournamentState?.entrants?.isNotEmpty() == true) {
            host.send(connectionId, ProtocolError("TOURNAMENT_ROSTER_LOCKED"))
            host.disconnect(connectionId)
            return
        }
        if (nickname.isBlank() || (recovered == null && _state.value.players.any {
                it.nickname.equals(nickname, ignoreCase = true)
            })) {
            host.send(connectionId, ProtocolError("INVALID_OR_DUPLICATE_NICKNAME"))
            return
        }
        if (recovered == null && _state.value.players.size >= _state.value.roomConfig.maxPlayers) {
            host.send(connectionId, ProtocolError("ROOM_FULL"))
            return
        }
        val player = recovered?.copy(connected = true) ?: run {
            val usedSeats = _state.value.players.mapTo(mutableSetOf()) { it.seat }
            val seat = (0 until _state.value.roomConfig.maxPlayers).first { it !in usedSeats }
            val participation = if (gameState?.phase == HandPhase.BETTING) {
                PlayerParticipationStatus.WAITING_NEXT_HAND
            } else PlayerParticipationStatus.PLAYING
            LobbyPlayer(
                UUID.randomUUID().toString(), nickname, isHost = false, seat = seat,
                chips = _state.value.roomConfig.initialStack,
                participation = participation,
                installationId = hello.installationId,
                accountId = account.accountId,
            )
        }
        peers[connectionId] = player
        val session = randomToken(16)
        peerSessions[connectionId] = session
        revision++
        _state.update { ui ->
            ui.copy(players = (ui.players.filterNot { it.id == player.id } + player).sortedBy(LobbyPlayer::seat))
        }
        host.send(
            connectionId,
            Welcome(
                player.id, session, randomToken(24), _state.value.roomId.orEmpty(), 1, revision,
                protocolMinor = Protocol.MINOR,
                hostPlayerId = "host",
                capabilities = buildList {
                    addAll(listOf("accounts", "refill_approval", "action_feedback"))
                    if (_state.value.roomConfig.tournament != null) add("tournament_v1")
                },
                accountId = account.accountId,
                authToken = account.token,
            ),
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
            CommandKind.REFILL -> {
                val amount = command.refill?.amount
                val accepted = amount != null && requestRefillAuthority(player.id, amount)
                host.send(
                    connectionId,
                    CommandResult(command.commandId, accepted, revision, if (accepted) null else "REFILL_NOT_AVAILABLE"),
                )
            }
            CommandKind.APPROVE_REFILL, CommandKind.REJECT_REFILL -> {
                host.send(connectionId, CommandResult(command.commandId, false, revision, "NOT_HOST"))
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
                    when {
                        player.chips == 0L && !player.id.startsWith("bot-") -> player.copy(
                            participation = when {
                                ui.roomConfig.tournament?.let {
                                    TournamentPolicy.rebuysOpen(it, tournamentElapsedMillis())
                                } == true -> PlayerParticipationStatus.WAITING_REFILL
                                ui.roomConfig.gameMode == RoomGameMode.KNOCKOUT -> PlayerParticipationStatus.ELIMINATED
                                else -> PlayerParticipationStatus.WAITING_REFILL
                            },
                        )
                        player.participation == PlayerParticipationStatus.WAITING_NEXT_HAND -> {
                            player.copy(participation = PlayerParticipationStatus.PLAYING)
                        }
                        else -> player
                    }
                },
            )
        }
        _state.value.roomConfig.tournament?.let { tournament ->
            val elapsed = tournamentElapsedMillis()
            reconcileTournamentBoundary()
            if (!TournamentPolicy.rebuysOpen(tournament, elapsed)) finalizeTournamentEliminations(elapsed)
        }
        if (_state.value.roomRunState == RoomRunState.PAUSED) {
            freezeTournamentClock()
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
                    player.participation.name, player.connected, player.installationId, player.accountId,
                )
            },
            config = ui.roomConfig,
            refillRequests = refillRequests.values.toList(),
            systemNotices = systemNotices.toList(),
            tournamentState = tournamentState?.copy(accumulatedActiveMillis = tournamentElapsedMillis()),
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

    private fun tournamentSnapshot(): com.friendholdem.protocol.TournamentSnapshot? {
        val tournament = _state.value.roomConfig.tournament ?: return null
        val state = tournamentState ?: return null
        return TournamentPolicy.snapshot(
            state = state,
            config = tournament,
            activeElapsedMillis = tournamentElapsedMillis(),
            clockAsOfEpochMillis = System.currentTimeMillis(),
            timerRunning = tournamentRunningSinceElapsed != null && _state.value.roomRunState == RoomRunState.ACTIVE,
            stacks = _state.value.players.associate { it.id to it.chips },
            rebuyPending = refillRequests.values.filter { it.state == RefillRequestState.PENDING }
                .mapTo(mutableSetOf()) { it.playerId },
        )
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
                val displayedStack = if (game.phase == HandPhase.COMPLETE) lobbyPlayer.chips else player?.stack ?: lobbyPlayer.chips
                PublicPlayer(
                    lobbyPlayer.id, lobbyPlayer.nickname, lobbyPlayer.seat,
                    displayedStack, player?.streetBet ?: 0,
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
            roomConfig = _state.value.roomConfig,
            refillRequests = refillRequests.values.toList(),
            systemNotices = systemNotices.toList(),
            tournament = tournamentSnapshot(),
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
            roomConfig = ui.roomConfig,
            refillRequests = refillRequests.values.toList(),
            systemNotices = systemNotices.toList(),
            tournament = tournamentSnapshot(),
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
                val authority = currentAuthority
                val username = currentUsername
                val accountId = message.accountId
                val authToken = message.authToken
                if (authority != null && username != null && accountId != null && authToken != null) {
                    secureAccountStore?.save(
                        SavedAuthorityProfile(
                            authority = authority,
                            username = username,
                            accountId = accountId,
                            authToken = authToken,
                            lastRoomId = message.roomId,
                        ),
                    )
                }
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
                        roomConfig = message.roomConfig,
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
            is CommandResult -> {
                revision = maxOf(revision, message.resultingRevision)
                completePendingCommand(
                    message.commandId,
                    if (message.accepted) CommandPhase.SUCCEEDED else CommandPhase.REJECTED,
                    message.errorCode,
                )
            }
            is Ping -> scope.launch { client?.send(Pong(message.nonce, revision)) }
            is ProtocolError -> {
                failAllPending(CommandPhase.DISCONNECTED, message.code)
                _state.update { it.copy(error = message.code, connected = false) }
            }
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
        hostDisconnectJob?.cancel(); hostDisconnectJob = null
        advertiser?.close(); advertiser = null
        server?.close(); server = null
        client?.close(); client = null
        peers.clear(); peerSessions.clear()
        pendingCommandJobs.values.forEach(Job::cancel); pendingCommandJobs.clear(); pendingCommands.clear()
        revision = 0
        gameState = null; clientPlayerId = null; clientSessionId = null
        historyBuilder = null; historyStore = null; publicHostCredential = null
        secureAccountStore = null; lanAccountStore = null; currentAuthority = null; currentUsername = null
        voluntaryRevealed.clear(); recentTableEvents.clear(); refillRequests.clear(); systemNotices.clear(); tableEventCursor = 0
        lastDealerSeat = null; lastHandNumber = 0
        tournamentState = null; tournamentRunningSinceElapsed = null
        tournamentJob?.cancel(); tournamentJob = null; tournamentTimerGeneration++
        scope.cancel()
        scope = newScope()
    }

    private fun splitLanAddress(value: String): Pair<String, String> {
        val separator = value.lastIndexOf('#')
        require(separator > 0 && separator < value.lastIndex) { "Use host:port#fingerprint" }
        val fingerprint = value.substring(separator + 1).trim()
        require(fingerprint.matches(Regex("[0-9a-fA-F]{64}"))) { "HOST_FINGERPRINT_REQUIRED" }
        return value.substring(0, separator).trim() to fingerprint.lowercase()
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
        val fallback = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .filterNot { network ->
                    val name = network.name.lowercase()
                    name.startsWith("rmnet") || name.startsWith("tun") || name.startsWith("ppp")
                }
                .sortedBy { network ->
                    val name = network.name.lowercase()
                    when {
                        "softap" in name || name.startsWith("ap") || name.startsWith("swlan") -> 0
                        name.startsWith("wlan") || name.startsWith("wifi") -> 1
                        name.startsWith("eth") -> 2
                        else -> 3
                    }
                }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull {
                    !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isMulticastAddress &&
                        it.hostAddress?.contains(':') == false
                }
        }.getOrNull()
        val address = (preferred ?: fallback)?.hostAddress?.substringBefore('%') ?: return ""
        return if (address.contains(':')) "[$address]:$port" else "$address:$port"
    }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
