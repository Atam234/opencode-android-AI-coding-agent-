#include "local_engine.h"

#include "ggml-cpu.h"

#include <algorithm>
#include <chrono>

namespace {

constexpr int kReadChunk = 64;
constexpr int kTuneSamples = 6;

double now_seconds() {
    using namespace std::chrono;
    return duration<double>(steady_clock::now().time_since_epoch()).count();
}

/** How much of text ends on a whole UTF-8 character. */
size_t complete_utf8(const std::string & text) {
    size_t start = text.size();
    for (int back = 0; back < 4 && start > 0; back++) {
        const auto byte = static_cast<unsigned char>(text[--start]);
        if ((byte & 0xC0) == 0x80) continue;
        const size_t length = byte < 0x80 ? 1 : byte >= 0xF0 ? 4 : byte >= 0xE0 ? 3 : 2;
        return start + length <= text.size() ? text.size() : start;
    }
    return text.size();
}

}  // namespace

std::unique_ptr<LocalEngine> LocalEngine::load(const std::string & path, int context, int fast_cores, int all_cores) {
    static const bool initialized = [] {
        llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
        llama_backend_init();
        return true;
    }();
    (void) initialized;

    std::unique_ptr<LocalEngine> engine(new LocalEngine());

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    engine->model = llama_model_load_from_file(path.c_str(), model_params);
    if (engine->model == nullptr) return nullptr;
    engine->vocab = llama_model_get_vocab(engine->model);

    llama_context_params params = llama_context_default_params();
    params.n_ctx = context;
    params.n_batch = kReadChunk;
    params.n_ubatch = kReadChunk;
    params.n_threads = fast_cores;
    params.n_threads_batch = fast_cores;
    params.no_perf = true;
    params.abort_callback = [](void * data) { return static_cast<LocalEngine *>(data)->stopped.load(); };
    params.abort_callback_data = engine.get();
    engine->ctx = llama_init_from_model(engine->model, params);
    if (engine->ctx == nullptr) return nullptr;
    engine->batch = llama_batch_ext_init(engine->ctx);

    ggml_threadpool_params pool_params = ggml_threadpool_params_default(std::max(fast_cores, all_cores));
    engine->pool = ggml_threadpool_new(&pool_params);
    if (engine->pool != nullptr) llama_attach_threadpool(engine->ctx, engine->pool, engine->pool);

    // Close to greedy: a small model writes better code that way, and the penalty stops its loops.
    engine->sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_penalties(llama_vocab_n_tokens(engine->vocab), 64, 1.05f, 0, 0));
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_top_k(20));
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_top_p(0.8f, 1));
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_temp(0.3f));
    llama_sampler_chain_add(engine->sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    engine->thread_options = {fast_cores};
    if (all_cores > fast_cores) engine->thread_options.push_back(all_cores);
    engine->use_threads(fast_cores);
    return engine;
}

LocalEngine::~LocalEngine() {
    if (sampler != nullptr) llama_sampler_free(sampler);
    if (batch != nullptr) llama_batch_ext_free(batch);
    if (ctx != nullptr) llama_free(ctx);
    if (pool != nullptr) ggml_threadpool_free(pool);
    if (model != nullptr) llama_model_free(model);
}

std::vector<llama_token> LocalEngine::tokenize(const std::string & text) const {
    const int size = static_cast<int>(text.size());
    std::vector<llama_token> tokens(size + 8);
    const int count = llama_tokenize(vocab, text.data(), size, tokens.data(), static_cast<int>(tokens.size()), true, true);
    tokens.resize(std::max(count, 0));
    return tokens;
}

int LocalEngine::count_tokens(const std::string & text) const {
    return static_cast<int>(tokenize(text).size());
}

void LocalEngine::use_threads(int count) {
    threads = count;
    llama_set_n_threads(ctx, count, count);
}

int LocalEngine::decode(const llama_token * tokens, int count) {
    const auto start = static_cast<llama_pos>(evaluated.size());
    llama_batch_ext_clear(batch);
    for (int i = 0; i < count; i++) {
        const int index = llama_batch_ext_add_token(batch, 0, tokens[i]);
        const llama_pos position = start + i;
        llama_batch_ext_set_pos(batch, index, &position);
    }
    llama_batch_ext_set_output_logits(batch, count - 1, true);
    const int result = llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch);
    if (result == 0) {
        evaluated.insert(evaluated.end(), tokens, tokens + count);
    } else {
        llama_memory_seq_rm(llama_get_memory(ctx), 0, start, -1);
    }
    return result;
}

/** The first reply tries each thread count for a few tokens; whether slow cores help depends on the chip. */
void LocalEngine::tune(double seconds) {
    if (option >= thread_options.size()) return;
    if (option_samples == 0) option_seconds.push_back(seconds);
    else option_seconds[option] = std::min(option_seconds[option], seconds);
    if (++option_samples < kTuneSamples) return;
    option_samples = 0;
    if (++option < thread_options.size()) {
        use_threads(thread_options[option]);
    } else {
        const auto best = std::min_element(option_seconds.begin(), option_seconds.end());
        use_threads(thread_options[best - option_seconds.begin()]);
    }
}

LocalEngine::Stats LocalEngine::generate(const std::string & prompt, int max_tokens,
                                         const std::function<void(int, int)> & on_prompt,
                                         const std::function<void(const std::string &)> & on_text) {
    Stats stats;
    stopped = false;
    const auto tokens = tokenize(prompt);
    const int total = static_cast<int>(tokens.size());
    const int context = static_cast<int>(llama_n_ctx(ctx));
    stats.prompt_tokens = total;
    if (total == 0 || total >= context) {
        stats.outcome = -1;
        return stats;
    }

    size_t shared = 0;
    while (shared < evaluated.size() && shared < tokens.size() && evaluated[shared] == tokens[shared]) shared++;
    // The last token is always read again: its logits pick the reply's first token.
    if (shared == tokens.size()) shared--;
    llama_memory_seq_rm(llama_get_memory(ctx), 0, static_cast<llama_pos>(shared), -1);
    evaluated.resize(shared);
    stats.reused_tokens = static_cast<int>(shared);
    llama_sampler_reset(sampler);

    double started = now_seconds();
    for (int read = static_cast<int>(shared); read < total;) {
        on_prompt(read, total);
        const int count = std::min(kReadChunk, total - read);
        const int result = decode(tokens.data() + read, count);
        if (result != 0) {
            stats.outcome = stopped ? 1 : -1;
            return stats;
        }
        read += count;
    }
    stats.prompt_seconds = now_seconds() - started;

    std::string pending;
    started = now_seconds();
    const int limit = std::min(max_tokens, context - total);
    while (true) {
        if (stopped) {
            stats.outcome = 1;
            break;
        }
        const llama_token token = llama_sampler_sample(sampler, ctx, -1);
        if (llama_vocab_is_eog(vocab, token)) break;

        char piece[256];
        const int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length > 0) pending.append(piece, length);
        stats.reply_tokens++;
        const size_t whole = complete_utf8(pending);
        if (whole > 0) {
            on_text(pending.substr(0, whole));
            pending.erase(0, whole);
        }
        if (stats.reply_tokens >= limit) {
            stats.outcome = 2;
            break;
        }

        const double before = now_seconds();
        if (decode(&token, 1) != 0) {
            stats.outcome = stopped ? 1 : -1;
            break;
        }
        tune(now_seconds() - before);
    }
    stats.reply_seconds = now_seconds() - started;
    stats.threads = threads;
    return stats;
}
