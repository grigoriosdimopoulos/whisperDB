#include "llm.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <exception>
#include <random>
#include <set>

#include "backends.h"
#include "chat.h"
#include "common.h"
#include "ggml-backend.h"
#include "letters.h"
#include "log.h"
#include "text.h"

namespace mneme {

namespace {

using Clock = std::chrono::steady_clock;

constexpr int kBatch = 256;  // small enough for smooth progress and quick cancel
constexpr int kWeighed = 32;  // when every token gets a number for each word of the vocabulary: a megabyte apiece

double ms_since(Clock::time_point t) {
    return std::chrono::duration<double, std::milli>(Clock::now() - t).count();
}

// Markers that end a turn in the common chat formats. Most models have proper
// end-of-turn tokens; this is a safety net for files with broken metadata.
const std::vector<std::string> kStops = {
    "<|im_end|>", "<|im_start|>", "<end_of_turn>", "<start_of_turn>", "<|eot_id|>", "<|end|>",
    "<|user|>", "<|assistant|>", "<|endoftext|>", "</s>", "[INST]", "<turn|>", "<|turn>",
};

std::string meta(const llama_model * model, const char * key) {
    char buf[512] = {0};
    const int n = llama_model_meta_val_str(model, key, buf, sizeof(buf));
    return n > 0 ? std::string(buf) : std::string();
}

} // namespace

LlmEngine::~LlmEngine() {
    unload();
}

void LlmEngine::unload() {
    cancel();
    std::lock_guard<std::mutex> lock(mutex_);
    unload_locked();
}

void LlmEngine::unload_locked() {
    templates_.reset();
    if (batch_) {
        llama_batch_ext_free(batch_);
        batch_ = nullptr;
    }
    if (ctx_) {
        llama_detach_threadpool(ctx_);
        llama_free(ctx_);
        ctx_ = nullptr;
    }
    if (auto free_pool = cpu_proc<decltype(ggml_threadpool_free) *>("ggml_threadpool_free")) {
        if (pool_batch_ && pool_batch_ != pool_) {
            free_pool(pool_batch_);
        }
        if (pool_) {
            free_pool(pool_);
        }
    }
    pool_ = pool_batch_ = nullptr;
    if (model_) {
        llama_model_free(model_);
        model_ = nullptr;
    }
    cache_.clear();
    foreign_.clear();
    lexicon_.reset();
}

bool LlmEngine::loaded() {
    std::lock_guard<std::mutex> lock(mutex_);
    return ctx_ != nullptr;
}

bool LlmEngine::load(const LlmConfig & config, const std::function<bool(float)> & progress, std::string & error) {
    std::lock_guard<std::mutex> lock(mutex_);
    unload_locked();
    cancel_ = false;
    config_ = config;

    struct ProgressData {
        const std::function<bool(float)> * fn;
        std::atomic<bool> * cancel;
    } progress_data{&progress, &cancel_};

    llama_model_params mp = llama_model_default_params();
    ggml_backend_dev_t devices[2] = {config.gpu ? gpu_device() : nullptr, nullptr};
    if (config.gpu && devices[0] == nullptr) {
        error = "gpu-unavailable";
        return false;
    }
    mp.devices = devices;
    mp.n_gpu_layers = config.gpu ? -1 : 0;
    mp.use_extra_bufts = !config.light;
    mp.progress_callback_user_data = &progress_data;
    mp.progress_callback = [](float value, void * data) {
        auto * d = static_cast<ProgressData *>(data);
        return !d->cancel->load() && (!*d->fn || (*d->fn)(value));
    };

    model_ = llama_model_load_from_file(config.model_path.c_str(), mp);
    if (!model_) {
        error = cancel_ ? "cancelled" : "model-unreadable";
        return false;
    }
    if (!llama_model_has_decoder(model_) || llama_model_has_encoder(model_) || llama_model_is_diffusion(model_) ||
        !meta(model_, (meta(model_, "general.architecture") + ".pooling_type").c_str()).empty()) {
        error = "not-a-chat-model";
        unload_locked();
        return false;
    }

    llama_context_params cp = llama_context_default_params();
    const int train = llama_model_n_ctx_train(model_);
    cp.n_ctx = (uint32_t) (train > 0 ? std::min(config.n_ctx, train) : config.n_ctx);
    cp.n_batch = kBatch;
    cp.n_ubatch = kBatch;
    cp.n_seq_max = 1;
    cp.offload_kqv = config.gpu;
    cp.op_offload = config.gpu;
    cp.no_perf = true;
    // Keep the full window of sliding-window models (Gemma), otherwise the
    // cache cannot be cut back to a common prefix and every turn starts cold.
    cp.swa_full = true;
    cp.abort_callback = [](void * data) { return static_cast<std::atomic<bool> *>(data)->load(); };
    cp.abort_callback_data = &cancel_;

    ctx_ = llama_init_from_model(model_, cp);
    if (!ctx_) {
        error = "context-failed";
        unload_locked();
        return false;
    }
    batch_ = llama_batch_ext_init(ctx_);
    attach_threads_locked(config.threads, config.threads_batch);

    try {
        auto tmpls = common_chat_templates_init(model_, "");
        templates_ = {tmpls.release(), common_chat_templates_free};
    } catch (const std::exception & e) {
        MLOGW("the chat template of the model cannot be used: %s", e.what());
        templates_.reset();
    }
    lexicon_ = std::make_unique<Lexicon>();
    for (const std::string & path : config.lexicon_paths) {
        if (!lexicon_->add_file(path)) {
            MLOGW("no dictionary: %s", path.c_str());
        }
    }
    if (lexicon_->empty()) {
        lexicon_.reset();
    }
    return true;
}

void LlmEngine::attach_threads_locked(int threads, int threads_batch) {
    const auto & topo = cpu_topology();
    const int fast = (int) topo.fast_cores.size();
    if (threads <= 0) {
        // Writing is limited by memory speed: more than 4 to 5 cores only fight
        // over the same bus. Leave one fast core free for the interface.
        threads = std::max(1, std::min(fast > 2 ? fast - 1 : fast, 5));
    }
    if (threads_batch <= 0) {
        threads_batch = std::max(threads, std::min(fast, 8));
    }
    threads_ = std::min(threads, topo.total);
    threads_batch_ = std::min(threads_batch, topo.total);
    llama_set_n_threads(ctx_, threads_, threads_batch_);

    auto new_pool = cpu_proc<decltype(ggml_threadpool_new) *>("ggml_threadpool_new");
    auto free_pool = cpu_proc<decltype(ggml_threadpool_free) *>("ggml_threadpool_free");
    if (!new_pool || !free_pool) {
        return;
    }

    llama_detach_threadpool(ctx_);
    if (pool_batch_ && pool_batch_ != pool_) {
        free_pool(pool_batch_);
    }
    if (pool_) {
        free_pool(pool_);
    }
    pool_ = pool_batch_ = nullptr;

    auto make = [&](int n, bool paused) -> ggml_threadpool_t {
        ggml_threadpool_params p = ggml_threadpool_params_default(n);
        // Keep the team on the fast cores, but let the scheduler choose which.
        if (n <= fast && fast < topo.total) {
            for (int core : topo.fast_cores) {
                if (core < GGML_MAX_N_THREADS) {
                    p.cpumask[core] = true;
                }
            }
        }
        p.strict_cpu = false;
        p.paused = paused;
        return new_pool(&p);
    };

    pool_ = make(threads_, false);
    pool_batch_ = threads_batch_ == threads_ ? pool_ : make(threads_batch_, true);
    if (pool_) {
        llama_attach_threadpool(ctx_, pool_, pool_batch_ ? pool_batch_ : pool_);
    }
}

void LlmEngine::set_threads(int threads, int threads_batch) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (ctx_) {
        attach_threads_locked(threads, threads_batch);
    }
}

ModelInfo LlmEngine::info() {
    std::lock_guard<std::mutex> lock(mutex_);
    ModelInfo out;
    if (!ctx_) {
        return out;
    }
    char buf[256] = {0};
    llama_model_desc(model_, buf, sizeof(buf));
    out.description = buf;
    out.name = meta(model_, "general.name");
    out.size_bytes = llama_model_size(model_);
    out.parameters = llama_model_n_params(model_);
    out.n_ctx = (int) llama_n_ctx(ctx_);
    out.n_ctx_train = llama_model_n_ctx_train(model_);
    out.threads = threads_;
    out.threads_batch = threads_batch_;
    out.gpu = config_.gpu;
    if (config_.gpu) {
        if (ggml_backend_dev_t dev = gpu_device()) {
            out.device = ggml_backend_dev_description(dev);
        }
    } else {
        out.device = cpu_features();
    }
    out.has_template = llama_model_chat_template(model_, nullptr) != nullptr;
    return out;
}

int LlmEngine::count_tokens(const std::string & text) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!model_) {
        return -1;
    }
    return (int) common_tokenize(llama_model_get_vocab(model_), text, false, false).size();
}

int LlmEngine::count_chat_tokens(const std::vector<ChatMessage> & messages) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!model_) {
        return -1;
    }
    return (int) render_locked(messages, true).tokens.size();
}

LlmEngine::Rendered LlmEngine::render_locked(const std::vector<ChatMessage> & messages, bool add_generation_prompt) {
    const llama_vocab * vocab = llama_model_get_vocab(model_);
    Rendered out;
    out.stops = kStops;

    auto apply = [&](const std::vector<ChatMessage> & msgs) -> bool {
        if (!templates_) {
            return false;
        }
        try {
            common_chat_templates_inputs in;
            for (const auto & m : msgs) {
                common_chat_msg msg;
                msg.role = m.role;
                msg.content = m.content;
                in.messages.push_back(std::move(msg));
            }
            in.add_generation_prompt = add_generation_prompt;
            in.enable_thinking = false;  // on a phone the answer matters more than a long monologue
            const common_chat_params params = common_chat_templates_apply(templates_.get(), in);
            std::vector<llama_token> tokens;
            for (const auto & part : params.prompt.parts) {
                // What people said must never be read as a control token.
                const auto t = common_tokenize(vocab, part.text, false, !part.is_input());
                tokens.insert(tokens.end(), t.begin(), t.end());
            }
            if (tokens.empty()) {
                return false;
            }
            out.tokens = std::move(tokens);
            out.stops.insert(out.stops.end(), params.additional_stops.begin(), params.additional_stops.end());
            return true;
        } catch (const std::exception & e) {
            MLOGW("chat template: %s", e.what());
            return false;
        }
    };

    bool ok = apply(messages);
    if (!ok && messages.size() > 1 && messages.front().role == "system") {
        // Some templates refuse a system message: fold it into the first question.
        std::vector<ChatMessage> merged(messages.begin() + 1, messages.end());
        merged.front().content = messages.front().content + "\n\n" + merged.front().content;
        ok = apply(merged);
    }
    if (!ok) {
        auto add = [&](const std::string & text, bool special) {
            const auto t = common_tokenize(vocab, text, false, special);
            out.tokens.insert(out.tokens.end(), t.begin(), t.end());
        };
        out.tokens.clear();
        for (const auto & m : messages) {
            add("<|im_start|>" + m.role + "\n", true);
            add(m.content, false);
            add("<|im_end|>\n", true);
        }
        if (add_generation_prompt) {
            add("<|im_start|>assistant\n", true);
        }
    }

    const llama_token bos = llama_vocab_bos(vocab);
    if (llama_vocab_get_add_bos(vocab) && bos != LLAMA_TOKEN_NULL &&
        (out.tokens.empty() || out.tokens.front() != bos)) {
        out.tokens.insert(out.tokens.begin(), bos);
    }
    return out;
}

int LlmEngine::decode_locked(const llama_token * tokens, int n, bool logits_last, bool logits_all) {
    llama_batch_ext_clear(batch_);
    for (int i = 0; i < n; ++i) {
        const int32_t idx = llama_batch_ext_add_token(batch_, 0, tokens[i]);
        if (idx < 0) {
            return -1;
        }
        const llama_pos pos = (llama_pos) (cache_.size() + i);
        llama_batch_ext_set_pos(batch_, idx, &pos);
        llama_batch_ext_set_output_logits(batch_, idx, logits_all || (logits_last && i == n - 1));
    }
    const int ret = llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch_);
    if (ret == 0) {
        cache_.insert(cache_.end(), tokens, tokens + n);
    } else {
        trim_cache_locked(cache_.size());  // drop whatever was half done
    }
    return ret;
}

void LlmEngine::trim_cache_locked(size_t keep) {
    llama_memory_t mem = llama_get_memory(ctx_);
    keep = std::min(keep, cache_.size());
    if (keep > 0 && llama_memory_seq_rm(mem, 0, (llama_pos) keep, -1) &&
        llama_memory_seq_pos_max(mem, 0) == (llama_pos) keep - 1) {
        cache_.resize(keep);
        return;
    }
    // Models with recurrent state cannot be rewound: start again.
    llama_memory_clear(mem, true);
    cache_.clear();
}

int LlmEngine::sync_locked(const std::vector<llama_token> & tokens, const std::function<bool(int, int)> & on_prompt,
                           int & reused) {
    size_t common = 0;
    const size_t limit = std::min(cache_.size(), tokens.size() - 1);  // the last token must run to get logits
    while (common < limit && cache_[common] == tokens[common]) {
        ++common;
    }
    if (common < cache_.size()) {
        trim_cache_locked(common);
    }
    reused = (int) cache_.size();

    const int total = (int) tokens.size();
    if (on_prompt && !on_prompt((int) cache_.size(), total)) {
        return 2;
    }
    while ((int) cache_.size() < total) {
        if (cancel_) {
            return 2;
        }
        const int done = (int) cache_.size();
        const int n = std::min(kBatch, total - done);
        const int ret = decode_locked(tokens.data() + done, n, done + n == total);
        if (ret != 0) {
            return ret;
        }
        if (on_prompt && !on_prompt((int) cache_.size(), total)) {
            return 2;
        }
    }
    return 0;
}

bool LlmEngine::warm_up(const std::vector<ChatMessage> & messages) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!ctx_) {
        return false;
    }
    cancel_ = false;
    // Render the same beginning with two different endings; what they share is
    // the part that every later conversation will start with.
    auto with = [&](const char * text) {
        auto m = messages;
        m.push_back({"user", text});
        return render_locked(m, true).tokens;
    };
    std::vector<llama_token> a = with("α");
    const std::vector<llama_token> b = with("1");
    size_t n = 0;
    while (n < a.size() && n < b.size() && a[n] == b[n]) {
        ++n;
    }
    a.resize(n);
    if (a.size() < 2 || a.size() >= llama_n_ctx(ctx_)) {
        return false;
    }
    int reused = 0;
    return sync_locked(a, nullptr, reused) == 0;
}

std::vector<llama_logit_bias> LlmEngine::out_of_place_locked(const std::vector<ChatMessage> & messages) {
    const llama_vocab * vocab = llama_model_get_vocab(model_);
    if (foreign_.empty()) {
        for (llama_token t = 0; t < llama_vocab_n_tokens(vocab); ++t) {
            if (llama_vocab_is_eog(vocab, t) || llama_vocab_is_control(vocab, t)) {
                continue;
            }
            const std::string piece = common_token_to_piece(vocab, t, false);
            int found = 0;
            for (size_t i = 0; i < piece.size();) {
                found = std::max(found, alphabet(utf8_next(piece, i)));
            }
            if (found > GREEK) {
                foreign_.emplace_back(t, found);
            }
        }
    }
    std::set<int> used = {LATIN};
    int letters = 0;
    int latin   = 0;
    for (const auto & m : messages) {
        letters = latin = 0;  // of the last one, in the end: that is where the question is
        for (size_t i = 0; i < m.content.size();) {
            const int a = alphabet(utf8_next(m.content, i));
            used.insert(a);
            letters += a > 0;
            latin   += a == LATIN;
        }
    }
    // Only where a Greek word is almost as likely does this change anything: names, and what is always written like this, remain.
    const bool greek = latin * 20 < letters;
    std::vector<llama_logit_bias> out;
    if (!messages.empty() && letters < 600 && wants_another_language(messages.back().content)) {
        return out;
    }
    for (const auto & [token, from] : foreign_) {
        if (used.count(from) == 0) {
            out.push_back({token, -INFINITY});
        } else if (from == LATIN && greek) {
            out.push_back({token, -2.5f});
        }
    }
    return out;
}

namespace {

using Chain = std::unique_ptr<llama_sampler, void (*)(llama_sampler *)>;

llama_token choose(llama_sampler * sampler, const std::vector<Candidate> & from) {
    std::vector<llama_token_data> data;
    for (const Candidate & c : from) {
        data.push_back({c.token, c.logit, 0});
    }
    llama_token_data_array all{data.data(), data.size(), -1, true};
    llama_sampler_apply(sampler, &all);
    const llama_token token = all.data[std::max<int64_t>(0, all.selected)].id;
    llama_sampler_accept(sampler, token);
    return token;
}

} // namespace

std::vector<Candidate> LlmEngine::likeliest_locked(llama_sampler * sampler) {
    const float * logits = llama_get_logits_ith(ctx_, -1);
    tokens_.resize((size_t) llama_vocab_n_tokens(llama_model_get_vocab(model_)));
    for (size_t i = 0; i < tokens_.size(); ++i) {
        tokens_[i] = {(llama_token) i, logits[i], 0};
    }
    llama_token_data_array all{tokens_.data(), tokens_.size(), -1, false};
    llama_sampler_apply(sampler, &all);
    std::vector<Candidate> out;
    for (size_t i = 0; i < all.size; ++i) {
        out.push_back({all.data[i].id, all.data[i].logit});
    }
    return out;
}

GenerateResult LlmEngine::generate(const std::vector<ChatMessage> & messages, const SamplingConfig & sampling,
                                   const GenerateSink & sink) {
    std::lock_guard<std::mutex> lock(mutex_);
    GenerateResult result;
    if (!ctx_) {
        return result;
    }
    cancel_ = false;

    const llama_vocab * vocab = llama_model_get_vocab(model_);
    const Rendered rendered = render_locked(messages, true);
    const int n_ctx = (int) llama_n_ctx(ctx_);
    result.prompt_tokens = (int) rendered.tokens.size();
    if (rendered.tokens.empty()) {
        return result;
    }
    if (result.prompt_tokens + 16 > n_ctx) {
        result.reason = FinishReason::PromptTooLong;
        return result;
    }

    auto started = Clock::now();
    const int ret = sync_locked(rendered.tokens, sink.on_prompt, result.reused_tokens);
    result.prompt_ms = ms_since(started);
    if (ret != 0) {
        result.reason = ret == 2 ? FinishReason::Cancelled : FinishReason::Error;
        return result;
    }

    // First those that look at every token there is, and leave a few of them.
    const Chain wish(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    // A small model that knows many languages sometimes ends a Greek word in Thai, or goes on in Spanish.
    const auto foreign = out_of_place_locked(messages);
    llama_sampler_chain_add(wish.get(), llama_sampler_init_logit_bias(llama_vocab_n_tokens(vocab), (int32_t) foreign.size(), foreign.data()));
    if (sampling.repeat_penalty > 1.0f) {
        llama_sampler_chain_add(wish.get(), llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 96,
                                                                         sampling.repeat_penalty, 0.0f, 0.0f));
    } else {
        // Greek repeats its endings all the time, and a model that pays for every repetition makes up others.
        // Only whole phrases that come again and again cost something here, so that no answer goes round in circles.
        llama_sampler_chain_add(wish.get(), llama_sampler_init_dry(vocab, 0.6f, 1.4f, 16, 256, nullptr, 0));
    }
    llama_sampler_chain_add(wish.get(), llama_sampler_init_top_k(sampling.top_k));
    // Then those that choose one of the few.
    const Chain choice(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    if (sampling.temperature <= 0.0f) {
        llama_sampler_chain_add(choice.get(), llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(choice.get(), llama_sampler_init_top_p(sampling.top_p, 1));
        llama_sampler_chain_add(choice.get(), llama_sampler_init_min_p(sampling.min_p, 1));
        llama_sampler_chain_add(choice.get(), llama_sampler_init_temp(sampling.temperature));
        const uint32_t seed = sampling.seed != 0 ? sampling.seed : std::random_device{}();
        llama_sampler_chain_add(choice.get(), llama_sampler_init_dist(seed));
    }

    // In between, the words. Those of the conversation exist, however strange they look: somebody said them.
    const auto piece = [&](llama_token token) {
        return llama_vocab_is_eog(vocab, token) ? std::string("\n") : common_token_to_piece(vocab, token, true);
    };
    std::unique_ptr<Wording> wording;
    if (lexicon_) {
        std::vector<std::string> said = {"κ.λπ. π.μ. μ.μ. εκατ. δισ. λεπ. κος"};  // short forms that no dictionary has
        for (const auto & m : messages) {
            if (m.role != "assistant") {
                said.push_back(m.content);
            }
        }
        lexicon_->set_names(said);
        wording = std::make_unique<Wording>(*lexicon_, piece, !llama_model_is_recurrent(model_) && !llama_model_is_hybrid(model_));
    }

    StreamFilter filter(rendered.stops);
    started = Clock::now();
    result.reason = FinishReason::Length;

    while (result.output_tokens < sampling.max_tokens && (int) cache_.size() < n_ctx) {
        if (cancel_) {
            result.reason = FinishReason::Cancelled;
            break;
        }
        std::vector<Candidate> next = likeliest_locked(wish.get());
        if (const int back = wording ? wording->weigh(next) : 0; back > 0) {
            const std::vector<llama_token> left(cache_.begin(), cache_.end() - back);
            trim_cache_locked(left.size());
            int reused = 0;
            if (cache_.size() != left.size() && sync_locked(left, nullptr, reused) != 0) {  // it had to forget everything
                result.reason = cancel_ ? FinishReason::Cancelled : FinishReason::Error;
                break;
            }
            result.output_tokens -= back;
            llama_sampler_reset(wish.get());
            for (size_t i = rendered.tokens.size(); i < cache_.size(); ++i) {
                llama_sampler_accept(wish.get(), cache_[i]);
            }
        }
        const llama_token token = choose(choice.get(), next);
        if (llama_vocab_is_eog(vocab, token)) {
            result.reason = FinishReason::Done;
            break;
        }
        llama_sampler_accept(wish.get(), token);
        ++result.output_tokens;

        const std::string text = filter.push(wording ? wording->write(token) : piece(token));
        if (!text.empty() && sink.on_text && !sink.on_text(text)) {
            result.reason = FinishReason::Cancelled;
            break;
        }
        if (filter.stopped()) {
            result.reason = FinishReason::Done;
            break;
        }
        const int code = decode_locked(&token, 1, true);
        if (code != 0) {
            result.reason = code == 2 ? FinishReason::Cancelled : FinishReason::Error;
            break;
        }
    }
    const std::string rest = (wording ? filter.push(wording->rest()) : "") + filter.flush();
    if (!rest.empty() && sink.on_text) {
        sink.on_text(rest);
    }
    result.output_ms = ms_since(started);
    return result;
}

namespace {

// The logarithm of the probability of one token.
float log_probability(const float * logits, int n, llama_token token) {
    float top = logits[0];
    for (int i = 1; i < n; ++i) {
        top = std::max(top, logits[i]);
    }
    // Whatever is far below the best adds nothing, and most of a vocabulary is.
    double sum = 0;
    for (int i = 0; i < n; ++i) {
        const float v = logits[i] - top;
        if (v > -20.0f) {
            sum += std::exp((double) v);
        }
    }
    return logits[token] - top - (float) std::log(sum);
}

} // namespace

std::vector<float> LlmEngine::weigh(const std::string & before, const std::vector<std::string> & texts) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!ctx_) {
        return {};
    }
    cancel_ = false;
    const llama_vocab * vocab = llama_model_get_vocab(model_);
    const int width = llama_vocab_n_tokens(vocab);
    std::vector<llama_token> start = common_tokenize(vocab, before, true, false);
    if (start.empty()) {  // nothing before it, and the model has no sign for a beginning
        start.push_back(llama_vocab_nl(vocab));
    }
    std::vector<float> out;
    std::vector<llama_token> last;  // the text before this one, and how likely each of its tokens was
    std::vector<float> likely;
    for (const std::string & text : texts) {
        const std::vector<llama_token> own = common_tokenize(vocab, text, false, false);
        std::vector<llama_token> all = start;
        all.insert(all.end(), own.begin(), own.end());
        if (own.empty() || all.size() > llama_n_ctx(ctx_)) {
            return {};
        }
        size_t same = 0;
        while (same < last.size() && same < own.size() && last[same] == own[same]) {
            ++same;
        }
        likely.resize(same);
        if (same < own.size()) {
            size_t at = start.size() + same;  // the first token that is not known yet; the one before it says how likely it is
            int reused = 0;
            if (sync_locked({all.begin(), all.begin() + (ptrdiff_t) at}, nullptr, reused) != 0) {
                return {};
            }
            const float * logits = llama_get_logits_ith(ctx_, -1);
            if (!logits) {
                return {};
            }
            likely.push_back(log_probability(logits, width, all[at]));
            while (at + 1 < all.size()) {
                if (cancel_) {
                    return {};
                }
                const int n = (int) std::min<size_t>(kWeighed, all.size() - 1 - at);
                if (decode_locked(all.data() + at, n, true, true) != 0) {
                    return {};
                }
                for (int i = 0; i < n; ++i) {
                    logits = llama_get_logits_ith(ctx_, i);
                    if (!logits) {
                        return {};
                    }
                    likely.push_back(log_probability(logits, width, all[at + (size_t) i + 1]));
                }
                at += (size_t) n;
            }
        }
        last = own;
        float sum = 0;
        for (float v : likely) {
            sum += v;
        }
        out.push_back(sum);
    }
    return out;
}

BenchResult LlmEngine::bench(int prompt_tokens, int output_tokens) {
    std::lock_guard<std::mutex> lock(mutex_);
    BenchResult out;
    if (!ctx_) {
        return out;
    }
    cancel_ = false;
    const llama_vocab * vocab = llama_model_get_vocab(model_);

    // Real text instead of random tokens, so that two devices can be compared.
    std::string text;
    while ((int) text.size() < prompt_tokens * 8) {
        text += "Memory is the mother of the Muses. She keeps what was said, by whom and when. ";
    }
    std::vector<llama_token> tokens = common_tokenize(vocab, text, false, false);
    prompt_tokens = std::min<int>(prompt_tokens, (int) llama_n_ctx(ctx_) - output_tokens - 8);
    if ((int) tokens.size() > prompt_tokens) {
        tokens.resize(prompt_tokens);
    }
    if (tokens.empty()) {
        return out;
    }

    llama_memory_clear(llama_get_memory(ctx_), true);
    cache_.clear();

    // The first pass touches memory that is not mapped yet; do not time it.
    if (decode_locked(tokens.data(), 1, true) != 0) {
        return out;
    }
    llama_get_logits_ith(ctx_, -1);
    trim_cache_locked(0);

    int reused = 0;
    auto started = Clock::now();
    if (sync_locked(tokens, nullptr, reused) != 0) {
        return out;
    }
    const float * logits = llama_get_logits_ith(ctx_, -1);  // waits for the device to finish
    const double prompt_ms = ms_since(started);

    const int n_vocab = llama_vocab_n_tokens(vocab);
    started = Clock::now();
    int done = 0;
    for (; done < output_tokens; ++done) {
        const llama_token best = (llama_token) (std::max_element(logits, logits + n_vocab) - logits);
        out.greedy.push_back(best);
        if (decode_locked(&best, 1, true) != 0) {
            break;
        }
        logits = llama_get_logits_ith(ctx_, -1);
    }
    const double output_ms = ms_since(started);
    if (prompt_ms > 0) {
        out.prompt_tps = tokens.size() * 1000.0 / prompt_ms;
    }
    if (output_ms > 0 && done > 0) {
        out.output_tps = done * 1000.0 / output_ms;
    }
    llama_memory_clear(llama_get_memory(ctx_), true);
    cache_.clear();
    return out;
}

} // namespace mneme
