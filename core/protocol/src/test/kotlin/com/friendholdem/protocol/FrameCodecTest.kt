package com.friendholdem.protocol

import com.lanholdem.core.model.Card
import com.lanholdem.core.model.Rank
import com.lanholdem.core.model.Suit
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FrameCodecTest {
    private val codec = FrameCodec()

    @Test fun `round trips polymorphic messages`() {
        val expected: WireMessage = Hello(appVersion = "1", nickname = "Ada", installationId = "device")
        val stream = ByteArrayOutputStream()
        codec.write(stream, expected)
        assertEquals(expected, codec.read(ByteArrayInputStream(stream.toByteArray())))
    }

    @Test fun `decodes protocol 2_0 hello with admission token absent`() {
        val payload = """
            {
              "type":"hello",
              "protocolMajor":2,
              "protocolMinor":0,
              "appVersion":"1",
              "roomId":null,
              "nickname":"Ada",
              "installationId":"device",
              "resumeToken":null
            }
        """.trimIndent().toByteArray()

        assertEquals(
            Hello(
                protocolMajor = 2,
                protocolMinor = 0,
                appVersion = "1",
                nickname = "Ada",
                installationId = "device",
            ),
            codec.decode(payload),
        )
    }

    @Test fun `decodes protocol 2_0 welcome with new fields absent`() {
        val payload = """
            {
              "type":"welcome",
              "playerId":"player-1",
              "sessionId":"session-1",
              "resumeToken":"resume-1",
              "roomId":"room-1",
              "roomEpoch":1,
              "stateRevision":2,
              "heartbeatMillis":5000
            }
        """.trimIndent().toByteArray()

        assertEquals(
            Welcome("player-1", "session-1", "resume-1", "room-1", 1, 2),
            codec.decode(payload),
        )
    }

    @Test fun `decodes protocol 2_0 snapshot with new fields absent`() {
        val payload = """
            {
              "type":"snapshot",
              "roomId":"room-1",
              "roomEpoch":1,
              "handId":null,
              "stateRevision":2,
              "phase":"LOBBY",
              "dealerSeat":null,
              "actingPlayerId":null,
              "actionDeadlineEpochMillis":null,
              "board":[],
              "pots":[],
              "players":[{
                "playerId":"player-1",
                "nickname":"Ada",
                "seat":0,
                "chips":100,
                "streetBet":0,
                "folded":false,
                "allIn":false,
                "connected":true
              }],
              "legalActions":[]
            }
        """.trimIndent().toByteArray()

        val snapshot = codec.decode(payload) as StateSnapshot
        assertEquals(RoomRunState.ACTIVE, snapshot.roomRunState)
        assertEquals(null, snapshot.hostPlayerId)
        assertEquals(null, snapshot.bettingOptions)
        assertEquals(0, snapshot.tableEventCursor)
        assertEquals(emptyList(), snapshot.recentTableEvents)
        assertEquals(PlayerParticipationStatus.PLAYING, snapshot.players.single().participationStatus)
        assertEquals(null, snapshot.nextHandAtEpochMillis)
        assertEquals(true, snapshot.autoNextHand)
    }

    @Test fun `round trips protocol 2_1 fields`() {
        val hello: WireMessage = Hello(
            appVersion = "1",
            nickname = "Ada",
            installationId = "device",
            admissionToken = "admit",
        )
        assertEquals(hello, codec.decode(codec.encode(hello)))

        val welcome: WireMessage = Welcome(
            playerId = "player-1",
            sessionId = "session-1",
            resumeToken = "resume-1",
            roomId = "room-1",
            roomEpoch = 1,
            stateRevision = 2,
            protocolMinor = Protocol.MINOR,
            hostPlayerId = "player-1",
            capabilities = listOf("pause"),
        )
        assertEquals(welcome, codec.decode(codec.encode(welcome)))
    }

    @Test fun `protocol 3_2 snapshot round trips auth tournament and hand scheduling`() {
        assertEquals(3, Protocol.MAJOR)
        assertEquals(2, Protocol.MINOR)
        val options = BettingOptionsPayload(
            currentBet = 20,
            callAmount = 5,
            minRaiseTo = 30,
            maxRaiseTo = 100,
            allInTo = 100,
            pot33AmountTo = 30,
            pot66AmountTo = 40,
            pot100AmountTo = 50,
        )
        val snapshot: WireMessage = StateSnapshot(
            roomId = "room-1",
            roomEpoch = 1,
            handId = 3,
            stateRevision = 4,
            phase = "BETTING",
            dealerSeat = 0,
            actingPlayerId = "player-1",
            actionDeadlineEpochMillis = 5_000,
            board = emptyList(),
            pots = listOf(25),
            players = listOf(
                PublicPlayer(
                    playerId = "player-1",
                    nickname = "Ada",
                    seat = 0,
                    chips = 100,
                    streetBet = 5,
                    folded = false,
                    allIn = false,
                    connected = true,
                    participationStatus = PlayerParticipationStatus.SITTING_OUT,
                ),
            ),
            legalActions = listOf("CALL", "RAISE"),
            roomConfig = RoomConfig(
                RoomGameMode.KNOCKOUT, 10_000, 50, 100, 5, 2,
                TournamentConfig(
                    "SMALL_TOURNAMENT_4_TO_5", 900_000,
                    listOf(TournamentBlindLevel(50, 100), TournamentBlindLevel(100, 200)),
                    2_700_000, 10_000,
                ),
            ),
            refillRequests = listOf(RefillRequestView("refill-1", "player-1", 2_000, requestedAtEpochMillis = 4_500)),
            systemNotices = listOf(SystemNotice("notice-1", "refill_approved_1", "player-1", 2_000, 4)),
            tournament = TournamentSnapshot(
                presetId = "SMALL_TOURNAMENT_4_TO_5",
                status = TournamentStatus.RUNNING,
                rosterLocked = true,
                entrantCount = 4,
                activeElapsedMillis = 1_000,
                clockAsOfEpochMillis = 2_000,
                timerRunning = true,
                currentLevelIndex = 0,
                currentSmallBlind = 50,
                currentBigBlind = 100,
                nextLevelAtActiveMillis = 900_000,
                rebuyEndsAtActiveMillis = 2_700_000,
                rebuysOpen = true,
                rebuyAmount = 10_000,
                standings = listOf(TournamentStanding("player-1", 1, 100, placementSharePercent = 70)),
            ),
            bettingOptions = options,
            nextHandAtEpochMillis = 10_000,
            autoNextHand = false,
        )

        assertEquals(snapshot, codec.decode(codec.encode(snapshot)))
    }

    @Test fun `protocol 2_3 directory messages and host credential round trip`() {
        val messages = listOf<WireMessage>(
            CreateRoomRequest("create-1"),
            CreateRoomResponse("create-1", "0123456789abcdef0123456789abcdef", "123456", "host-secret", "admit", 9_000),
            ResolveInviteRequest("resolve-1", "123456"),
            ResolveInviteResponse("resolve-1", "0123456789abcdef0123456789abcdef", "admit-2", 10_000),
            DirectoryError("bad-1", "ROOM_NOT_FOUND"),
            Hello(
                appVersion = "1", nickname = "Host", installationId = "device",
                hostCredential = "host-secret", username = "host", password = "1",
                authIntent = AuthIntent.REGISTER,
            ),
        )
        messages.forEach { assertEquals(it, codec.decode(codec.encode(it))) }
    }

    @Test fun `protocol 2_2 payload supports absent full raise range`() {
        val options = BettingOptionsPayload(
            currentBet = 20,
            callAmount = 3,
            allInTo = 18,
        )
        assertEquals(null, options.minRaiseTo)
        assertEquals(null, options.maxRaiseTo)
        assertEquals(null, options.pot33AmountTo)
    }

    @Test fun `card codec emits canonical uppercase and accepts either case`() {
        val aceOfSpades = Card(Rank.ACE, Suit.SPADES)
        assertEquals("AS", ProtocolCardCodec.encode(aceOfSpades))
        assertEquals("TD", ProtocolCardCodec.encode(Card(Rank.TEN, Suit.DIAMONDS)))
        assertEquals("2C", ProtocolCardCodec.encode(Card(Rank.TWO, Suit.CLUBS)))
        assertEquals(aceOfSpades, ProtocolCardCodec.decode("as"))
        assertEquals(Card(Rank.TEN, Suit.DIAMONDS), ProtocolCardCodec.decode("tD"))
    }

    @Test fun `protocol 2_5 table events round trip`() {
        val event = TableEvent(
            eventId = "event-7",
            sequence = 7,
            handId = 3,
            resultingRevision = 11,
            kind = TableEventKind.CARDS_REVEALED,
            playerId = "player-1",
            action = "SHOW_CARDS",
            amount = 25,
            street = "SHOWDOWN",
            cards = listOf("AS", "TD"),
            potIndex = 0,
            awards = mapOf("player-1" to 100),
            revealReason = CardVisibility.VOLUNTARY,
        )
        val snapshot: WireMessage = StateSnapshot(
            roomId = "room-1",
            roomEpoch = 1,
            handId = 3,
            stateRevision = 11,
            phase = "SHOWDOWN",
            dealerSeat = 0,
            actingPlayerId = null,
            actionDeadlineEpochMillis = null,
            board = listOf("2C", "3C", "4C", "5C", "6C"),
            pots = listOf(100),
            players = emptyList(),
            legalActions = emptyList(),
            tableEventCursor = 7,
            recentTableEvents = listOf(event),
        )

        assertEquals(snapshot, codec.decode(codec.encode(snapshot)))
    }

    @Test fun `maximum recent event window remains within frame size`() {
        val events = List(Protocol.MAX_RECENT_TABLE_EVENTS) { index ->
            TableEvent(
                eventId = "event-$index",
                sequence = index.toLong(),
                resultingRevision = index.toLong(),
                kind = TableEventKind.PLAYER_ACTED,
                playerId = "player-1",
                action = "CHECK",
            )
        }
        val snapshot = StateSnapshot(
            roomId = "room-1",
            roomEpoch = 1,
            handId = 1,
            stateRevision = 100,
            phase = "BETTING",
            dealerSeat = 0,
            actingPlayerId = "player-1",
            actionDeadlineEpochMillis = null,
            board = emptyList(),
            pots = listOf(100),
            players = emptyList(),
            legalActions = listOf("CHECK"),
            tableEventCursor = 100,
            recentTableEvents = events,
        )

        val encoded = codec.encode(snapshot)
        kotlin.test.assertTrue(encoded.size <= Protocol.MAX_FRAME_BYTES)
        assertEquals(snapshot, codec.decode(encoded))
        assertFailsWith<IllegalArgumentException> {
            snapshot.copy(recentTableEvents = events + events.first())
        }
    }

    @Test fun `rejects oversized chat`() {
        assertFailsWith<IllegalArgumentException> {
            ChatMessage("m", "p", "Ada", "好".repeat(200), 1)
        }
    }

    @Test fun `rejects invalid frame length`() {
        assertFailsWith<IllegalArgumentException> {
            codec.read(ByteArrayInputStream(byteArrayOf(0, 1, 0, 1)))
        }
    }
}
