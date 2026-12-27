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
import ai.opencode.feature.system.localai.LocalAIClient
import ai.opencode.feature.system.localai.LocalMessage
import ai.opencode.feature.system.localai.LocalModel
import ai.opencode.feature.system.localai.LocalModelsClient
import ai.opencode.feature.system.localai.LocalModelsClient.Status
import ai.opencode.feature.system.localai.LocalReplyEvent
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

private object LocalAIKeys {
    val model = SharedKey.appStorage<String?>("local-ai-model", null)
    val messages = SharedKey.fileStorage<List<LocalMessage>>(FileDirectory.Documents, "local-ai-chat.json", emptyList())
}

/** Offline AI: one conversation with a model that runs on the phone. It never reaches a server. */
class LocalAIFeature : Reducer<LocalAIFeature.State, LocalAIFeature.Action> {
    data class State(
        val messages: Shared<List<LocalMessage>> = shared(LocalAIKeys.messages),
        val modelID: Shared<String?> = shared(LocalAIKeys.model),
        val recommended: LocalModel = LocalModel.Small,
        val isAvailable: Boolean = true,
        /** Null until they're first read. */
        val statuses: Map<LocalModel, Status>? = null,
        val showsModels: Boolean = false,
        val modelToRemove: LocalModel? = null,
        val draft: String = "",
        val reply: Reply? = null,
        /** The last reply's speed. */
        val tokensPerSecond: Float? = null,
        val reachedLimit: Boolean = false,
        val error: String? = null,
    ) {
        val installed: List<LocalModel> get() = LocalModel.entries.filter { statuses?.get(it) == Status.Installed }

        /** The picked model while it's installed, else any that is. */
        val model: LocalModel? get() = LocalModel.find(modelID.value).takeIf { it in installed } ?: installed.firstOrNull()

        val isPickingModel: Boolean get() = showsModels || (statuses != null && model == null)

        val canSend: Boolean get() = reply == null && model != null && draft.isNotBlank()
    }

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
        data class RemoveTapped(val model: LocalModel) : Action
        data object RemoveCancelled : Action
        data object RemoveConfirmed : Action
        data class DraftChanged(val text: String) : Action
        data object SendTapped : Action
        data object RetryTapped : Action
        data object StopTapped : Action
        data object NewChatTapped : Action
        data class ReplyEvent(val event: LocalReplyEvent) : Action
        data class ReplyFailed(val message: String?) : Action
        data class ModelsFailed(val message: String?) : Action
    }

    private object StatusID
    private object ReplyID

    private val models by Dependency(LocalModelsClient)
    private val ai by Dependency(LocalAIClient)
    private val clock by Dependency(Clock)
    private val uuid by Dependency(UuidClient)
    private val haptics by Dependency(HapticsClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> = when (action) {
        Action.Task -> Reduced(state.copy(recommended = ai.recommended(), isAvailable = ai.isAvailable()), watchModels())
        is Action.StatusesLoaded -> Reduced(state.copy(statuses = action.statuses))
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
        is Action.RemoveTapped ->
            // Cancelling a download loses nothing worth asking about.
            if (state.statuses?.get(action.model) == Status.Installed) Reduced(state.copy(modelToRemove = action.model))
            else changeModels(state) { models.remove(action.model) }
        Action.RemoveCancelled -> Reduced(state.copy(modelToRemove = null))
        Action.RemoveConfirmed -> {
            val model = state.modelToRemove
            if (model == null) {
                Reduced(state)
            } else {
                val stopped = finishReply(state).copy(modelToRemove = null)
                val changed = changeModels(stopped) {
                    ai.unload()
                    models.remove(model)
                }
                Reduced(changed.state, Effect.merge(Effect.cancel(ReplyID), changed.effect))
            }
        }
        is Action.DraftChanged -> Reduced(state.copy(draft = action.text))
        Action.SendTapped ->
            if (!state.canSend) {
                Reduced(state)
            } else {
                haptics.play(Haptic.confirm)
                val message = LocalMessage(uuid.next().toString(), isFromUser = true, text = state.draft.trim())
                state.messages.update { it + message }
                answer(state.copy(draft = ""))
            }
        Action.RetryTapped -> if (state.reply == null) answer(state) else Reduced(state)
        Action.StopTapped -> {
            haptics.play(Haptic.cancel)
            Reduced(finishReply(state), Effect.cancel(ReplyID))
        }
        Action.NewChatTapped -> {
            state.messages.set(emptyList())
            Reduced(state.copy(reply = null, error = null, tokensPerSecond = null, reachedLimit = false), Effect.cancel(ReplyID))
        }
        is Action.ReplyEvent -> Reduced(received(state, action.event))
        is Action.ReplyFailed -> {
            haptics.play(Haptic.error)
            Reduced(finishReply(state).copy(error = action.message))
        }
        is Action.ModelsFailed -> {
            haptics.play(Haptic.error)
            Reduced(state.copy(error = action.message))
        }
    }

    private fun received(state: State, event: LocalReplyEvent): State {
        val reply = state.reply ?: return state
        return when (event) {
            LocalReplyEvent.Loading -> state.copy(reply = reply.copy(phase = Reply.Phase.Loading))
            is LocalReplyEvent.Reading -> state.copy(reply = reply.copy(phase = Reply.Phase.Reading(event.fraction)))
            is LocalReplyEvent.Text -> state.copy(reply = reply.copy(text = reply.text + event.text, phase = Reply.Phase.Writing))
            is LocalReplyEvent.Finished ->
                finishReply(state).copy(tokensPerSecond = event.tokensPerSecond, reachedLimit = event.reachedLimit)
        }
    }

    /** Keeps what was written, even of a stopped reply. */
    private fun finishReply(state: State): State {
        val reply = state.reply ?: return state
        if (reply.text.isNotBlank()) state.messages.update { it + LocalMessage(reply.id, isFromUser = false, text = reply.text) }
        return state.copy(reply = null)
    }

    private fun answer(state: State): Reduced<State, Action> {
        val model = state.model ?: return Reduced(state)
        val messages = state.messages.value
        if (messages.lastOrNull()?.isFromUser != true) return Reduced(state)
        return Reduced(
            state.copy(reply = Reply(uuid.next().toString()), error = null, tokensPerSecond = null, reachedLimit = false),
            Effect.run<Action> { send ->
                try {
                    ai.reply(model, messages).collect { send(Action.ReplyEvent(it)) }
                } catch (error: IOException) {
                    send(Action.ReplyFailed(error.message))
                }
            }.cancellable(ReplyID, cancelInFlight = true),
        )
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
            watchModels(),
        ),
    )

    /** Reads the files' state, again every second while one downloads. */
    private fun watchModels(): Effect<Action> = Effect.run<Action> { send ->
        while (true) {
            val statuses = models.statuses()
            send(Action.StatusesLoaded(statuses))
            if (statuses.values.none { it is Status.Downloading }) break
            clock.sleep(1.seconds)
        }
    }.cancellable(StatusID, cancelInFlight = true)
}
