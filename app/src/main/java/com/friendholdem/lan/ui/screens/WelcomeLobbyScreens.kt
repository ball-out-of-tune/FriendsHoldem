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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.friendholdem.auth.AccountCredentials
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
fun WelcomeScreen(onRegister: () -> Unit, onLogin: () -> Unit) {
    CyberScaffold { insets ->
        CyberScrollContent(contentPadding = insets, modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(CyberSpacing.xxl))
            WelcomeBrand(Modifier.fillMaxWidth())
            Spacer(Modifier.height(CyberSpacing.xl))
            CyberCard(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.auth_choose_title), style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(CyberSpacing.xs))
                Text(stringResource(R.string.auth_authority_local), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(CyberSpacing.lg))
                CyberPrimaryButton(stringResource(R.string.login_account), onLogin)
                Spacer(Modifier.height(CyberSpacing.sm))
                androidx.compose.material3.OutlinedButton(onClick = onRegister, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.register_account))
                }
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
fun RegisterScreen(
    username: String,
    displayName: String,
    password: String,
    confirmation: String,
    error: String?,
    onUsernameChange: (String) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onConfirmationChange: (String) -> Unit,
    onRegister: () -> Unit,
    onLoginInstead: () -> Unit,
    onBack: () -> Unit,
) = AuthFormScreen(
    registering = true,
    username = username,
    displayName = displayName,
    password = password,
    confirmation = confirmation,
    error = error,
    onUsernameChange = onUsernameChange,
    onDisplayNameChange = onDisplayNameChange,
    onPasswordChange = onPasswordChange,
    onConfirmationChange = onConfirmationChange,
    onSubmit = onRegister,
    onAlternative = onLoginInstead,
    onBack = onBack,
)

@Composable
fun LoginScreen(
    username: String,
    password: String,
    error: String?,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onLogin: () -> Unit,
    onUseSaved: (() -> Unit)?,
    onRegisterInstead: () -> Unit,
    onForgetSaved: () -> Unit,
    onBack: () -> Unit,
) = AuthFormScreen(
    registering = false,
    username = username,
    displayName = "",
    password = password,
    confirmation = "",
    error = error,
    onUsernameChange = onUsernameChange,
    onDisplayNameChange = {},
    onPasswordChange = onPasswordChange,
    onConfirmationChange = {},
    onSubmit = onLogin,
    onAlternative = onRegisterInstead,
    onUseSaved = onUseSaved,
    onForgetSaved = onForgetSaved,
    onBack = onBack,
)

@Composable
private fun AuthFormScreen(
    registering: Boolean,
    username: String,
    displayName: String,
    password: String,
    confirmation: String,
    error: String?,
    onUsernameChange: (String) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onConfirmationChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onAlternative: () -> Unit,
    onBack: () -> Unit,
    onUseSaved: (() -> Unit)? = null,
    onForgetSaved: (() -> Unit)? = null,
) {
    val usernameValid = runCatching { AccountCredentials.normalizeUsername(username); true }.getOrDefault(false)
    val passwordValid = AccountCredentials.isValidPassword(password)
    val valid = usernameValid && passwordValid && (!registering || displayName.isNotBlank() && password == confirmation)
    CyberScaffold(
        title = stringResource(if (registering) R.string.register_account else R.string.login_account),
        onBack = onBack,
        backLabel = stringResource(R.string.back),
    ) { insets ->
        CyberScrollContent(contentPadding = insets) {
            CyberCard(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.auth_authority_local), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(CyberSpacing.md))
                OutlinedTextField(
                    value = username,
                    onValueChange = { onUsernameChange(it.take(24)) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.account_username)) },
                    singleLine = true,
                    isError = username.isNotEmpty() && !usernameValid,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                if (registering) {
                    Spacer(Modifier.height(CyberSpacing.md))
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { onDisplayNameChange(it.take(24)) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.display_name)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    )
                }
                Spacer(Modifier.height(CyberSpacing.md))
                OutlinedTextField(
                    value = password,
                    onValueChange = { onPasswordChange(it.take(128)) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.password)) },
                    supportingText = { Text(stringResource(R.string.password_any_length_hint)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = if (registering) ImeAction.Next else ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (valid) onSubmit() }),
                )
                if (registering) {
                    Spacer(Modifier.height(CyberSpacing.md))
                    OutlinedTextField(
                        value = confirmation,
                        onValueChange = { onConfirmationChange(it.take(128)) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.confirm_password)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        isError = confirmation.isNotEmpty() && password != confirmation,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (valid) onSubmit() }),
                    )
                }
                error?.let { code ->
                    val message = when (code) {
                        "ACCOUNT_EXISTS" -> stringResource(R.string.auth_error_account_exists)
                        "INVALID_CREDENTIALS" -> stringResource(R.string.auth_error_invalid_credentials)
                        "TOKEN_INVALID" -> stringResource(R.string.auth_error_token_invalid)
                        "INVALID_USERNAME" -> stringResource(R.string.auth_error_invalid_username)
                        "RATE_LIMITED" -> stringResource(R.string.auth_error_rate_limited)
                        else -> code
                    }
                    Text(message, Modifier.fillMaxWidth().padding(top = CyberSpacing.sm), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                }
                Spacer(Modifier.height(CyberSpacing.md))
                CyberPrimaryButton(
                    stringResource(if (registering) R.string.register_and_continue else R.string.login_and_continue),
                    onSubmit,
                    valid,
                )
                onUseSaved?.let { useSaved ->
                    Spacer(Modifier.height(CyberSpacing.xs))
                    androidx.compose.material3.OutlinedButton(onClick = useSaved, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.use_saved_login))
                    }
                }
                TextButton(onClick = onAlternative, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (registering) R.string.have_account_login else R.string.no_account_register))
                }
                onForgetSaved?.let { forget ->
                    TextButton(onClick = forget, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.forget_saved_login)) }
                }
            }
        }
    }
}

@Composable
fun LobbyScreen(
    nickname: String,
    onCreate: () -> Unit,
    onJoin: () -> Unit,
    onHistory: () -> Unit,
    onSwitchAccount: () -> Unit,
    onLogout: () -> Unit,
    onRecover: suspend () -> Boolean,
) {
    val expanded = isExpandedWindow()
    var recovering by remember { mutableStateOf(false) }
    var recoveryFailed by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    CyberScaffold { insets ->
        CyberScrollContent(contentPadding = insets) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.lobby), style = MaterialTheme.typography.headlineLarge)
                    Text(stringResource(R.string.greeting, nickname), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = onSwitchAccount) { Text(stringResource(R.string.switch_account)) }
                    TextButton(onClick = onLogout) { Text(stringResource(R.string.logout)) }
                }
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
