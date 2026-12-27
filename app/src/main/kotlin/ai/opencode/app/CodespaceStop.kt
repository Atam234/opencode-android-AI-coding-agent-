package ai.opencode.app

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.core.sharing.shared
import ai.opencode.server.CodespacesClient
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.ServerSharedKeys
import ai.opencode.server.codespaceName
import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Stops the current server's Codespace a few minutes after the app is left. */
internal object CodespaceStop {
    private const val WORK = "codespace-stop"
    private const val GRACE_MINUTES = 5L

    fun schedule(context: Context) {
        if (shared(ServerSharedKeys.gitHubToken).value == null) return
        if (shared(ServerSharedKeys.savedServer).value?.codespaceName == null) return
        val request = OneTimeWorkRequestBuilder<CodespaceStopWorker>()
            .setInitialDelay(GRACE_MINUTES, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.LINEAR, GRACE_MINUTES, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }
}

class CodespaceStopWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return Result.success()
        val server = shared(ServerSharedKeys.savedServer).value ?: return Result.success()
        if (SceneWindows.all.any { it.isResolved && it.store.state.hasLiveCall }) return Result.retry()
        val isBusy = try {
            dependency(OpenCodeClient).homeSnapshot(server).activeSessionIDs.isNotEmpty()
        } catch (error: OpenCodeClientError) {
            // Without an answer the Codespace may be busy or being set up; GitHub's idle timeout stops it.
            return if (runAttemptCount < 3) Result.retry() else Result.success()
        }
        if (isBusy) return Result.retry()
        return try {
            dependency(CodespacesClient).stop(server)
            Result.success()
        } catch (error: OpenCodeClientError) {
            AppLog.app.error { "Codespace stop failed: ${error.logSummary}" }
            if (error.statusCode == null && runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}
