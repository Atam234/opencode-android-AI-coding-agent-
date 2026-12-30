package ai.opencode.server

import ai.opencode.core.dependencies.Clock
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.core.sharing.shared
import ai.opencode.core.strings.localized
import ai.opencode.server.live.awaitResponse
import ai.opencode.server.retry.TransportFailure
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The GitHub Codespace this server runs in, from its forwarded port's address; null anywhere else. */
val OpenCodeServer.codespaceName: String?
    get() = CODESPACE_ADDRESS.matchEntire(url.trim())?.groupValues?.get(1)

private val CODESPACE_ADDRESS = Regex("""https://([a-z0-9-]+)-\d+\.app\.github\.dev/?""", RegexOption.IGNORE_CASE)

/** Starts and stops the Codespace a server runs in, with the GitHub token saved in Settings. */
data class CodespacesClient(
    /** Checks that [token] can see [server]'s Codespace. Throws [OpenCodeClientError]. */
    val verify: suspend (server: OpenCodeServer, token: String) -> Unit,
    /**
     * Starts [server]'s Codespace if it's stopped and waits for the server to answer. False when there
     * was nothing to start: no token, not a Codespace, or already running. Throws [OpenCodeClientError].
     */
    val wake: suspend (server: OpenCodeServer) -> Boolean,
    /**
     * Has [server]'s Codespace report activity while a session works, for up to four hours at a time.
     * GitHub doesn't count the app's requests, so it would stop the Codespace after 30 minutes.
     * Does nothing without a token. Throws [OpenCodeClientError].
     */
    val keepAwake: suspend (server: OpenCodeServer) -> Unit,
    /** Throws [OpenCodeClientError]. */
    val stop: suspend (server: OpenCodeServer) -> Unit,
) {
    companion object Key : DependencyKey<CodespacesClient> {
        override val liveValue = CodespacesClient(
            verify = { server, token -> server.codespaceName?.let { codespaceState(it, token) } },
            wake = ::wakeCodespace,
            keepAwake = ::keepCodespaceAwake,
            stop = { server ->
                val token = shared(ServerSharedKeys.gitHubToken).value
                val name = server.codespaceName
                if (token != null && name != null) {
                    gitHub("POST", "user/codespaces/$name/stop", token)
                    AppLog.app.info("Codespace stop requested")
                }
            },
        )

        override val testValue = CodespacesClient(verify = { _, _ -> }, wake = { false }, keepAwake = {}, stop = {})
    }
}

private suspend fun keepCodespaceAwake(server: OpenCodeServer) {
    if (server.codespaceName == null || shared(ServerSharedKeys.gitHubToken).value == null) return
    val port = CODESPACE_PORT.find(server.url)?.groupValues?.get(1) ?: return
    val result = dependency(ServerCommandClient).run(server, null, keepAwakeCommand(port), 30.seconds)
    AppLog.app.info { "Codespace keep-awake: exit ${result.exitCode}" }
}

private val CODESPACE_PORT = Regex("""-(\d+)\.app\.github\.dev""", RegexOption.IGNORE_CASE)

/**
 * Leaves one loop running on the server. `gh codespace ssh -- <command>` is GitHub's own way to
 * keep a Codespace active while a command runs. Four hours is GitHub's longest idle timeout.
 */
internal fun keepAwakeCommand(port: String): String = """
cat > "${'$'}HOME/.augop-awake.sh" <<'AWAKE'
exec 9> "${'$'}HOME/.augop-awake.lock"
flock -n 9 || exit 0
kept=/workspaces/.augop
[ -n "${'$'}GH_TOKEN" ] || export GH_TOKEN="${'$'}(cat ${'$'}kept/github-token)"
password="${'$'}{OPENCODE_PASSWORD:-${'$'}(cat ${'$'}kept/password)}"
export PATH="${'$'}kept/bin:${'$'}PATH"
rounds=0
while true; do
  if printf 'user = "opencode:%s"
' "${'$'}password" | curl -s -m 10 -K - http://127.0.0.1:$port/api/session/active | grep -q '"ses_'; then
    if [ ${'$'}rounds -lt 120 ]; then
      rounds=${'$'}((rounds + 1))
      timeout -k 5 110 gh codespace ssh -c "${'$'}CODESPACE_NAME" -- sleep 90 < /dev/null 9>&-
      echo "${'$'}(date +%T) round ${'$'}rounds: ${'$'}?"
    fi
  else
    rounds=0
  fi
  sleep "${'$'}{AUGOP_AWAKE_PAUSE:-30}"
done
AWAKE
setsid nohup bash "${'$'}HOME/.augop-awake.sh" > "${'$'}HOME/.augop-awake.log" 2>&1 < /dev/null &
""".trimStart()

private val wakeTimeout = 4.minutes
private val pollInterval = 3.seconds
private const val maximumRejections = 20

private suspend fun wakeCodespace(server: OpenCodeServer): Boolean {
    val name = server.codespaceName ?: return false
    val token = shared(ServerSharedKeys.gitHubToken).value ?: return false
    val status = shared(ServerSharedKeys.codespaceStatus)
    val client = dependency(OpenCodeClient)
    val clock = dependency(Clock)
    val deadline = clock.now() + wakeTimeout
    var state: String
    try {
        state = codespaceState(name, token)
        val wasRunning = state == "Available"
        if (!wasRunning) AppLog.app.info { "Codespace is $state; starting it" }
        while (state != "Available") {
            status.set(state)
            if (clock.now() >= deadline) return false
            if (state in stoppedStates) {
                try {
                    gitHub("POST", "user/codespaces/$name/start", token)
                } catch (error: OpenCodeClientError) {
                    // Another start is already on its way.
                    if (error.statusCode != 409) throw error
                }
            }
            clock.sleep(pollInterval)
            state = codespaceState(name, token)
        }
        if (wasRunning) {
            status.set(availableStatus(healthFailure(client, server)))
            return false
        }
    } catch (error: OpenCodeClientError) {
        status.set("GitHub · ${summary(error)}")
        throw error
    }
    var rejections = 0
    while (clock.now() < deadline) {
        val failure = healthFailure(client, server)
        status.set(availableStatus(failure))
        if (failure == null) return true
        // GitHub also answers 401 while the port is still private.
        if (failure.statusCode == 401 && ++rejections == maximumRejections) return true
        clock.sleep(pollInterval)
    }
    AppLog.app.notice { "Codespace started, but its server didn’t answer" }
    return false
}

private suspend fun healthFailure(client: OpenCodeClient, server: OpenCodeServer): OpenCodeClientError? = try {
    client.health(server)
    null
} catch (error: OpenCodeClientError) {
    error
}

private fun availableStatus(failure: OpenCodeClientError?): String = if (failure == null) "Available" else "Available · ${summary(failure)}"

private fun summary(error: OpenCodeClientError): String = error.statusCode?.let { "HTTP $it" } ?: error.message

private val stoppedStates = setOf("Shutdown", "Archived", "Unavailable", "Unknown", "Failed")

private suspend fun codespaceState(name: String, token: String): String {
    val body = gitHub("GET", "user/codespaces/$name", token)
    return try {
        Json.parseToJsonElement(body.decodeToString()).jsonObject.getValue("state").jsonPrimitive.content
    } catch (error: Exception) {
        throw OpenCodeClientError(OpenCodeClientError.UNREACHABLE_MESSAGE)
    }
}

internal suspend fun gitHub(method: String, path: String, token: String): ByteArray {
    val request = try {
        Request.Builder()
            .url("https://api.github.com/$path")
            .method(method, if (method == "GET") null else ByteArray(0).toRequestBody())
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("Authorization", "Bearer $token")
            .build()
    } catch (error: IllegalArgumentException) {
        // A header can't carry the characters of a mistyped token.
        throw OpenCodeClientError(localized(R.string.server_error_http_status, 401), statusCode = 401)
    }
    val response = try {
        dependency(OpenCodeTransport).request.newCall(request).awaitResponse()
    } catch (error: IOException) {
        throw TransportFailure.of(error)?.let(OpenCodeClientError::unreachable) ?: OpenCodeClientError(OpenCodeClientError.UNREACHABLE_MESSAGE)
    }
    if (response.code !in 200..299) {
        AppLog.network.notice { "GitHub $method: HTTP ${response.code}" }
        throw OpenCodeClientError(localized(R.string.server_error_http_status, response.code), statusCode = response.code)
    }
    return response.body
}
