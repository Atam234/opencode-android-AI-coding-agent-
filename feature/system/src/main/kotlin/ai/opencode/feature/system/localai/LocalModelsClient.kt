package ai.opencode.feature.system.localai

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.core.strings.localized
import ai.opencode.feature.system.R
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest

/** The model files on the phone. Android's DownloadManager fetches them, so a download outlives the app. */
data class LocalModelsClient(
    /** The offered models' and [picked] files' states, in that order. */
    val statuses: suspend (picked: List<PickedModel>) -> Map<LocalModel, Status>,
    /** Checks a file from the system's picker and keeps access to it. Throws [IOException] with a message for the person. */
    val pick: suspend (uri: String) -> PickedModel,
    /** Throws [IOException] with a message for the person. */
    val download: suspend (LocalModel) -> Unit,
    /** Cancels a download or deletes its file. A picked file is only forgotten. */
    val remove: suspend (LocalModel) -> Unit,
) {
    sealed interface Status {
        data object Absent : Status
        /** [isWaiting]: for a network, or for Android to try again. */
        data class Downloading(val fraction: Float, val isWaiting: Boolean = false) : Status
        data object Failed : Status
        data object Installed : Status
        /** A picked file that was moved or deleted. */
        data object Missing : Status
    }

    companion object Key : DependencyKey<LocalModelsClient> {
        override val liveValue: LocalModelsClient by lazy {
            val store = LocalModelStore(dependency(AppContext))
            LocalModelsClient(statuses = store::statuses, pick = store::pick, download = store::download, remove = store::remove)
        }
        override val testValue = LocalModelsClient(statuses = { emptyMap() }, pick = { throw IOException() }, download = {}, remove = {})
    }
}

/** Where a downloaded model lives; null while the phone's storage isn't mounted. */
private fun downloadedFile(context: Context, source: LocalModel.Source.Download): File? =
    context.getExternalFilesDir(null)?.let { File(it, "$FOLDER/${source.fileName}") }

/** Throws [IOException] when the file is gone, or isn't a real file (a cloud drive streams one). */
internal fun openLocalModel(context: Context, model: LocalModel): ParcelFileDescriptor = when (val source = model.source) {
    is LocalModel.Source.Download ->
        ParcelFileDescriptor.open(downloadedFile(context, source) ?: throw FileNotFoundException(), ParcelFileDescriptor.MODE_READ_ONLY)
    is LocalModel.Source.PickedFile -> openPicked(context, Uri.parse(source.uri))
}

private fun openPicked(context: Context, uri: Uri): ParcelFileDescriptor {
    val descriptor = try {
        context.contentResolver.openFileDescriptor(uri, "r")
    } catch (error: SecurityException) {
        throw IOException(error)
    } catch (error: IllegalArgumentException) {
        throw IOException(error)
    } ?: throw FileNotFoundException()
    if (descriptor.statSize > 0) return descriptor
    descriptor.close()
    throw IOException("not a file on the phone")
}

private const val FOLDER = "models"
private const val MAGIC = "GGUF"
private const val PARTIAL = ".part"
/** Left free, so the phone doesn't run out of storage while it downloads. */
private const val SPARE_BYTES = 300_000_000L

private class LocalModelStore(private val context: Context) {
    private class Entry(val id: Long, val status: Int, val received: Long)

    private val downloads = context.getSystemService(DownloadManager::class.java)
    private val lock = Mutex()

    suspend fun statuses(picked: List<PickedModel>): Map<LocalModel, LocalModelsClient.Status> = withContext(Dispatchers.IO) {
        lock.withLock { (LocalModel.offered + picked.map { it.model }).associateWith(::status) }
    }

    suspend fun pick(uri: String): PickedModel = withContext(Dispatchers.IO) {
        val source = Uri.parse(uri)
        val (magic, size) = try {
            openPicked(context, source).use { descriptor ->
                val start = ByteArray(MAGIC.length)
                val count = FileInputStream(descriptor.fileDescriptor).read(start)
                String(start, 0, count.coerceAtLeast(0)) to descriptor.statSize
            }
        } catch (error: IOException) {
            AppLog.app.info { "local model file not readable: ${error.javaClass.simpleName}" }
            throw IOException(localized(R.string.system_local_model_not_on_phone))
        }
        if (magic != MAGIC) throw IOException(localized(R.string.system_local_model_not_gguf))
        try {
            context.contentResolver.takePersistableUriPermission(source, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            throw IOException(localized(R.string.system_local_model_not_on_phone))
        }
        AppLog.app.info { "local model file added: $size bytes" }
        PickedModel(uri, fileName(source), size)
    }

    private fun fileName(uri: Uri): String {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        return name ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
    }

    suspend fun download(model: LocalModel) = withContext(Dispatchers.IO) {
        lock.withLock {
            val source = model.source as? LocalModel.Source.Download ?: return@withLock
            val file = downloadedFile(context, source) ?: throw IOException(localized(R.string.system_local_model_no_storage))
            if (file.exists() || entries(source).any { it.status != DownloadManager.STATUS_FAILED }) return@withLock
            discard(source, file)
            val folder = checkNotNull(file.parentFile)
            folder.mkdirs()
            if (folder.usableSpace < model.byteCount + SPARE_BYTES) {
                val needed = android.text.format.Formatter.formatShortFileSize(context, model.byteCount + SPARE_BYTES)
                throw IOException(localized(R.string.system_local_model_no_space, needed))
            }
            downloads.enqueue(
                DownloadManager.Request(Uri.parse(source.url))
                    .setTitle(model.displayName)
                    .setDestinationInExternalFilesDir(context, null, "$FOLDER/${source.fileName}$PARTIAL"),
            )
            AppLog.app.info { "local model download started: ${model.id}" }
        }
    }

    suspend fun remove(model: LocalModel) = withContext(Dispatchers.IO) {
        lock.withLock {
            when (val source = model.source) {
                is LocalModel.Source.Download -> {
                    val file = downloadedFile(context, source) ?: return@withLock
                    discard(source, file)
                    file.delete()
                }
                is LocalModel.Source.PickedFile -> try {
                    context.contentResolver.releasePersistableUriPermission(Uri.parse(source.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) {
                    // Android already took it back with the file.
                }
            }
            AppLog.app.info { "local model removed: ${if (model.isPicked) "picked file" else model.id}" }
        }
    }

    private fun discard(source: LocalModel.Source.Download, file: File) {
        entries(source).forEach { downloads.remove(it.id) }
        partial(file).delete()
    }

    private fun partial(file: File) = File(file.path + PARTIAL)

    private fun status(model: LocalModel): LocalModelsClient.Status = when (val source = model.source) {
        is LocalModel.Source.Download -> status(model, source)
        is LocalModel.Source.PickedFile -> try {
            openLocalModel(context, model).close()
            LocalModelsClient.Status.Installed
        } catch (_: IOException) {
            LocalModelsClient.Status.Missing
        }
    }

    private fun status(model: LocalModel, source: LocalModel.Source.Download): LocalModelsClient.Status {
        val file = downloadedFile(context, source) ?: return LocalModelsClient.Status.Absent
        if (file.exists()) return LocalModelsClient.Status.Installed
        val entry = entries(source).maxByOrNull { it.id } ?: return LocalModelsClient.Status.Absent
        return when (entry.status) {
            DownloadManager.STATUS_SUCCESSFUL -> install(model, source, file)
            DownloadManager.STATUS_FAILED -> LocalModelsClient.Status.Failed
            else -> LocalModelsClient.Status.Downloading(
                (entry.received.toFloat() / model.byteCount).coerceIn(0f, 1f),
                isWaiting = entry.status != DownloadManager.STATUS_RUNNING,
            )
        }
    }

    private fun install(model: LocalModel, source: LocalModel.Source.Download, file: File): LocalModelsClient.Status {
        val partial = partial(file)
        val isIntact = partial.length() == model.byteCount && sha256(partial) == source.sha256
        AppLog.app.info { "local model downloaded: ${model.id}, intact $isIntact" }
        // Renamed first: removing the entry deletes the file it names.
        val isInstalled = isIntact && partial.renameTo(file)
        discard(source, file)
        return if (isInstalled) LocalModelsClient.Status.Installed else LocalModelsClient.Status.Failed
    }

    private fun entries(source: LocalModel.Source.Download): List<Entry> {
        val found = ArrayList<Entry>()
        downloads.query(DownloadManager.Query())?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val uri = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
            val status = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val received = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            while (cursor.moveToNext()) {
                if (cursor.getString(uri) == source.url) found += Entry(cursor.getLong(id), cursor.getInt(status), cursor.getLong(received))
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
