package ai.opencode.feature.settings

import ai.opencode.core.R as CoreR
import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.diagnostics.HidesFromScreenshots
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.sharing.shared
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.store.cancellable
import ai.opencode.core.ui.OpenCodeAlertDialog
import ai.opencode.core.ui.OpenCodeErrorText
import ai.opencode.core.ui.OpenCodeTextField
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.feature.voice.R as VoiceR
import ai.opencode.server.CodespacesClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.ServerSharedKeys
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/** Settings › Start Automatically: the GitHub token that starts and stops the server's Codespace. */
class CodespaceFeature : Reducer<CodespaceFeature.State, CodespaceFeature.Action> {
    data class State(
        /** The server the dialog is open for. */
        val server: OpenCodeServer? = null,
        val isSaving: Boolean = false,
        val error: String? = null,
    )

    sealed interface Action {
        data class Opened(val server: OpenCodeServer) : Action
        data object Dismissed : Action
        data class SaveTapped(val token: String) : Action
        data class Verified(val token: String, val error: String?) : Action
        data object RemoveTapped : Action
    }

    private val codespaces by Dependency(CodespacesClient)
    private val haptics by Dependency(HapticsClient)

    private object VerifyID

    override fun reduce(state: State, action: Action): Reduced<State, Action> = when (action) {
        is Action.Opened -> Reduced(state.copy(server = action.server, error = null))
        Action.Dismissed -> Reduced(state.copy(server = null, isSaving = false, error = null), Effect.cancel(VerifyID))
        is Action.SaveTapped -> {
            val server = state.server
            val token = action.token.trim()
            if (server == null || token.isEmpty() || state.isSaving) {
                Reduced(state)
            } else {
                val client = codespaces
                Reduced(
                    state.copy(isSaving = true, error = null),
                    Effect.run<Action> { send ->
                        val error = try {
                            client.verify(server, token)
                            null
                        } catch (error: OpenCodeClientError) {
                            error.message
                        }
                        send(Action.Verified(token, error))
                    }.cancellable(VerifyID, cancelInFlight = true),
                )
            }
        }
        is Action.Verified ->
            if (action.error != null) {
                haptics.play(Haptic.error)
                Reduced(state.copy(isSaving = false, error = action.error))
            } else {
                haptics.play(Haptic.success)
                shared(ServerSharedKeys.gitHubToken).set(action.token)
                Reduced(state.copy(server = null, isSaving = false))
            }
        Action.RemoveTapped -> {
            shared(ServerSharedKeys.gitHubToken).set(null)
            Reduced(state.copy(server = null, isSaving = false, error = null), Effect.cancel(VerifyID))
        }
    }
}

/** Off, or what the last attempt to start the Codespace found. */
@Composable
internal fun CodespaceRow(store: SettingsStore, server: OpenCodeServer, symbol: String?) {
    val token by remember { shared(ServerSharedKeys.gitHubToken).flow }.collectAsState()
    val status by remember { shared(ServerSharedKeys.codespaceStatus).flow }.collectAsState()
    SettingsRow(
        stringResource(R.string.settings_codespace_title),
        symbol,
        SettingsTint.Green,
        value = status.takeIf { token != null },
        showsChevron = false,
        badge = stringResource(if (token != null) R.string.settings_value_on else R.string.settings_value_off),
    ) { store.send(SettingsFeature.Action.Codespace(CodespaceFeature.Action.Opened(server))) }
}

@Composable
internal fun CodespaceDialog(state: CodespaceFeature.State, send: (CodespaceFeature.Action) -> Unit) {
    if (state.server == null) return
    val savedToken by remember { shared(ServerSharedKeys.gitHubToken).flow }.collectAsState()
    val isOn = savedToken != null
    var token by remember { mutableStateOf("") }
    HidesFromScreenshots()
    OpenCodeAlertDialog(
        onDismissRequest = { send(CodespaceFeature.Action.Dismissed) },
        title = { Text(stringResource(R.string.settings_codespace_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.settings_codespace_message))
                OpenCodeTextField(
                    value = token,
                    onValueChange = { token = it },
                    placeholder = stringResource(VoiceR.string.voice_provider_key_placeholder, "GitHub"),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().testTag("codespace-token-field"),
                )
                state.error?.let { OpenCodeErrorText(it) }
            }
        },
        confirmButton = {
            TextButton(onClick = { send(CodespaceFeature.Action.SaveTapped(token)) }, enabled = token.isNotBlank() && !state.isSaving) {
                Text(stringResource(CoreR.string.common_save))
            }
        },
        dismissButton = {
            Row {
                if (isOn) {
                    TextButton(onClick = { send(CodespaceFeature.Action.RemoveTapped) }) {
                        Text(stringResource(CoreR.string.common_remove), color = OpenCodeTheme.colors.destructive)
                    }
                }
                TextButton(onClick = { send(CodespaceFeature.Action.Dismissed) }) {
                    Text(stringResource(CoreR.string.common_cancel))
                }
            }
        },
    )
}
