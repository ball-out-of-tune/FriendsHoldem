package com.friendholdem.server

import com.friendholdem.protocol.AuthIntent
import com.friendholdem.protocol.ClientCommand
import com.friendholdem.protocol.CreateRoomRequest
import com.friendholdem.protocol.CreateRoomResponse
import com.friendholdem.protocol.CommandKind
import com.friendholdem.protocol.CommandResult
import com.friendholdem.protocol.CardVisibility
import com.friendholdem.protocol.FrameCodec
import com.friendholdem.protocol.Hello
import com.friendholdem.protocol.Ping
import com.friendholdem.protocol.Pong
import com.friendholdem.protocol.PlayerActionPayload
import com.friendholdem.protocol.PlayerParticipationStatus
import com.friendholdem.protocol.ProtocolError
import com.friendholdem.protocol.ResolveInviteRequest
import com.friendholdem.protocol.ResolveInviteResponse
import com.friendholdem.protocol.RoomConfig
import com.friendholdem.protocol.RoomGameMode
import com.friendholdem.protocol.RoomRunState
import com.friendholdem.protocol.StateSnapshot
import com.friendholdem.protocol.TableEventKind
import com.friendholdem.protocol.Welcome
import com.friendholdem.protocol.WireMessage
import com.friendholdem.tournament.SmallTournamentPreset
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HoldemServerIntegrationTest {
    @Test
    fun `raw TCP two clients synchronize lobby and host starts game`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-test")
        HoldemServer("127.0.0.1", 0, dataDirectory, "test-node").use { server ->
            RawTestClient(server.port, "Alice", "install-a").use { first ->
                val firstLobby = first.receive<StateSnapshot>()
                assertEquals(1, firstLobby.players.size)
                assertEquals("LOBBY", firstLobby.phase)
                assertEquals(first.welcome.playerId, first.welcome.hostPlayerId)
                assertEquals(first.welcome.playerId, firstLobby.hostPlayerId)

                RawTestClient(server.port, "Bob", "install-b").use { second ->
                    val firstSynchronized = first.receive<StateSnapshot>()
                    val secondLobby = second.receive<StateSnapshot>()
                    assertEquals(2, firstSynchronized.players.size)
                    assertEquals(firstSynchronized.stateRevision, secondLobby.stateRevision)
                    assertEquals(first.welcome.playerId, second.welcome.hostPlayerId)

                    first.send(ClientCommand(
                        commandId = "start-1",
                        expectedRevision = firstSynchronized.stateRevision,
                        sessionId = first.welcome.sessionId,
                        kind = CommandKind.START_GAME,
                    ))
                    val result = first.receive<CommandResult>()
                    assertTrue(result.accepted, result.errorCode)
                    val firstGame = first.receive<StateSnapshot>()
                    val secondGame = second.receive<StateSnapshot>()
                    assertNotNull(firstGame.handId)
                    assertEquals(firstGame.stateRevision, secondGame.stateRevision)
                    assertEquals(2, firstGame.players.single { it.playerId == first.welcome.playerId }.cards.size)
                    assertTrue(firstGame.players.single { it.playerId == first.welcome.playerId }.cards.all { it != null })
                    assertTrue(firstGame.players.single { it.playerId == second.welcome.playerId }.cards.all { it == null })
                    assertTrue(secondGame.players.single { it.playerId == second.welcome.playerId }.cards.all { it != null })
                    assertTrue(secondGame.players.single { it.playerId == first.welcome.playerId }.cards.all { it == null })

                    second.send(Ping(42, secondGame.stateRevision))
                    val pong = second.receive<Pong>()
                    assertEquals(42, pong.nonce)
                }
            }
        }
        val audit = Files.list(dataDirectory).use { paths -> paths.filter { it.fileName.toString().startsWith("audit-") }.findFirst().orElseThrow() }
        val auditText = Files.readString(audit)
        assertTrue(auditText.lines().any { it.contains("\"event\":\"hand_started\"") })
        assertTrue(auditText.lines().any { it.contains("\"event\":\"hand_event\"") && it.contains("\"type\":\"HOLE_CARDS_DEALT\"") })
        assertFalse(auditText.contains("\"event\":\"snapshot\""))
    }

    @Test
    fun `WebSocket and raw clients share room and host controls pause state`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-ws-test")
        HoldemServer(
            host = "127.0.0.1",
            requestedPort = 0,
            dataDirectory = dataDirectory,
            nodeId = "mixed-room",
            requestedWsPort = 0,
            wsPath = "/game",
        ).use { server ->
            RawTestClient(server.port, "Host", "raw-host", roomId = "mixed-room").use { host ->
                host.receive<StateSnapshot>()
                WebSocketTestClient(server.webSocketPort!!, "/game", "Guest", "ws-guest", roomId = "mixed-room").use { guest ->
                    var hostState = host.receive<StateSnapshot>()
                    var guestState = guest.receive<StateSnapshot>()
                    assertEquals(2, hostState.players.size)
                    assertEquals(host.welcome.playerId, guest.welcome.hostPlayerId)
                    assertEquals(host.welcome.playerId, guestState.hostPlayerId)

                    host.send(command(host, "pause", hostState.stateRevision, CommandKind.PAUSE_AFTER_HAND))
                    assertTrue(host.receive<CommandResult>().accepted)
                    hostState = host.receive()
                    guestState = guest.receive()
                    assertEquals(RoomRunState.PAUSED, hostState.roomRunState)
                    assertEquals(RoomRunState.PAUSED, guestState.roomRunState)

                    host.send(command(host, "resume", hostState.stateRevision, CommandKind.RESUME_ROOM))
                    assertTrue(host.receive<CommandResult>().accepted)
                    hostState = host.receive()
                    guestState = guest.receive()
                    assertEquals(RoomRunState.ACTIVE, guestState.roomRunState)

                    host.send(command(host, "start", hostState.stateRevision, CommandKind.START_GAME))
                    assertTrue(host.receive<CommandResult>().accepted)
                    hostState = host.receive()
                    guest.receive<StateSnapshot>()

                    host.send(command(host, "pause-after", hostState.stateRevision, CommandKind.PAUSE_AFTER_HAND))
                    assertTrue(host.receive<CommandResult>().accepted)
                    hostState = host.receive()
                    guestState = guest.receive()
                    assertEquals(RoomRunState.PAUSE_PENDING, guestState.roomRunState)

                    host.send(command(host, "cancel", hostState.stateRevision, CommandKind.CANCEL_PAUSE))
                    assertTrue(host.receive<CommandResult>().accepted)
                    assertEquals(RoomRunState.ACTIVE, host.receive<StateSnapshot>().roomRunState)
                    assertEquals(RoomRunState.ACTIVE, guest.receive<StateSnapshot>().roomRunState)
                }
            }
        }
    }

    @Test
    fun `WebSocket rejects text and oversized binary messages`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-ws-rejection-test")
        HoldemServer(
            host = "127.0.0.1",
            requestedPort = 0,
            dataDirectory = dataDirectory,
            nodeId = "ws-rejection-room",
            requestedWsPort = 0,
            rawTcpEnabled = false,
        ).use { server ->
            val uri = URI.create("ws://127.0.0.1:${server.webSocketPort}/ws")

            val textListener = CloseListener()
            val textSocket = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(uri, textListener).join()
            textSocket.sendText("not-binary", true).join()
            assertEquals(1003, textListener.status.get(3, TimeUnit.SECONDS))

            val largeListener = CloseListener()
            val largeSocket = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(uri, largeListener).join()
            largeSocket.sendBinary(ByteBuffer.wrap(ByteArray(64 * 1024 + 1)), true).join()
            assertEquals(1009, largeListener.status.get(3, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `room id and optional admission token are validated during Hello`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-admission-test")
        HoldemServer(
            host = "127.0.0.1",
            requestedPort = 0,
            dataDirectory = dataDirectory,
            nodeId = "private-room",
            admissionToken = "let-me-in",
        ).use { server ->
            rawExchange(server.port, Hello(appVersion = "test", roomId = "wrong-room", nickname = "A", installationId = "a")) {
                assertEquals("ROOM_ID_MISMATCH", assertIs<ProtocolError>(it).code)
            }
            rawExchange(server.port, Hello(appVersion = "test", roomId = "private-room", nickname = "A", installationId = "a")) {
                assertEquals("ADMISSION_DENIED", assertIs<ProtocolError>(it).code)
            }
            RawTestClient(server.port, "A", "a", "private-room", "let-me-in").use { admitted ->
                assertEquals("private-room", admitted.welcome.roomId)
                assertEquals(admitted.welcome.playerId, admitted.welcome.hostPlayerId)
                admitted.receive<StateSnapshot>()
            }
        }
    }

    @Test
    fun `directory creates idempotently resolves invite and isolates rooms`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-directory-test")
        HoldemServer(
            host = "127.0.0.1",
            requestedPort = 0,
            dataDirectory = dataDirectory,
            nodeId = "legacy",
            requestedWsPort = 0,
            rawTcpEnabled = false,
        ).use { server ->
            val endpoint = URI.create("ws://127.0.0.1:${server.webSocketPort}/ws")
            val created = WebSocketWireClient(endpoint).use { client ->
                client.send(CreateRoomRequest("create-a"))
                client.receive<CreateRoomResponse>()
            }
            val retried = WebSocketWireClient(endpoint).use { client ->
                client.send(CreateRoomRequest("create-a"))
                client.receive<CreateRoomResponse>()
            }
            assertEquals(created, retried)
            assertEquals(32, created.roomId.length)
            assertTrue(created.inviteCode.matches(Regex("\\d{6}")))

            WebSocketWireClient(endpoint).use { host ->
                host.send(Hello(
                    appVersion = "test", roomId = created.roomId, nickname = "Host",
                    installationId = "host", admissionToken = created.admissionToken,
                    hostCredential = created.hostCredential, username = "host-user", password = "Password123",
                    authIntent = AuthIntent.REGISTER,
                ))
                val hostWelcome = host.receive<Welcome>()
                assertEquals(hostWelcome.playerId, hostWelcome.hostPlayerId)
                host.receive<StateSnapshot>()

                WebSocketWireClient(endpoint).use { guest ->
                    guest.send(ResolveInviteRequest("resolve-a", created.inviteCode))
                    val resolved = guest.receive<ResolveInviteResponse>()
                    assertEquals(created.roomId, resolved.roomId)
                    guest.send(Hello(
                        appVersion = "test", roomId = resolved.roomId, nickname = "Guest",
                        installationId = "guest", admissionToken = resolved.admissionToken,
                        username = "guest-user", password = "Password123", authIntent = AuthIntent.REGISTER,
                    ))
                    val guestWelcome = guest.receive<Welcome>()
                    assertEquals(hostWelcome.playerId, guestWelcome.hostPlayerId)
                    val hostRoom = host.receive<StateSnapshot>()
                    val guestRoom = guest.receive<StateSnapshot>()
                    assertEquals(2, hostRoom.players.size)
                    assertEquals(created.roomId, guestRoom.roomId)

                    guest.send(ClientCommand("guest-start", guestRoom.stateRevision, guestWelcome.sessionId, CommandKind.START_GAME))
                    assertEquals("NOT_HOST", guest.receive<CommandResult>().errorCode)
                }

                WebSocketWireClient(endpoint).use { second ->
                    second.send(CreateRoomRequest("create-b"))
                    val other = second.receive<CreateRoomResponse>()
                    assertTrue(other.roomId != created.roomId)
                    second.send(Hello(
                        appVersion = "test", roomId = other.roomId, nickname = "OtherHost",
                        installationId = "other", admissionToken = other.admissionToken,
                        hostCredential = other.hostCredential, username = "other-user", password = "Password123",
                        authIntent = AuthIntent.REGISTER,
                    ))
                    second.receive<Welcome>()
                    val otherLobby = second.receive<StateSnapshot>()
                    assertEquals(1, otherLobby.players.size)
                    assertEquals(other.roomId, otherLobby.roomId)
                }
            }
        }
    }

    @Test
    fun `player acted amount preserves action amount across street advance`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-action-amount-test")
        HoldemServer("127.0.0.1", 0, dataDirectory, "action-amount-room").use { server ->
            RawTestClient(server.port, "A", "amount-a").use { first ->
                first.receive<StateSnapshot>()
                RawTestClient(server.port, "B", "amount-b").use { second ->
                    val lobby = first.receive<StateSnapshot>()
                    second.receive<StateSnapshot>()
                    first.send(command(first, "start-amounts", lobby.stateRevision, CommandKind.START_GAME))
                    assertTrue(first.receive<CommandResult>().accepted)
                    var firstState = first.receive<StateSnapshot>()
                    var secondState = second.receive<StateSnapshot>()

                    fun actAndAssert(
                        action: String,
                        expectedAmount: Long,
                        amountTo: Long? = null,
                        expectedStreetBetAfter: Long = expectedAmount,
                    ) {
                        val actor = if (firstState.actingPlayerId == first.welcome.playerId) first else second
                        val observer = if (actor === first) second else first
                        val actorState = if (actor === first) firstState else secondState
                        actor.send(ClientCommand(
                            "amount-$action-${actorState.stateRevision}", actorState.stateRevision,
                            actor.welcome.sessionId, CommandKind.PLAYER_ACTION,
                            PlayerActionPayload(action, amountTo),
                        ))
                        assertTrue(actor.receive<CommandResult>().accepted)
                        val actorAfter = actor.receive<StateSnapshot>()
                        val observerAfter = observer.receive<StateSnapshot>()
                        val event = actorAfter.recentTableEvents.single {
                            it.kind == TableEventKind.PLAYER_ACTED &&
                                it.resultingRevision == actorAfter.stateRevision && it.action == action
                        }
                        assertEquals(actor.welcome.playerId, event.playerId)
                        assertEquals(expectedAmount, event.amount)
                        assertEquals(
                            expectedStreetBetAfter,
                            actorAfter.players.single { it.playerId == actor.welcome.playerId }.streetBet,
                        )
                        assertEquals(actorAfter.stateRevision, observerAfter.stateRevision)
                        if (actor === first) {
                            firstState = actorAfter
                            secondState = observerAfter
                        } else {
                            secondState = actorAfter
                            firstState = observerAfter
                        }
                    }

                    val raisingState = if (firstState.actingPlayerId == first.welcome.playerId) firstState else secondState
                    val raiseTo = assertNotNull(raisingState.bettingOptions?.minRaiseTo)
                    actAndAssert("RAISE", expectedAmount = raiseTo, amountTo = raiseTo)
                    actAndAssert("CALL", expectedAmount = raiseTo, expectedStreetBetAfter = 0)
                    val allInState = if (firstState.actingPlayerId == first.welcome.playerId) firstState else secondState
                    val allInTo = assertNotNull(allInState.bettingOptions?.allInTo)
                    actAndAssert("ALL_IN", expectedAmount = allInTo)
                }
            }
        }
    }

    @Test
    fun `bot action delays next human deadline while ordinary human turns keep twenty seconds`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-bot-deadline-test")
        HoldemServer("127.0.0.1", 0, dataDirectory, "bot-deadline").use { server ->
            RawTestClient(server.port, "Host", "bot-deadline-host").use { host ->
                var hostState = host.receive<StateSnapshot>()
                host.send(command(host, "add-bot", hostState.stateRevision, CommandKind.ADD_TEST_BOT))
                assertTrue(host.receive<CommandResult>().accepted)
                hostState = host.receive()
                RawTestClient(server.port, "Guest", "bot-deadline-guest").use { guest ->
                    hostState = host.receive()
                    guest.receive<StateSnapshot>()
                    host.send(command(host, "start", hostState.stateRevision, CommandKind.START_GAME))
                    assertTrue(host.receive<CommandResult>().accepted)
                    val started = host.receive<StateSnapshot>()
                    guest.receive<StateSnapshot>()
                    assertEquals(host.welcome.playerId, started.actingPlayerId)
                    val ordinaryRemaining = assertNotNull(started.actionDeadlineEpochMillis) - System.currentTimeMillis()
                    assertTrue(ordinaryRemaining in 19_000L..20_500L, "ordinary deadline remaining=$ordinaryRemaining")

                    host.send(ClientCommand(
                        "call-before-bot", started.stateRevision, host.welcome.sessionId,
                        CommandKind.PLAYER_ACTION, PlayerActionPayload("CALL"),
                    ))
                    assertTrue(host.receive<CommandResult>().accepted)
                    val afterBot = host.receive<StateSnapshot>()
                    guest.receive<StateSnapshot>()
                    assertEquals(guest.welcome.playerId, afterBot.actingPlayerId)
                    assertTrue(afterBot.recentTableEvents.any {
                        it.kind == TableEventKind.PLAYER_ACTED && it.playerId?.startsWith("bot-") == true
                    })
                    val delayedRemaining = assertNotNull(afterBot.actionDeadlineEpochMillis) - System.currentTimeMillis()
                    assertTrue(delayedRemaining in 21_500L..23_000L, "bot-delayed deadline remaining=$delayedRemaining")
                }
            }
        }
    }

    @Test
    fun `deadline betting options exact raise and timeout fold use authoritative path`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-timeout-fold-test")
        HoldemServer(
            "127.0.0.1", 0, dataDirectory, "timed-fold", actionTimeoutMillis = 250,
        ).use { server ->
            RawTestClient(server.port, "A", "a").use { first ->
                first.receive<StateSnapshot>()
                RawTestClient(server.port, "B", "b").use { second ->
                    val lobby = first.receive<StateSnapshot>()
                    second.receive<StateSnapshot>()
                    first.send(command(first, "start", lobby.stateRevision, CommandKind.START_GAME))
                    assertTrue(first.receive<CommandResult>().accepted)
                    val firstGame = first.receive<StateSnapshot>()
                    val secondGame = second.receive<StateSnapshot>()
                    val actor = if (firstGame.actingPlayerId == first.welcome.playerId) first else second
                    val actorState = if (actor === first) firstGame else secondGame
                    val observerState = if (actor === first) secondGame else firstGame
                    assertNotNull(actorState.actionDeadlineEpochMillis)
                    assertNotNull(actorState.bettingOptions)
                    assertNull(observerState.bettingOptions)
                    val raiseTo = assertNotNull(actorState.bettingOptions?.minRaiseTo)
                    actor.send(ClientCommand(
                        "raise-exact", actorState.stateRevision, actor.welcome.sessionId,
                        CommandKind.PLAYER_ACTION, PlayerActionPayload("RAISE", raiseTo),
                    ))
                    assertTrue(actor.receive<CommandResult>().accepted)
                    val actorAfter = actor.receive<StateSnapshot>()
                    val other = if (actor === first) second else first
                    other.receive<StateSnapshot>()
                    assertEquals(raiseTo, actorAfter.players.single { it.playerId == actor.welcome.playerId }.streetBet)
                    val afterTimeout = actor.receive<StateSnapshot>()
                    assertEquals("COMPLETE", afterTimeout.phase)
                    assertNull(afterTimeout.actionDeadlineEpochMillis)
                }
            }
        }
        val audit = Files.list(dataDirectory).use { paths -> paths.filter { it.fileName.toString().startsWith("audit-") }.findFirst().orElseThrow() }
        val text = Files.readString(audit)
        assertTrue(text.contains("\"event\":\"action_timeout\""))
        assertTrue(text.contains("\"action\":\"FOLD\""))
        assertTrue(text.lines().filter { it.isNotBlank() }.all { it.contains("\"roomId\":\"timed-fold\"") })
    }

    @Test
    fun `timeout checks when legal and rearms deadline`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-timeout-check-test")
        HoldemServer(
            "127.0.0.1", 0, dataDirectory, "timed-check", actionTimeoutMillis = 250,
        ).use { server ->
            RawTestClient(server.port, "A", "a").use { first ->
                first.receive<StateSnapshot>()
                RawTestClient(server.port, "B", "b").use { second ->
                    val lobby = first.receive<StateSnapshot>()
                    second.receive<StateSnapshot>()
                    first.send(command(first, "start", lobby.stateRevision, CommandKind.START_GAME))
                    first.receive<CommandResult>()
                    val firstGame = first.receive<StateSnapshot>()
                    val secondGame = second.receive<StateSnapshot>()
                    val actor = if (firstGame.actingPlayerId == first.welcome.playerId) first else second
                    val other = if (actor === first) second else first
                    val actorState = if (actor === first) firstGame else secondGame
                    actor.send(ClientCommand(
                        "call", actorState.stateRevision, actor.welcome.sessionId,
                        CommandKind.PLAYER_ACTION, PlayerActionPayload("CALL"),
                    ))
                    assertTrue(actor.receive<CommandResult>().accepted)
                    val afterCall = actor.receive<StateSnapshot>()
                    val otherAfterCall = other.receive<StateSnapshot>()
                    val checkingState = if (otherAfterCall.actingPlayerId == other.welcome.playerId) otherAfterCall else afterCall
                    assertTrue("CHECK" in checkingState.legalActions)
                    assertNotNull(checkingState.actionDeadlineEpochMillis)
                    val afterCheck = actor.receive<StateSnapshot>()
                    assertTrue(afterCheck.phase != "PREFLOP")
                    assertNotNull(afterCheck.actionDeadlineEpochMillis)
                }
            }
        }
        val audit = Files.list(dataDirectory).use { paths -> paths.filter { it.fileName.toString().startsWith("audit-") }.findFirst().orElseThrow() }
        val text = Files.readString(audit)
        assertTrue(text.contains("\"event\":\"action_timeout\""))
        assertTrue(text.contains("\"action\":\"CHECK\""))
    }

    @Test
    fun `showdown reveals live hands and publishes safe table events`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-showdown-test")
        HoldemServer("127.0.0.1", 0, dataDirectory, "showdown-room").use { server ->
            RawTestClient(server.port, "A", "showdown-a").use { first ->
                first.receive<StateSnapshot>()
                RawTestClient(server.port, "B", "showdown-b").use { second ->
                    val lobby = first.receive<StateSnapshot>()
                    second.receive<StateSnapshot>()
                    first.send(command(first, "start-showdown", lobby.stateRevision, CommandKind.START_GAME))
                    assertTrue(first.receive<CommandResult>().accepted)
                    val firstStarted = first.receive<StateSnapshot>()
                    val secondStarted = second.receive<StateSnapshot>()

                    val own = firstStarted.players.single { it.playerId == first.welcome.playerId }
                    val opponent = firstStarted.players.single { it.playerId == second.welcome.playerId }
                    assertEquals(CardVisibility.PRIVATE, own.cardVisibility)
                    assertTrue(own.cards.all { it != null })
                    assertEquals(CardVisibility.HIDDEN, opponent.cardVisibility)
                    assertEquals(listOf(null, null), opponent.cards)
                    assertTrue(firstStarted.recentTableEvents.none { it.kind == TableEventKind.CARDS_REVEALED })

                    val (firstComplete, secondComplete) = playPassiveHand(first, second, firstStarted, secondStarted)
                    assertEquals("COMPLETE", firstComplete.phase)
                    assertEquals(5, firstComplete.board.size)
                    firstComplete.players.forEach { player ->
                        assertEquals(CardVisibility.SHOWDOWN, player.cardVisibility)
                        assertTrue(player.cards.all { it != null })
                    }
                    secondComplete.players.forEach { player ->
                        assertEquals(CardVisibility.SHOWDOWN, player.cardVisibility)
                        assertTrue(player.cards.all { it != null })
                    }
                    val events = secondComplete.recentTableEvents
                    assertTrue(events.any { it.kind == TableEventKind.HAND_STARTED })
                    assertTrue(events.any { it.kind == TableEventKind.PLAYER_ACTED })
                    assertEquals(listOf("FLOP", "TURN", "RIVER"), events.filter { it.kind == TableEventKind.STREET_DEALT }.map { it.street })
                    assertEquals(2, events.count { it.kind == TableEventKind.CARDS_REVEALED && it.revealReason == CardVisibility.SHOWDOWN })
                    assertEquals(TableEventKind.HAND_COMPLETED, events.last().kind)
                    assertEquals(events.last().sequence, secondComplete.tableEventCursor)
                }
            }
        }
    }

    @Test
    fun `fold win stays hidden and voluntary reveal is idempotent and resets next hand`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-voluntary-reveal-test")
        HoldemServer("127.0.0.1", 0, dataDirectory, "reveal-room").use { server ->
            RawTestClient(server.port, "A", "reveal-a").use { first ->
                first.receive<StateSnapshot>()
                RawTestClient(server.port, "B", "reveal-b").use { second ->
                    val lobby = first.receive<StateSnapshot>()
                    second.receive<StateSnapshot>()
                    first.send(command(first, "start-fold", lobby.stateRevision, CommandKind.START_GAME))
                    first.receive<CommandResult>()
                    var firstState = first.receive<StateSnapshot>()
                    var secondState = second.receive<StateSnapshot>()
                    val actor = if (firstState.actingPlayerId == first.welcome.playerId) first else second
                    val observer = if (actor === first) second else first
                    val actorState = if (actor === first) firstState else secondState
                    actor.send(ClientCommand(
                        "fold-now", actorState.stateRevision, actor.welcome.sessionId,
                        CommandKind.PLAYER_ACTION, PlayerActionPayload("FOLD"),
                    ))
                    assertTrue(actor.receive<CommandResult>().accepted)
                    val actorComplete = actor.receive<StateSnapshot>()
                    val observerComplete = observer.receive<StateSnapshot>()
                    if (actor === first) { firstState = actorComplete; secondState = observerComplete }
                    else { secondState = actorComplete; firstState = observerComplete }

                    assertEquals(0, firstState.board.size)
                    assertTrue(firstState.recentTableEvents.none { it.kind == TableEventKind.CARDS_REVEALED })
                    assertEquals(CardVisibility.HIDDEN, firstState.players.single { it.playerId == second.welcome.playerId }.cardVisibility)
                    assertEquals(listOf(null, null), firstState.players.single { it.playerId == second.welcome.playerId }.cards)

                    val revealRevision = secondState.stateRevision
                    second.send(ClientCommand(
                        "show-other", revealRevision, second.welcome.sessionId,
                        CommandKind.SHOW_CARDS, targetPlayerId = first.welcome.playerId,
                    ))
                    val rejected = second.receive<CommandResult>()
                    assertFalse(rejected.accepted)
                    assertEquals("INVALID_TARGET", rejected.errorCode)
                    assertEquals(revealRevision, rejected.resultingRevision)

                    val reveal = command(second, "show-self", revealRevision, CommandKind.SHOW_CARDS)
                    second.send(reveal)
                    val firstResult = second.receive<CommandResult>()
                    assertTrue(firstResult.accepted)
                    val firstAfterReveal = first.receive<StateSnapshot>()
                    val secondAfterReveal = second.receive<StateSnapshot>()
                    val shownToObserver = firstAfterReveal.players.single { it.playerId == second.welcome.playerId }
                    assertEquals(CardVisibility.VOLUNTARY, shownToObserver.cardVisibility)
                    assertTrue(shownToObserver.cards.all { it != null })
                    val revealEvent = firstAfterReveal.recentTableEvents.last()
                    assertEquals(TableEventKind.CARDS_REVEALED, revealEvent.kind)
                    assertEquals(CardVisibility.VOLUNTARY, revealEvent.revealReason)
                    assertEquals(shownToObserver.cards.filterNotNull(), revealEvent.cards)

                    second.send(reveal)
                    val retry = second.receive<CommandResult>()
                    assertTrue(retry.accepted)
                    assertEquals(firstResult.resultingRevision, retry.resultingRevision)

                    first.send(command(first, "next-hand", firstAfterReveal.stateRevision, CommandKind.START_GAME))
                    assertTrue(first.receive<CommandResult>().accepted)
                    val firstNext = first.receive<StateSnapshot>()
                    val secondNext = second.receive<StateSnapshot>()
                    assertEquals(CardVisibility.HIDDEN, firstNext.players.single { it.playerId == second.welcome.playerId }.cardVisibility)
                    assertEquals(listOf(null, null), firstNext.players.single { it.playerId == second.welcome.playerId }.cards)
                    assertEquals(CardVisibility.PRIVATE, secondNext.players.single { it.playerId == second.welcome.playerId }.cardVisibility)
                }
            }
        }
        val audit = Files.list(dataDirectory).use { paths -> paths.filter { it.fileName.toString().startsWith("audit-") }.findFirst().orElseThrow() }
        assertEquals(1, Files.readString(audit).lines().count { it.contains("\"event\":\"cards_revealed\"") })
    }

    @Test
    fun `completed hand publishes award and scheduler starts clean next hand without eight second wait`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-next-hand-test")
        HoldemServer(
            "127.0.0.1", 0, dataDirectory, "next-hand-room", nextHandDelayMillis = 100,
        ).use { server ->
            RawTestClient(server.port, "A", "next-a").use { first ->
                first.receive<StateSnapshot>()
                RawTestClient(server.port, "B", "next-b").use { second ->
                    val lobby = first.receive<StateSnapshot>()
                    second.receive<StateSnapshot>()
                    first.send(command(first, "start", lobby.stateRevision, CommandKind.START_GAME))
                    assertTrue(first.receive<CommandResult>().accepted)
                    val firstStarted = first.receive<StateSnapshot>()
                    val secondStarted = second.receive<StateSnapshot>()
                    val actor = if (firstStarted.actingPlayerId == first.welcome.playerId) first else second
                    val observer = if (actor === first) second else first
                    val actorState = if (actor === first) firstStarted else secondStarted
                    actor.send(ClientCommand(
                        "fold", actorState.stateRevision, actor.welcome.sessionId,
                        CommandKind.PLAYER_ACTION, PlayerActionPayload("FOLD"),
                    ))
                    assertTrue(actor.receive<CommandResult>().accepted)
                    val complete = actor.receive<StateSnapshot>()
                    observer.receive<StateSnapshot>()
                    assertEquals("COMPLETE", complete.phase)
                    assertNotNull(complete.nextHandAtEpochMillis)
                    assertTrue(complete.autoNextHand)
                    assertTrue(complete.recentTableEvents.any { it.kind == TableEventKind.POT_AWARDED && it.awards.isNotEmpty() })
                    assertEquals(TableEventKind.HAND_COMPLETED, complete.recentTableEvents.last().kind)

                    val next = actor.receive<StateSnapshot>()
                    observer.receive<StateSnapshot>()
                    assertEquals(complete.handId!! + 1, next.handId)
                    assertNull(next.nextHandAtEpochMillis)
                    assertEquals(listOf(TableEventKind.HAND_STARTED), next.recentTableEvents.map { it.kind })
                }
            }
        }
    }

    @Test
    fun `leave force folds but keeps seat and return during hand waits for next hand`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-participation-test")
        HoldemServer("127.0.0.1", 0, dataDirectory, "participation-room", nextHandDelayMillis = 5_000).use { server ->
            RawTestClient(server.port, "Host", "part-host").use { host ->
                var hostState = host.receive<StateSnapshot>()
                host.send(command(host, "bot", hostState.stateRevision, CommandKind.ADD_TEST_BOT))
                assertTrue(host.receive<CommandResult>().accepted)
                hostState = host.receive()
                RawTestClient(server.port, "Guest", "part-guest").use { guest ->
                    hostState = host.receive()
                    var guestState = guest.receive<StateSnapshot>()
                    val originalSeat = guestState.players.single { it.playerId == guest.welcome.playerId }.seat
                    host.send(command(host, "start", hostState.stateRevision, CommandKind.START_GAME))
                    assertTrue(host.receive<CommandResult>().accepted)
                    host.receive<StateSnapshot>()
                    guestState = guest.receive()

                    guest.send(command(guest, "leave", guestState.stateRevision, CommandKind.LEAVE_SEAT))
                    assertTrue(guest.receive<CommandResult>().accepted)
                    host.receive<StateSnapshot>()
                    guestState = guest.receive()
                    val sitting = guestState.players.single { it.playerId == guest.welcome.playerId }
                    assertEquals(originalSeat, sitting.seat)
                    assertEquals(PlayerParticipationStatus.SITTING_OUT, sitting.participationStatus)
                    assertTrue(sitting.folded)

                    guest.send(command(guest, "return", guestState.stateRevision, CommandKind.RETURN_TO_SEAT))
                    assertTrue(guest.receive<CommandResult>().accepted)
                    host.receive<StateSnapshot>()
                    val waiting = guest.receive<StateSnapshot>().players.single { it.playerId == guest.welcome.playerId }
                    assertEquals(originalSeat, waiting.seat)
                    assertEquals(PlayerParticipationStatus.WAITING_NEXT_HAND, waiting.participationStatus)
                }
            }
        }
    }

    private fun playPassiveHand(
        first: RawTestClient,
        second: RawTestClient,
        initialFirst: StateSnapshot,
        initialSecond: StateSnapshot,
    ): Pair<StateSnapshot, StateSnapshot> {
        var firstState = initialFirst
        var secondState = initialSecond
        repeat(12) { turn ->
            if (firstState.phase == "COMPLETE") return firstState to secondState
            val actor = if (firstState.actingPlayerId == first.welcome.playerId) first else second
            val actorState = if (actor === first) firstState else secondState
            val action = if ("CHECK" in actorState.legalActions) "CHECK" else "CALL"
            actor.send(ClientCommand(
                "passive-$turn", actorState.stateRevision, actor.welcome.sessionId,
                CommandKind.PLAYER_ACTION, PlayerActionPayload(action),
            ))
            assertTrue(actor.receive<CommandResult>().accepted)
            val actorAfter = actor.receive<StateSnapshot>()
            val observer = if (actor === first) second else first
            val observerAfter = observer.receive<StateSnapshot>()
            if (actor === first) { firstState = actorAfter; secondState = observerAfter }
            else { secondState = actorAfter; firstState = observerAfter }
        }
        error("Passive hand did not complete")
    }

    private fun command(client: RawTestClient, id: String, revision: Long, kind: CommandKind) = ClientCommand(
        commandId = id,
        expectedRevision = revision,
        sessionId = client.welcome.sessionId,
        kind = kind,
    )

    @Test
    fun `small tournament locks roster and starts with preset blinds`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-small-tournament-test")
        HoldemServer(
            host = "127.0.0.1", requestedPort = 0, dataDirectory = dataDirectory,
            nodeId = "tournament-node", requestedWsPort = 0, rawTcpEnabled = false,
        ).use { server ->
            val endpoint = URI.create("ws://127.0.0.1:${server.webSocketPort}/ws")
            WebSocketWireClient(endpoint).use { host ->
                host.send(CreateRoomRequest("tournament-create", SmallTournamentPreset.roomConfig()))
                val created = host.receive<CreateRoomResponse>()
                assertEquals(SmallTournamentPreset.roomConfig(), created.config)
                host.send(Hello(
                    appVersion = "test", roomId = created.roomId, nickname = "TournamentHost",
                    installationId = "tournament-host", admissionToken = created.admissionToken,
                    hostCredential = created.hostCredential, username = "tournament-host", password = "Password123",
                    authIntent = AuthIntent.REGISTER,
                ))
                val welcome = host.receive<Welcome>()
                var snapshot = host.receive<StateSnapshot>()
                host.send(ClientCommand(
                    "add-tournament-bot", snapshot.stateRevision, welcome.sessionId, CommandKind.ADD_TEST_BOT,
                ))
                assertTrue(host.receive<CommandResult>().accepted)
                snapshot = host.receive()
                host.send(ClientCommand(
                    "start-tournament", snapshot.stateRevision, welcome.sessionId, CommandKind.START_GAME,
                ))
                assertTrue(host.receive<CommandResult>().accepted)
                val started = host.receive<StateSnapshot>()
                val tournament = assertNotNull(started.tournament)
                assertTrue(tournament.rosterLocked)
                assertEquals(2, tournament.entrantCount)
                assertEquals(50, tournament.currentSmallBlind)
                assertEquals(100, tournament.currentBigBlind)

                WebSocketWireClient(endpoint).use { late ->
                    late.send(ResolveInviteRequest("late-resolve", created.inviteCode))
                    val resolved = late.receive<ResolveInviteResponse>()
                    late.send(Hello(
                        appVersion = "test", roomId = resolved.roomId, nickname = "LatePlayer",
                        installationId = "late-device", admissionToken = resolved.admissionToken,
                        username = "late-player", password = "Password123", authIntent = AuthIntent.REGISTER,
                    ))
                    assertEquals("TOURNAMENT_ROSTER_LOCKED", late.receive<ProtocolError>().code)
                }
            }
        }
    }

    @Test
    fun `dynamic room and host ownership survive server restart`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-dynamic-restart-test")
        var inviteCode = ""
        var roomId = ""
        var playerId = ""
        HoldemServer(
            host = "127.0.0.1", requestedPort = 0, dataDirectory = dataDirectory,
            nodeId = "restart-node", requestedWsPort = 0, rawTcpEnabled = false,
        ).use { server ->
            val endpoint = URI.create("ws://127.0.0.1:${server.webSocketPort}/ws")
            WebSocketWireClient(endpoint).use { client ->
                client.send(CreateRoomRequest("restart-create", RoomConfig(RoomGameMode.KNOCKOUT, 2_000, 10, 20)))
                val created = client.receive<CreateRoomResponse>()
                inviteCode = created.inviteCode
                roomId = created.roomId
                client.send(Hello(
                    appVersion = "test", roomId = roomId, nickname = "RestartHost",
                    installationId = "restart-device", admissionToken = created.admissionToken,
                    hostCredential = created.hostCredential, username = "restart-host", password = "Password123",
                    authIntent = AuthIntent.REGISTER,
                ))
                val welcome = client.receive<Welcome>()
                playerId = welcome.playerId
                assertEquals(playerId, welcome.hostPlayerId)
                val snapshot = client.receive<StateSnapshot>()
                assertEquals(2_000, snapshot.roomConfig.initialStack)
            }
        }

        HoldemServer(
            host = "127.0.0.1", requestedPort = 0, dataDirectory = dataDirectory,
            nodeId = "restart-node", requestedWsPort = 0, rawTcpEnabled = false,
        ).use { restarted ->
            val endpoint = URI.create("ws://127.0.0.1:${restarted.webSocketPort}/ws")
            WebSocketWireClient(endpoint).use { client ->
                client.send(ResolveInviteRequest("restart-resolve", inviteCode))
                val resolved = client.receive<ResolveInviteResponse>()
                assertEquals(roomId, resolved.roomId)
                client.send(Hello(
                    appVersion = "test", roomId = roomId, nickname = "RestartHost",
                    installationId = "restart-device-2", admissionToken = resolved.admissionToken,
                    username = "restart-host", password = "Password123", authIntent = AuthIntent.PASSWORD_LOGIN,
                ))
                val welcome = client.receive<Welcome>()
                assertEquals(playerId, welcome.playerId)
                assertEquals(playerId, welcome.hostPlayerId)
                val snapshot = client.receive<StateSnapshot>()
                assertEquals(RoomRunState.PAUSED, snapshot.roomRunState)
                assertEquals(RoomGameMode.KNOCKOUT, snapshot.roomConfig.gameMode)
            }
        }
    }

    @Test
    fun `account login and rotating token restore the same room player`() {
        val dataDirectory = Files.createTempDirectory("lanholdem-account-resume-test")
        HoldemServer("127.0.0.1", 0, dataDirectory, "account-room").use { server ->
            val firstWelcome = RawTestClient(
                server.port, "AccountUser", "device-one", username = "account-user", password = "Password123",
            ).use { first ->
                val welcome = first.welcome
                val lobby = first.receive<StateSnapshot>()
                assertEquals(welcome.playerId, lobby.players.single().playerId)
                assertTrue(welcome.accountId != null)
                assertTrue(welcome.authToken != null)
                welcome
            }

            rawExchange(
                server.port,
                Hello(
                    appVersion = "test", roomId = "account-room", nickname = "Duplicate",
                    installationId = "duplicate-device", username = "account-user", password = "Another1",
                    authIntent = AuthIntent.REGISTER,
                ),
            ) { assertEquals("ACCOUNT_EXISTS", assertIs<ProtocolError>(it).code) }
            rawExchange(
                server.port,
                Hello(
                    appVersion = "test", roomId = "account-room", nickname = "Missing",
                    installationId = "missing-device", username = "missing-account", password = "1",
                    authIntent = AuthIntent.PASSWORD_LOGIN,
                ),
            ) { assertEquals("INVALID_CREDENTIALS", assertIs<ProtocolError>(it).code) }

            RawTestClient(
                server.port, "AccountUser", "device-two", username = "account-user", password = "Password123",
                authIntent = AuthIntent.PASSWORD_LOGIN,
            ).use { second ->
                assertEquals(firstWelcome.playerId, second.welcome.playerId)
                assertEquals(firstWelcome.accountId, second.welcome.accountId)
                second.receive<StateSnapshot>()
            }

            RawTestClient(
                server.port, "AccountUser", "device-three", username = "account-user", password = null,
                authToken = firstWelcome.authToken,
            ).use { resumed ->
                assertEquals(firstWelcome.playerId, resumed.welcome.playerId)
                resumed.receive<StateSnapshot>()
            }

            rawExchange(
                server.port,
                Hello(
                    appVersion = "test", roomId = "account-room", nickname = "AccountUser",
                    installationId = "attacker", username = "account-user", password = "Wrong1234",
                    authIntent = AuthIntent.PASSWORD_LOGIN,
                ),
            ) { assertEquals("INVALID_CREDENTIALS", assertIs<ProtocolError>(it).code) }
        }
    }

    private fun rawExchange(port: Int, hello: Hello, assertion: (WireMessage) -> Unit) {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 3_000
            val codec = FrameCodec()
            codec.write(socket.getOutputStream(), hello)
            assertion(codec.read(socket.getInputStream()))
        }
    }

    private class RawTestClient(
        port: Int,
        nickname: String,
        installationId: String,
        roomId: String? = null,
        admissionToken: String? = null,
        username: String = "u_${installationId.take(20)}",
        password: String? = "Password123",
        authToken: String? = null,
        authIntent: AuthIntent = if (authToken != null) AuthIntent.TOKEN_LOGIN else AuthIntent.REGISTER,
    ) : AutoCloseable {
        private val socket = Socket("127.0.0.1", port).apply { soTimeout = 3_000 }
        private val codec = FrameCodec()
        val welcome: Welcome

        init {
            send(Hello(
                appVersion = "test", roomId = roomId, nickname = nickname, installationId = installationId,
                admissionToken = admissionToken, username = username, password = password, authToken = authToken,
                authIntent = authIntent,
            ))
            welcome = receive()
        }

        fun send(message: WireMessage) = codec.write(socket.getOutputStream(), message)
        inline fun <reified T : WireMessage> receive(): T = assertIs(codec.read(socket.getInputStream()))
        override fun close() = socket.close()
    }

    private class WebSocketTestClient(
        port: Int,
        path: String,
        nickname: String,
        installationId: String,
        roomId: String? = null,
    ) : AutoCloseable {
        private val codec = FrameCodec()
        private val listener = BinaryListener()
        private val socket = HttpClient.newHttpClient().newWebSocketBuilder()
            .buildAsync(URI.create("ws://127.0.0.1:$port$path"), listener).join()
        val welcome: Welcome

        init {
            send(Hello(
                appVersion = "test", roomId = roomId, nickname = nickname, installationId = installationId,
                username = "u_${installationId.take(20)}", password = "Password123",
                authIntent = AuthIntent.REGISTER,
            ))
            welcome = receive()
        }

        fun send(message: WireMessage) {
            socket.sendBinary(ByteBuffer.wrap(codec.encode(message)), true).join()
        }

        inline fun <reified T : WireMessage> receive(): T = assertIs(codec.decode(listener.receive()))

        override fun close() {
            runCatching { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(3, TimeUnit.SECONDS) }
        }
    }

    private class WebSocketWireClient(uri: URI) : AutoCloseable {
        private val codec = FrameCodec()
        private val listener = BinaryListener()
        private val socket = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(uri, listener).join()

        fun send(message: WireMessage) {
            socket.sendBinary(ByteBuffer.wrap(codec.encode(message)), true).join()
        }

        inline fun <reified T : WireMessage> receive(): T = assertIs(codec.decode(listener.receive()))

        override fun close() {
            runCatching { socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(3, TimeUnit.SECONDS) }
        }
    }

    private class CloseListener : WebSocket.Listener {
        val status = CompletableFuture<Int>()

        override fun onOpen(webSocket: WebSocket) {
            webSocket.request(1)
        }

        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
            status.complete(statusCode)
            return null
        }

        override fun onError(webSocket: WebSocket, error: Throwable) {
            status.completeExceptionally(error)
        }
    }

    private class BinaryListener : WebSocket.Listener {
        private val messages = LinkedBlockingQueue<ByteArray>()
        private var pending = ByteArray(0)

        override fun onOpen(webSocket: WebSocket) {
            webSocket.request(1)
        }

        @Synchronized
        override fun onBinary(webSocket: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? {
            val chunk = ByteArray(data.remaining())
            data.get(chunk)
            pending += chunk
            if (last) {
                messages.put(pending)
                pending = ByteArray(0)
            }
            webSocket.request(1)
            return null
        }

        fun receive(): ByteArray = messages.poll(3, TimeUnit.SECONDS) ?: error("Timed out waiting for WebSocket message")
    }
}
