package com.friendholdem.server

import com.friendholdem.protocol.*
import com.friendholdem.transport.jvm.MessageConnection
import com.friendholdem.transport.jvm.SocketServer
import com.friendholdem.transport.jvm.WebSocketServer
import com.lanholdem.core.history.EngineHistoryAdapter
import com.lanholdem.core.history.HandEventChainBuilder
import com.lanholdem.core.rules.*
import com.friendholdem.tournament.TournamentPolicy
import com.friendholdem.tournament.TournamentState
import java.io.EOFException
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val BOT_PLAYBACK_DELAY_MILLIS = 2_500L

class HoldemServer(
    val host: String,
    requestedPort: Int,
    dataDirectory: Path,
    val nodeId: String,
    val wsHost: String = "127.0.0.1",
    requestedWsPort: Int? = null,
    val wsPath: String = "/ws",
    rawTcpEnabled: Boolean = true,
    admissionToken: String? = null,
    actionTimeoutMillis: Long = 20_000,
    maxRooms: Int = 1_000,
    directoryRequestsPerMinute: Int = 60,
    admissionTokenTtlMillis: Long = 60_000,
    nextHandDelayMillis: Long = 8_000,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val actionScheduler = Executors.newScheduledThreadPool(2) { task ->
        Thread(task, "lanholdem-action-timeout").apply { isDaemon = true }
    }
    private val checkpointStore = RoomCheckpointStore(dataDirectory)
    private val accountStore = AccountStore(dataDirectory)
    private val legacyRoom = Room(
        roomId = nodeId,
        audit = AuditLog(dataDirectory, nodeId),
        staticAdmissionToken = admissionToken,
        hostCredentialHash = null,
        legacyHost = true,
        actionTimeoutMillis = actionTimeoutMillis,
        scheduler = actionScheduler,
        nextHandDelayMillis = nextHandDelayMillis,
        checkpointStore = checkpointStore,
        inviteCode = null,
        requestedConfig = null,
        recovered = checkpointStore.load(nodeId),
    )
    private val directory = RoomDirectory(
        dataDirectory, actionScheduler, actionTimeoutMillis, nextHandDelayMillis, maxRooms,
        directoryRequestsPerMinute, admissionTokenTtlMillis, checkpointStore, nodeId,
    )
    private val transport = if (rawTcpEnabled) SocketServer(host, requestedPort, ::serveConnection) else null
    private val webSocketTransport = requestedWsPort?.let { WebSocketServer(wsHost, it, wsPath, ::serveConnection) }
    private val heartbeat = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "lanholdem-heartbeat").apply { isDaemon = true }
    }.apply {
        scheduleAtFixedRate({
            legacyRoom.sendHeartbeats()
            directory.rooms().forEach { it.sendHeartbeats() }
        }, 5, 5, TimeUnit.SECONDS)
    }

    val port: Int get() = transport?.port ?: -1
    val webSocketPort: Int? get() = webSocketTransport?.port

    init {
        require(rawTcpEnabled || requestedWsPort != null) { "At least one listener must be enabled" }
        require(actionTimeoutMillis > 0) { "Action timeout must be positive" }
    }

    private fun serveConnection(connection: MessageConnection) {
        var joinedRoom: Room? = null
        try {
            var first = connection.receive()
            when (first) {
                is CreateRoomRequest -> {
                    val result = directory.create(first, connection.remoteAddress)
                    connection.send(result)
                    if (result is DirectoryError) return
                    first = connection.receive()
                }
                is ResolveInviteRequest -> {
                    val result = directory.resolve(first, connection.remoteAddress)
                    connection.send(result)
                    if (result is DirectoryError) return
                    first = connection.receive()
                }
                else -> Unit
            }
            if (first !is Hello) {
                connection.send(ProtocolError("EXPECTED_HELLO"))
                return
            }
            if (first.protocolMajor != Protocol.MAJOR) {
                connection.send(ProtocolError("INCOMPATIBLE_PROTOCOL"))
                return
            }
            val requestedRoomId = first.roomId
            val room = when {
                requestedRoomId == null || requestedRoomId == nodeId -> legacyRoom
                else -> directory.room(requestedRoomId)
            }
            if (room == null) {
                connection.send(ProtocolError("ROOM_ID_MISMATCH"))
                return
            }
            room.rejectionFor(first)?.let { code ->
                connection.send(ProtocolError(code))
                return
            }
            val authentication = accountStore.authenticate(first)
            val account = authentication.account
            if (account == null) {
                connection.send(ProtocolError(authentication.errorCode ?: "AUTHENTICATION_FAILED"))
                return
            }
            if (!room.join(connection, first, account)) return
            joinedRoom = room
            while (!connection.isClosed) {
                when (val message = connection.receive()) {
                    is ClientCommand -> room.command(connection, message)
                    is Ping -> room.replyPong(connection, message)
                    is Pong -> room.recordPong(connection, message)
                    else -> connection.send(ProtocolError("UNEXPECTED_MESSAGE"))
                }
            }
        } catch (_: EOFException) {
        } catch (_: java.io.IOException) {
        } catch (_: IllegalStateException) {
        } catch (_: IllegalArgumentException) {
            runCatching { connection.send(ProtocolError("INVALID_MESSAGE")) }
        } finally {
            joinedRoom?.disconnect(connection)
        }
    }

    fun startGame(): Boolean = legacyRoom.startByServer()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        heartbeat.shutdownNow()
        legacyRoom.close()
        directory.close()
        actionScheduler.shutdownNow()
        transport?.close()
        webSocketTransport?.close()
    }
}

private class RoomDirectory(
    private val dataDirectory: Path,
    private val scheduler: ScheduledExecutorService,
    private val actionTimeoutMillis: Long,
    private val nextHandDelayMillis: Long,
    private val maxRooms: Int,
    private val requestsPerMinute: Int,
    private val tokenTtlMillis: Long,
    private val checkpointStore: RoomCheckpointStore,
    private val legacyRoomId: String,
) {
    private data class Cached(val signature: String, val response: WireMessage)
    private data class Rate(var windowStart: Long, var count: Int)

    private val random = SecureRandom()
    private val byId = linkedMapOf<String, Room>()
    private val byCode = linkedMapOf<String, String>()
    private val cache = linkedMapOf<String, Cached>()
    private val rates = mutableMapOf<String, Rate>()

    init {
        checkpointStore.loadAll()
            .filter { it.roomId != legacyRoomId && it.inviteCode?.matches(Regex("\\d{6}")) == true }
            .forEach { checkpoint ->
                val code = checkNotNull(checkpoint.inviteCode)
                if (code !in byCode && byId.size < maxRooms) {
                    byId[checkpoint.roomId] = Room(
                        roomId = checkpoint.roomId,
                        audit = AuditLog(dataDirectory, checkpoint.roomId),
                        staticAdmissionToken = null,
                        hostCredentialHash = null,
                        legacyHost = false,
                        actionTimeoutMillis = actionTimeoutMillis,
                        scheduler = scheduler,
                        nextHandDelayMillis = nextHandDelayMillis,
                        checkpointStore = checkpointStore,
                        inviteCode = code,
                        requestedConfig = null,
                        recovered = checkpoint,
                    )
                    byCode[code] = checkpoint.roomId
                }
            }
    }

    @Synchronized fun rooms(): List<Room> = byId.values.toList()
    @Synchronized fun room(roomId: String): Room? = byId[roomId]

    @Synchronized fun create(request: CreateRoomRequest, remote: String): WireMessage {
        val signature = "create"
        cached(remote, request.requestId, signature)?.let { return it }
        validateRequest(request.requestId, remote)?.let { return it }
        if (byId.size >= maxRooms) return remember(remote, request.requestId, signature, DirectoryError(request.requestId, "CAPACITY_EXCEEDED"))
        val roomId = randomBytes(16).joinToString("") { "%02x".format(it) }
        var code: String
        do code = random.nextInt(1_000_000).toString().padStart(6, '0') while (code in byCode)
        val credential = token(32)
        val room = Room(
            roomId = roomId,
            audit = AuditLog(dataDirectory, roomId),
            staticAdmissionToken = null,
            hostCredentialHash = sha256(credential),
            legacyHost = false,
            actionTimeoutMillis = actionTimeoutMillis,
            scheduler = scheduler,
            nextHandDelayMillis = nextHandDelayMillis,
            checkpointStore = checkpointStore,
            inviteCode = code,
            requestedConfig = request.config,
            recovered = null,
        )
        byId[roomId] = room
        byCode[code] = roomId
        val admission = room.issueAdmission(tokenTtlMillis)
        val response = CreateRoomResponse(
            request.requestId, roomId, code, credential, admission.first, admission.second, request.config,
        )
        return remember(remote, request.requestId, signature, response)
    }

    @Synchronized fun resolve(request: ResolveInviteRequest, remote: String): WireMessage {
        val signature = "resolve:${request.inviteCode}"
        cached(remote, request.requestId, signature)?.let { return it }
        validateRequest(request.requestId, remote)?.let { return it }
        if (!request.inviteCode.matches(Regex("\\d{6}"))) {
            return remember(remote, request.requestId, signature, DirectoryError(request.requestId, "INVALID_INVITE_CODE"))
        }
        val room = byCode[request.inviteCode]?.let(byId::get)
            ?: return remember(remote, request.requestId, signature, DirectoryError(request.requestId, "ROOM_NOT_FOUND"))
        val admission = room.issueAdmission(tokenTtlMillis)
        return remember(remote, request.requestId, signature, ResolveInviteResponse(
            request.requestId, room.roomId, admission.first, admission.second,
        ))
    }

    private fun validateRequest(requestId: String, remote: String): DirectoryError? {
        if (requestId.isBlank() || requestId.length > 128) return DirectoryError(requestId, "INVALID_REQUEST")
        val now = System.currentTimeMillis()
        val rate = rates.getOrPut(remote) { Rate(now, 0) }
        if (now - rate.windowStart >= 60_000) { rate.windowStart = now; rate.count = 0 }
        rate.count++
        return if (rate.count > requestsPerMinute) DirectoryError(requestId, "RATE_LIMITED") else null
    }

    private fun cached(remote: String, requestId: String, signature: String): WireMessage? {
        val found = cache["$remote\u0000$requestId"] ?: return null
        return if (found.signature == signature) found.response else DirectoryError(requestId, "REQUEST_ID_CONFLICT")
    }

    private fun remember(remote: String, requestId: String, signature: String, response: WireMessage): WireMessage {
        cache["$remote\u0000$requestId"] = Cached(signature, response)
        if (cache.size > 10_000) cache.remove(cache.keys.first())
        return response
    }

    @Synchronized fun close() { byId.values.forEach(Room::close); byId.clear(); byCode.clear() }
    private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
    private fun token(size: Int) = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(size))
    private fun sha256(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
}

private class Room(
    val roomId: String,
    private val audit: AuditLog,
    private val staticAdmissionToken: String?,
    private val hostCredentialHash: ByteArray?,
    private val legacyHost: Boolean,
    private val actionTimeoutMillis: Long,
    private val scheduler: ScheduledExecutorService,
    private val nextHandDelayMillis: Long,
    private val checkpointStore: RoomCheckpointStore,
    private val inviteCode: String?,
    requestedConfig: RoomConfig?,
    recovered: RoomCheckpoint?,
) {
    private data class Player(
        val id: String, val accountId: String?, val nickname: String, val installationId: String, val seat: Int,
        var chips: Long, var connected: Boolean = true,
        var participation: PlayerParticipationStatus = PlayerParticipationStatus.PLAYING,
    )
    private data class Session(
        val id: String, val token: String, val connection: MessageConnection, val player: Player,
        var lastPongNonce: Long? = null,
    )

    private val config = recovered?.config ?: requestedConfig ?: RoomConfig()
    private val sessions = linkedMapOf<MessageConnection, Session>()
    private val players = recovered?.players?.mapTo(mutableListOf()) {
        Player(it.id, it.accountId, it.nickname, it.installationId, it.seat, it.chips, false, it.participation)
    } ?: mutableListOf()
    private val admissions = mutableMapOf<String, Long>()
    private var hostPlayerId: String? = recovered?.hostPlayerId
    private var revision = 0L
    private var handNumber = recovered?.handNumber ?: 0L
    private var lastDealerSeat: Int? = recovered?.dealerSeat
    private var game: EngineState? = null
    private var historyBuilder: HandEventChainBuilder? = null
    private val voluntaryRevealed = mutableSetOf<String>()
    private val recentTableEvents = mutableListOf<TableEvent>()
    private val refillRequests = recovered?.refillRequests
        ?.associateByTo(linkedMapOf(), RefillRequestView::requestId) ?: linkedMapOf()
    private val systemNotices = ArrayDeque<SystemNotice>().apply {
        addAll(recovered?.systemNotices.orEmpty().takeLast(Protocol.MAX_SYSTEM_NOTICES))
    }
    private var refillNoticeIndex = 0
    private var tableEventCursor = 0L
    private var roomRunState = recovered?.runState ?: RoomRunState.ACTIVE
    private var autoNextHand = recovered?.autoNextHand ?: true
    private var closed = false
    private var timerGeneration = 0L
    private var actionDeadline: Long? = null
    private var actionFuture: ScheduledFuture<*>? = null
    private var nextHandAt: Long? = null
    private var nextHandFuture: ScheduledFuture<*>? = null
    private var tournamentState: TournamentState? = recovered?.tournamentState
    private var tournamentRunningSinceNanos: Long? = null
    private var tournamentTimerGeneration = 0L
    private var tournamentFuture: ScheduledFuture<*>? = null

    @Synchronized fun issueAdmission(ttlMillis: Long): Pair<String, Long> {
        val token = UUID.randomUUID().toString() + UUID.randomUUID().toString()
        val expires = System.currentTimeMillis() + ttlMillis
        admissions[token] = expires
        admissions.entries.removeIf { it.value < System.currentTimeMillis() }
        return token to expires
    }

    @Synchronized fun rejectionFor(hello: Hello): String? {
        if (hello.roomId != null && hello.roomId != roomId) return "ROOM_ID_MISMATCH"
        if (staticAdmissionToken != null && hello.admissionToken != staticAdmissionToken) return "ADMISSION_DENIED"
        if (!legacyHost) {
            val token = hello.admissionToken ?: return "ADMISSION_DENIED"
            val expiry = admissions[token] ?: return "ADMISSION_DENIED"
            if (expiry < System.currentTimeMillis()) return "ADMISSION_EXPIRED"
            val credential = hello.hostCredential
            if (hostCredentialHash != null && credential != null && !MessageDigest.isEqual(
                    hostCredentialHash, MessageDigest.getInstance("SHA-256").digest(credential.toByteArray())
                )) return "HOST_CREDENTIAL_INVALID"
        }
        return null
    }

    @Synchronized fun join(connection: MessageConnection, hello: Hello, account: AuthenticatedAccount): Boolean {
        check(!closed)
        require(hello.nickname.isNotBlank() && hello.nickname.length <= 40)
        require(hello.installationId.isNotBlank())
        val recoveredPlayer = players.firstOrNull { it.accountId == account.accountId }
        if (recoveredPlayer == null && tournamentState?.entrants?.isNotEmpty() == true) {
            connection.send(ProtocolError("TOURNAMENT_ROSTER_LOCKED")); connection.close(); return false
        }
        if (recoveredPlayer == null && players.size >= config.maxPlayers) {
            connection.send(ProtocolError("ROOM_FULL")); connection.close(); return false
        }
        sessions.entries.filter { it.value.player.accountId == account.accountId }.forEach { (oldConnection, _) ->
            sessions.remove(oldConnection)
            runCatching { oldConnection.send(ProtocolError("SESSION_REPLACED")) }
            oldConnection.close()
        }
        if (!legacyHost) hello.admissionToken?.let(admissions::remove)
        val player = recoveredPlayer ?: run {
            val seat = (0 until config.maxPlayers).first { candidate -> players.none { it.seat == candidate } }
            Player(
                UUID.randomUUID().toString(), account.accountId, hello.nickname.trim(), hello.installationId, seat,
                chips = config.initialStack,
            ).also(players::add)
        }
        player.connected = true
        val seat = player.seat
        val session = Session(UUID.randomUUID().toString(), UUID.randomUUID().toString(), connection, player)
        sessions[connection] = session
        val validHostCredential = hostCredentialHash != null && hello.hostCredential != null
        if (validHostCredential) hostPlayerId = player.id
        else if (hostPlayerId == null && legacyHost) hostPlayerId = player.id
        revision++
        connection.send(Welcome(
            player.id, session.id, session.token, roomId, 1, revision,
            protocolMinor = Protocol.MINOR, hostPlayerId = hostPlayerId,
            capabilities = buildList {
                addAll(listOf("websocket", "room_pause", "directory", "action_timeout", "accounts", "refill_approval"))
                if (config.tournament != null) add("tournament_v1")
            },
            accountId = account.accountId,
            authToken = account.token,
        ))
        audit.append("player_joined", mapOf("playerId" to player.id, "seat" to seat, "host" to (player.id == hostPlayerId)))
        checkpointBetweenHands()
        rescheduleNextHand()
        broadcastSnapshots()
        return true
    }

    @Synchronized fun disconnect(connection: MessageConnection) {
        val session = sessions.remove(connection) ?: return
        session.player.connected = false
        if (legacyHost && hostPlayerId == session.player.id) hostPlayerId = players.firstOrNull { it.connected }?.id
        revision++
        audit.append("player_disconnected", mapOf("playerId" to session.player.id))
        checkpointBetweenHands()
        rescheduleNextHand()
        broadcastSnapshots()
    }

    @Synchronized fun command(connection: MessageConnection, command: ClientCommand) {
        val session = sessions[connection]
        if (session == null || session.id != command.sessionId) {
            connection.send(CommandResult(command.commandId, false, revision, "INVALID_SESSION")); return
        }
        // Retrying a successfully applied reveal is idempotent, even if its original revision is now stale.
        if (
            command.kind == CommandKind.SHOW_CARDS &&
            (command.targetPlayerId == null || command.targetPlayerId == session.player.id) &&
            session.player.id in voluntaryRevealed
        ) {
            connection.send(CommandResult(command.commandId, true, revision)); return
        }
        if (command.expectedRevision != revision) {
            connection.send(CommandResult(command.commandId, false, revision, "STALE_REVISION")); return
        }
        when (command.kind) {
            CommandKind.START_GAME -> startCommand(session, command)
            CommandKind.PLAYER_ACTION -> actionCommand(session, command)
            CommandKind.SEND_CHAT -> chatCommand(session, command)
            CommandKind.PAUSE_AFTER_HAND -> pauseAfterHandCommand(session, command)
            CommandKind.CANCEL_PAUSE -> cancelPauseCommand(session, command)
            CommandKind.RESUME_ROOM -> resumeRoomCommand(session, command)
            CommandKind.ADD_TEST_BOT -> addTestBotCommand(session, command)
            CommandKind.SHOW_CARDS -> showCardsCommand(session, command)
            CommandKind.LEAVE_SEAT -> leaveSeatCommand(session, command)
            CommandKind.RETURN_TO_SEAT -> returnToSeatCommand(session, command)
            CommandKind.REFILL -> requestRefillCommand(session, command)
            CommandKind.APPROVE_REFILL -> decideRefillCommand(session, command, approve = true)
            CommandKind.REJECT_REFILL -> decideRefillCommand(session, command, approve = false)
            else -> connection.send(CommandResult(command.commandId, false, revision, "UNSUPPORTED_COMMAND"))
        }
    }

    private fun requireHost(session: Session, command: ClientCommand): Boolean {
        if (session.player.id == hostPlayerId) return true
        session.connection.send(CommandResult(command.commandId, false, revision, "NOT_HOST")); return false
    }

    private fun leaveSeatCommand(session: Session, command: ClientCommand) {
        val targetId = command.targetPlayerId ?: session.player.id
        val target = players.firstOrNull { it.id == targetId }
        val allowed = targetId == session.player.id ||
            (session.player.id == hostPlayerId && target?.id?.startsWith("bot-") == true)
        if (!allowed || target == null) {
            session.connection.send(CommandResult(command.commandId, false, revision, "INVALID_TARGET")); return
        }
        target.participation = PlayerParticipationStatus.SITTING_OUT
        val before = game
        if (before != null && before.phase == HandPhase.BETTING) {
            val handPlayer = before.players.firstOrNull { it.id == target.id }
            if (handPlayer != null && !handPlayer.folded) {
                val next = PokerEngine.forceFold(before, handPlayer.seat)
                game = next
                next.players.forEach { result -> players.firstOrNull { it.id == result.id }?.chips = result.stack }
                revision++
                appendTableEvent(
                    TableEventKind.PLAYER_ACTED, next.handNumber, target.id, "FOLD",
                    actionAmountToBeforeAdvance(before, handPlayer.seat, EngineAction.Fold),
                )
                recordDealtStreets(before, next)
                audit.append("player_force_folded", mapOf("handId" to next.handNumber, "playerId" to target.id))
                if (next.phase == HandPhase.COMPLETE) completeHand(before, next) else armDeadline()
            } else revision++
        } else revision++
        audit.append("player_sat_out", mapOf("playerId" to target.id))
        checkpointBetweenHands()
        rescheduleNextHand()
        session.connection.send(CommandResult(command.commandId, true, revision))
        broadcastSnapshots()
    }

    private fun returnToSeatCommand(session: Session, command: ClientCommand) {
        if (command.targetPlayerId != null && command.targetPlayerId != session.player.id) {
            session.connection.send(CommandResult(command.commandId, false, revision, "INVALID_TARGET")); return
        }
        session.player.participation = if (game != null && game?.phase != HandPhase.COMPLETE) {
            PlayerParticipationStatus.WAITING_NEXT_HAND
        } else PlayerParticipationStatus.PLAYING
        revision++
        audit.append("player_returned", mapOf("playerId" to session.player.id, "participation" to session.player.participation.name))
        checkpointBetweenHands()
        rescheduleNextHand()
        session.connection.send(CommandResult(command.commandId, true, revision))
        broadcastSnapshots()
    }

    private fun requestRefillCommand(session: Session, command: ClientCommand) {
        reconcileTournamentBoundary()
        val payload = command.refill
        val tournament = config.tournament
        if (tournament != null && !TournamentPolicy.rebuysOpen(tournament, tournamentElapsedMillis())) {
            session.connection.send(CommandResult(command.commandId, false, revision, "TOURNAMENT_REBUY_CLOSED")); return
        }
        if (payload == null || session.player.chips != 0L) {
            session.connection.send(CommandResult(command.commandId, false, revision, "REFILL_NOT_AVAILABLE")); return
        }
        val activePlayer = game?.takeIf { it.phase == HandPhase.BETTING }?.players?.firstOrNull { it.id == session.player.id }
        if (activePlayer != null) {
            session.connection.send(CommandResult(command.commandId, false, revision, "HAND_IN_PROGRESS")); return
        }
        if (refillRequests.values.any { it.playerId == session.player.id && it.state == RefillRequestState.PENDING }) {
            session.connection.send(CommandResult(command.commandId, false, revision, "REFILL_ALREADY_PENDING")); return
        }
        val amount = tournament?.rebuyAmount ?: payload.amount
        if (tournament != null && payload.amount != tournament.rebuyAmount) {
            session.connection.send(CommandResult(command.commandId, false, revision, "INVALID_TOURNAMENT_REBUY_AMOUNT")); return
        }
        refillRequests.entries.removeIf { it.value.playerId == session.player.id }
        val requestId = payload.requestId ?: UUID.randomUUID().toString()
        refillRequests[requestId] = RefillRequestView(
            requestId = requestId,
            playerId = session.player.id,
            amount = amount,
            requestedAtEpochMillis = System.currentTimeMillis(),
        )
        session.player.participation = if (config.gameMode == RoomGameMode.KNOCKOUT) {
            PlayerParticipationStatus.ELIMINATED_AWAITING_APPROVAL
        } else PlayerParticipationStatus.WAITING_REFILL
        revision++
        checkpointBetweenHands()
        audit.append("refill_requested", mapOf("playerId" to session.player.id, "amount" to amount, "requestId" to requestId))
        session.connection.send(CommandResult(command.commandId, true, revision))
        broadcastSnapshots()
    }

    private fun decideRefillCommand(session: Session, command: ClientCommand, approve: Boolean) {
        if (!requireHost(session, command)) return
        reconcileTournamentBoundary()
        val tournament = config.tournament
        if (approve && tournament != null && !TournamentPolicy.rebuysOpen(tournament, tournamentElapsedMillis())) {
            session.connection.send(CommandResult(command.commandId, false, revision, "TOURNAMENT_REBUY_CLOSED")); return
        }
        val payload = command.refill
        val requestId = payload?.requestId
        val request = requestId?.let(refillRequests::get)
        if (request == null || request.state != RefillRequestState.PENDING) {
            session.connection.send(CommandResult(command.commandId, false, revision, "REFILL_REQUEST_NOT_FOUND")); return
        }
        val player = players.firstOrNull { it.id == request.playerId }
        if (player == null || player.chips != 0L) {
            session.connection.send(CommandResult(command.commandId, false, revision, "REFILL_NOT_AVAILABLE")); return
        }
        refillRequests[requestId] = request.copy(
            state = if (approve) RefillRequestState.APPROVED else RefillRequestState.REJECTED,
        )
        if (approve) {
            player.chips = request.amount
            player.participation = if (game?.phase == HandPhase.BETTING) {
                PlayerParticipationStatus.WAITING_NEXT_HAND
            } else PlayerParticipationStatus.PLAYING
        } else {
            player.participation = when {
                tournament != null && TournamentPolicy.rebuysOpen(tournament, tournamentElapsedMillis()) -> {
                    PlayerParticipationStatus.WAITING_REFILL
                }
                config.gameMode == RoomGameMode.KNOCKOUT -> PlayerParticipationStatus.ELIMINATED
                else -> PlayerParticipationStatus.WAITING_REFILL
            }
        }
        revision++
        if (approve) {
            val notice = SystemNotice(
                noticeId = UUID.randomUUID().toString(),
                key = "refill_approved_${refillNoticeIndex++ % 5 + 1}",
                playerId = player.id,
                amount = request.amount,
                resultingRevision = revision,
            )
            systemNotices += notice
            while (systemNotices.size > Protocol.MAX_SYSTEM_NOTICES) systemNotices.removeFirst()
        }
        checkpointBetweenHands()
        rescheduleNextHand()
        audit.append(
            if (approve) "refill_approved" else "refill_rejected",
            mapOf("playerId" to player.id, "amount" to request.amount, "requestId" to requestId),
        )
        session.connection.send(CommandResult(command.commandId, true, revision))
        broadcastSnapshots()
    }

    private fun addTestBotCommand(session: Session, command: ClientCommand) {
        if (!requireHost(session, command)) return
        if (game != null || players.size >= config.maxPlayers || players.any { it.id.startsWith("bot-") }) {
            session.connection.send(CommandResult(command.commandId, false, revision, "BOT_NOT_AVAILABLE"))
            return
        }
        val seat = (0 until config.maxPlayers).first { candidate -> players.none { it.seat == candidate } }
        val bot = Player(
            "bot-${UUID.randomUUID()}", null, "AI Tester", "server-ai", seat,
            chips = config.initialStack,
            connected = true,
        )
        players += bot
        revision++
        audit.append("test_bot_added", mapOf("playerId" to bot.id, "seat" to seat))
        session.connection.send(CommandResult(command.commandId, true, revision))
        broadcastSnapshots()
    }

    private fun pauseAfterHandCommand(session: Session, command: ClientCommand) {
        if (!requireHost(session, command)) return
        if (roomRunState != RoomRunState.ACTIVE) {
            session.connection.send(CommandResult(command.commandId, false, revision, "INVALID_ROOM_STATE")); return
        }
        roomRunState = if (game == null || game?.phase == HandPhase.COMPLETE) RoomRunState.PAUSED else RoomRunState.PAUSE_PENDING
        if (roomRunState == RoomRunState.PAUSED) {
            clearDeadline()
            freezeTournamentClock()
        }
        cancelNextHand()
        revision++
        session.connection.send(CommandResult(command.commandId, true, revision))
        audit.append("room_pause_requested", mapOf("state" to roomRunState.name)); broadcastSnapshots()
    }

    private fun cancelPauseCommand(session: Session, command: ClientCommand) {
        if (!requireHost(session, command)) return
        if (roomRunState != RoomRunState.PAUSE_PENDING) {
            session.connection.send(CommandResult(command.commandId, false, revision, "INVALID_ROOM_STATE")); return
        }
        roomRunState = RoomRunState.ACTIVE; revision++
        rescheduleNextHand()
        session.connection.send(CommandResult(command.commandId, true, revision)); audit.append("room_pause_cancelled"); broadcastSnapshots()
    }

    private fun resumeRoomCommand(session: Session, command: ClientCommand) {
        if (!requireHost(session, command)) return
        if (roomRunState != RoomRunState.PAUSED) {
            session.connection.send(CommandResult(command.commandId, false, revision, "INVALID_ROOM_STATE")); return
        }
        roomRunState = RoomRunState.ACTIVE; revision++
        resumeTournamentClock()
        checkpointBetweenHands()
        rescheduleNextHand()
        session.connection.send(CommandResult(command.commandId, true, revision)); audit.append("room_resumed"); broadcastSnapshots()
    }

    private fun startCommand(session: Session, command: ClientCommand) {
        if (!requireHost(session, command)) return
        val error = startHand()
        session.connection.send(CommandResult(command.commandId, error == null, revision, error))
        if (error == null) broadcastSnapshots()
    }

    @Synchronized fun startByServer(): Boolean {
        val error = startHand(); if (error == null) broadcastSnapshots(); return error == null
    }

    private fun tournamentElapsedMillis(): Long {
        val state = tournamentState ?: return 0
        val running = tournamentRunningSinceNanos ?: return state.accumulatedActiveMillis
        return state.accumulatedActiveMillis + ((System.nanoTime() - running) / 1_000_000L).coerceAtLeast(0)
    }

    private fun freezeTournamentClock() {
        val state = tournamentState ?: return
        tournamentState = state.copy(accumulatedActiveMillis = tournamentElapsedMillis())
        tournamentRunningSinceNanos = null
        scheduleTournamentBoundary()
    }

    private fun resumeTournamentClock() {
        val state = tournamentState ?: return
        if (state.status != TournamentStatus.RUNNING || roomRunState != RoomRunState.ACTIVE) return
        if (tournamentRunningSinceNanos == null) tournamentRunningSinceNanos = System.nanoTime()
        scheduleTournamentBoundary()
    }

    private fun scheduleTournamentBoundary() {
        tournamentTimerGeneration++
        tournamentFuture?.cancel(false)
        tournamentFuture = null
        val state = tournamentState ?: return
        val tournament = config.tournament ?: return
        if (state.status != TournamentStatus.RUNNING || roomRunState != RoomRunState.ACTIVE || tournamentRunningSinceNanos == null) return
        val elapsed = tournamentElapsedMillis()
        val nextLevel = TournamentPolicy.nextLevelAt(tournament, elapsed)
        val nextBoundary = listOfNotNull(
            nextLevel,
            tournament.rebuyDurationMillis.takeIf { elapsed < it },
        ).minOrNull() ?: return
        val generation = tournamentTimerGeneration
        val delayMillis = (nextBoundary - elapsed).coerceAtLeast(1)
        tournamentFuture = scheduler.schedule({ onTournamentBoundary(generation) }, delayMillis, TimeUnit.MILLISECONDS)
    }

    @Synchronized private fun onTournamentBoundary(generation: Long) {
        if (generation != tournamentTimerGeneration || closed) return
        reconcileTournamentBoundary()
        broadcastSnapshots()
        scheduleTournamentBoundary()
    }

    private fun reconcileTournamentBoundary() {
        val tournament = config.tournament ?: return
        val state = tournamentState ?: return
        val elapsed = tournamentElapsedMillis()
        val newLevel = TournamentPolicy.levelIndex(tournament, elapsed)
        if (newLevel != state.appliedLevelIndex && game?.phase != HandPhase.BETTING) {
            tournamentState = state.copy(appliedLevelIndex = newLevel)
            revision++
            audit.append("tournament_level_changed", mapOf("level" to newLevel + 1))
        }
        if (!TournamentPolicy.rebuysOpen(tournament, elapsed)) {
            val pending = refillRequests.filterValues { it.state == RefillRequestState.PENDING }
            if (pending.isNotEmpty()) {
                pending.forEach { (id, request) ->
                    refillRequests[id] = request.copy(state = RefillRequestState.REJECTED)
                    players.firstOrNull { it.id == request.playerId }?.participation = PlayerParticipationStatus.ELIMINATED
                }
                revision++
            }
            if (game?.phase != HandPhase.BETTING) finalizeTournamentEliminations(elapsed)
        }
    }

    private fun finalizeTournamentEliminations(elapsed: Long = tournamentElapsedMillis()) {
        val tournament = config.tournament ?: return
        var state = tournamentState ?: return
        val stacks = players.associate { it.id to it.chips }
        val eliminations = TournamentPolicy.finalEliminations(state, stacks, handNumber)
        state = state.copy(eliminations = eliminations, accumulatedActiveMillis = elapsed)
        state = TournamentPolicy.maybeComplete(
            state, stacks, elapsed, tournament,
            refillRequests.values.any { it.state == RefillRequestState.PENDING },
        )
        tournamentState = state
        if (state.status == TournamentStatus.COMPLETED) {
            cancelNextHand()
            tournamentRunningSinceNanos = null
            tournamentFuture?.cancel(false)
            tournamentFuture = null
            audit.append("tournament_completed", mapOf("championPlayerId" to state.championPlayerId))
        }
    }

    private fun startHand(): String? {
        if (tournamentState?.status == TournamentStatus.COMPLETED) return "TOURNAMENT_COMPLETE"
        if (roomRunState == RoomRunState.PAUSED) return "ROOM_PAUSED"
        if (roomRunState == RoomRunState.PAUSE_PENDING) return "ROOM_PAUSE_PENDING"
        if (game != null && game?.phase != HandPhase.COMPLETE) return "GAME_IN_PROGRESS"
        reconcileTournamentBoundary()
        val seated = eligiblePlayers()
        if (seated.size !in 2..config.maxPlayers) return "NEED_2_TO_${config.maxPlayers}_PLAYERS"
        cancelNextHand()
        handNumber++
        voluntaryRevealed.clear()
        recentTableEvents.clear()
        val tournament = config.tournament
        val elapsed = tournamentElapsedMillis()
        val blind = tournament?.let { TournamentPolicy.level(it, elapsed) }
        game = PokerEngine.startHand(
            seated.map { TablePlayer(it.id, it.nickname, it.seat, it.chips) },
            blind?.smallBlind ?: config.smallBlind,
            blind?.bigBlind ?: config.bigBlind,
            lastDealerSeat,
            handNumber,
        )
        if (tournament != null) {
            val currentGame = checkNotNull(game)
            val existing = tournamentState
            tournamentState = if (existing == null) {
                TournamentPolicy.lockRoster(
                    seated.map { it.id to it.seat },
                    seated.associate { it.id to it.chips },
                    currentGame.dealerSeat,
                )
            } else TournamentPolicy.beginHand(
                existing,
                seated.associate { it.id to it.chips },
                currentGame.dealerSeat,
                elapsed,
                tournament,
            )
            if (tournamentRunningSinceNanos == null) tournamentRunningSinceNanos = System.nanoTime()
            scheduleTournamentBoundary()
        }
        lastDealerSeat = game?.dealerSeat
        val builder = HandEventChainBuilder(roomId, 1, handNumber.toString())
        historyBuilder = builder
        EngineHistoryAdapter.appendHandStart(builder, checkNotNull(game)).forEach(audit::appendHandEvent)
        revision++
        appendTableEvent(kind = TableEventKind.HAND_STARTED, handId = handNumber)
        audit.append("hand_started", mapOf("handId" to handNumber, "playerIds" to seated.map { it.id }))
        game?.takeIf { it.phase == HandPhase.COMPLETE }?.let { completed -> completeHand(null, completed) }
        val botActed = runBotTurns()
        armDeadline(botActed)
        return null
    }

    private fun actionCommand(session: Session, command: ClientCommand) {
        val state = game
        val payload = command.action
        if (state == null || state.phase != HandPhase.BETTING || payload == null) {
            session.connection.send(CommandResult(command.commandId, false, revision, "NO_ACTIVE_HAND")); return
        }
        val enginePlayer = state.players.firstOrNull { it.id == session.player.id }
        if (enginePlayer == null) {
            session.connection.send(CommandResult(command.commandId, false, revision, "NOT_SEATED")); return
        }
        val action = when (payload.action.uppercase()) {
            "FOLD" -> EngineAction.Fold
            "CHECK" -> EngineAction.Check
            "CALL" -> EngineAction.Call
            "BET", "RAISE" -> payload.amountTo?.let(EngineAction::RaiseTo)
            "ALL_IN", "ALLIN" -> EngineAction.AllIn
            else -> null
        }
        if (action == null) {
            session.connection.send(CommandResult(command.commandId, false, revision, "INVALID_ACTION")); return
        }
        if (!applyAction(state, enginePlayer.seat, session.player.id, action, payload.action.uppercase(), payload.amountTo, false)) {
            session.connection.send(CommandResult(command.commandId, false, revision, "ILLEGAL_ACTION")); return
        }
        val botActed = runBotTurns()
        armDeadline(botActed)
        session.connection.send(CommandResult(command.commandId, true, revision)); broadcastSnapshots()
    }

    private fun runBotTurns(): Boolean {
        var acted = false
        repeat(20) {
            val state = game ?: return acted
            if (state.phase != HandPhase.BETTING) return acted
            val seat = state.actingSeat ?: return acted
            val actor = state.players.firstOrNull { it.seat == seat } ?: return acted
            if (!actor.id.startsWith("bot-")) return acted
            val action = TestBotPolicy.choose(state, actor.id) ?: return acted
            val name = when (action) {
                EngineAction.Check -> "CHECK"
                EngineAction.Call -> "CALL"
                EngineAction.Fold -> "FOLD"
                EngineAction.AllIn -> "ALL_IN"
                is EngineAction.RaiseTo -> "RAISE"
            }
            val amountTo = (action as? EngineAction.RaiseTo)?.amount
            if (!applyAction(state, seat, actor.id, action, name, amountTo, false)) return acted
            acted = true
        }
        return acted
    }

    private fun applyAction(
        state: EngineState, seat: Int, playerId: String, action: EngineAction,
        actionName: String, amountTo: Long?, timeout: Boolean,
    ): Boolean {
        val next = try { PokerEngine.act(state, seat, action) } catch (_: IllegalArgumentException) { return false }
        historyBuilder?.let { builder -> EngineHistoryAdapter.appendActionTransition(builder, state, action, next).forEach(audit::appendHandEvent) }
        game = next
        next.players.forEach { handPlayer -> players.firstOrNull { it.id == handPlayer.id }?.chips = handPlayer.stack }
        revision++
        appendTableEvent(
            kind = TableEventKind.PLAYER_ACTED,
            handId = next.handNumber,
            playerId = playerId,
            action = actionName,
            amount = actionAmountToBeforeAdvance(state, seat, action),
        )
        recordDealtStreets(state, next)
        audit.append(if (timeout) "action_timeout" else "player_action", mapOf(
            "handId" to next.handNumber, "playerId" to playerId, "action" to actionName, "amountTo" to amountTo,
        ))
        if (next.phase == HandPhase.COMPLETE) completeHand(state, next) else armDeadline()
        return true
    }

    private fun recordDealtStreets(previous: EngineState, next: EngineState) {
        var offset = previous.board.size
        while (offset < next.board.size) {
            val count = if (offset == 0) 3 else 1
            val dealt = next.board.drop(offset).take(count)
            if (dealt.isEmpty()) break
            val street = when (offset) {
                0 -> "FLOP"
                3 -> "TURN"
                else -> "RIVER"
            }
            appendTableEvent(
                kind = TableEventKind.STREET_DEALT,
                handId = next.handNumber,
                street = street,
                cards = dealt.map(ProtocolCardCodec::encode),
            )
            offset += dealt.size
        }
    }

    private fun completeHand(previous: EngineState?, state: EngineState) {
        clearDeadline()
        val showdown = state.board.size == 5 && state.players.count { !it.folded } >= 2
        if (showdown) {
            state.players.filterNot { it.folded }.forEach { player ->
                appendTableEvent(
                    kind = TableEventKind.CARDS_REVEALED,
                    handId = state.handNumber,
                    playerId = player.id,
                    cards = player.cards.map(ProtocolCardCodec::encode),
                    revealReason = CardVisibility.SHOWDOWN,
                )
            }
        }
        val awards = previous?.let { before ->
            state.players.mapNotNull { finalPlayer ->
                val old = before.players.first { it.id == finalPlayer.id }
                val newlyCommitted = finalPlayer.totalBet - old.totalBet
                val award = finalPlayer.stack - (old.stack - newlyCommitted)
                if (award > 0) finalPlayer.id to award else null
            }.toMap()
        }.orEmpty()
        if (awards.isNotEmpty()) appendTableEvent(
            kind = TableEventKind.POT_AWARDED,
            handId = state.handNumber,
            potIndex = 0,
            awards = awards,
        )
        appendTableEvent(kind = TableEventKind.HAND_COMPLETED, handId = state.handNumber)
        players.filter { it.participation == PlayerParticipationStatus.WAITING_NEXT_HAND && it.chips > 0 }.forEach {
            it.participation = PlayerParticipationStatus.PLAYING
        }
        val tournament = config.tournament
        val elapsed = tournamentElapsedMillis()
        players.filter { it.chips == 0L && !it.id.startsWith("bot-") }.forEach {
            it.participation = when {
                tournament != null && TournamentPolicy.rebuysOpen(tournament, elapsed) -> PlayerParticipationStatus.WAITING_REFILL
                config.gameMode == RoomGameMode.KNOCKOUT -> PlayerParticipationStatus.ELIMINATED
                else -> PlayerParticipationStatus.WAITING_REFILL
            }
        }
        if (tournament != null) {
            reconcileTournamentBoundary()
            if (!TournamentPolicy.rebuysOpen(tournament, elapsed)) finalizeTournamentEliminations(elapsed)
        }
        players.filterNot { it.connected }.filter { it.chips > 0 }.forEach {
            it.participation = PlayerParticipationStatus.SITTING_OUT
        }
        if (roomRunState == RoomRunState.PAUSE_PENDING) {
            roomRunState = RoomRunState.PAUSED
            freezeTournamentClock()
            audit.append("room_paused")
        }
        audit.append("hand_completed", mapOf("handId" to state.handNumber, "winners" to state.winners.toList()))
        checkpointBetweenHands()
        rescheduleNextHand()
    }

    private fun appendTableEvent(
        kind: TableEventKind,
        handId: Long? = game?.handNumber,
        playerId: String? = null,
        action: String? = null,
        amount: Long? = null,
        street: String? = null,
        cards: List<String> = emptyList(),
        potIndex: Int? = null,
        awards: Map<String, Long> = emptyMap(),
        revealReason: CardVisibility? = null,
    ) {
        val sequence = ++tableEventCursor
        recentTableEvents += TableEvent(
            eventId = "$roomId-$sequence",
            sequence = sequence,
            handId = handId,
            resultingRevision = revision,
            kind = kind,
            playerId = playerId,
            action = action,
            amount = amount,
            street = street,
            cards = cards,
            potIndex = potIndex,
            awards = awards,
            revealReason = revealReason,
        )
        while (recentTableEvents.size > Protocol.MAX_RECENT_TABLE_EVENTS) recentTableEvents.removeAt(0)
    }

    private fun armDeadline(botActed: Boolean = false) {
        clearDeadline()
        val state = game ?: return
        val seat = state.actingSeat ?: return
        if (state.phase != HandPhase.BETTING || roomRunState == RoomRunState.PAUSED) return
        val actor = state.players.firstOrNull { it.seat == seat }?.id ?: return
        val generation = ++timerGeneration
        val delayMillis = actionTimeoutMillis + if (botActed) BOT_PLAYBACK_DELAY_MILLIS else 0L
        val deadline = System.currentTimeMillis() + delayMillis
        actionDeadline = deadline
        actionFuture = scheduler.schedule({ onTimeout(generation, state.handNumber, actor, deadline) }, delayMillis, TimeUnit.MILLISECONDS)
    }

    @Synchronized private fun onTimeout(generation: Long, hand: Long, actor: String, deadline: Long) {
        val state = game ?: return
        val currentActor = state.actingSeat?.let { seat -> state.players.firstOrNull { it.seat == seat }?.id }
        if (closed || generation != timerGeneration || state.handNumber != hand || currentActor != actor || actionDeadline != deadline) return
        if (System.currentTimeMillis() < deadline) return
        val seat = state.actingSeat ?: return
        val action = TimeoutPolicy.choose(state, seat)
        val name = if (action == EngineAction.Check) "CHECK" else "FOLD"
        if (applyAction(state, seat, actor, action, name, null, true)) {
            val botActed = runBotTurns()
            armDeadline(botActed)
            broadcastSnapshots()
        }
    }

    private fun clearDeadline() {
        timerGeneration++
        actionFuture?.cancel(false)
        actionFuture = null
        actionDeadline = null
    }

    private fun eligiblePlayers(): List<Player> = players.filter {
        it.participation == PlayerParticipationStatus.PLAYING && it.connected && it.chips > 0
    }.sortedBy { it.seat }

    private fun cancelNextHand() {
        nextHandFuture?.cancel(false)
        nextHandFuture = null
        nextHandAt = null
    }

    private fun rescheduleNextHand() {
        cancelNextHand()
        if (closed || !autoNextHand || roomRunState != RoomRunState.ACTIVE ||
            tournamentState?.status == TournamentStatus.COMPLETED ||
            game?.phase != HandPhase.COMPLETE || eligiblePlayers().size < 2
        ) return
        val deadline = System.currentTimeMillis() + nextHandDelayMillis
        nextHandAt = deadline
        nextHandFuture = scheduler.schedule({ startScheduledHand(deadline) }, nextHandDelayMillis, TimeUnit.MILLISECONDS)
    }

    @Synchronized private fun startScheduledHand(deadline: Long) {
        if (closed || nextHandAt != deadline || System.currentTimeMillis() < deadline) return
        nextHandFuture = null
        nextHandAt = null
        if (roomRunState == RoomRunState.ACTIVE && autoNextHand && eligiblePlayers().size >= 2 && startHand() == null) {
            broadcastSnapshots()
        } else {
            rescheduleNextHand()
            broadcastSnapshots()
        }
    }

    private fun checkpointBetweenHands() {
        if (game != null && game?.phase != HandPhase.COMPLETE) return
        checkpointStore.save(RoomCheckpoint(
            roomId = roomId,
            players = players.map {
                CheckpointPlayer(
                    it.id, it.nickname, it.installationId, it.seat, it.chips, it.participation, it.accountId,
                )
            },
            dealerSeat = lastDealerSeat,
            handNumber = handNumber,
            runState = roomRunState,
            autoNextHand = autoNextHand,
            config = config,
            refillRequests = refillRequests.values.toList(),
            systemNotices = systemNotices.toList(),
            inviteCode = inviteCode,
            hostPlayerId = hostPlayerId,
            tournamentState = tournamentState?.copy(accumulatedActiveMillis = tournamentElapsedMillis()),
        ))
    }

    private fun showCardsCommand(session: Session, command: ClientCommand) {
        val state = game
        if (command.targetPlayerId != null && command.targetPlayerId != session.player.id) {
            session.connection.send(CommandResult(command.commandId, false, revision, "INVALID_TARGET")); return
        }
        if (state == null || state.phase != HandPhase.COMPLETE) {
            session.connection.send(CommandResult(command.commandId, false, revision, "HAND_NOT_COMPLETE")); return
        }
        val player = state.players.firstOrNull { it.id == session.player.id }
        if (player == null || player.cards.size != 2) {
            session.connection.send(CommandResult(command.commandId, false, revision, "NO_HOLE_CARDS")); return
        }

        voluntaryRevealed += session.player.id
        revision++
        val cards = player.cards.map(ProtocolCardCodec::encode)
        appendTableEvent(
            kind = TableEventKind.CARDS_REVEALED,
            handId = state.handNumber,
            playerId = session.player.id,
            action = "SHOW_CARDS",
            cards = cards,
            revealReason = CardVisibility.VOLUNTARY,
        )
        audit.append("cards_revealed", mapOf(
            "handId" to state.handNumber, "playerId" to session.player.id, "reason" to CardVisibility.VOLUNTARY.name,
        ))
        session.connection.send(CommandResult(command.commandId, true, revision))
        broadcastSnapshots()
    }

    private fun chatCommand(session: Session, command: ClientCommand) {
        val text = command.text
        if (text.isNullOrBlank()) { session.connection.send(CommandResult(command.commandId, false, revision, "INVALID_CHAT")); return }
        val chat = try { ChatMessage(UUID.randomUUID().toString(), session.player.id, session.player.nickname, text, System.currentTimeMillis()) }
            catch (_: IllegalArgumentException) { session.connection.send(CommandResult(command.commandId, false, revision, "INVALID_CHAT")); return }
        session.connection.send(CommandResult(command.commandId, true, revision)); broadcast(chat)
        audit.append("chat_sent", mapOf("playerId" to session.player.id, "messageId" to chat.messageId))
    }

    @Synchronized fun replyPong(connection: MessageConnection, ping: Ping) {
        if (connection in sessions) runCatching { connection.send(Pong(ping.nonce, revision)) }
    }
    @Synchronized fun recordPong(connection: MessageConnection, pong: Pong) { sessions[connection]?.lastPongNonce = pong.nonce }
    @Synchronized fun sendHeartbeats() { if (!closed) broadcast(Ping(System.nanoTime(), revision)) }

    private fun broadcastSnapshots() {
        sessions.values.toList().forEach { session ->
            runCatching { session.connection.send(snapshotFor(session.player.id)) }.onFailure { session.connection.close() }
        }
    }
    private fun broadcast(message: WireMessage) {
        sessions.values.toList().forEach { session -> runCatching { session.connection.send(message) }.onFailure { session.connection.close() } }
    }

    private fun snapshotFor(viewerId: String): StateSnapshot {
        val state = game
        val engineById = state?.players?.associateBy { it.id }.orEmpty()
        val isShowdown = state?.let { completed ->
            completed.phase == HandPhase.COMPLETE && completed.board.size == 5 && completed.players.count { !it.folded } >= 2
        } == true
        val publicPlayers = players.sortedBy { it.seat }.map { lobbyPlayer ->
            val handPlayer = engineById[lobbyPlayer.id]
            val visibility = when {
                handPlayer == null -> CardVisibility.HIDDEN
                lobbyPlayer.id in voluntaryRevealed -> CardVisibility.VOLUNTARY
                isShowdown && !handPlayer.folded -> CardVisibility.SHOWDOWN
                lobbyPlayer.id == viewerId -> CardVisibility.PRIVATE
                else -> CardVisibility.HIDDEN
            }
            val displayedStack = if (state?.phase == HandPhase.COMPLETE) lobbyPlayer.chips else handPlayer?.stack ?: lobbyPlayer.chips
            PublicPlayer(
                lobbyPlayer.id, lobbyPlayer.nickname, lobbyPlayer.seat,
                displayedStack, handPlayer?.streetBet ?: 0,
                handPlayer?.folded ?: false, handPlayer?.allIn ?: false, lobbyPlayer.connected,
                when {
                    handPlayer == null -> emptyList()
                    visibility == CardVisibility.HIDDEN -> List(2) { null }
                    else -> handPlayer.cards.map(ProtocolCardCodec::encode)
                },
                visibility,
                lobbyPlayer.participation,
            )
        }
        val actingSeat = state?.actingSeat
        val actingId = actingSeat?.let { seat -> state.players.firstOrNull { it.seat == seat }?.id }
        val betting = if (actingId == viewerId) {
            val options = BettingOptionsCalculator.calculate(checkNotNull(state), checkNotNull(actingSeat))
            BettingOptionsPayload(
                options.currentBet, options.toCall, options.minRaiseTo, options.maxRaiseTo, options.allInTo,
                BettingOptionsCalculator.pot33AmountTo(state, actingSeat),
                BettingOptionsCalculator.pot66AmountTo(state, actingSeat),
                BettingOptionsCalculator.pot100AmountTo(state, actingSeat),
            )
        } else null
        val tournamentSnapshot = config.tournament?.let { tournament ->
            tournamentState?.let { tournamentState ->
                TournamentPolicy.snapshot(
                    state = tournamentState,
                    config = tournament,
                    activeElapsedMillis = tournamentElapsedMillis(),
                    clockAsOfEpochMillis = System.currentTimeMillis(),
                    timerRunning = tournamentRunningSinceNanos != null && roomRunState == RoomRunState.ACTIVE,
                    stacks = players.associate { it.id to it.chips },
                    rebuyPending = refillRequests.values.filter { it.state == RefillRequestState.PENDING }
                        .mapTo(mutableSetOf()) { it.playerId },
                )
            }
        }
        return StateSnapshot(
            roomId, 1, state?.handNumber, revision,
            when { state == null -> "LOBBY"; state.phase == HandPhase.COMPLETE -> "COMPLETE"; else -> state.street.name },
            state?.dealerSeat, actingId, actionDeadline, state?.board?.map(ProtocolCardCodec::encode).orEmpty(),
            state?.let { listOf(it.pot) }.orEmpty(), publicPlayers,
            if (actingId == viewerId) PokerEngine.legalActions(state!!).toList() else emptyList(),
            roomConfig = config,
            refillRequests = refillRequests.values.toList(),
            systemNotices = systemNotices.toList(),
            tournament = tournamentSnapshot,
            roomRunState = roomRunState,
            hostPlayerId = hostPlayerId,
            bettingOptions = betting,
            tableEventCursor = tableEventCursor,
            recentTableEvents = recentTableEvents.toList(),
            nextHandAtEpochMillis = nextHandAt,
            autoNextHand = autoNextHand,
        )
    }

    @Synchronized fun close() {
        if (closed) return
        checkpointBetweenHands()
        closed = true
        clearDeadline(); cancelNextHand()
        tournamentFuture?.cancel(false); tournamentFuture = null
        broadcast(RoomClosed(RoomCloseReason.HOST_UNAVAILABLE))
        sessions.keys.forEach { it.close() }; sessions.clear(); audit.append("server_stopped")
    }

}
