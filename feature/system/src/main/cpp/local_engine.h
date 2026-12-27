#pragma once

#include "llama.h"

#include <atomic>
#include <cstdio>
#include <functional>
#include <memory>
#include <string>
#include <vector>

/** One GGUF model and one conversation's evaluated tokens. Everything but stop() runs on one thread. */
class LocalEngine {
public:
    struct Stats {
        int prompt_tokens = 0;
        int reused_tokens = 0;
        int reply_tokens = 0;
        double prompt_seconds = 0;
        double reply_seconds = 0;
        int threads = 0;
        /** 0 finished, 1 stopped, 2 reached the length limit, 3 kept repeating itself, -1 failed. */
        int outcome = 0;
    };

    struct Message {
        std::string role;
        std::string text;
    };

    /** Null when the file isn't a chat model llama.cpp knows, or memory runs out. The caller closes file. */
    static std::unique_ptr<LocalEngine> load(FILE * file, int context, int fast_cores, int all_cores);
    ~LocalEngine();

    LocalEngine(const LocalEngine &) = delete;
    LocalEngine & operator=(const LocalEngine &) = delete;

    int count_tokens(const std::string & text) const;

    /** Whole UTF-8 characters go to on_text; on_prompt gets the tokens read so far and how many there are. */
    Stats generate(const std::vector<Message> & messages, int max_tokens,
                   const std::function<void(int, int)> & on_prompt,
                   const std::function<void(const std::string &)> & on_text);

    /** Ends the reply in progress, from any thread. */
    void stop() { stopped = true; }

private:
    LocalEngine() = default;

    /** The conversation in the format the model was trained on. */
    std::string format(const std::vector<Message> & messages) const;
    std::vector<llama_token> tokenize(const std::string & text) const;
    int decode(const llama_token * tokens, int count);
    void use_threads(int count);
    void tune(double seconds);

    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    llama_sampler * sampler = nullptr;
    llama_batch_ext * batch = nullptr;
    ggml_threadpool * pool = nullptr;
    const llama_vocab * vocab = nullptr;
    /** The tokens in the context, so the next prompt only reads what's new. */
    std::vector<llama_token> evaluated;
    std::atomic<bool> stopped{false};

    int threads = 0;
    std::vector<int> thread_options;
    std::vector<double> option_seconds;
    size_t option = 0;
    int option_samples = 0;
};
