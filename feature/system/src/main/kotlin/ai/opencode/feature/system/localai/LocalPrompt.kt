package ai.opencode.feature.system.localai

import kotlinx.serialization.Serializable

@Serializable
data class LocalMessage(
    val id: String,
    val isFromUser: Boolean,
    val text: String,
    /** What the model reads in place of [text]: the request with the project's files. */
    val sent: String? = null,
    /** What came of the model's own steps, sent back to it as the user's turn. */
    val isResult: Boolean = false,
) {
    val prompt: String get() = sent ?: text
}

/** What the model is told, and how much of the conversation it gets. The engine puts it in the model's own format. */
internal object LocalPrompt {
    // Small models write nonsense in most languages but English, and still understand many.
    const val SYSTEM =
        "You are a coding assistant running offline on the user's phone. The user may write in Tagalog or another language. " +
            "Always answer in simple English. Keep explanations short. Put code in Markdown code blocks that name the language."

    /** Kept this short because a phone reads it slowly, and small models lose longer ones. */
    val PROJECT_SYSTEM = """
        You are a coding agent. You work in a project folder on a Linux server, and you act only through code blocks. The user may write in Tagalog.

        A block that starts with file and a file name creates or replaces that file, so write its whole content.
        A block that starts with run runs a shell command.

        Do what the user asks right away, without explaining. Then you get the results. When everything works, answer in one short sentence with no blocks.
    """.trimIndent()

    /** Shows the block format better than describing it does. */
    val projectExample = listOf(
        LocalMessage("", isFromUser = true, text = "Files:\nnotes.txt\n\nMake a script that counts to 3 and run it."),
        LocalMessage("", isFromUser = false, text = "```file count.sh\nfor i in 1 2 3; do echo \$i; done\n```\n```run\nsh count.sh\n```"),
        LocalMessage("", isFromUser = true, text = "Results:\nWrote count.sh\n$ sh count.sh\n1\n2\n3"),
        LocalMessage("", isFromUser = false, text = "I made count.sh. It counts to 3."),
    )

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
