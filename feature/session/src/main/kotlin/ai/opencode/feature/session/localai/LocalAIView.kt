package ai.opencode.feature.session.localai

import ai.opencode.core.R as CoreR
import ai.opencode.core.store.StoreOf
import ai.opencode.core.store.observe
import ai.opencode.core.store.rememberScope
import ai.opencode.core.ui.OpenCodeFonts
import ai.opencode.core.ui.openCodeHairline
import ai.opencode.feature.session.FolderBrowserFeature
import ai.opencode.feature.session.ProjectPickerSheet
import ai.opencode.feature.system.localai.LocalReplyEvent
import androidx.compose.foundation.layout.heightIn
import ai.opencode.core.ui.OpenCodeAlertDialog
import ai.opencode.core.ui.OpenCodeContentUnavailable
import ai.opencode.core.ui.OpenCodeErrorText
import ai.opencode.core.ui.OpenCodeIcon
import ai.opencode.core.ui.OpenCodeIconButton
import ai.opencode.core.ui.OpenCodeIconButtonStyle
import ai.opencode.core.ui.OpenCodePrimaryButton
import ai.opencode.core.ui.OpenCodeSecondaryButton
import ai.opencode.core.ui.OpenCodeShape
import ai.opencode.core.ui.OpenCodeSurfaces
import ai.opencode.core.ui.OpenCodeTextField
import ai.opencode.core.ui.OpenCodeTextStyles
import ai.opencode.core.ui.OpenCodeTheme
import ai.opencode.core.ui.OpenCodeTopBar
import ai.opencode.core.ui.OpenCodeTopBarBackButton
import ai.opencode.core.ui.SFSymbol
import ai.opencode.core.ui.openCodeTapTarget
import ai.opencode.feature.session.R
import ai.opencode.feature.session.localai.LocalAIFeature.Action
import ai.opencode.feature.session.localai.LocalAIFeature.Reply
import ai.opencode.feature.system.localai.LocalMessage
import ai.opencode.feature.system.localai.LocalModel
import ai.opencode.feature.system.localai.LocalModelsClient.Status
import ai.opencode.feature.transcript.StandaloneMarkdown
import ai.opencode.feature.media.TranscriptMetrics
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** The Offline AI screen: the conversation, or the models to download and pick from. */
@Composable
fun LocalAIView(store: StoreOf<LocalAIFeature.State, Action>, onClose: () -> Unit) {
    LaunchedEffect(store) { store.send(Action.Task) }
    val state by store.observe { it }
    val messages by state.messages.flow.collectAsState()
    val pickedID by state.modelID.flow.collectAsState()
    // Observed so a change redraws; the state reads the project through its server.
    val savedProject by state.savedProject.flow.collectAsState()
    val server by state.server.flow.collectAsState()
    val project = savedProject?.takeIf { it.serverID == server?.persistenceID }
    LocalAIContent(state, messages, pickedID, project, hasServer = server != null, store::send, onClose)
    state.projectPicker?.let { LocalProjectPicker(store, it, project) }
}

@Composable
private fun LocalProjectPicker(store: StoreOf<LocalAIFeature.State, Action>, picker: LocalAIFeature.ProjectPicker, project: LocalProject?) {
    val browser = store.rememberScope<LocalAIFeature.State, Action, FolderBrowserFeature.State, FolderBrowserFeature.Action>(
        // The last state while the sheet slides away.
        state = { it.projectPicker?.browser ?: picker.browser },
        action = Action::FolderBrowser,
    )
    ProjectPickerSheet(
        projects = picker.projects.filter { it.name.contains(picker.filter.trim(), ignoreCase = true) },
        draftProject = picker.projects.firstOrNull { it.directory == project?.directory },
        projectFilter = picker.filter,
        onProjectFilterChange = { store.send(Action.ProjectFilterChanged(it)) },
        onProjectPicked = { store.send(Action.ProjectPicked(it)) },
        onCancel = { store.send(Action.ProjectPickerClosed) },
        folderBrowser = browser,
    )
}

@Composable
internal fun LocalAIContent(
    state: LocalAIFeature.State,
    messages: List<LocalMessage>,
    pickedID: String?,
    project: LocalProject?,
    hasServer: Boolean,
    send: (Action) -> Unit,
    onClose: () -> Unit,
) {
    val back = { if (state.showsModels && state.model != null) send(Action.ModelsClosed) else onClose() }
    BackHandler(onBack = back)
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { send(Action.FilePicked(it.toString())) }
    }
    val model = state.model
    Column(Modifier.fillMaxSize().background(OpenCodeTheme.colors.canvas)) {
        OpenCodeTopBar(
            title = {
                Column {
                    Text(stringResource(R.string.session_local_ai_title), style = OpenCodeTextStyles.headline)
                    if (model != null) {
                        Text(
                            model.displayName,
                            style = OpenCodeTextStyles.footnote,
                            color = OpenCodeTheme.colors.secondaryText,
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis,
                        )
                    }
                }
            },
            navigation = { OpenCodeTopBarBackButton(back) },
            actions = {
                if (!state.isPickingModel && model != null) {
                    OpenCodeIconButton(
                        SFSymbol.SquareAndPencil,
                        stringResource(R.string.session_local_ai_new_chat),
                        onClick = { send(Action.NewChatTapped) },
                        style = OpenCodeIconButtonStyle.Standard,
                        enabled = messages.isNotEmpty(),
                    )
                    OpenCodeIconButton(
                        SFSymbol.Cpu,
                        stringResource(R.string.session_local_ai_models),
                        onClick = { send(Action.ModelsTapped) },
                        style = OpenCodeIconButtonStyle.Standard,
                    )
                }
            },
        )
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            when {
                !state.isAvailable -> OpenCodeContentUnavailable(
                    SFSymbol.Cpu,
                    stringResource(R.string.session_local_ai_unavailable),
                    Modifier.fillMaxSize(),
                )
                state.isPickingModel -> LocalModelList(state, pickedID, onPickFile = { filePicker.launch(arrayOf("*/*")) }, send)
                model != null -> LocalConversation(state, messages, project, hasServer, send)
            }
        }
    }
    state.modelToRemove?.let { removing ->
        OpenCodeAlertDialog(
            onDismissRequest = { send(Action.RemoveCancelled) },
            title = { Text(stringResource(R.string.session_local_ai_delete_title, removing.displayName)) },
            confirmButton = {
                TextButton(onClick = { send(Action.RemoveConfirmed) }) {
                    Text(stringResource(CoreR.string.common_delete), color = OpenCodeTheme.colors.destructive)
                }
            },
            dismissButton = { TextButton(onClick = { send(Action.RemoveCancelled) }) { Text(stringResource(CoreR.string.common_cancel)) } },
        )
    }
}

@Composable
private fun LocalModelList(state: LocalAIFeature.State, pickedID: String?, onPickFile: () -> Unit, send: (Action) -> Unit) {
    val current = state.installed.firstOrNull { it.id == pickedID } ?: state.model
    Column(
        Modifier.widthIn(max = TranscriptMetrics.readableColumnWidth).fillMaxWidth()
            .verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.session_local_ai_intro),
            style = OpenCodeTextStyles.subheadline,
            color = OpenCodeTheme.colors.secondaryText,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        state.error?.let { OpenCodeErrorText(it) }
        OpenCodeSecondaryButton(
            stringResource(R.string.session_local_ai_add_file),
            onClick = onPickFile,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.isAddingFile,
        )
        for ((model, status) in state.statuses.orEmpty().toList().sortedByDescending { it.first.isPicked }) {
            LocalModelCard(
                model = model,
                status = status,
                isCurrent = model == current,
                isRecommended = model == state.recommended,
                isTooLarge = model in state.tooLarge,
                send = send,
            )
        }
    }
}

@Composable
private fun LocalModelCard(
    model: LocalModel,
    status: Status,
    isCurrent: Boolean,
    isRecommended: Boolean,
    isTooLarge: Boolean,
    send: (Action) -> Unit,
) {
    val context = LocalContext.current
    val colors = OpenCodeTheme.colors
    Column(
        Modifier.fillMaxWidth().background(colors.groupedCard, OpenCodeShape.card).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(model.displayName, style = OpenCodeTextStyles.headline, color = colors.text)
        val summary = when (val source = model.source) {
            is LocalModel.Source.Download -> stringResource(source.summary)
            is LocalModel.Source.PickedFile ->
                stringResource(R.string.session_local_ai_file_summary, Formatter.formatShortFileSize(context, model.byteCount))
        }
        Text(summary, style = OpenCodeTextStyles.subheadline, color = colors.secondaryText)
        if (isTooLarge) {
            Text(stringResource(R.string.session_local_ai_too_large), style = OpenCodeTextStyles.footnote, color = colors.warning)
        }
        if (isRecommended) {
            Text(
                stringResource(R.string.session_local_ai_recommended),
                style = OpenCodeTextStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = colors.accent,
            )
        }
        when (status) {
            Status.Absent, Status.Failed -> {
                if (status == Status.Failed) OpenCodeErrorText(stringResource(R.string.session_local_ai_download_failed))
                OpenCodePrimaryButton(
                    stringResource(R.string.session_local_ai_download, Formatter.formatShortFileSize(context, model.byteCount)),
                    onClick = { send(Action.DownloadTapped(model)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            is Status.Downloading -> {
                LinearProgressIndicator(progress = { status.fraction }, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (status.isWaiting) stringResource(R.string.session_local_ai_waiting)
                        else stringResource(R.string.session_local_ai_downloading, percent(status.fraction)),
                        style = OpenCodeTextStyles.footnote,
                        color = colors.secondaryText,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { send(Action.RemoveTapped(model)) }) { Text(stringResource(CoreR.string.common_cancel)) }
                }
            }
            Status.Missing -> {
                OpenCodeErrorText(stringResource(R.string.session_local_ai_file_missing))
                OpenCodeSecondaryButton(
                    stringResource(CoreR.string.common_remove),
                    onClick = { send(Action.RemoveTapped(model)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Status.Installed -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OpenCodePrimaryButton(
                    stringResource(if (isCurrent) R.string.session_local_ai_chat else R.string.session_local_ai_use),
                    onClick = { send(Action.ModelTapped(model)) },
                    modifier = Modifier.weight(1f),
                )
                OpenCodeSecondaryButton(stringResource(if (model.isPicked) CoreR.string.common_remove else CoreR.string.common_delete), onClick = { send(Action.RemoveTapped(model)) })
            }
        }
    }
}

@Composable
private fun LocalConversation(
    state: LocalAIFeature.State,
    messages: List<LocalMessage>,
    project: LocalProject?,
    hasServer: Boolean,
    send: (Action) -> Unit,
) {
    KeepScreenOn(state.reply != null || state.isServerWorking)
    Column(
        Modifier.widthIn(max = TranscriptMetrics.readableColumnWidth).fillMaxSize().navigationBarsPadding().imePadding(),
    ) {
        if (messages.isEmpty() && state.reply == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                OpenCodeContentUnavailable(
                    SFSymbol.Cpu,
                    project?.name ?: stringResource(R.string.session_local_ai_empty_title),
                    Modifier.verticalScroll(rememberScrollState()),
                    description = stringResource(if (project != null) R.string.session_local_ai_project_description else R.string.session_local_ai_empty_description),
                )
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                reverseLayout = true,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Bottom),
            ) {
                item(key = "status") { LocalReplyStatus(state, canRetry = messages.lastOrNull()?.isFromUser == true, send) }
                state.reply?.takeIf { it.text.isNotEmpty() }?.let { reply ->
                    item(key = reply.id) { StandaloneMarkdown(reply.id, reply.text, isStreaming = true) }
                }
                items(messages.asReversed(), key = { it.id }) { message ->
                    when {
                        message.isResult -> LocalStepResults(message.text)
                        message.isFromUser -> LocalUserMessage(message.text)
                        else -> StandaloneMarkdown(message.id, message.text)
                    }
                }
            }
        }
        if (state.pendingSteps.isNotEmpty()) LocalStepsRequest(state.pendingSteps, send)
        if (hasServer) LocalProjectRow(project, isEnabled = !state.isBusy, send)
        LocalComposer(state, send)
    }
}

@Composable
private fun LocalUserMessage(text: String) {
    Box(Modifier.fillMaxWidth().padding(start = 40.dp), contentAlignment = Alignment.CenterEnd) {
        SelectionContainer {
            Text(
                text,
                style = OpenCodeTextStyles.body,
                color = OpenCodeTheme.colors.text,
                modifier = Modifier.background(OpenCodeTheme.colors.userBubble, OpenCodeShape.card).padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

/** What the server answered, as the model reads it. */
@Composable
private fun LocalStepResults(text: String) {
    SelectionContainer {
        Text(
            text.substringAfter('\n'),
            style = OpenCodeTextStyles.caption1.copy(fontFamily = OpenCodeFonts.monospace),
            color = OpenCodeTheme.colors.secondaryText,
            modifier = Modifier.fillMaxWidth().background(OpenCodeSurfaces.neutralFill, OpenCodeShape.card).padding(12.dp),
        )
    }
}

/** The steps the model wants to take on the server. The files' contents are in its message above. */
@Composable
private fun LocalStepsRequest(steps: List<LocalStep>, send: (Action) -> Unit) {
    val colors = OpenCodeTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).background(colors.groupedCard, OpenCodeShape.card)
            .openCodeHairline(OpenCodeShape.card).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.session_local_ai_steps_title), style = OpenCodeTextStyles.headline, color = colors.text)
        Column(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (step in steps) {
                Text(
                    when (step) {
                        is LocalStep.WriteFile -> stringResource(R.string.session_local_ai_step_write, step.path)
                        is LocalStep.Run -> "$ ${step.command}"
                    },
                    style = OpenCodeTextStyles.footnote.copy(fontFamily = OpenCodeFonts.monospace),
                    color = colors.text,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OpenCodePrimaryButton(stringResource(R.string.session_local_ai_allow), onClick = { send(Action.StepsAllowed) }, modifier = Modifier.weight(1f))
            OpenCodeSecondaryButton(stringResource(R.string.session_local_ai_always_allow), onClick = { send(Action.StepsAlwaysAllowed) })
        }
        TextButton(onClick = { send(Action.StepsDenied) }) { Text(stringResource(R.string.session_local_ai_deny)) }
    }
}

/** The server folder the model works in, or the way to pick one. */
@Composable
private fun LocalProjectRow(project: LocalProject?, isEnabled: Boolean, send: (Action) -> Unit) {
    val color = if (project != null) OpenCodeTheme.colors.text else OpenCodeTheme.colors.secondaryText
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f, fill = false).clickable(enabled = isEnabled, role = Role.Button) { send(Action.ProjectTapped) }.openCodeTapTarget(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OpenCodeIcon(if (project != null) SFSymbol.FolderFill else SFSymbol.Folder, contentDescription = null, size = 16.dp, tint = color)
            Text(
                project?.name ?: stringResource(R.string.session_local_ai_choose_project),
                style = OpenCodeTextStyles.subheadline,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
            )
        }
        if (project != null) {
            OpenCodeIconButton(
                SFSymbol.Xmark,
                stringResource(R.string.session_local_ai_clear_project),
                onClick = { send(Action.ProjectCleared) },
                style = OpenCodeIconButtonStyle.Standard,
                enabled = isEnabled,
            )
        }
    }
}

/** What the model is doing, why it stopped, or how fast it was. */
@Composable
private fun LocalReplyStatus(state: LocalAIFeature.State, canRetry: Boolean, send: (Action) -> Unit) {
    val speed = state.tokensPerSecond
    val text = when (val phase = state.reply?.phase) {
        Reply.Phase.Loading -> stringResource(R.string.session_local_ai_loading)
        is Reply.Phase.Reading -> stringResource(R.string.session_local_ai_reading, percent(phase.fraction))
        Reply.Phase.Writing -> stringResource(R.string.session_local_ai_writing)
        null -> when {
            state.isServerWorking -> stringResource(R.string.session_local_ai_server_working)
            state.replyEnd == LocalReplyEvent.End.Repeating -> stringResource(R.string.session_local_ai_repeating)
            state.replyEnd == LocalReplyEvent.End.LengthLimit -> stringResource(R.string.session_local_ai_limit)
            speed != null -> stringResource(R.string.session_local_ai_speed, speed)
            else -> null
        }
    }
    Column {
        state.error?.let { OpenCodeErrorText(it) }
        if (text != null) Text(text, style = OpenCodeTextStyles.footnote, color = OpenCodeTheme.colors.secondaryText)
        if (!state.isBusy && canRetry) {
            Row(
                Modifier.clickable(role = Role.Button) { send(Action.RetryTapped) }.openCodeTapTarget(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OpenCodeIcon(SFSymbol.ArrowClockwise, contentDescription = null, size = 16.dp)
                Text(stringResource(CoreR.string.common_try_again), style = OpenCodeTextStyles.subheadline)
            }
        }
    }
}

@Composable
private fun LocalComposer(state: LocalAIFeature.State, send: (Action) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        OpenCodeTextField(
            value = state.draft,
            onValueChange = { send(Action.DraftChanged(it)) },
            modifier = Modifier.weight(1f),
            placeholder = stringResource(R.string.session_local_ai_placeholder),
            maxLines = 6,
        )
        if (state.reply != null || state.isServerWorking) {
            OpenCodeIconButton(SFSymbol.StopFill, stringResource(R.string.session_local_ai_stop), onClick = { send(Action.StopTapped) })
        } else {
            OpenCodeIconButton(
                SFSymbol.ArrowUp,
                stringResource(CoreR.string.common_send),
                onClick = { send(Action.SendTapped) },
                tint = if (state.canSend) OpenCodeTheme.colors.sendButtonBackground else OpenCodeSurfaces.neutralFill,
                enabled = state.canSend,
            )
        }
    }
}

/** Android may freeze the app once the screen turns off, which would stop the reply. */
@Composable
private fun KeepScreenOn(isOn: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, isOn) {
        view.keepScreenOn = isOn
        onDispose { view.keepScreenOn = false }
    }
}

private fun percent(fraction: Float): Int = (fraction * 100).roundToInt()
