package ai.opencode.feature.system.localai

import kotlinx.serialization.Serializable

@Serializable
data class LocalMessage(val id: String, val isFromUser: Boolean, val text: String)

/** What the model is told, and how much of the conversation it gets. The engine puts it in the model's own format. */
internal object LocalPrompt {
    const val SYSTEM =
        "You are a coding assistant running offline on the user's phone. Reply in the user's language. " +
            "Keep explanations short. Put code in Markdown code blocks that name the language."

    /**
     * The first message to send so the rest fits in [limit] tokens; null when the last one alone doesn't.
     * Replayed from the start each time and cut to half the limit, so the window stays put for many
     * turns and the engine keeps what it has already read.
     */
    fun windowStart(messages: List<LocalMessage>, costs: List<Int>, limit: Int): Int? {
        if (costs.last() > limit) return null
        var start = 0
        var total = 0
        for (index in costs.indices) {
            total += costs[index]
            if (total <= limit) continue
            while (start < index && (total > limit / 2 || !messages[start].isFromUser)) total -= costs[start++]
        }
        return start
    }
}
