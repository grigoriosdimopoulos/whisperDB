// Drives the engine from a terminal: the same code as in the app, no Android.
//   mneme_cli chat  model.gguf [threads] < messages      (lines "role<TAB>text", "---" ends a turn)
//   mneme_cli bench model.gguf [threads]
//   mneme_cli count model.gguf "text"                  (into how many tokens it falls apart)
//   mneme_cli stt   model.bin vad.bin audio.wav [language]
//   mneme_cli vad   vad.bin audio.wav                  (from where to where somebody speaks)
//   mneme_cli stop  model vad.bin short.wav long.wav   (a wish to stop reaches the work it is meant for, and no other)
//   mneme_cli voice vad.bin audio.wav                  (how likely it is, for every 32 ms)
//   mneme_cli hear  model.gguf audio.wav [language] [encoder-output.bin]   (one piece, every reading of it)
//   mneme_cli try   model.gguf language "beams,word,name" ... -- a.wav b.wav ...
//                   (all readings for every setting; the sound is listened to only once)
//   mneme_cli weigh model.gguf < lines                 (how likely is each line as text: log-probability, tokens)
//   mneme_cli judge model.gguf < lines                 (the same as the app does it: each line after what stands in the first one)
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iostream>
#include <string>
#include <thread>

#include "backends.h"
#include "cohere.h"
#include "llama.h"
#include "llm.h"
#include "log.h"
#include "stt.h"
#include "whisper.h"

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
    if (const char * folder = std::getenv("MNEME_LEXICON")) {
        config.lexicon_paths = {std::string(folder) + "/el-words.bin", std::string(folder) + "/el-spoken.bin"};
    }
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
    sampling.seed = std::getenv("MNEME_SEED") ? (uint32_t) std::atoi(std::getenv("MNEME_SEED")) : 7;  // the same words every time
    if (const char * n = std::getenv("MNEME_MAX_TOKENS")) {
        sampling.max_tokens = std::atoi(n);
    }
    if (const char * t = std::getenv("MNEME_TEMPERATURE")) {
        sampling.temperature = (float) std::atof(t);
    }
    if (const char * p = std::getenv("MNEME_REPEAT_PENALTY")) {
        sampling.repeat_penalty = (float) std::atof(p);
    }
    const char * cancel_after = std::getenv("MNEME_CANCEL_AFTER");
    while (std::getline(std::cin, line)) {
        if (line == "===") {  // a new conversation
            messages.clear();
            continue;
        }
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
    std::string error;
    if (!engine.load(model, std::getenv("MNEME_LIGHT") != nullptr, error)) {
        std::fprintf(stderr, "load failed: %s\n", error.c_str());
        return 1;
    }
    SttConfig config;
    config.audio_path = audio;
    config.vad_model_path = vad;
    config.language = lang;
    if (const char * folder = std::getenv("MNEME_LEXICON")) {
        config.lexicon_paths = {std::string(folder) + "/el-words.bin", std::string(folder) + "/el-spoken.bin"};
    }
    if (const char * beams = std::getenv("MNEME_BEAMS")) {
        config.beams = std::atoi(beams);
    }
    if (const char * price = std::getenv("MNEME_PRICE")) {  // "4,2": an unknown word, an unknown name
        std::sscanf(price, "%f,%f", &config.price.word, &config.price.name);
    }
    if (const char * pieces = std::getenv("MNEME_PIECES")) {  // a file with the begin and the end of a piece in every line, in samples
        std::ifstream in(pieces);
        for (Span piece; in >> piece.begin >> piece.end;) {
            config.pieces.push_back(piece);
        }
    }
    config.doubts = std::getenv("MNEME_DOUBTS") != nullptr;  // the other readings as well, with a ~ in front
    SttSink sink;
    float last = 0;
    bool monotonic = true;
    sink.on_progress = [&](float p) {
        monotonic = monotonic && p >= last - 1e-4f && p <= 1.0001f;
        last = p;
    };
    sink.on_again = [&] {
        std::printf("# not a word: listening to all of it again\n");
        last = 0;
    };
    sink.on_speech = [&](const std::vector<Span> & spans) {
        for (const Span & s : spans) {
            std::printf("# speech %.2f - %.2f\n", s.begin / 16000.0, s.end / 16000.0);
        }
    };
    sink.on_segment = [&](const Segment & s) {
        if (config.doubts) {
            std::printf("%s%d/%d %.2f ", s.reading ? "~" : "", s.piece, s.reading, s.score);
        }
        std::printf("[%7.2f - %7.2f] ns=%.2f p=%.2f ", s.t0_ms / 1000.0, s.t1_ms / 1000.0, s.no_speech, s.confidence);
        for (const Word & w : s.words) {
            std::printf("%s", w.text.c_str());
        }
        std::printf("\n");
        if (std::getenv("MNEME_WORDS")) {
            for (const Word & w : s.words) {
                std::printf("      %7.2f %7.2f %4.2f%s%s\n", w.t0_ms / 1000.0, w.t1_ms / 1000.0, w.confidence,
                            w.text.c_str(), w.strange ? "   ?" : "");
            }
        }
    };
    const auto t = std::chrono::steady_clock::now();
    const SttResult r = engine.transcribe(config, sink);
    const Heard & h = r.heard;
    std::printf("# heard: %.1f of %.1f s given to the model in %d pieces (%d without a word), detector: voice in %.1f s, "
                "no sound in %.1f s, quiet %.0f dB, voices %.0f dB, %s%s%s, %d words\n",
                h.listened_ms / 1000.0, h.total_ms / 1000.0, h.pieces, h.wordless, h.voice_ms / 1000.0,
                h.silent_ms / 1000.0, h.quiet_db, h.voice_db, h.clear ? "clear" : "not clear",
                h.drowned ? ", noise as loud as the voices" : "", h.twice ? ", listened twice" : "", h.words);
    if (!r.ok && !r.cancelled) {
        std::printf("# nothing was written: %s\n", r.problem.c_str());
    }
    std::printf("# ok %d language %s segments %d progress %.2f %s, %.1f s\n", r.ok, r.language.c_str(), r.segments, last,
                monotonic ? "monotonic" : "NOT MONOTONIC",
                std::chrono::duration<double>(std::chrono::steady_clock::now() - t).count());
    return r.ok ? 0 : 1;
}

// How likely somebody speaks, for every 32 ms.
// A wish to stop carries the ticket of the work it means. It may come before that work
// has begun, and it may come when the next piece of work is already running.
static int stop(const std::string & model, const std::string & vad, const std::string & brief, const std::string & lengthy) {
    using Clock = std::chrono::steady_clock;
    const auto seconds = [](Clock::time_point t) { return std::chrono::duration<double>(Clock::now() - t).count(); };
    SttEngine engine;
    std::string error;
    if (!engine.load(model, std::getenv("MNEME_LIGHT") != nullptr, error)) {
        std::fprintf(stderr, "load failed: %s\n", error.c_str());
        return 1;
    }
    int failures = 0;
    const auto check = [&](bool ok, const char * what) {
        std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
        failures += ok ? 0 : 1;
    };
    int segments = 0;
    SttSink sink;
    sink.on_segment = [&](const Segment &) { ++segments; };
    const auto work = [&](int64_t ticket, const std::string & audio) {
        SttConfig config;
        config.audio_path = audio;
        config.vad_model_path = vad;
        config.language = "el";
        config.ticket = ticket;
        segments = 0;
        return engine.transcribe(config, sink);
    };
    const auto later = [&](int64_t ticket) {
        return std::thread([&engine, ticket] {
            std::this_thread::sleep_for(std::chrono::milliseconds(1500));
            engine.cancel(ticket);
        });
    };

    engine.cancel(7);
    auto t = Clock::now();
    SttResult r = work(7, lengthy);
    check(r.cancelled && !r.ok && segments == 0 && seconds(t) < 1, "a wish that came before the work stops it at once");

    engine.cancel(7);
    engine.cancel(3);
    r = work(8, brief);
    check(r.ok && !r.cancelled && segments > 0, "a wish for work that is over does not stop the next");

    engine.cancel(10);
    r = work(9, brief);
    check(r.ok && segments > 0, "nor does a wish for work that is still to come");
    r = work(10, brief);
    check(r.cancelled && segments == 0, "which is stopped when its turn comes");
    r = work(10, brief);
    check(r.ok && segments > 0, "and only once");

    std::thread wish = later(11);
    t = Clock::now();
    r = work(11, lengthy);
    const double took = seconds(t);
    wish.join();
    check(r.cancelled && !r.ok && took < 12, "a wish in the middle of the work stops it");

    wish = later(11);
    r = work(12, brief);
    wish.join();
    check(r.ok && segments > 0, "a wish for other work does not");

    engine.cancel();
    r = work(0, brief);
    check(r.ok && segments > 0, "work without a ticket goes on after everything was stopped");
    std::printf(failures == 0 ? "all passed\n" : "%d failed\n", failures);
    return failures == 0 ? 0 : 1;
}

static int voice(const std::string & model, const std::string & audio) {
    whisper_vad_context_params params = whisper_vad_default_context_params();
    params.use_gpu = false;
    params.n_threads = 1;
    whisper_vad_context * vad = whisper_vad_init_from_file_with_params(model.c_str(), params);
    WavReader wav;
    std::vector<float> pcm;
    if (!vad || !wav.open(audio) || wav.read(0, wav.samples(), pcm) <= 0 || !whisper_vad_detect_speech(vad, pcm.data(), (int) pcm.size())) {
        return 1;
    }
    for (int i = 0; i < whisper_vad_n_probs(vad); ++i) {
        std::printf("%.3f\n", whisper_vad_probs(vad)[i]);
    }
    whisper_vad_free(vad);
    return 0;
}

static int hear(const std::string & model, const std::string & audio, const std::string & lang, const char * dump) {
    using Clock = std::chrono::steady_clock;
    const auto ms = [](Clock::time_point t) { return std::chrono::duration<double, std::milli>(Clock::now() - t).count(); };
    CohereModel cohere;
    std::string error;
    auto t = Clock::now();
    if (!CohereModel::recognises(model) || !cohere.load(model, std::getenv("MNEME_THREADS") ? std::atoi(std::getenv("MNEME_THREADS")) : 4, std::getenv("MNEME_LIGHT") != nullptr, error)) {
        std::fprintf(stderr, "load failed: %s\n", error.c_str());
        return 1;
    }
    std::printf("# %s, loaded in %.0f ms\n", cohere.name().c_str(), ms(t));
    WavReader wav;
    std::vector<float> pcm;
    if (!wav.open(audio) || wav.read(0, cohere.max_samples(), pcm) <= 0) {
        return 1;
    }
    Lexicon lexicon;
    ReadOptions options;
    options.language = lang;
    if (const char * folder = std::getenv("MNEME_LEXICON")) {
        lexicon.add_file(std::string(folder) + "/el-words.bin");
        lexicon.add_file(std::string(folder) + "/el-spoken.bin");
        options.lexicon = &lexicon;
        options.price = {4, 2};
    }
    if (const char * beams = std::getenv("MNEME_BEAMS")) {
        options.beams = std::atoi(beams);
    }
    t = Clock::now();
    if (!cohere.listen(pcm.data(), (int64_t) pcm.size())) {
        return 1;
    }
    const double heard = ms(t);
    std::vector<Reading> readings;
    std::vector<HeardWord> words;
    t = Clock::now();
    if (!cohere.read(options, readings)) {
        return 1;
    }
    const double read = ms(t);
    t = Clock::now();
    cohere.words(readings.front(), options, words);
    std::printf("# %.1f s of sound: listened %.0f ms, wrote %zu tokens in %.0f ms, timed %.0f ms\n", pcm.size() / 16000.0,
                heard, readings.front().tokens.size(), read, ms(t));
    for (const Reading & r : readings) {
        std::printf("%8.4f %8.2f %5.1f %s\n", r.score, r.acoustic, r.price, r.text.c_str());
    }
    for (const HeardWord & w : words) {
        std::printf("  %6.2f %6.2f %4.2f %s\n", w.t0_ms / 1000.0, w.t1_ms / 1000.0, w.confidence, w.text.c_str());
    }
    if (dump) {
        std::vector<float> out;
        int frames = 0;
        int width = 0;
        cohere.encoded(out, frames, width);
        FILE * f = std::fopen(dump, "wb");
        std::fwrite(out.data(), sizeof(float), out.size(), f);
        std::fclose(f);
        std::printf("# encoder: %d x %d\n", frames, width);
    }
    return 0;
}

static int try_settings(const std::string & model, const std::string & lang, int argc, char ** argv) {
    std::vector<std::string> settings;
    std::vector<std::string> files;
    bool behind = false;
    for (int i = 0; i < argc; ++i) {
        if (std::strcmp(argv[i], "--") == 0) {
            behind = true;
        } else {
            (behind ? files : settings).push_back(argv[i]);
        }
    }
    CohereModel cohere;
    std::string error;
    if (!cohere.load(model, std::getenv("MNEME_THREADS") ? std::atoi(std::getenv("MNEME_THREADS")) : 4, std::getenv("MNEME_LIGHT") != nullptr, error)) {
        std::fprintf(stderr, "load failed: %s\n", error.c_str());
        return 1;
    }
    Lexicon lexicon;
    if (const char * folder = std::getenv("MNEME_LEXICON")) {
        lexicon.add_file(std::string(folder) + "/el-words.bin");
        lexicon.add_file(std::string(folder) + "/el-spoken.bin");
    }
    for (const std::string & file : files) {
        WavReader wav;
        std::vector<float> pcm;
        if (!wav.open(file) || wav.read(0, wav.samples(), pcm) <= 0) {
            return 1;
        }
        const std::string name = file.substr(file.rfind('/') + 1);
        int piece = 0;
        std::vector<Span> pieces;
        cut_pieces(pcm, {0, (int64_t) pcm.size()}, cohere.max_samples(), pieces);
        for (const Span & span : pieces) {
            if (!cohere.listen(pcm.data() + span.begin, span.end - span.begin)) {
                return 1;
            }
            for (const std::string & setting : settings) {
                ReadOptions options;
                options.language = lang;
                std::sscanf(setting.c_str(), "%d,%f,%f", &options.beams, &options.price.word, &options.price.name);
                options.lexicon = options.price.word > 0 ? &lexicon : nullptr;
                std::vector<Reading> readings;
                cohere.read(options, readings);
                int rank = 0;
                for (const Reading & r : readings) {
                    std::printf("%s\t%s\t%d\t%d\t%.2f\t%.4f\t%.3f\t%.1f\t%zu\t%s\n", setting.c_str(), name.c_str(), piece,
                                rank++, span.begin / 16000.0, r.score, r.acoustic, r.price, r.tokens.size(), r.text.c_str());
                }
            }
            std::fflush(stdout);
            ++piece;
        }
    }
    return 0;
}

static int weigh(const std::string & path) {
    llama_model_params mp = llama_model_default_params();
    llama_model * model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) {
        return 1;
    }
    const llama_vocab * vocab = llama_model_get_vocab(model);
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = 2048;
    cp.n_batch = cp.n_ubatch = 1024;
    cp.n_threads = cp.n_threads_batch = std::getenv("MNEME_THREADS") ? std::atoi(std::getenv("MNEME_THREADS")) : 4;
    llama_context * ctx = llama_init_from_model(model, cp);
    const int n_vocab = llama_vocab_n_tokens(vocab);
    std::string line;
    while (std::getline(std::cin, line)) {
        std::vector<llama_token> tokens(line.size() + 8);
        const int n = llama_tokenize(vocab, line.c_str(), (int) line.size(), tokens.data(), (int) tokens.size(), true, false);
        if (n < 2 || n > 1000) {
            std::printf("0 %d\n", n);
            continue;
        }
        llama_memory_clear(llama_get_memory(ctx), true);
        llama_batch batch = llama_batch_init(n, 0, 1);
        for (int i = 0; i < n; ++i) {
            batch.token[i] = tokens[(size_t) i];
            batch.pos[i] = i;
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i] = 1;
        }
        batch.n_tokens = n;
        double total = 0;
        if (llama_decode(ctx, batch) == 0) {
            for (int i = 0; i + 1 < n; ++i) {
                const float * logits = llama_get_logits_ith(ctx, i);
                float top = logits[0];
                for (int k = 1; k < n_vocab; ++k) {
                    top = std::max(top, logits[k]);
                }
                double sum = 0;
                for (int k = 0; k < n_vocab; ++k) {
                    sum += std::exp((double) (logits[k] - top));
                }
                total += logits[tokens[(size_t) i + 1]] - top - std::log(sum);
            }
        }
        llama_batch_free(batch);
        std::printf("%.4f %d\n", total, n - 1);
        std::fflush(stdout);
    }
    llama_free(ctx);
    llama_model_free(model);
    return 0;
}

static int judge(const std::string & path) {
    LlmEngine engine;
    LlmConfig config;
    config.model_path = path;
    std::string error;
    if (!engine.load(config, nullptr, error)) {
        std::fprintf(stderr, "load failed: %s\n", error.c_str());
        return 1;
    }
    std::string before;
    std::getline(std::cin, before);
    std::vector<std::string> texts;
    for (std::string line; std::getline(std::cin, line);) {
        texts.push_back(" " + line);
    }
    const auto t = std::chrono::steady_clock::now();
    const std::vector<float> values = engine.weigh(before, texts);
    for (float v : values) {
        std::printf("%.4f\n", v);
    }
    std::fprintf(stderr, "%zu of %zu texts, %.2f s\n", values.size(), texts.size(),
                 std::chrono::duration<double>(std::chrono::steady_clock::now() - t).count());
    return values.size() == texts.size() ? 0 : 1;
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
    if (mode == "hear" && argc > 3) {
        return hear(argv[2], argv[3], argc > 4 ? argv[4] : "", argc > 5 ? argv[5] : nullptr);
    }
    if (mode == "try" && argc > 4) {
        return try_settings(argv[2], argv[3], argc - 4, argv + 4);
    }
    if (mode == "judge") {
        return judge(argv[2]);
    }
    if (mode == "weigh") {
        return weigh(argv[2]);
    }
    if (mode == "stop" && argc > 5) {
        return stop(argv[2], argv[3], argv[4], argv[5]);
    }
    if (mode == "voice" && argc > 3) {
        return voice(argv[2], argv[3]);
    }
    if (mode == "vad" && argc > 3) {
        SttEngine engine;
        std::vector<Span> spans;
        Heard h;
        if (!engine.detect_speech(argv[3], argv[2], spans, &h)) {
            return 1;
        }
        for (const Span & s : spans) {
            std::printf("%.2f %.2f\n", s.begin / 16000.0, s.end / 16000.0);
        }
        std::printf("# %.1f s, voice in %.1f s, no sound in %.1f s, quiet %.0f dB, voices %.0f dB, %s\n", h.total_ms / 1000.0,
                    h.voice_ms / 1000.0, h.silent_ms / 1000.0, h.quiet_db, h.voice_db, h.clear ? "clear" : "not clear");
        return 0;
    }
    return 2;
}
