package ai.opencode.feature.session.localai

import ai.opencode.core.dependencies.Clock
import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.dependencies.UuidClient
import ai.opencode.core.haptics.Haptic
import ai.opencode.core.haptics.HapticsClient
import ai.opencode.core.sharing.FileDirectory
import ai.opencode.core.sharing.Shared
import ai.opencode.core.sharing.SharedKey
import ai.opencode.core.sharing.shared
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.store.cancellable
import ai.opencode.core.store.map
import ai.opencode.core.store.Send
import ai.opencode.feature.system.localai.LocalAIClient
import ai.opencode.feature.system.localai.LocalMessage
import ai.opencode.feature.system.localai.LocalModel
import ai.opencode.feature.system.localai.LocalModelsClient
import ai.opencode.feature.system.localai.LocalModelsClient.Status
import ai.opencode.feature.system.localai.LocalReplyEvent
import ai.opencode.feature.system.localai.PickedModel
import ai.opencode.feature.session.FolderBrowserFeature
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.ServerCommandClient
import ai.opencode.server.ServerSharedKeys
import ai.opencode.server.model.OpenCodeProject
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.seconds

private const val MAXIMUM_ROUNDS = 8
private val contextTimeout = 20.seconds

private object LocalAIKeys {
    val model = SharedKey.appStorage<String?>("local-ai-model", null)
    val picked = SharedKey.fileStorage<List<PickedModel>>(FileDirectory.Documents, "local-ai-models.json", emptyList())
    val project = SharedKey.fileStorage<LocalProject?>(FileDirectory.Documents, "local-ai-project.json", null)
    val messages = SharedKey.fileStorage<List<LocalMessage>>(FileDirectory.Documents, "local-ai-chat.json", emptyList())
}

/** A folder on a saved server that the model works in. */
@Serializable
data class LocalProject(val serverID: String, val directory: String, val name: String)

/**
 * Offline AI: one conversation with a model that runs on the phone. With a project, the model's
 * steps run in that folder on the server, once the person allows them.
 */
class LocalAIFeature : Reducer<LocalAIFeature.State, LocalAIFeature.Action> {
    data class State(
        val messages: Shared<List<LocalMessage>> = shared(LocalAIKeys.messages),
        val modelID: Shared<String?> = shared(LocalAIKeys.model),
        val picked: Shared<List<PickedModel>> = shared(LocalAIKeys.picked),
        val savedProject: Shared<LocalProject?> = shared(LocalAIKeys.project),
        val server: Shared<OpenCodeServer?> = shared(ServerSharedKeys.savedServer),
        val projectPicker: ProjectPicker? = null,
        val recommended: LocalModel = LocalModel.Small,
        val isAvailable: Boolean = true,
        /** Null until they're first read. */
        val statuses: Map<LocalModel, Status>? = null,
        /** Models that need more memory than the phone can spare. */
        val tooLarge: Set<LocalModel> = emptySet(),
        val isAddingFile: Boolean = false,
        val showsModels: Boolean = false,
        val modelToRemove: LocalModel? = null,
        val draft: String = "",
        val reply: Reply? = null,
        /** The last reply's speed. */
        val tokensPerSecond: Float? = null,
        val replyEnd: LocalReplyEvent.End = LocalReplyEvent.End.Complete,
        /** The server is reading the project's files or running steps. */
        val isServerWorking: Boolean = false,
        /** Steps waiting for the person's answer. */
        val pendingSteps: List<LocalStep> = emptyList(),
        /** Always Allow, until the chat or the project changes. */
        val allowsSteps: Boolean = false,
        /** Rounds of steps since the person's last message. */
        val rounds: Int = 0,
        val error: String? = null,
    ) {
        val installed: List<LocalModel> get() = statuses.orEmpty().filterValues { it == Status.Installed }.keys.toList()

        /** The picked model while it's installed, else any that is. */
        val model: LocalModel? get() = installed.firstOrNull { it.id == modelID.value } ?: installed.firstOrNull()

        val isPickingModel: Boolean get() = showsModels || (statuses != null && model == null)

        val canSend: Boolean get() = !isBusy && model != null && draft.isNotBlank()

        /** The project, while its server is the current one. */
        val project: LocalProject? get() = savedProject.value?.takeIf { it.serverID == server.value?.persistenceID }

        val isBusy: Boolean get() = reply != null || isServerWorking || pendingSteps.isNotEmpty()
    }

    /** The Project sheet. */
    data class ProjectPicker(val projects: List<OpenCodeProject>, val filter: String = "", val browser: FolderBrowserFeature.State)

    /** The reply being written. */
    data class Reply(val id: String, val text: String = "", val phase: Phase = Phase.Loading) {
        sealed interface Phase {
            data object Loading : Phase
            data class Reading(val fraction: Float) : Phase
            data object Writing : Phase
        }
    }

    sealed interface Action {
        data object Task : Action
        data class StatusesLoaded(val statuses: Map<LocalModel, Status>) : Action
        data object ModelsTapped : Action
        data object ModelsClosed : Action
        data class ModelTapped(val model: LocalModel) : Action
        data class DownloadTapped(val model: LocalModel) : Action
        /** A file from the system's picker. */
        data class FilePicked(val uri: String) : Action
        data class FileAdded(val file: PickedModel) : Action
        data class RemoveTapped(val model: LocalModel) : Action
        data object RemoveCancelled : Action
        data object RemoveConfirmed : Action
        data class DraftChanged(val text: String) : Action
        data object SendTapped : Action
        data object RetryTapped : Action
        data object StopTapped : Action
        data object NewChatTapped : Action
        data object ProjectTapped : Action
        data object ProjectCleared : Action
        data object ProjectPickerClosed : Action
        data class ProjectFilterChanged(val text: String) : Action
        data class ProjectPicked(val project: OpenCodeProject) : Action
        data class FolderBrowser(val action: FolderBrowserFeature.Action) : Action
        data class ProjectRead(val messageID: String, val context: String) : Action
        data object StepsAllowed : Action
        data object StepsAlwaysAllowed : Action
        data object StepsDenied : Action
        data class StepsRan(val results: String) : Action
        /** The server didn't answer; the steps can be allowed again. */
        data class StepsFailed(val steps: List<LocalStep>, val message: String?) : Action
        data class ReplyEvent(val event: LocalReplyEvent) : Action
        data class ReplyFailed(val message: String?) : Action
        data class ModelsFailed(val message: String?) : Action
    }

    private object StatusID
    /** The reply, or the server's work for it. */
    private object ReplyID
    private object BrowserID
    private val browser = FolderBrowserFeature()
    private val commands by Dependency(ServerCommandClient)

    private val models by Dependency(LocalModelsClient)
    private val ai by Dependency(LocalAIClient)
    private val clock by Dependency(Clock)
    private val uuid by Dependency(UuidClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> = when (action) {
        Action.ProjectTapped -> {
            val server = state.server.value
            if (server == null || state.isBusy) {
                Reduced(state)
            } else {
                val known = shared(ServerSharedKeys.cachedHomeSnapshots).value[server.persistenceID]?.snapshot?.projects.orEmpty()
                Reduced(state.copy(projectPicker = ProjectPicker(known, browser = FolderBrowserFeature.State(server))))
            }
        }
        Action.ProjectPickerClosed -> Reduced(state.copy(projectPicker = null), Effect.cancel(BrowserID))
        is Action.ProjectFilterChanged -> Reduced(state.copy(projectPicker = state.projectPicker?.copy(filter = action.text)))
        is Action.ProjectPicked -> {
            haptics.play(Haptic.selection)
            val server = state.server.value
            val next = changeProject(state, server?.let { LocalProject(it.persistenceID, action.project.directory, action.project.name) })
            Reduced(next.copy(projectPicker = null), Effect.cancel(BrowserID))
        }
        Action.ProjectCleared -> Reduced(if (state.isBusy) state else changeProject(state, null))
        is Action.FolderBrowser -> browse(state, action.action)
        is Action.ProjectRead -> {
            state.messages.update { all -> all.map { if (it.id == action.messageID) it.copy(sent = LocalSteps.message(action.context, it.text)) else it } }
            answer(state.copy(isServerWorking = false))
        }
        Action.StepsAllowed -> {
            haptics.play(Haptic.confirm)
            runSteps(state, state.pendingSteps)
        }
        Action.StepsAlwaysAllowed -> {
            haptics.play(Haptic.confirm)
            runSteps(state.copy(allowsSteps = true), state.pendingSteps)
        }
        Action.StepsDenied -> {
            haptics.play(Haptic.cancel)
            Reduced(state.copy(pendingSteps = emptyList()))
        }
        is Action.StepsFailed -> {
            haptics.play(Haptic.error)
            Reduced(state.copy(isServerWorking = false, pendingSteps = action.steps, error = action.message))
        }
        is Action.StepsRan -> {
            state.messages.update { it + LocalMessage(uuid.next().toString(), isFromUser = true, text = action.results, isResult = true) }
            answer(state.copy(isServerWorking = false))
        }
        Action.Task -> Reduced(state.copy(recommended = ai.recommended(), isAvailable = ai.isAvailable()), watchModels(state))
        is Action.StatusesLoaded -> Reduced(state.copy(statuses = action.statuses, tooLarge = action.statuses.keys.filter(ai.isTooLarge).toSet()))
        Action.ModelsTapped -> Reduced(state.copy(showsModels = true, error = null))
        Action.ModelsClosed -> Reduced(state.copy(showsModels = false))
        is Action.ModelTapped -> {
            haptics.play(Haptic.selection)
            state.modelID.set(action.model.id)
            Reduced(state.copy(showsModels = false))
        }
        is Action.DownloadTapped -> {
            haptics.play(Haptic.tap)
            changeModels(state) { models.download(action.model) }
        }
        is Action.FilePicked -> {
            haptics.play(Haptic.tap)
            Reduced(
                state.copy(isAddingFile = true, error = null),
                Effect.run<Action> { send ->
                    send(
                        try {
                            Action.FileAdded(models.pick(action.uri))
                        } catch (error: IOException) {
                            Action.ModelsFailed(error.message)
                        },
                    )
                },
            )
        }
        is Action.FileAdded -> {
            haptics.play(Haptic.success)
            state.picked.update { files -> files.filterNot { it.uri == action.file.uri } + action.file }
            state.modelID.set(action.file.model.id)
            val next = state.copy(isAddingFile = false)
            Reduced(next, watchModels(next))
        }
        is Action.RemoveTapped ->
            // Only deleting a downloaded model loses something worth asking about.
            if (state.statuses?.get(action.model) == Status.Installed && !action.model.isPicked) Reduced(state.copy(modelToRemove = action.model))
            else remove(state, action.model)
        Action.RemoveCancelled -> Reduced(state.copy(modelToRemove = null))
        Action.RemoveConfirmed -> {
            val model = state.modelToRemove
            if (model == null) Reduced(state) else remove(state.copy(modelToRemove = null), model)
        }
        is Action.DraftChanged -> Reduced(state.copy(draft = action.text))
        Action.SendTapped ->
            if (!state.canSend) {
                Reduced(state)
            } else {
                haptics.play(Haptic.confirm)
                val message = LocalMessage(uuid.next().toString(), isFromUser = true, text = state.draft.trim())
                state.messages.update { it + message }
                begin(state.copy(draft = ""))
            }
        Action.RetryTapped -> if (state.isBusy) Reduced(state) else begin(state)
        Action.StopTapped -> {
            haptics.play(Haptic.cancel)
            Reduced(finishReply(state).copy(isServerWorking = false, pendingSteps = emptyList()), Effect.cancel(ReplyID))
        }
        Action.NewChatTapped -> {
            state.messages.set(emptyList())
            Reduced(
                state.copy(
                    reply = null,
                    error = null,
                    tokensPerSecond = null,
                    replyEnd = LocalReplyEvent.End.Complete,
                    isServerWorking = false,
                    pendingSteps = emptyList(),
                    allowsSteps = false,
                ),
                Effect.cancel(ReplyID),
            )
        }
        is Action.ReplyEvent -> {
            val next = received(state, action.event)
            if (action.event is LocalReplyEvent.Finished && state.reply != null) propose(next, state.reply) else Reduced(next)
        }
        is Action.ReplyFailed -> {
            haptics.play(Haptic.error)
            Reduced(finishReply(state).copy(isServerWorking = false, error = action.message))
        }
        is Action.ModelsFailed -> {
            haptics.play(Haptic.error)
            Reduced(state.copy(isAddingFile = false, error = action.message))
        }
    }

    private fun received(state: State, event: LocalReplyEvent): State {
        val reply = state.reply ?: return state
        return when (event) {
            LocalReplyEvent.Loading -> state.copy(reply = reply.copy(phase = Reply.Phase.Loading))
            is LocalReplyEvent.Reading -> state.copy(reply = reply.copy(phase = Reply.Phase.Reading(event.fraction)))
            is LocalReplyEvent.Text -> state.copy(reply = reply.copy(text = reply.text + event.text, phase = Reply.Phase.Writing))
            is LocalReplyEvent.Finished ->
                finishReply(state).copy(tokensPerSecond = event.tokensPerSecond, replyEnd = event.end)
        }
    }

    /** Keeps what was written, even of a stopped reply. */
    private fun finishReply(state: State): State {
        val reply = state.reply ?: return state
        if (reply.text.isNotBlank()) state.messages.update { it + LocalMessage(reply.id, isFromUser = false, text = reply.text) }
        return state.copy(reply = null)
    }

    private fun changeProject(state: State, project: LocalProject?): State {
        if (state.savedProject.value != project) {
            state.savedProject.set(project)
            // The old project's files and results would mislead the model.
            state.messages.set(emptyList())
        }
        return state.copy(allowsSteps = false, error = null, tokensPerSecond = null, replyEnd = LocalReplyEvent.End.Complete)
    }

    private fun browse(state: State, action: FolderBrowserFeature.Action): Reduced<State, Action> {
        val picker = state.projectPicker ?: return Reduced(state)
        val delegate = (action as? FolderBrowserFeature.Action.Delegate)?.delegate
        if (delegate is FolderBrowserFeature.Delegate.Selected) {
            return Reduced(state, Effect.send(Action.ProjectPicked(OpenCodeProject.folder(delegate.directory, picker.projects))))
        }
        val (browser, effect) = browser.reduce(picker.browser, action)
        return Reduced(state.copy(projectPicker = picker.copy(browser = browser)), effect.map(Action::FolderBrowser).cancellable(BrowserID))
    }

    /** Answers the last message, once the model has the project's files to go by. */
    private fun begin(state: State): Reduced<State, Action> {
        val project = state.project
        val server = state.server.value
        val message = state.messages.value.lastOrNull()
        val start = state.copy(rounds = 0, error = null, tokensPerSecond = null, replyEnd = LocalReplyEvent.End.Complete)
        if (project == null || server == null || message == null || !message.isFromUser || message.prompt != message.text || message.isResult) return answer(start)
        return onServer(start, { Action.ReplyFailed(it) }) { send ->
            val context = commands.run(server, project.directory, LocalSteps.contextCommand(message.text), contextTimeout)
            send(Action.ProjectRead(message.id, context.output))
        }
    }

    /** Offers what the finished reply asks to do. */
    private fun propose(state: State, reply: Reply): Reduced<State, Action> {
        val project = state.project ?: return Reduced(state)
        if (state.replyEnd == LocalReplyEvent.End.Repeating) return Reduced(state)
        val messages = state.messages.value
        val request = messages.lastOrNull { it.isFromUser && !it.isResult }?.text.orEmpty()
        fun steps(text: String, isCut: Boolean) = LocalSteps.parse(text, request, project.directory, isCut)
        val steps = steps(reply.text, isCut = state.replyEnd == LocalReplyEvent.End.LengthLimit)
        val previous = messages.dropLast(1).lastOrNull()?.takeIf { it.isResult }
            ?.let { messages.dropLast(2).lastOrNull() }?.let { steps(it.text, isCut = false) }
        // A small model that tries the same thing again would go on forever.
        if (steps.isEmpty() || steps == previous || state.rounds >= MAXIMUM_ROUNDS) return Reduced(state)
        if (state.allowsSteps) return runSteps(state, steps)
        haptics.play(Haptic.attention)
        return Reduced(state.copy(pendingSteps = steps))
    }

    private fun runSteps(state: State, steps: List<LocalStep>): Reduced<State, Action> {
        val project = state.project
        val server = state.server.value
        if (steps.isEmpty() || project == null || server == null) return Reduced(state.copy(pendingSteps = emptyList()))
        return onServer(state.copy(pendingSteps = emptyList(), rounds = state.rounds + 1), { Action.StepsFailed(steps, it) }) { send ->
            val results = steps.map { LocalSteps.result(it, commands.run(server, project.directory, it.shellCommand, it.timeout)) }
            send(Action.StepsRan("Results:\n" + results.joinToString("\n")))
        }
    }

    private fun onServer(state: State, failed: (String?) -> Action, work: suspend (Send<Action>) -> Unit): Reduced<State, Action> = Reduced(
        state.copy(isServerWorking = true, error = null),
        Effect.run<Action> { send ->
            try {
                work(send)
            } catch (error: OpenCodeClientError) {
                send(failed(error.message))
            }
        }.cancellable(ReplyID, cancelInFlight = true),
    )

    private fun answer(state: State): Reduced<State, Action> {
        val model = state.model ?: return Reduced(state)
        val messages = state.messages.value
        val inProject = state.project != null
        if (messages.lastOrNull()?.isFromUser != true) return Reduced(state)
        return Reduced(
            state.copy(reply = Reply(uuid.next().toString()), error = null, tokensPerSecond = null, replyEnd = LocalReplyEvent.End.Complete),
            Effect.run<Action> { send ->
                try {
                    ai.reply(model, messages, inProject).collect { send(Action.ReplyEvent(it)) }
                } catch (error: IOException) {
                    send(Action.ReplyFailed(error.message))
                }
            }.cancellable(ReplyID, cancelInFlight = true),
        )
    }

    private fun remove(state: State, model: LocalModel): Reduced<State, Action> {
        val isInUse = model == state.model
        state.picked.update { files -> files.filterNot { it.model.id == model.id } }
        val changed = changeModels(if (isInUse) finishReply(state) else state) {
            if (isInUse) ai.unload()
            models.remove(model)
        }
        return if (isInUse) Reduced(changed.state, Effect.merge(Effect.cancel(ReplyID), changed.effect)) else changed
    }

    private fun changeModels(state: State, change: suspend () -> Unit): Reduced<State, Action> = Reduced(
        state.copy(error = null),
        Effect.concatenate(
            Effect.run<Action> { send ->
                try {
                    change()
                } catch (error: IOException) {
                    send(Action.ModelsFailed(error.message))
                }
            },
            watchModels(state),
        ),
    )

    /** Reads the files' state, again every second while one downloads. */
    private fun watchModels(state: State): Effect<Action> = Effect.run<Action> { send ->
        while (true) {
            val statuses = models.statuses(state.picked.value)
            send(Action.StatusesLoaded(statuses))
            if (statuses.values.none { it is Status.Downloading }) break
            clock.sleep(1.seconds)
        }
    }.cancellable(StatusID, cancelInFlight = true)
}
