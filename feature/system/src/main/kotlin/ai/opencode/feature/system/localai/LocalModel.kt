package ai.opencode.feature.system.localai

import ai.opencode.feature.system.R
import androidx.annotation.StringRes
import kotlinx.serialization.Serializable

/** A chat model that runs on the phone, from a GGUF file. */
data class LocalModel(
    val id: String,
    val displayName: String,
    val byteCount: Long,
    val source: Source,
) {
    sealed interface Source {
        /** Offered by the app, from its maker's own Hugging Face repository. */
        data class Download(val url: String, val sha256: String, @StringRes val summary: Int) : Source {
            val fileName: String get() = url.substringAfterLast('/')
        }

        /** A file the person picked, read where it is. */
        data class PickedFile(val uri: String) : Source
    }

    val isPicked: Boolean get() = source is Source.PickedFile

    companion object {
        val Small = LocalModel(
            id = "qwen2.5-coder-0.5b",
            displayName = "Qwen2.5 Coder 0.5B",
            byteCount = 428_730_240,
            source = Source.Download(
                url = "https://huggingface.co/Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-0.5b-instruct-q4_0.gguf",
                sha256 = "9739055e046d62a937e5b7879012209ef40ebea8a1569a96028de491f3f091d5",
                summary = R.string.system_local_model_small_summary,
            ),
        )
        val Medium = LocalModel(
            id = "qwen2.5-coder-1.5b",
            displayName = "Qwen2.5 Coder 1.5B",
            byteCount = 1_066_227_264,
            source = Source.Download(
                url = "https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-1.5b-instruct-q4_0.gguf",
                sha256 = "aa8353e0d0fca3a0041828701e90db7635197400f040676d11d7798665fa316e",
                summary = R.string.system_local_model_medium_summary,
            ),
        )
        val offered = listOf(Small, Medium)
    }
}

/** A picked model file, as it's remembered. */
@Serializable
data class PickedModel(val uri: String, val fileName: String, val byteCount: Long) {
    val model: LocalModel
        get() = LocalModel(uri, fileName.removeSuffix(".gguf"), byteCount, LocalModel.Source.PickedFile(uri))
}
