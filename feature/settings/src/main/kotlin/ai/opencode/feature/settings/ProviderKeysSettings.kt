package ai.opencode.feature.settings

import ai.opencode.core.R as CoreR
import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.diagnostics.HidesFromScreenshots
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.store.cancellable
import ai.opencode.core.store.observe
import ai.opencode.core.store.scope
import ai.opencode.core.ui.OpenCodeAlertDialog
import ai.opencode.core.ui.OpenCodeContentUnavailable
import ai.opencode.core.ui.OpenCodeErrorText
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeSearchField
import ai.opencode.core.ui.OpenCodeTextField
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.ProviderIcon
import ai.opencode.core.ui.SFSymbol
import ai.opencode.core.ui.openCodeTapTarget
import ai.opencode.feature.voice.R as VoiceR
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.OpenCodeKeyProvider
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/** Settings › API Key: the model providers' API keys. The server keeps them; the phone never stores one. */
class ProviderKeysFeature : Reducer<ProviderKeysFeature.State, ProviderKeysFeature.Action> {
    /** What the dialog over the list is for. */
    sealed interface Prompt {
        data class Add(val provider: OpenCodeKeyProvider) : Prompt
        data class Remove(val credentialID: String, val label: String) : Prompt
    }

    data class State(
        val server: OpenCodeServer,
        val providers: List<OpenCodeKeyProvider> = emptyList(),
        val isLoading: Boolean = false,
        val loadError: String? = null,
        val prompt: Prompt? = null,
        val isSaving: Boolean = false,
        val saveError: String? = null,
    ) {
        val connected: List<OpenCodeKeyProvider> get() = providers.filter { it.connections.isNotEmpty() }

        /** The best-known providers first, then the server's own order. */
        fun matching(query: String): List<OpenCodeKeyProvider> {
            val text = query.trim()
            return providers
                .filter { it.name.contains(text, ignoreCase = true) || it.id.contains(text, ignoreCase = true) }
                .sortedBy { provider -> popular.indexOf(provider.id).let { if (it < 0) popular.size else it } }
        }
    }

    sealed interface Action {
        data object Task : Action
        data class Loaded(val result: Result<List<OpenCodeKeyProvider>>) : Action
        data class ProviderTapped(val provider: OpenCodeKeyProvider) : Action
        data class ConnectionTapped(val credentialID: String, val label: String) : Action
        data object PromptDismissed : Action
        data class SaveTapped(val key: String) : Action
        data object RemoveConfirmed : Action
        data class ChangeFinished(val error: String?) : Action
    }

    private val openCodeClient by Dependency(OpenCodeClient)
    private val haptics by Dependency(HapticsClient)

    private object LoadID
    private object ChangeID

    companion object {
        private val popular = listOf("opencode", "anthropic", "openai", "google", "openrouter", "groq", "deepseek", "xai", "mistral")
    }

    override fun reduce(state: State, action: Action): Reduced<State, Action> = when (action) {
        Action.Task -> load(state)
        is Action.Loaded -> action.result.fold(
            onSuccess = { Reduced(state.copy(isLoading = false, loadError = null, providers = it)) },
            onFailure = { Reduced(state.copy(isLoading = false, loadError = it.message)) },
        )
        is Action.ProviderTapped -> Reduced(state.copy(prompt = Prompt.Add(action.provider), saveError = null))
        is Action.ConnectionTapped -> Reduced(state.copy(prompt = Prompt.Remove(action.credentialID, action.label), saveError = null))
        Action.PromptDismissed -> Reduced(if (state.isSaving) state else state.copy(prompt = null, saveError = null))
        is Action.SaveTapped -> {
            val provider = (state.prompt as? Prompt.Add)?.provider
            val key = action.key.trim()
            if (provider == null || key.isEmpty()) {
                Reduced(state)
            } else {
                change(state) { openCodeClient.connectProviderKey(state.server, provider.id, key) }
            }
        }
        Action.RemoveConfirmed -> {
            val prompt = state.prompt as? Prompt.Remove
            if (prompt == null) Reduced(state) else change(state) { openCodeClient.removeCredential(state.server, prompt.credentialID) }
        }
        is Action.ChangeFinished ->
            if (action.error != null) {
                haptics.play(Haptic.error)
                Reduced(state.copy(isSaving = false, saveError = action.error))
            } else {
                haptics.play(Haptic.success)
                load(state.copy(isSaving = false, prompt = null))
            }
    }

    private fun change(state: State, request: suspend () -> Unit): Reduced<State, Action> {
        if (state.isSaving) return Reduced(state)
        return Reduced(
            state.copy(isSaving = true, saveError = null),
            Effect.run<Action> { send ->
                val error = try {
                    request()
                    null
                } catch (error: OpenCodeClientError) {
                    error.message
                }
                send(Action.ChangeFinished(error))
            }.cancellable(ChangeID),
        )
    }

    private fun load(state: State): Reduced<State, Action> {
        val server = state.server
        val client = openCodeClient
        return Reduced(
            state.copy(isLoading = true, loadError = null),
            Effect.run<Action> { send ->
                val result = try {
                    Result.success(client.keyProviders(server))
                } catch (error: OpenCodeClientError) {
                    Result.failure(error)
                }
                send(Action.Loaded(result))
            }.cancellable(LoadID, cancelInFlight = true),
        )
    }
}

private val placeholderServer = OpenCodeServer(url = "", username = "", password = "")

/** Settings › API Key. */
@Composable
fun ProviderKeysSettingsView(store: SettingsStore) {
    val keys = remember(store) {
        store.scope<SettingsFeature.State, SettingsFeature.Action, ProviderKeysFeature.State, ProviderKeysFeature.Action>(
            state = { it.providerKeys ?: ProviderKeysFeature.State(it.server ?: placeholderServer) },
            action = { SettingsFeature.Action.ProviderKeys(it) },
        )
    }
    val state by keys.observe { it }
    var filter by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(keys) { keys.send(ProviderKeysFeature.Action.Task) }
    val connectedHeader = stringResource(R.string.settings_connection_status_connected)
    val providersHeader = stringResource(R.string.settings_models_providers_header)

    Box(Modifier.fillMaxSize()) {
        SettingsPageScaffold(title = stringResource(R.string.settings_voice_api_key_title), store = store) {
            if (state.providers.isNotEmpty()) {
                item(key = "search") {
                    OpenCodeSearchField(
                        value = filter,
                        onValueChange = { filter = it },
                        placeholder = stringResource(CoreR.string.common_search),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
            if (filter.isEmpty() && state.connected.isNotEmpty()) {
                settingsSection(key = "connected", header = connectedHeader) {
                    state.connected.flatMap { provider -> provider.connections.map { provider to it } }.forEachIndexed { index, (provider, connection) ->
                        if (index > 0) SettingsDivider()
                        val credentialID = connection.credentialID
                        SettingsRowFrame(
                            Modifier.testTag("provider-keys-connected-${provider.id}"),
                            onClick = credentialID?.let { id ->
                                { keys.send(ProviderKeysFeature.Action.ConnectionTapped(id, connection.label.ifEmpty { provider.name })) }
                            },
                        ) {
                            ProviderIcon(provider.id, Modifier.size(20.dp), tint = OpenCodeTheme.colors.secondaryText)
                            SettingsRowText(provider.name, connection.label.takeIf { it.isNotEmpty() && it != provider.name }, Modifier.weight(1f))
                            if (credentialID != null) {
                                Text(stringResource(CoreR.string.common_remove), style = SettingsText.summary, color = OpenCodeTheme.colors.destructive)
                            }
                        }
                    }
                }
            }
            val matching = state.matching(filter)
            if (matching.isNotEmpty()) {
                settingsSection(key = "providers", header = providersHeader) {
                    matching.forEachIndexed { index, provider ->
                        if (index > 0) SettingsDivider()
                        SettingsRowFrame(
                            Modifier.testTag("provider-keys-${provider.id}"),
                            onClick = { keys.send(ProviderKeysFeature.Action.ProviderTapped(provider)) },
                        ) {
                            ProviderIcon(provider.id, Modifier.size(20.dp), tint = OpenCodeTheme.colors.secondaryText)
                            Text(provider.name, style = SettingsText.title, color = OpenCodeTheme.colors.text, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        if (state.providers.isEmpty()) {
            if (state.isLoading) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else if (state.loadError != null) {
                OpenCodeContentUnavailable(
                    symbol = SFSymbol.ExclamationmarkTriangle,
                    title = stringResource(R.string.settings_models_load_failed_title),
                    modifier = Modifier.align(Alignment.Center),
                    description = state.loadError,
                    action = stringResource(CoreR.string.common_try_again),
                    onAction = { keys.send(ProviderKeysFeature.Action.Task) },
                )
            }
        }
    }
    when (val prompt = state.prompt) {
        is ProviderKeysFeature.Prompt.Add -> AddKeyDialog(prompt.provider, state, keys::send)
        is ProviderKeysFeature.Prompt.Remove -> RemoveKeyDialog(prompt.label, state, keys::send)
        null -> Unit
    }
}

@Composable
private fun AddKeyDialog(provider: OpenCodeKeyProvider, state: ProviderKeysFeature.State, send: (ProviderKeysFeature.Action) -> Unit) {
    var key by remember(provider.id) { mutableStateOf("") }
    var reveals by remember(provider.id) { mutableStateOf(false) }
    val revealDescription = stringResource(if (reveals) R.string.settings_voice_key_hide_description else R.string.settings_voice_key_show_description)
    HidesFromScreenshots()
    OpenCodeAlertDialog(
        onDismissRequest = { send(ProviderKeysFeature.Action.PromptDismissed) },
        title = { Text(provider.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OpenCodeTextField(
                    value = key,
                    onValueChange = { key = it },
                    placeholder = stringResource(VoiceR.string.voice_provider_key_placeholder, provider.name),
                    singleLine = true,
                    visualTransformation = if (reveals) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    trailingIcon = {
                        Box(
                            Modifier
                                .clickable(role = Role.Button) { reveals = !reveals }
                                .openCodeTapTarget()
                                .semantics { contentDescription = revealDescription },
                            contentAlignment = Alignment.Center,
                        ) {
                            OpenCodeIcon(if (reveals) SFSymbol.EyeSlash else SFSymbol.Eye, contentDescription = null, tint = OpenCodeTheme.colors.secondaryText)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("provider-keys-field"),
                )
                state.saveError?.let { OpenCodeErrorText(it) }
            }
        },
        confirmButton = {
            TextButton(onClick = { send(ProviderKeysFeature.Action.SaveTapped(key)) }, enabled = key.isNotBlank() && !state.isSaving) {
                Text(stringResource(CoreR.string.common_save))
            }
        },
        dismissButton = { CancelButton(state, send) },
    )
}

@Composable
private fun RemoveKeyDialog(label: String, state: ProviderKeysFeature.State, send: (ProviderKeysFeature.Action) -> Unit) {
    OpenCodeAlertDialog(
        onDismissRequest = { send(ProviderKeysFeature.Action.PromptDismissed) },
        title = { Text(stringResource(R.string.settings_servers_remove_title, label)) },
        text = state.saveError?.let { error -> { OpenCodeErrorText(error) } },
        confirmButton = {
            TextButton(onClick = { send(ProviderKeysFeature.Action.RemoveConfirmed) }, enabled = !state.isSaving) {
                Text(stringResource(CoreR.string.common_remove), color = OpenCodeTheme.colors.destructive)
            }
        },
        dismissButton = { CancelButton(state, send) },
    )
}

@Composable
private fun CancelButton(state: ProviderKeysFeature.State, send: (ProviderKeysFeature.Action) -> Unit) {
    TextButton(onClick = { send(ProviderKeysFeature.Action.PromptDismissed) }, enabled = !state.isSaving) {
        Text(stringResource(CoreR.string.common_cancel))
    }
}
