package ai.opencode.feature.system.localai

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.core.strings.localized
import ai.opencode.feature.system.R
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** The model files on the phone. Android's DownloadManager fetches them, so a download outlives the app. */
data class LocalModelsClient(
    val statuses: suspend () -> Map<LocalModel, Status>,
    /** Throws [IOException] with a message for the person. */
    val download: suspend (LocalModel) -> Unit,
    /** Cancels a download or deletes the file. */
    val remove: suspend (LocalModel) -> Unit,
) {
    sealed interface Status {
        data object Absent : Status
        /** [isWaiting]: for a network, or for Android to try again. */
        data class Downloading(val fraction: Float, val isWaiting: Boolean = false) : Status
        data object Failed : Status
        data object Installed : Status
    }

    companion object Key : DependencyKey<LocalModelsClient> {
        override val liveValue: LocalModelsClient by lazy {
            val store = LocalModelStore(dependency(AppContext))
            LocalModelsClient(statuses = store::statuses, download = store::download, remove = store::remove)
        }
        override val testValue = LocalModelsClient(statuses = { emptyMap() }, download = {}, remove = {})
    }
}

/** Where the installed models live; null while the phone's storage isn't mounted. */
internal fun localModelFile(context: Context, model: LocalModel): File? =
    context.getExternalFilesDir(null)?.let { File(it, "$FOLDER/${model.fileName}") }

private const val FOLDER = "models"
private const val PARTIAL = ".part"
/** Left free, so the phone doesn't run out of storage while it downloads. */
private const val SPARE_BYTES = 300_000_000L

private class LocalModelStore(private val context: Context) {
    private class Entry(val id: Long, val status: Int, val received: Long)

    private val downloads = context.getSystemService(DownloadManager::class.java)
    private val lock = Mutex()

    suspend fun statuses(): Map<LocalModel, LocalModelsClient.Status> = withContext(Dispatchers.IO) {
        lock.withLock { LocalModel.entries.associateWith(::status) }
    }

    suspend fun download(model: LocalModel) = withContext(Dispatchers.IO) {
        lock.withLock {
            val file = localModelFile(context, model) ?: throw IOException(localized(R.string.system_local_model_no_storage))
            if (file.exists() || entries(model).any { it.status != DownloadManager.STATUS_FAILED }) return@withLock
            discard(model, file)
            val folder = checkNotNull(file.parentFile)
            folder.mkdirs()
            if (folder.usableSpace < model.byteCount + SPARE_BYTES) {
                val needed = android.text.format.Formatter.formatShortFileSize(context, model.byteCount + SPARE_BYTES)
                throw IOException(localized(R.string.system_local_model_no_space, needed))
            }
            downloads.enqueue(
                DownloadManager.Request(Uri.parse(model.url))
                    .setTitle(model.displayName)
                    .setDestinationInExternalFilesDir(context, null, "$FOLDER/${model.fileName}$PARTIAL"),
            )
            AppLog.app.info { "local model download started: ${model.id}" }
        }
    }

    suspend fun remove(model: LocalModel) = withContext(Dispatchers.IO) {
        lock.withLock {
            val file = localModelFile(context, model) ?: return@withLock
            discard(model, file)
            file.delete()
            AppLog.app.info { "local model removed: ${model.id}" }
        }
    }

    private fun discard(model: LocalModel, file: File) {
        entries(model).forEach { downloads.remove(it.id) }
        partial(file).delete()
    }

    private fun partial(file: File) = File(file.path + PARTIAL)

    private fun status(model: LocalModel): LocalModelsClient.Status {
        val file = localModelFile(context, model) ?: return LocalModelsClient.Status.Absent
        if (file.exists()) return LocalModelsClient.Status.Installed
        val entry = entries(model).maxByOrNull { it.id } ?: return LocalModelsClient.Status.Absent
        return when (entry.status) {
            DownloadManager.STATUS_SUCCESSFUL -> install(model, file)
            DownloadManager.STATUS_FAILED -> LocalModelsClient.Status.Failed
            else -> LocalModelsClient.Status.Downloading(
                (entry.received.toFloat() / model.byteCount).coerceIn(0f, 1f),
                isWaiting = entry.status != DownloadManager.STATUS_RUNNING,
            )
        }
    }

    private fun install(model: LocalModel, file: File): LocalModelsClient.Status {
        val partial = partial(file)
        val isIntact = partial.length() == model.byteCount && sha256(partial) == model.sha256
        AppLog.app.info { "local model downloaded: ${model.id}, intact $isIntact" }
        // Renamed first: removing the entry deletes the file it names.
        val isInstalled = isIntact && partial.renameTo(file)
        discard(model, file)
        return if (isInstalled) LocalModelsClient.Status.Installed else LocalModelsClient.Status.Failed
    }

    private fun entries(model: LocalModel): List<Entry> {
        val found = ArrayList<Entry>()
        downloads.query(DownloadManager.Query())?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val uri = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
            val status = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val received = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            while (cursor.moveToNext()) {
                if (cursor.getString(uri) == model.url) found += Entry(cursor.getLong(id), cursor.getInt(status), cursor.getLong(received))
            }
        }
        return found
    }
}

private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(1 shl 20)
    file.inputStream().use { input ->
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
