#include "local_engine.h"

#include <jni.h>
#include <unistd.h>

#include <exception>

namespace {

LocalEngine * engine_of(jlong handle) { return reinterpret_cast<LocalEngine *>(handle); }

std::string bytes_of(JNIEnv * env, jbyteArray array) {
    const jsize size = env->GetArrayLength(array);
    std::string text(size, '\0');
    env->GetByteArrayRegion(array, 0, size, reinterpret_cast<jbyte *>(text.data()));
    return text;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_ai_opencode_feature_system_localai_NativeEngine_load(JNIEnv *, jclass, jint descriptor, jint context, jint fast_cores, jint all_cores) {
    // The caller keeps its descriptor; the model's memory map outlives both.
    const int copy = dup(descriptor);
    FILE * file = copy < 0 ? nullptr : fdopen(copy, "rb");
    if (file == nullptr) {
        if (copy >= 0) close(copy);
        return 0;
    }
    rewind(file);
    jlong handle = 0;
    try {
        handle = reinterpret_cast<jlong>(LocalEngine::load(file, context, fast_cores, all_cores).release());
    } catch (const std::exception &) {
    }
    fclose(file);
    return handle;
}

JNIEXPORT void JNICALL
Java_ai_opencode_feature_system_localai_NativeEngine_free(JNIEnv *, jclass, jlong handle) {
    delete engine_of(handle);
}

JNIEXPORT void JNICALL
Java_ai_opencode_feature_system_localai_NativeEngine_stop(JNIEnv *, jclass, jlong handle) {
    engine_of(handle)->stop();
}

JNIEXPORT jint JNICALL
Java_ai_opencode_feature_system_localai_NativeEngine_countTokens(JNIEnv * env, jclass, jlong handle, jbyteArray text) {
    return engine_of(handle)->count_tokens(bytes_of(env, text));
}

/** texts[0] is the system message; from_user tells the others apart. Returns [outcome, prompt tokens, reused tokens, reply tokens, prompt ms, reply ms, threads] */
JNIEXPORT jintArray JNICALL
Java_ai_opencode_feature_system_localai_NativeEngine_generate(JNIEnv * env, jclass, jlong handle, jobjectArray texts, jbooleanArray from_user, jint max_tokens, jobject listener) {
    LocalEngine * engine = engine_of(handle);
    const jclass type = env->GetObjectClass(listener);
    const jmethodID on_prompt = env->GetMethodID(type, "onPrompt", "(II)V");
    const jmethodID on_text = env->GetMethodID(type, "onText", "([B)V");
    std::vector<LocalEngine::Message> messages;
    std::vector<jboolean> is_user(env->GetArrayLength(from_user));
    env->GetBooleanArrayRegion(from_user, 0, static_cast<jsize>(is_user.size()), is_user.data());
    for (jsize i = 0; i < env->GetArrayLength(texts); i++) {
        const auto text = static_cast<jbyteArray>(env->GetObjectArrayElement(texts, i));
        messages.push_back({i == 0 ? "system" : is_user[i] ? "user" : "assistant", bytes_of(env, text)});
        env->DeleteLocalRef(text);
    }
    LocalEngine::Stats stats;
    try {
        stats = engine->generate(
            messages, max_tokens,
            [&](int read, int total) {
                env->CallVoidMethod(listener, on_prompt, read, total);
                if (env->ExceptionCheck()) engine->stop();
            },
            [&](const std::string & text) {
                if (env->ExceptionCheck()) return;
                const auto size = static_cast<jsize>(text.size());
                const jbyteArray bytes = env->NewByteArray(size);
                if (bytes == nullptr) return engine->stop();
                env->SetByteArrayRegion(bytes, 0, size, reinterpret_cast<const jbyte *>(text.data()));
                env->CallVoidMethod(listener, on_text, bytes);
                env->DeleteLocalRef(bytes);
                if (env->ExceptionCheck()) engine->stop();
            });
    } catch (const std::exception &) {
        stats.outcome = -1;
    }
    if (env->ExceptionCheck()) return nullptr;
    const jint values[] = {
        stats.outcome, stats.prompt_tokens, stats.reused_tokens, stats.reply_tokens,
        static_cast<jint>(stats.prompt_seconds * 1000), static_cast<jint>(stats.reply_seconds * 1000), stats.threads,
    };
    const jintArray result = env->NewIntArray(7);
    if (result != nullptr) env->SetIntArrayRegion(result, 0, 7, values);
    return result;
}

}  // extern "C"
