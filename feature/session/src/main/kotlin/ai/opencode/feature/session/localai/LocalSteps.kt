package ai.opencode.feature.session.localai

import ai.opencode.server.ServerCommandResult
import java.util.Base64
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Something a model on the phone asked to do in a project on the server. */
sealed interface LocalStep {
    /** [path] is inside the project. */
    data class WriteFile(val path: String, val content: String) : LocalStep
    data class Run(val command: String) : LocalStep

    /** Models like to start web servers, which never finish. */
    val timeout: Duration get() = if (this is Run && LocalSteps.startsServer(command)) 10.seconds else 3.minutes

    val shellCommand: String
        get() = when (this) {
            is Run -> command
            is WriteFile -> {
                val folder = path.substringBeforeLast('/', "")
                val makeFolder = if (folder.isEmpty()) "" else "mkdir -p -- ${LocalSteps.quoted(folder)} && "
                "${makeFolder}printf %s '${Base64.getEncoder().encodeToString(content.toByteArray())}' | base64 -d > ${LocalSteps.quoted("./$path")}"
            }
        }
}

/** Reads the steps a model wrote as Markdown code blocks, and tells it what came of them. */
object LocalSteps {
    private val opening = Regex("""^```[ \t]*([^`]*)$""")
    private val filePath = Regex("""[\w./@+-]*\w\.\w+""")
    private val shells = setOf("run", "bash", "sh", "shell", "console", "zsh")
    private val languageFiles = mapOf(
        "html" to "index.html", "css" to "style.css", "javascript" to "main.js", "js" to "main.js",
        "python" to "main.py", "py" to "main.py", "kotlin" to "Main.kt", "java" to "Main.java",
        "typescript" to "main.ts", "ts" to "main.ts", "json" to "data.json",
    )
    private val serverStart = Regex("""http\.server|\b(npm|yarn|pnpm|bun) (run )?(dev|start|serve)\b|\bflask run\b|\bphp -S\b|\bnpx (serve|http-server|vite)\b|manage\.py runserver""")
    private const val MODEL_OUTPUT_LENGTH = 1_200
    private const val FILE_LENGTH = 3_000
    private const val MAXIMUM_FILES = 2

    /** [request] is what the person asked, which often names the file. [isCut]: the reply stopped in the middle. */
    fun parse(reply: String, request: String, directory: String, isCut: Boolean): List<LocalStep> {
        val steps = mutableListOf<LocalStep>()
        var info: String? = null
        val body = mutableListOf<String>()
        fun close() {
            info?.let { step(it, body.toList(), request, directory) }?.let { steps += it }
            info = null
            body.clear()
        }
        for (line in reply.lines()) {
            val open = opening.find(line.trimEnd())
            when {
                info == null -> if (open != null) info = open.groupValues[1].trim()
                line.trim() == "```" -> close()
                else -> body += line
            }
        }
        if (!isCut) close()
        return steps
    }

    private fun step(info: String, body: List<String>, request: String, directory: String): LocalStep? {
        val words = info.split(Regex("\\s+"))
        val language = words.first().lowercase()
        if (language in shells) return body.joinToString("\n").trim().takeIf { it.isNotEmpty() }?.let(LocalStep::Run)
        val named = words.lastOrNull { it.contains('.') }
        val path = named ?: languageFiles[language]?.let { fallback ->
            val extension = ".${fallback.substringAfterLast('.')}"
            val candidates = filePath.findAll(body.firstOrNull().orEmpty()) + filePath.findAll(request)
            candidates.map { it.value }.firstOrNull { it.endsWith(extension) } ?: fallback
        } ?: return null
        val inside = inside(path, directory) ?: return null
        val content = if (body.firstOrNull()?.trim() == path) body.drop(1) else body
        return LocalStep.WriteFile(inside, content.joinToString("\n") + "\n")
    }

    private fun inside(path: String, directory: String): String? {
        val relative = when {
            path.startsWith("$directory/") -> path.removePrefix("$directory/")
            path.startsWith("/") || path.startsWith("~") -> path.substringAfterLast('/')
            else -> path.removePrefix("./")
        }
        return relative.takeIf { it.isNotEmpty() && it.split('/').none { part -> part == ".." || part.isEmpty() } }
    }

    /** Prints the project's files, and what's in those [message] names. */
    fun contextCommand(message: String): String {
        val files = filePath.findAll(message).map { it.value }.filterNot { it.startsWith("/") || ".." in it }.distinct().take(MAXIMUM_FILES)
        val reads = files.joinToString("") { file ->
            val name = quoted(file)
            "\nif [ -f $name ]; then printf '\\n%s contains:\\n```\\n' $name; head -c $FILE_LENGTH -- $name; printf '\\n```\\n'; fi"
        }
        return """
            files="$(git ls-files -co --exclude-standard 2>/dev/null | head -40)"
            [ -n "${'$'}files" ] || files="$(find . -maxdepth 2 -type f -not -path '*/.*' 2>/dev/null | sed 's|^\./||' | sort | head -40)"
            printf 'Files:\n%s\n' "${'$'}{files:-none}"
        """.trimIndent() + reads
    }

    fun message(context: String, request: String): String = "${context.trim()}\n\n$request"

    fun result(step: LocalStep, result: ServerCommandResult): String {
        val output = result.output.trim().let { if (it.length > MODEL_OUTPUT_LENGTH) "…" + it.takeLast(MODEL_OUTPUT_LENGTH) else it }
        val failure = when (result.exitCode) {
            0 -> null
            null -> "(stopped, it was still running)"
            else -> "(exit code ${result.exitCode})"
        }
        val heading = when (step) {
            is LocalStep.WriteFile -> if (failure == null) "Wrote ${step.path}" else "Couldn’t write ${step.path}"
            is LocalStep.Run -> "$ ${step.command}"
        }
        return listOfNotNull(heading, output.ifEmpty { null }, failure).joinToString("\n")
    }

    fun startsServer(command: String): Boolean = serverStart.containsMatchIn(command)

    fun quoted(text: String): String = "'${text.replace("'", "'\\''")}'"
}
