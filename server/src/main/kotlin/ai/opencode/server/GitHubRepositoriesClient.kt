package ai.opencode.server

import ai.opencode.core.dependencies.Clock
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.core.sharing.shared
import ai.opencode.core.strings.localized
import ai.opencode.server.live.DataPayload
import ai.opencode.server.live.ShellInfo
import ai.opencode.server.live.encodedBody
import ai.opencode.server.live.request
import ai.opencode.server.live.requestShellOutput
import ai.opencode.server.retry.RetryPolicy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Serializable
data class GitHubRepository(
    /** `owner/name`. */
    @SerialName("full_name") val fullName: String,
    @SerialName("private") val isPrivate: Boolean = false,
)

/** The repositories the GitHub token saved in Settings can see, and their checkouts in a server's Codespace. */
data class GitHubRepositoriesClient(
    /** Most recently pushed first. Throws [OpenCodeClientError]. */
    val list: suspend () -> List<GitHubRepository>,
    /** The folder [repository] is checked out in on [server], cloned first if needed. Throws [OpenCodeClientError]. */
    val checkout: suspend (server: OpenCodeServer, repository: GitHubRepository) -> String,
) {
    companion object Key : DependencyKey<GitHubRepositoriesClient> {
        override val liveValue = GitHubRepositoriesClient(list = ::listRepositories, checkout = ::checkOut)
        override val testValue = GitHubRepositoriesClient(list = { emptyList() }, checkout = { _, _ -> "" })
    }
}

private const val PAGE_SIZE = 100
private const val MAXIMUM_PAGES = 20
private val cloneTimeout = 10.minutes
private val responseJson = Json { ignoreUnknownKeys = true }

private suspend fun listRepositories(): List<GitHubRepository> {
    val token = shared(ServerSharedKeys.gitHubToken).value
        ?: throw OpenCodeClientError(localized(R.string.server_error_http_status, 401), statusCode = 401)
    val repositories = mutableListOf<GitHubRepository>()
    for (page in 1..MAXIMUM_PAGES) {
        val body = gitHub("GET", "user/repos?sort=pushed&per_page=$PAGE_SIZE&page=$page", token)
        val batch = try {
            responseJson.decodeFromString<List<GitHubRepository>>(body.decodeToString())
        } catch (error: IllegalArgumentException) {
            throw OpenCodeClientError(OpenCodeClientError.UNREACHABLE_MESSAGE)
        }
        repositories += batch
        if (batch.size < PAGE_SIZE) break
    }
    return repositories.distinctBy { it.fullName }
}

@Serializable
private data class ShellBody(val command: String, val timeout: Long)

private suspend fun checkOut(server: OpenCodeServer, repository: GitHubRepository): String {
    val command = checkoutCommand(repository.fullName) ?: throw OpenCodeClientError(localized(R.string.server_error_invalid_url))
    val clock = dependency(Clock)
    var shell = request<DataPayload<ShellInfo>>(
        "/api/shell",
        method = "POST",
        body = encodedBody(ShellBody(command, cloneTimeout.inWholeMilliseconds)),
        retry = RetryPolicy.once,
        server = server,
    ).data
    while (shell.status == "running") {
        clock.sleep(1.seconds)
        shell = request<DataPayload<ShellInfo>>("/api/shell/${shell.id}", server = server).data
    }
    val output = requestShellOutput(server, directory = null, shell.id, cursor = 0, limit = 20_000).output.trim()
    val lastLine = output.lines().last()
    if (shell.exit != 0.0 || !lastLine.startsWith("/")) {
        AppLog.app.notice { "Checkout failed: ${shell.status} ${shell.exit}" }
        throw OpenCodeClientError(output.ifEmpty { shell.status })
    }
    return lastLine
}

private val repositoryName = Regex("""[A-Za-z0-9-_]+/[A-Za-z0-9._-]+""")

/**
 * Prints the checkout's folder last. Git reads the token from the Codespace's own copy
 * (`scripts/codespace-auto.sh`), so it's never in the command; the clone keeps that helper for pushing.
 */
internal fun checkoutCommand(fullName: String, root: String = "/workspaces", host: String = "https://github.com"): String? {
    val (owner, name) = fullName.takeIf(repositoryName::matches)?.split("/") ?: return null
    if (name == "." || name == "..") return null
    return """
        export GIT_TERMINAL_PROMPT=0
        url='$host/$owner/$name.git'
        token='$root/.augop/github-token'
        folder='$root/$name'
        is_checkout() {
          [ -e "$1/.git" ] && [ "$(git -C "$1" remote get-url origin 2>/dev/null | sed 's/\.git$//' | tr A-Z a-z)" = "$(echo "${'$'}{url%.git}" | tr A-Z a-z)" ]
        }
        if [ -e "${'$'}folder" ] && ! is_checkout "${'$'}folder"; then folder='$root/$owner-$name'; fi
        if ! is_checkout "${'$'}folder"; then
          if [ -s "${'$'}token" ]; then
            set -- -c 'credential.$host.helper=' -c "credential.$host.helper=!f() { [ \"\${'$'}1\" = get ] && echo username=x-access-token && echo \"password=\${'$'}(cat '${'$'}token')\"; }; f"
          fi
          partial="$(mktemp -d "${'$'}folder.XXXXXX")" || exit 1
          git clone --quiet "$@" "${'$'}url" "${'$'}partial" || { rm -rf "${'$'}partial"; exit 1; }
          chmod 755 "${'$'}partial"
          mv -T "${'$'}partial" "${'$'}folder" 2>/dev/null || rm -rf "${'$'}partial"
          is_checkout "${'$'}folder" || exit 1
        fi
        printf '\n%s\n' "${'$'}folder"
    """.trimIndent()
}
