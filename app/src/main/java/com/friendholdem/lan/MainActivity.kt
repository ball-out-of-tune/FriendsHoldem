package com.friendholdem.lan

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.friendholdem.lan.network.AndroidHistoryStore
import com.friendholdem.lan.network.HostGameService
import com.friendholdem.lan.network.InstallationIdentity
import com.friendholdem.lan.network.RoomRuntime
import com.friendholdem.lan.ui.components.CyberBackground
import com.friendholdem.lan.ui.screens.CreateRoomScreen
import com.friendholdem.lan.ui.screens.HistoryScreen
import com.friendholdem.lan.ui.screens.HostingMode
import com.friendholdem.lan.ui.screens.JoinRoomScreen
import com.friendholdem.lan.ui.screens.LobbyScreen
import com.friendholdem.lan.ui.screens.ReplayScreen
import com.friendholdem.lan.ui.screens.WaitingRoomScreen
import com.friendholdem.lan.ui.screens.WelcomeScreen
import com.friendholdem.lan.ui.table.PokerTableScreen
import com.friendholdem.lan.ui.theme.FriendsHoldemTheme
import com.lanholdem.core.history.ReplayFrame
import kotlinx.coroutines.launch

private enum class AppScreen { Welcome, Lobby, Create, Join, Waiting, Table, History, Replay }
private const val PRIMARY_PUBLIC_SERVER_URL = "wss://austin-tract-demands-phase.trycloudflare.com/game"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        setContent { FriendsHoldemTheme { FriendsHoldemApp(intent?.data) } }
    }
}

@Composable
private fun FriendsHoldemApp(initialJoinUri: Uri? = null) {
    var screenName by rememberSaveable { mutableStateOf(AppScreen.Welcome.name) }
    val initialServer = remember(initialJoinUri) { initialJoinUri?.getQueryParameter("server").orEmpty() }
    val initialRoomId = remember(initialJoinUri) { initialJoinUri?.getQueryParameter("roomId") }
    val initialAdmissionToken = remember(initialJoinUri) { initialJoinUri?.getQueryParameter("token") }
    var nickname by rememberSaveable { mutableStateOf("") }
    var roomName by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val historyStore = remember(context) { AndroidHistoryStore(context.applicationContext) }
    val savedHands by historyStore.observeAllHands().collectAsState(initial = emptyList())
    var replayFrames by remember { mutableStateOf<List<ReplayFrame>>(emptyList()) }
    var replayIndex by rememberSaveable { mutableStateOf(0) }
    val roomState by RoomRuntime.state.collectAsState()
    val screen = AppScreen.valueOf(screenName)

    LaunchedEffect(roomState.game?.handId) {
        if (roomState.game != null && screen == AppScreen.Waiting) screenName = AppScreen.Table.name
    }

    val goBack = {
        screenName = when (screen) {
            AppScreen.Welcome -> AppScreen.Welcome.name
            AppScreen.Lobby -> AppScreen.Welcome.name
            AppScreen.Create, AppScreen.Join -> AppScreen.Lobby.name
            AppScreen.Waiting -> AppScreen.Lobby.name
            AppScreen.Table -> AppScreen.Waiting.name
            AppScreen.History -> AppScreen.Lobby.name
            AppScreen.Replay -> AppScreen.History.name
        }
    }
    BackHandler(enabled = screen != AppScreen.Welcome, onBack = goBack)

    Surface(Modifier.fillMaxSize()) {
        CyberBackground {
            when (screen) {
                AppScreen.Welcome -> WelcomeScreen(
                    nickname = nickname,
                    onNicknameChange = { nickname = it.take(18) },
                    onContinue = {
                        if (nickname.isNotBlank()) {
                            screenName = if (initialServer.isNotBlank()) AppScreen.Join.name else AppScreen.Lobby.name
                        }
                    },
                )
                AppScreen.Lobby -> LobbyScreen(
                    nickname = nickname,
                    onCreate = { screenName = AppScreen.Create.name },
                    onJoin = { screenName = AppScreen.Join.name },
                    onHistory = { screenName = AppScreen.History.name },
                    onRename = { screenName = AppScreen.Welcome.name },
                    onRecover = {
                        val recovered = RoomRuntime.recover(context)
                        if (recovered) {
                            roomName = RoomRuntime.state.value.roomName
                            runCatching { ContextCompat.startForegroundService(context, Intent(context, HostGameService::class.java)) }
                            screenName = AppScreen.Waiting.name
                        }
                        recovered
                    },
                )
                AppScreen.Create -> CreateRoomScreen(
                    nickname = nickname,
                    onBack = goBack,
                    onCreate = { name, hostingMode ->
                        val created = when (hostingMode) {
                            HostingMode.LAN -> runCatching {
                                RoomRuntime.host(context, name, nickname)
                                runCatching { ContextCompat.startForegroundService(context, Intent(context, HostGameService::class.java)) }
                                true
                            }.getOrDefault(false)
                            HostingMode.PUBLIC -> RoomRuntime.createPublicRoom(
                                PRIMARY_PUBLIC_SERVER_URL,
                                nickname,
                                InstallationIdentity.id(context),
                                name,
                            )
                        }
                        if (created) {
                            roomName = name
                            screenName = AppScreen.Waiting.name
                        }
                        created
                    },
                )
                AppScreen.Join -> JoinRoomScreen(
                    initialAddress = initialServer,
                    initialRoomId = initialRoomId,
                    initialAdmissionToken = initialAdmissionToken,
                    onBack = goBack,
                    onResolveInvite = { code ->
                        val joined = RoomRuntime.resolvePublicInvite(
                            PRIMARY_PUBLIC_SERVER_URL,
                            code,
                            nickname,
                            InstallationIdentity.id(context),
                        )
                        if (joined) {
                            roomName = code
                            screenName = AppScreen.Waiting.name
                        }
                        joined
                    },
                    onJoin = { address, expectedRoomId, admissionToken ->
                        val joined = runCatching {
                            RoomRuntime.join(
                                address,
                                nickname,
                                InstallationIdentity.id(context),
                                expectedRoomId = expectedRoomId,
                                admissionToken = admissionToken,
                            )
                        }.isSuccess
                        if (joined) {
                            roomName = address
                            screenName = AppScreen.Waiting.name
                        }
                        joined
                    },
                )
                AppScreen.Waiting -> WaitingRoomScreen(
                    nickname = nickname,
                    roomName = roomName,
                    roomState = roomState,
                    onBack = {
                        if (roomState.role == RoomRuntime.Role.HOST) {
                            context.stopService(Intent(context, HostGameService::class.java))
                        } else {
                            RoomRuntime.close()
                        }
                        goBack()
                    },
                    onStart = { screenName = AppScreen.Table.name },
                    onAddAi = RoomRuntime::addTestBot,
                )
                AppScreen.Table -> PokerTableScreen(
                    nickname = nickname,
                    roomState = roomState,
                    onSendChat = { RoomRuntime.sendChat(it, nickname) },
                    onLeave = goBack,
                )
                AppScreen.History -> HistoryScreen(
                    hands = savedHands,
                    onBack = goBack,
                    onOpen = { hand ->
                        coroutineScope.launch {
                            replayFrames = historyStore.replayFrames(hand.handId)
                            replayIndex = 0
                            if (replayFrames.isNotEmpty()) screenName = AppScreen.Replay.name
                        }
                    },
                )
                AppScreen.Replay -> ReplayScreen(
                    frames = replayFrames,
                    index = replayIndex,
                    onIndex = { replayIndex = it },
                    onBack = goBack,
                )
            }
        }
    }
}
