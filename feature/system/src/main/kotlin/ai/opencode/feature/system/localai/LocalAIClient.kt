package ai.opencode.feature.system.localai

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.core.strings.localized
import ai.opencode.feature.system.R
import android.app.ActivityManager
import android.content.Context
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

/** Runs a [LocalModel] on the phone's processor, with no network. */
data class LocalAIClient(
    val isAvailable: () -> Boolean,
    /** The model that suits this phone's memory. */
    val recommended: () -> LocalModel,
    /** Whether [LocalModel] needs more memory than this phone can spare. */
    val isTooLarge: (LocalModel) -> Boolean,
    /**
     * Loads [LocalModel] if needed and answers the last message, as an agent in a project when [Boolean].
     * Cancelling stops the reply. Fails with [IOException].
     */
    val reply: (LocalModel, List<LocalMessage>, Boolean) -> Flow<LocalReplyEvent>,
    /** Gives the model's memory back. */
    val unload: suspend () -> Unit,
) {
    companion object Key : DependencyKey<LocalAIClient> {
        override val liveValue: LocalAIClient by lazy {
            val runner = LocalEngineRunner(dependency(AppContext))
            LocalAIClient(
                isAvailable = { NativeEngine.isAvailable },
                recommended = runner::recommended,
                isTooLarge = runner::isTooLarge,
                reply = runner::reply,
                unload = runner::unload,
            )
        }
        override val testValue = LocalAIClient(
            isAvailable = { false },
            recommended = { LocalModel.Small },
            isTooLarge = { false },
            reply = { _, _, _ -> emptyFlow() },
            unload = {},
        )
    }
}

sealed interface LocalReplyEvent {
    enum class End { Complete, LengthLimit, Repeating }

    data object Loading : LocalReplyEvent
    /** How much of the prompt has been read, 0 to 1. */
    data class Reading(val fraction: Float) : LocalReplyEvent
    data class Text(val text: String) : LocalReplyEvent
    data class Finished(val tokensPerSecond: Float, val end: End = End.Complete) : LocalReplyEvent
}

private const val CONTEXT_TOKENS = 4096
private const val REPLY_TOKENS = 1024
/** Room for the system message, the project example and the reply's opening. */
private const val PROMPT_TOKENS = CONTEXT_TOKENS - REPLY_TOKENS - 320
/** At most what a chat format adds around a message. */
private const val TURN_TOKENS = 12
private const val MEDIUM_MODEL_MEMORY = 5_000_000_000L
/** Below the UI's own threads, but not Android's background group, which only gets the slow cores. */
private const val ENGINE_PRIORITY = Process.THREAD_PRIORITY_DEFAULT + 4

private const val OUTCOME_FAILED = -1
private const val OUTCOME_LIMIT = 2
private const val OUTCOME_REPEATING = 3

private class LocalEngineRunner(private val context: Context) {
    private val dispatcher = Executors.newSingleThreadExecutor { work ->
        Thread({
            Process.setThreadPriority(ENGINE_PRIORITY)
            work.run()
        }, "local-ai")
    }.asCoroutineDispatcher()

    /** Guards [handle] between the engine's thread and whoever stops it. */
    private val lock = Any()
    private var handle = 0L
    private var loaded: LocalModel? = null

    fun recommended(): LocalModel = if (totalMemory() >= MEDIUM_MODEL_MEMORY) LocalModel.Medium else LocalModel.Small

    fun isTooLarge(model: LocalModel): Boolean = model.byteCount > totalMemory() * 2 / 5

    private fun totalMemory(): Long {
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        return memory.totalMem
    }

    fun reply(model: LocalModel, messages: List<LocalMessage>, inProject: Boolean): Flow<LocalReplyEvent> = callbackFlow {
        launch(dispatcher) {
            if (loaded != model) {
                trySend(LocalReplyEvent.Loading)
                load(model)
            }
            val costs = messages.map { NativeEngine.countTokens(handle, it.prompt.toByteArray()) + TURN_TOKENS }
            val start = LocalPrompt.windowStart(messages, costs, PROMPT_TOKENS)
                ?: throw IOException(localized(R.string.system_local_ai_message_too_long))
            val listener = object : NativeEngine.Listener {
                override fun onPrompt(read: Int, total: Int) = emit(LocalReplyEvent.Reading(read.toFloat() / total))
                override fun onText(text: ByteArray) = emit(LocalReplyEvent.Text(String(text)))
                private fun emit(event: LocalReplyEvent) {
                    if (trySend(event).isFailure) throw CancellationException()
                }
            }
            val sent = (if (inProject) LocalPrompt.projectExample else emptyList()) + messages.drop(start)
            val texts = (listOf(if (inProject) LocalPrompt.PROJECT_SYSTEM else LocalPrompt.SYSTEM) + sent.map { it.prompt }).map { it.toByteArray() }.toTypedArray()
            val isFromUser = booleanArrayOf(false) + sent.map { it.isFromUser }
            val result = NativeEngine.generate(handle, texts, isFromUser, REPLY_TOKENS, listener)
            val (outcome, promptTokens, reused, replyTokens) = result
            val promptMillis = result[4]
            val replyMillis = result[5]
            AppLog.app.info {
                "local reply: outcome $outcome, prompt $promptTokens ($reused reused) in $promptMillis ms, " +
                    "reply $replyTokens in $replyMillis ms, ${result[6]} threads"
            }
            if (outcome == OUTCOME_FAILED) throw IOException(localized(R.string.system_local_ai_reply_failed))
            val speed = if (replyMillis > 0) replyTokens * 1000f / replyMillis else 0f
            val end = when (outcome) {
                OUTCOME_LIMIT -> LocalReplyEvent.End.LengthLimit
                OUTCOME_REPEATING -> LocalReplyEvent.End.Repeating
                else -> LocalReplyEvent.End.Complete
            }
            trySend(LocalReplyEvent.Finished(speed, end))
            close()
        }
        awaitClose { synchronized(lock) { if (handle != 0L) NativeEngine.stop(handle) } }
    }.buffer(Channel.UNLIMITED)

    suspend fun unload() = withContext(dispatcher) { free() }

    private fun load(model: LocalModel) {
        free()
        val cores = Runtime.getRuntime().availableProcessors()
        val loadedHandle = try {
            if (!NativeEngine.isAvailable) 0L
            else openLocalModel(context, model).use { NativeEngine.load(it.fd, CONTEXT_TOKENS, fastCores(cores), cores) }
        } catch (_: IOException) {
            0L
        }
        AppLog.app.info { "local model load: ${if (model.isPicked) "picked file" else model.id}, ${if (loadedHandle != 0L) "ready" else "failed"}, $cores cores" }
        if (loadedHandle == 0L) throw IOException(localized(if (model.isPicked) R.string.system_local_ai_picked_load_failed else R.string.system_local_ai_load_failed))
        synchronized(lock) { handle = loadedHandle }
        loaded = model
    }

    private fun free() {
        val old = synchronized(lock) { handle.also { handle = 0L } }
        loaded = null
        if (old != 0L) NativeEngine.free(old)
    }

    /** The cores within a fifth of the fastest one's clock. */
    private fun fastCores(cores: Int): Int {
        val clocks = (0 until cores).mapNotNull { core ->
            runCatching { File("/sys/devices/system/cpu/cpu$core/cpufreq/cpuinfo_max_freq").readText().trim().toInt() }.getOrNull()
        }
        val fastest = clocks.maxOrNull() ?: return (cores / 2).coerceAtLeast(1)
        return clocks.count { it >= fastest * 0.8 }.coerceAtLeast(minOf(2, cores))
    }
}
