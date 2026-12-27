// Runs the engine on a computer: local_engine_cli <model.gguf> <fast cores> <all cores> <max tokens> <message>...
#include "local_engine.h"

#include <cstdio>
#include <cstdlib>

int main(int argc, char ** argv) {
    if (argc < 6) return 2;
    const auto engine = LocalEngine::load(argv[1], 2048, atoi(argv[2]), atoi(argv[3]));
    if (!engine) return 1;
    std::string prompt = "<|im_start|>system\nYou are a helpful coding assistant.<|im_end|>\n";
    for (int i = 5; i < argc; i++) {
        prompt += std::string("<|im_start|>user\n") + argv[i] + "<|im_end|>\n<|im_start|>assistant\n";
        std::string reply;
        const auto stats = engine->generate(prompt, atoi(argv[4]), [](int, int) {}, [&](const std::string & text) {
            reply += text;
            fputs(text.c_str(), stdout);
            fflush(stdout);
        });
        prompt += reply + "<|im_end|>\n";
        printf("\n[outcome %d, prompt %d (%d reused) in %.2fs, reply %d in %.2fs, %d threads]\n", stats.outcome, stats.prompt_tokens,
               stats.reused_tokens, stats.prompt_seconds, stats.reply_tokens, stats.reply_seconds, stats.threads);
    }
}
