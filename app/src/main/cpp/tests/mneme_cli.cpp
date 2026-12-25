// Drives the engine from a terminal: the same code as in the app, no Android.
//   mneme_cli chat  model.gguf [threads] < messages      (lines "role<TAB>text", "---" ends a turn)
//   mneme_cli bench model.gguf [threads]
//   mneme_cli count model.gguf "text"                  (into how many tokens it falls apart)
//   mneme_cli stt   model.bin vad.bin audio.wav [language]
//   mneme_cli vad   vad.bin audio.wav
#include <chrono>
#include <cstdio>
#include <cstring>
#include <iostream>
#include <string>

#include "backends.h"
#include "llm.h"
#include "log.h"
#include "stt.h"

using namespace mneme;

static std::string lib_dir() {
    const char * dir = std::getenv("MNEME_LIB_DIR");
    return dir ? dir : ".";
}

static int chat(const std::string & model, int threads) {
    LlmEngine engine;
    LlmConfig config;
    config.model_path = model;
    config.threads = threads;
    config.threads_batch = threads;
    std::string error;
    if (!engine.load(config, nullptr, error)) {
        std::fprintf(stderr, "load failed: %s\n", error.c_str());
        return 1;
    }
    const ModelInfo info = engine.info();
    std::printf("# %s | %s | ctx %d | threads %d/%d | %s\n", info.name.c_str(), info.description.c_str(), info.n_ctx,
                info.threads, info.threads_batch, info.device.c_str());

    std::vector<ChatMessage> messages;
    std::string line;
    SamplingConfig sampling;
    sampling.seed = 7;
    if (const char * n = std::getenv("MNEME_MAX_TOKENS")) {
        sampling.max_tokens = std::atoi(n);
    }
    const char * cancel_after = std::getenv("MNEME_CANCEL_AFTER");
    while (std::getline(std::cin, line)) {
        if (line != "---") {
            const size_t tab = line.find('\t');
            if (tab == std::string::npos) {
                messages.back().content += "\n" + line;
            } else {
                messages.push_back({line.substr(0, tab), line.substr(tab + 1)});
            }
            continue;
        }
        std::string answer;
        int pieces = 0;
        GenerateSink sink;
        sink.on_text = [&](const std::string & text) {
            answer += text;
            std::fwrite(text.data(), 1, text.size(), stdout);
            std::fflush(stdout);
            return !cancel_after || ++pieces < std::atoi(cancel_after);
        };
        const GenerateResult r = engine.generate(messages, sampling, sink);
        std::printf("\n# reason %d | prompt %d (reused %d) %.0f ms = %.1f t/s | output %d, %.1f t/s\n", (int) r.reason,
                    r.prompt_tokens, r.reused_tokens, r.prompt_ms,
                    (r.prompt_tokens - r.reused_tokens) * 1000.0 / std::max(1.0, r.prompt_ms), r.output_tokens,
                    r.output_tokens * 1000.0 / std::max(1.0, r.output_ms));
        messages.push_back({"assistant", answer});
    }
    return 0;
}

static int bench(const std::string & model, int threads) {
    LlmEngine engine;
    LlmConfig config;
    config.model_path = model;
    config.threads = threads;
    config.threads_batch = threads;
    std::string error;
    if (!engine.load(config, nullptr, error)) {
        std::fprintf(stderr, "load failed: %s\n", error.c_str());
        return 1;
    }
    const BenchResult r = engine.bench(256, 16);
    std::printf("prompt %.1f t/s, output %.1f t/s, greedy:", r.prompt_tps, r.output_tps);
    for (int t : r.greedy) {
        std::printf(" %d", t);
    }
    std::printf("\n");
    return 0;
}

static int count(const std::string & model, const std::string & text) {
    LlmEngine engine;
    LlmConfig config;
    config.model_path = model;
    std::string error;
    if (!engine.load(config, nullptr, error)) {
        std::fprintf(stderr, "load failed: %s\n", error.c_str());
        return 1;
    }
    std::printf("%d tokens, %zu bytes, %s\n", engine.count_tokens(text), text.size(), engine.info().name.c_str());
    return 0;
}

static int stt(const std::string & model, const std::string & vad, const std::string & audio, const std::string & lang) {
    SttEngine engine;
    if (!engine.load(model)) {
        std::fprintf(stderr, "load failed\n");
        return 1;
    }
    SttConfig config;
    config.audio_path = audio;
    config.vad_model_path = vad;
    config.language = lang;
    SttSink sink;
    float last = 0;
    bool monotonic = true;
    sink.on_progress = [&](float p) {
        monotonic = monotonic && p >= last - 1e-4f && p <= 1.0001f;
        last = p;
    };
    sink.on_speech = [&](const std::vector<Span> & spans) {
        for (const Span & s : spans) {
            std::printf("# speech %.2f - %.2f\n", s.begin / 16000.0, s.end / 16000.0);
        }
    };
    sink.on_segment = [&](const Segment & s) {
        std::printf("[%7.2f - %7.2f] ns=%.2f p=%.2f ", s.t0_ms / 1000.0, s.t1_ms / 1000.0, s.no_speech, s.confidence);
        for (const Word & w : s.words) {
            std::printf("%s", w.text.c_str());
        }
        std::printf("\n");
        if (std::getenv("MNEME_WORDS")) {
            for (const Word & w : s.words) {
                std::printf("      %7.2f %7.2f%s\n", w.t0_ms / 1000.0, w.t1_ms / 1000.0, w.text.c_str());
            }
        }
    };
    const auto t = std::chrono::steady_clock::now();
    const SttResult r = engine.transcribe(config, sink);
    std::printf("# ok %d language %s segments %d progress %.2f %s, %.1f s\n", r.ok, r.language.c_str(), r.segments, last,
                monotonic ? "monotonic" : "NOT MONOTONIC",
                std::chrono::duration<double>(std::chrono::steady_clock::now() - t).count());
    return r.ok ? 0 : 1;
}

int main(int argc, char ** argv) {
    redirect_library_logs();
    if (argc < 3 || !load_cpu_backend(lib_dir())) {
        std::fprintf(stderr, "usage: mneme_cli chat|bench|count|stt|vad ...\n");
        return 2;
    }
    llama_backend_init();
    const std::string mode = argv[1];
    if (mode == "chat") {
        return chat(argv[2], argc > 3 ? std::atoi(argv[3]) : 4);
    }
    if (mode == "bench") {
        return bench(argv[2], argc > 3 ? std::atoi(argv[3]) : 4);
    }
    if (mode == "count" && argc > 3) {
        return count(argv[2], argv[3]);
    }
    if (mode == "stt" && argc > 4) {
        return stt(argv[2], argv[3], argv[4], argc > 5 ? argv[5] : "");
    }
    if (mode == "vad" && argc > 3) {
        SttEngine engine;
        std::vector<Span> spans;
        if (!engine.detect_speech(argv[3], argv[2], spans)) {
            return 1;
        }
        for (const Span & s : spans) {
            std::printf("%.2f %.2f\n", s.begin / 16000.0, s.end / 16000.0);
        }
        return 0;
    }
    return 2;
}
