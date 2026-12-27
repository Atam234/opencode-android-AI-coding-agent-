// Runs the engine on a computer: local_engine_cli <model.gguf> <fast cores> <all cores> <max tokens> <message>...
#include "local_engine.h"

#include <cstdio>
#include <cstdlib>

int main(int argc, char ** argv) {
    if (argc < 6) return 2;
    FILE * file = fopen(argv[1], "rb");
    if (file == nullptr) return 1;
    const auto engine = LocalEngine::load(file, 2048, atoi(argv[2]), atoi(argv[3]));
    fclose(file);
    if (!engine) {
        puts("not a chat model");
        return 1;
    }
    std::vector<LocalEngine::Message> messages = {{"system", "You are a helpful coding assistant."}};
    for (int i = 5; i < argc; i++) {
        messages.push_back({"user", argv[i]});
        std::string reply;
        const auto stats = engine->generate(messages, atoi(argv[4]), [](int, int) {}, [&](const std::string & text) {
            reply += text;
            fputs(text.c_str(), stdout);
            fflush(stdout);
        });
        messages.push_back({"assistant", reply});
        printf("\n[outcome %d, prompt %d (%d reused) in %.2fs, reply %d in %.2fs, %d threads]\n", stats.outcome, stats.prompt_tokens,
               stats.reused_tokens, stats.prompt_seconds, stats.reply_tokens, stats.reply_seconds, stats.threads);
    }
}
