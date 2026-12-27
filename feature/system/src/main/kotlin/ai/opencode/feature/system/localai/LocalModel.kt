package ai.opencode.feature.system.localai

import ai.opencode.feature.system.R
import androidx.annotation.StringRes

/** A model that runs on the phone: a GGUF file from its maker's own Hugging Face repository. */
enum class LocalModel(
    val id: String,
    val displayName: String,
    @StringRes val summary: Int,
    val byteCount: Long,
    val sha256: String,
    private val repository: String,
    val fileName: String,
) {
    Small(
        id = "qwen2.5-coder-0.5b",
        displayName = "Qwen2.5 Coder 0.5B",
        summary = R.string.system_local_model_small_summary,
        byteCount = 428_730_240,
        sha256 = "9739055e046d62a937e5b7879012209ef40ebea8a1569a96028de491f3f091d5",
        repository = "Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF",
        fileName = "qwen2.5-coder-0.5b-instruct-q4_0.gguf",
    ),
    Medium(
        id = "qwen2.5-coder-1.5b",
        displayName = "Qwen2.5 Coder 1.5B",
        summary = R.string.system_local_model_medium_summary,
        byteCount = 1_066_227_264,
        sha256 = "aa8353e0d0fca3a0041828701e90db7635197400f040676d11d7798665fa316e",
        repository = "Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF",
        fileName = "qwen2.5-coder-1.5b-instruct-q4_0.gguf",
    ),
    ;

    val url: String get() = "https://huggingface.co/$repository/resolve/main/$fileName"

    companion object {
        fun find(id: String?): LocalModel? = entries.firstOrNull { it.id == id }
    }
}
