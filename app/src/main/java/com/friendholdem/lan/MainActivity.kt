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
import com.friendholdem.lan.ui.screens.LoginScreen
import com.friendholdem.lan.ui.screens.RegisterScreen
import com.friendholdem.lan.ui.screens.ReplayScreen
import com.friendholdem.lan.ui.screens.WaitingRoomScreen
import com.friendholdem.lan.ui.screens.WelcomeScreen
import com.friendholdem.lan.ui.table.PokerTableScreen
import com.friendholdem.lan.ui.theme.FriendsHoldemTheme
import com.friendholdem.auth.AccountCredentials
import com.friendholdem.protocol.AuthIntent
import com.friendholdem.protocol.RoomConfig
import com.lanholdem.core.history.ReplayFrame
import kotlinx.coroutines.launch

private enum class AppScreen { Welcome, Register, Login, Lobby, Create, Join, Waiting, Table, History, Replay }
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
    var username by rememberSaveable { mutableStateOf("") }
    var nickname by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordConfirmation by remember { mutableStateOf("") }
    var authIntentName by rememberSaveable { mutableStateOf(AuthIntent.PASSWORD_LOGIN.name) }
    var credentialsReady by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    var roomName by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val historyStore = remember(context) { AndroidHistoryStore(context.applicationContext) }
    val savedHands by historyStore.observeAllHands().collectAsState(initial = emptyList())
    var replayFrames by remember { mutableStateOf<List<ReplayFrame>>(emptyList()) }
    var replayIndex by rememberSaveable { mutableStateOf(0) }
    val roomState by RoomRuntime.state.collectAsState()
    val restoredScreen = runCatching { AppScreen.valueOf(screenName) }.getOrNull()
    val screen = restoredScreen ?: AppScreen.Welcome
    val authIntent = runCatching { AuthIntent.valueOf(authIntentName) }.getOrDefault(AuthIntent.PASSWORD_LOGIN)

    LaunchedEffect(screenName, restoredScreen) {
        if (restoredScreen == null) screenName = AppScreen.Welcome.name
    }
    LaunchedEffect(roomState.game?.handId) {
        if (roomState.game != null && screen == AppScreen.Waiting) screenName = AppScreen.Table.name
    }
    LaunchedEffect(screen, roomState.role, credentialsReady) {
        val protected = screen in setOf(
            AppScreen.Lobby, AppScreen.Create, AppScreen.Join, AppScreen.Waiting,
            AppScreen.Table, AppScreen.History, AppScreen.Replay,
        )
        if (protected && !credentialsReady) screenName = AppScreen.Login.name
        else if (screen in setOf(AppScreen.Waiting, AppScreen.Table) && roomState.role == RoomRuntime.Role.NONE) {
            screenName = AppScreen.Login.name
        }
    }
    LaunchedEffect(roomState.error) {
        val code = roomState.error ?: return@LaunchedEffect
        if (code in setOf(
                "AUTH_INTENT_REQUIRED", "INVALID_USERNAME", "INVALID_PASSWORD", "ACCOUNT_EXISTS",
                "INVALID_CREDENTIALS", "TOKEN_INVALID", "RATE_LIMITED",
            )) {
            credentialsReady = false
            if (code == "TOKEN_INVALID") {
                runCatching { AccountCredentials.normalizeUsername(username) }.getOrNull()?.let {
                    com.friendholdem.lan.network.SecureAccountStore(context.applicationContext)
                        .clear(PRIMARY_PUBLIC_SERVER_URL.lowercase(), it)
                }
            }
            authError = code
            screenName = if (authIntentName == AuthIntent.REGISTER.name) AppScreen.Register.name else AppScreen.Login.name
        }
    }

    val goBack = {
        screenName = when (screen) {
            AppScreen.Welcome -> AppScreen.Welcome.name
            AppScreen.Register, AppScreen.Login -> AppScreen.Welcome.name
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
                    onRegister = { authError = null; screenName = AppScreen.Register.name },
                    onLogin = { authError = null; screenName = AppScreen.Login.name },
                )
                AppScreen.Register -> RegisterScreen(
                    username = username,
                    displayName = nickname,
                    password = password,
                    confirmation = passwordConfirmation,
                    error = authError,
                    onUsernameChange = { username = it; authError = null },
                    onDisplayNameChange = { nickname = it; authError = null },
                    onPasswordChange = { password = it; authError = null },
                    onConfirmationChange = { passwordConfirmation = it; authError = null },
                    onRegister = {
                        val validUsername = runCatching { AccountCredentials.normalizeUsername(username); true }.getOrDefault(false)
                        if (validUsername && nickname.isNotBlank() && AccountCredentials.isValidPassword(password) && password == passwordConfirmation) {
                            authIntentName = AuthIntent.REGISTER.name
                            credentialsReady = true
                            authError = null
                            screenName = if (initialServer.isNotBlank()) AppScreen.Join.name else AppScreen.Lobby.name
                        }
                    },
                    onLoginInstead = { password = ""; passwordConfirmation = ""; authError = null; screenName = AppScreen.Login.name },
                    onBack = goBack,
                )
                AppScreen.Login -> {
                    val normalized = runCatching { AccountCredentials.normalizeUsername(username) }.getOrNull()
                    val savedProfile = remember(normalized, screenName, roomState.error) {
                        normalized?.let {
                            com.friendholdem.lan.network.SecureAccountStore(context.applicationContext)
                                .profile(PRIMARY_PUBLIC_SERVER_URL.lowercase(), it)
                        }
                    }
                    LoginScreen(
                        username = username,
                        password = password,
                        error = authError,
                        onUsernameChange = { username = it; authError = null },
                        onPasswordChange = { password = it; authError = null },
                        onLogin = {
                            val validUsername = runCatching { AccountCredentials.normalizeUsername(username); true }.getOrDefault(false)
                            if (validUsername && AccountCredentials.isValidPassword(password)) {
                                nickname = username
                                authIntentName = AuthIntent.PASSWORD_LOGIN.name
                                credentialsReady = true
                                authError = null
                                screenName = if (initialServer.isNotBlank()) AppScreen.Join.name else AppScreen.Lobby.name
                            }
                        },
                        onUseSaved = savedProfile?.let {
                            {
                                nickname = username
                                password = ""
                                authIntentName = AuthIntent.TOKEN_LOGIN.name
                                credentialsReady = true
                                authError = null
                                screenName = if (initialServer.isNotBlank()) AppScreen.Join.name else AppScreen.Lobby.name
                            }
                        },
                        onRegisterInstead = { password = ""; authError = null; screenName = AppScreen.Register.name },
                        onForgetSaved = {
                            normalized?.let {
                                com.friendholdem.lan.network.SecureAccountStore(context.applicationContext)
                                    .clear(PRIMARY_PUBLIC_SERVER_URL.lowercase(), it)
                            }
                            authError = null
                        },
                        onBack = goBack,
                    )
                }
                AppScreen.Lobby -> LobbyScreen(
                    nickname = nickname,
                    onCreate = { screenName = AppScreen.Create.name },
                    onJoin = { screenName = AppScreen.Join.name },
                    onHistory = { screenName = AppScreen.History.name },
                    onSwitchAccount = {
                        RoomRuntime.close(); password = ""; passwordConfirmation = ""
                        credentialsReady = false; authError = null; screenName = AppScreen.Login.name
                    },
                    onLogout = {
                        RoomRuntime.close()
                        com.friendholdem.lan.network.SecureAccountStore(context.applicationContext).clearAll()
                        password = ""; passwordConfirmation = ""; credentialsReady = false
                        authError = null; screenName = AppScreen.Welcome.name
                    },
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
                    onCreate = { name, hostingMode, config ->
                        val created = when (hostingMode) {
                            HostingMode.LAN -> runCatching {
                                RoomRuntime.host(context, name, username, nickname, password, authIntent, config)
                                runCatching { ContextCompat.startForegroundService(context, Intent(context, HostGameService::class.java)) }
                                true
                            }.getOrDefault(false)
                            HostingMode.PUBLIC -> RoomRuntime.createPublicRoom(
                                context,
                                PRIMARY_PUBLIC_SERVER_URL,
                                username,
                                nickname,
                                password,
                                authIntent,
                                InstallationIdentity.id(context),
                                name,
                                config,
                            )
                        }
                        if (created) {
                            roomName = name
                            password = ""
                            passwordConfirmation = ""
                            authIntentName = AuthIntent.TOKEN_LOGIN.name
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
                            context,
                            PRIMARY_PUBLIC_SERVER_URL,
                            code,
                            username,
                            nickname,
                            password,
                            authIntent,
                            InstallationIdentity.id(context),
                        )
                        if (joined) {
                            roomName = code
                            password = ""
                            authIntentName = AuthIntent.TOKEN_LOGIN.name
                            screenName = AppScreen.Waiting.name
                        }
                        joined
                    },
                    onJoin = { address, expectedRoomId, admissionToken ->
                        val joined = runCatching {
                            RoomRuntime.join(
                                context,
                                address,
                                username,
                                nickname,
                                password,
                                authIntent,
                                InstallationIdentity.id(context),
                                expectedRoomId = expectedRoomId,
                                admissionToken = admissionToken,
                            )
                        }.isSuccess
                        if (joined) {
                            roomName = address
                            password = ""
                            authIntentName = AuthIntent.TOKEN_LOGIN.name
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
