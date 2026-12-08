package com.friendholdem.lan.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.friendholdem.lan.R
import com.friendholdem.lan.ui.components.CyberCard
import com.friendholdem.lan.ui.components.CyberChoiceCard
import com.friendholdem.lan.ui.components.CyberPrimaryButton
import com.friendholdem.lan.ui.components.CyberScaffold
import com.friendholdem.lan.ui.components.CyberScrollContent
import com.friendholdem.lan.ui.components.CyberStatusBadge
import com.friendholdem.lan.ui.components.isExpandedWindow
import com.friendholdem.lan.ui.theme.CyberSpacing
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource

@Composable
fun WelcomeScreen(nickname: String, onNicknameChange: (String) -> Unit, onContinue: () -> Unit) {
    val expanded = isExpandedWindow()
    CyberScaffold { insets ->
        CyberScrollContent(
            contentPadding = insets,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (expanded) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = CyberSpacing.xxl),
                    horizontalArrangement = Arrangement.spacedBy(CyberSpacing.xxl),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WelcomeBrand(Modifier.weight(1f))
                    WelcomeForm(nickname, onNicknameChange, onContinue, Modifier.weight(1f))
                }
            } else {
                Spacer(Modifier.height(CyberSpacing.xxl))
                WelcomeBrand(Modifier.fillMaxWidth())
                Spacer(Modifier.height(CyberSpacing.xl))
                WelcomeForm(nickname, onNicknameChange, onContinue, Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(CyberSpacing.lg))
            Text(
                stringResource(R.string.local_only),
                Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun WelcomeBrand(modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("♠", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.secondary)
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.tagline),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun WelcomeForm(
    nickname: String,
    onNicknameChange: (String) -> Unit,
    onContinue: () -> Unit,
    modifier: Modifier,
) {
    CyberCard(modifier) {
        Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(CyberSpacing.xs))
        Text(stringResource(R.string.welcome_body), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(CyberSpacing.lg))
        OutlinedTextField(
            value = nickname,
            onValueChange = onNicknameChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.nickname)) },
            placeholder = { Text(stringResource(R.string.nickname_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (nickname.isNotBlank()) onContinue() }),
        )
        Spacer(Modifier.height(CyberSpacing.md))
        CyberPrimaryButton(stringResource(R.string.continue_label), onContinue, nickname.isNotBlank())
    }
}

@Composable
fun LobbyScreen(
    nickname: String,
    onCreate: () -> Unit,
    onJoin: () -> Unit,
    onHistory: () -> Unit,
    onRename: () -> Unit,
    onRecover: suspend () -> Boolean,
) {
    val expanded = isExpandedWindow()
    var recovering by rememberSaveable { mutableStateOf(false) }
    var recoveryFailed by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    CyberScaffold { insets ->
        CyberScrollContent(contentPadding = insets) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.lobby), style = MaterialTheme.typography.headlineLarge)
                    Text(stringResource(R.string.greeting, nickname), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = onRename) { Text(stringResource(R.string.edit_name)) }
            }
            Spacer(Modifier.height(CyberSpacing.xl))
            if (expanded) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(CyberSpacing.md)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CyberSpacing.md)) {
                        CyberChoiceCard("＋", stringResource(R.string.create_room), stringResource(R.string.create_room_desc), onCreate)
                        CyberChoiceCard("↗", stringResource(R.string.join_room), stringResource(R.string.join_room_desc), onJoin)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CyberSpacing.md)) {
                        CyberChoiceCard("↺", stringResource(R.string.hand_history), stringResource(R.string.hand_history_desc), onHistory)
                        CyberChoiceCard(
                            "⏻",
                            stringResource(R.string.recover_checkpoint),
                            stringResource(R.string.recover_checkpoint_desc),
                            onClick = {
                                if (!recovering) scope.launch {
                                    recovering = true
                                    recoveryFailed = !onRecover()
                                    recovering = false
                                }
                            },
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(CyberSpacing.md)) {
                    CyberChoiceCard("＋", stringResource(R.string.create_room), stringResource(R.string.create_room_desc), onCreate)
                    CyberChoiceCard("↗", stringResource(R.string.join_room), stringResource(R.string.join_room_desc), onJoin)
                    CyberChoiceCard("↺", stringResource(R.string.hand_history), stringResource(R.string.hand_history_desc), onHistory)
                    CyberChoiceCard(
                        "⏻",
                        if (recovering) stringResource(R.string.recovering_checkpoint) else stringResource(R.string.recover_checkpoint),
                        stringResource(R.string.recover_checkpoint_desc),
                        onClick = {
                            if (!recovering) scope.launch {
                                recovering = true
                                recoveryFailed = !onRecover()
                                recovering = false
                            }
                        },
                    )
                }
            }
            if (recoveryFailed) {
                Text(
                    stringResource(R.string.recover_checkpoint_failed),
                    Modifier.fillMaxWidth().padding(top = CyberSpacing.md),
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(CyberSpacing.lg))
            CyberStatusBadge(stringResource(R.string.local_network_ready))
        }
    }
}
