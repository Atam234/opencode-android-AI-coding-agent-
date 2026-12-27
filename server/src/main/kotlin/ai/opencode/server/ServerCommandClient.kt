package ai.opencode.server

import ai.opencode.core.dependencies.Clock
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency
import ai.opencode.server.live.DataPayload
import ai.opencode.server.live.ShellInfo
import ai.opencode.server.live.encodedBody
import ai.opencode.server.live.locationQuery
import ai.opencode.server.live.request
import ai.opencode.server.live.requestShellOutput
import ai.opencode.server.live.requestStopShell
import ai.opencode.server.retry.RetryPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

data class ServerCommandResult(
    /** The end of what it printed, at most [OUTPUT_LIMIT] bytes. */
    val output: String,
    /** Null when it timed out or was killed. */
    val exitCode: Int?,
) {
    companion object {
        const val OUTPUT_LIMIT = 20_000
    }
}

/** Runs a shell command in one of the server's folders and waits for it. */
data class ServerCommandClient(
    /** A null directory is the server's default folder. Cancelling stops the command. Throws [OpenCodeClientError]. */
    val run: suspend (server: OpenCodeServer, directory: String?, command: String, timeout: Duration) -> ServerCommandResult,
) {
    companion object Key : DependencyKey<ServerCommandClient> {
        override val liveValue = ServerCommandClient(run = ::runCommand)
        override val testValue = ServerCommandClient(run = { _, _, _, _ -> ServerCommandResult("", 0) })
    }
}

@Serializable
private data class ShellBody(val command: String, val timeout: Long)

private val pollInterval = 500.milliseconds

internal suspend fun runCommand(server: OpenCodeServer, directory: String?, command: String, timeout: Duration): ServerCommandResult {
    val clock = dependency(Clock)
    var shell = request<DataPayload<ShellInfo>>(
        "/api/shell",
        query = locationQuery(directory),
        method = "POST",
        body = encodedBody(ShellBody(command, timeout.inWholeMilliseconds)),
        retry = RetryPolicy.once,
        server = server,
    ).data
    try {
        while (shell.status == "running") {
            clock.sleep(pollInterval)
            shell = request<DataPayload<ShellInfo>>("/api/shell/${shell.id}", query = locationQuery(directory), server = server).data
        }
    } catch (error: CancellationException) {
        withContext(NonCancellable) {
            try {
                requestStopShell(server, directory, shell.id)
            } catch (_: OpenCodeClientError) {
                // Its own time limit ends it.
            }
        }
        throw error
    }
    val limit = ServerCommandResult.OUTPUT_LIMIT
    var page = requestShellOutput(server, directory, shell.id, cursor = 0, limit = limit)
    if (page.size > limit) page = requestShellOutput(server, directory, shell.id, cursor = page.size - limit, limit = limit)
    return ServerCommandResult(page.output, shell.exit?.toInt())
}
