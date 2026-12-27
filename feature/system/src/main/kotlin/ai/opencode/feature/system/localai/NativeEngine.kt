package ai.opencode.feature.system.localai

import androidx.annotation.Keep

/** `local_engine_jni.cpp`: llama.cpp behind a handle. Text crosses as UTF-8, since JNI strings can't hold every emoji. */
internal object NativeEngine {
    /** Called on the thread that runs [generate]; throwing ends the reply. */
    @Keep
    interface Listener {
        fun onPrompt(read: Int, total: Int)
        fun onText(text: ByteArray)
    }

    /** False where the app ships no engine (an x86 emulator). */
    val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("opencode_local_ai")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @JvmStatic external fun load(descriptor: Int, context: Int, fastCores: Int, allCores: Int): Long
    @JvmStatic external fun free(handle: Long)
    @JvmStatic external fun stop(handle: Long)
    @JvmStatic external fun countTokens(handle: Long, text: ByteArray): Int
    /** [texts] starts with the system message. Returns [outcome, prompt tokens, reused tokens, reply tokens, prompt ms, reply ms, threads] */
    @JvmStatic external fun generate(handle: Long, texts: Array<ByteArray>, isFromUser: BooleanArray, maxTokens: Int, listener: Listener): IntArray
}
