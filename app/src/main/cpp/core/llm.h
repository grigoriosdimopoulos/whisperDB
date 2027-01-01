#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

#include "ggml.h"
#include "lexicon.h"
#include "llama.h"
#include "wording.h"

struct common_chat_templates;

namespace mneme {

struct ChatMessage {
    std::string role;  // "system", "user" or "assistant"
    std::string content;
};

struct LlmConfig {
    std::string model_path;
    int  n_ctx = 4096;
    int  threads = 0;        // while writing the answer; 0 = choose
    int  threads_batch = 0;  // while reading the prompt; 0 = choose
    bool gpu = false;
    bool light = false;      // use the weights where they lie in the file: slower, but the phone can take their memory back
    std::vector<std::string> lexicon_paths;  // the words that exist; without them it writes what it likes
};

struct SamplingConfig {
    int      max_tokens = 512;
    float    temperature = 0.35f;
    int      top_k = 40;
    float    top_p = 0.92f;
    float    min_p = 0.05f;
    float    repeat_penalty = 1.07f;
    uint32_t seed = 0;  // 0 = random
};

enum class FinishReason { Done = 0, Length = 1, Cancelled = 2, PromptTooLong = 3, Error = 4 };

struct GenerateResult {
    FinishReason reason = FinishReason::Error;
    int    prompt_tokens = 0;
    int    reused_tokens = 0;  // found in the cache, no work needed
    int    output_tokens = 0;
    double prompt_ms = 0;
    double output_ms = 0;
};

struct BenchResult {
    double prompt_tps = 0;
    double output_tps = 0;
    std::vector<int32_t> greedy;  // short greedy continuation, to compare devices
};

struct GenerateSink {
    // Prompt tokens read so far. Return false to stop.
    std::function<bool(int done, int total)> on_prompt;
    // Text that is complete and safe to show. Return false to stop.
    std::function<bool(const std::string & text)> on_text;
};

struct ModelInfo {
    std::string name;
    std::string description;  // e.g. "qwen3 0.6B Q4_0"
    uint64_t    size_bytes = 0;
    uint64_t    parameters = 0;
    int         n_ctx = 0;
    int         n_ctx_train = 0;
    int         threads = 0;
    int         threads_batch = 0;
    bool        gpu = false;
    std::string device;  // the processor that does the work
    bool        has_template = false;
};

class LlmEngine {
public:
    LlmEngine() = default;
    ~LlmEngine();
    LlmEngine(const LlmEngine &) = delete;
    LlmEngine & operator=(const LlmEngine &) = delete;

    bool load(const LlmConfig & config, const std::function<bool(float)> & progress, std::string & error);
    void unload();
    bool loaded();
    ModelInfo info();

    int count_tokens(const std::string & text);

    // Number of tokens the whole conversation takes, template included.
    int count_chat_tokens(const std::vector<ChatMessage> & messages);

    GenerateResult generate(const std::vector<ChatMessage> & messages, const SamplingConfig & sampling,
                            const GenerateSink & sink);

    // Reads the beginning of a conversation ahead of time, so that the first
    // answer does not have to wait for it.
    bool warm_up(const std::vector<ChatMessage> & messages);

    // How likely each of several texts is after what stands before it, as the logarithm of its probability.
    // The model only reads here, and what the texts have in common it reads once. Empty when it was stopped
    // or went wrong, or when they are too long.
    std::vector<float> weigh(const std::string & before, const std::vector<std::string> & texts);

    void set_threads(int threads, int threads_batch);
    BenchResult bench(int prompt_tokens, int output_tokens);

    // May be called from any thread; stops the running call within milliseconds.
    void cancel() { cancel_.store(true); }

private:
    struct Rendered {
        std::vector<llama_token> tokens;
        std::vector<std::string> stops;
    };

    void unload_locked();
    void attach_threads_locked(int threads, int threads_batch);
    Rendered render_locked(const std::vector<ChatMessage> & messages, bool add_generation_prompt);
    // Brings the context to exactly `tokens`, reusing the common prefix.
    // Returns 0 on success, otherwise the llama_process() code.
    int  sync_locked(const std::vector<llama_token> & tokens, const std::function<bool(int, int)> & on_prompt, int & reused);
    int  decode_locked(const llama_token * tokens, int n, bool logits_last, bool logits_all = false);
    void trim_cache_locked(size_t keep);
    // The tokens that have no place in an answer, because they are written in an alphabet that nobody has used here,
    // and those that have little: Latin ones where the question is Greek.
    std::vector<llama_logit_bias> out_of_place_locked(const std::vector<ChatMessage> & messages);
    // What the model would write next, after the samplers that look at every token there is.
    std::vector<Candidate> likeliest_locked(llama_sampler * sampler);

    std::mutex mutex_;
    std::atomic<bool> cancel_{false};

    llama_model *   model_ = nullptr;
    llama_context * ctx_ = nullptr;
    llama_batch_ext * batch_ = nullptr;
    std::unique_ptr<common_chat_templates, void (*)(common_chat_templates *)> templates_{nullptr, nullptr};
    ggml_threadpool_t pool_ = nullptr;
    ggml_threadpool_t pool_batch_ = nullptr;
    std::vector<llama_token> cache_;  // what the KV cache holds right now
    std::vector<std::pair<llama_token, int>> foreign_;  // the tokens with letters that are not Greek, and which alphabet they are from
    std::vector<llama_token_data> tokens_;              // every token there is, and how much the model wants it
    std::unique_ptr<Lexicon> lexicon_;
    LlmConfig config_;
    int threads_ = 0;
    int threads_batch_ = 0;
};

} // namespace mneme
