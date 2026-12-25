#include "stt.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>

#include "backends.h"
#include "log.h"
#include "whisper.h"

namespace mneme {

namespace {

constexpr int64_t kRate = 16000;
constexpr int64_t kBlock = 5 * 60 * kRate;      // work on five minutes at a time
constexpr int64_t kCutWindow = 60 * kRate;      // where to look for a silence to cut at
constexpr int64_t kGap = kRate / 10;            // silence put between joined speech spans
constexpr int64_t kMinSpeech = kRate / 4;

uint32_t le32(const unsigned char * p) {
    return (uint32_t) p[0] | (uint32_t) p[1] << 8 | (uint32_t) p[2] << 16 | (uint32_t) p[3] << 24;
}

uint16_t le16(const unsigned char * p) {
    return (uint16_t) (p[0] | p[1] << 8);
}

// Where each piece of the shortened audio came from.
struct Piece {
    int64_t at;      // start in the shortened audio
    int64_t source;  // start in the file
    int64_t length;
};

int64_t to_source(const std::vector<Piece> & pieces, int64_t sample) {
    for (size_t i = 0; i < pieces.size(); ++i) {
        const Piece & p = pieces[i];
        if (sample < p.at) {
            return p.source;  // inside the gap before this piece
        }
        if (sample < p.at + p.length) {
            return p.source + (sample - p.at);
        }
    }
    return pieces.empty() ? sample : pieces.back().source + pieces.back().length;
}

int64_t to_ms(int64_t samples) {
    return samples * 1000 / kRate;
}

} // namespace

WavReader::~WavReader() {
    if (file_) {
        std::fclose(static_cast<FILE *>(file_));
    }
}

bool WavReader::open(const std::string & path) {
    FILE * f = std::fopen(path.c_str(), "rb");
    if (!f) {
        return false;
    }
    file_ = f;

    unsigned char head[12];
    if (std::fread(head, 1, 12, f) != 12 || std::memcmp(head, "RIFF", 4) != 0 || std::memcmp(head + 8, "WAVE", 4) != 0) {
        return false;
    }
    bool format_ok = false;
    unsigned char chunk[8];
    while (std::fread(chunk, 1, 8, f) == 8) {
        const uint32_t size = le32(chunk + 4);
        if (std::memcmp(chunk, "fmt ", 4) == 0) {
            unsigned char fmt[16];
            if (size < 16 || std::fread(fmt, 1, 16, f) != 16) {
                return false;
            }
            format_ok = le16(fmt) == 1 && le16(fmt + 2) == 1 && le32(fmt + 4) == kRate && le16(fmt + 14) == 16;
            fseeko(f, (off_t) (size - 16 + (size & 1)), SEEK_CUR);
        } else if (std::memcmp(chunk, "data", 4) == 0) {
            data_offset_ = ftello(f);
            fseeko(f, 0, SEEK_END);
            // A recording that was cut short may have a wrong length in its header.
            const int64_t available = ftello(f) - data_offset_;
            const int64_t bytes = (size == 0 || size == 0xFFFFFFFFu) ? available : std::min<int64_t>(size, available);
            samples_ = bytes / 2;
            return format_ok;
        } else {
            fseeko(f, (off_t) size + (size & 1), SEEK_CUR);
        }
    }
    return false;
}

int64_t WavReader::read(int64_t first, int64_t count, std::vector<float> & out) {
    out.clear();
    count = std::min(count, samples_ - first);
    if (!file_ || count <= 0) {
        return 0;
    }
    FILE * f = static_cast<FILE *>(file_);
    fseeko(f, (off_t) (data_offset_ + first * 2), SEEK_SET);
    std::vector<int16_t> raw((size_t) count);
    const size_t got = std::fread(raw.data(), 2, raw.size(), f);
    out.resize(got);
    for (size_t i = 0; i < got; ++i) {
        out[i] = raw[i] / 32768.0f;
    }
    return (int64_t) got;
}

SttEngine::~SttEngine() {
    unload();
}

void SttEngine::unload() {
    cancel();
    std::lock_guard<std::mutex> lock(mutex_);
    if (ctx_) {
        whisper_free(ctx_);
        ctx_ = nullptr;
    }
    if (vad_) {
        whisper_vad_free(vad_);
        vad_ = nullptr;
    }
    vad_path_.clear();
}

bool SttEngine::loaded() {
    std::lock_guard<std::mutex> lock(mutex_);
    return ctx_ != nullptr;
}

std::string SttEngine::description() {
    std::lock_guard<std::mutex> lock(mutex_);
    return ctx_ ? whisper_model_type_readable(ctx_) : "";
}

bool SttEngine::multilingual() {
    std::lock_guard<std::mutex> lock(mutex_);
    return ctx_ && whisper_is_multilingual(ctx_);
}

bool SttEngine::load(const std::string & path) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (ctx_) {
        whisper_free(ctx_);
        ctx_ = nullptr;
    }
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    ctx_ = whisper_init_from_file_with_params(path.c_str(), params);
    return ctx_ != nullptr;
}

bool SttEngine::ensure_vad_locked(const std::string & path) {
    if (vad_ && vad_path_ == path) {
        return true;
    }
    if (vad_) {
        whisper_vad_free(vad_);
        vad_ = nullptr;
    }
    whisper_vad_context_params params = whisper_vad_default_context_params();
    params.n_threads = 1;  // tiny network: more threads only cost time
    params.use_gpu = false;
    vad_ = whisper_vad_init_from_file_with_params(path.c_str(), params);
    vad_path_ = vad_ ? path : "";
    return vad_ != nullptr;
}

bool SttEngine::speech_in_block_locked(const std::vector<float> & pcm, std::vector<Span> & out) {
    out.clear();
    whisper_vad_params params = whisper_vad_default_params();
    params.threshold = 0.45f;
    params.min_speech_duration_ms = 200;
    params.min_silence_duration_ms = 350;
    params.speech_pad_ms = 180;
    whisper_vad_segments * segments = whisper_vad_segments_from_samples(vad_, params, pcm.data(), (int) pcm.size());
    if (!segments) {
        return false;
    }
    const int n = whisper_vad_segments_n_segments(segments);
    for (int i = 0; i < n; ++i) {
        Span s;
        s.begin = std::max<int64_t>(0, (int64_t) (whisper_vad_segments_get_segment_t0(segments, i) * kRate / 100));
        s.end = std::min<int64_t>((int64_t) pcm.size(),
                                  (int64_t) (whisper_vad_segments_get_segment_t1(segments, i) * kRate / 100));
        if (s.end - s.begin < kMinSpeech) {
            continue;
        }
        if (!out.empty() && s.begin <= out.back().end) {
            out.back().end = std::max(out.back().end, s.end);
        } else {
            out.push_back(s);
        }
    }
    whisper_vad_free_segments(segments);
    return true;
}

namespace {

// The place to end a block: the middle of the longest silence near its end.
int64_t cut_point(const std::vector<Span> & speech, int64_t length) {
    int64_t best_gap = 0;
    int64_t cut = length;
    const int64_t from = std::max<int64_t>(length / 2, length - kCutWindow);
    for (size_t i = 0; i < speech.size(); ++i) {
        const int64_t gap_begin = speech[i].end;
        const int64_t gap_end = i + 1 < speech.size() ? speech[i + 1].begin : length;
        const int64_t middle = (gap_begin + gap_end) / 2;
        if (middle >= from && gap_end - gap_begin > best_gap) {
            best_gap = gap_end - gap_begin;
            cut = middle;
        }
    }
    return cut;
}

struct CallbackData {
    whisper_context * ctx;
    const SttSink * sink;
    std::atomic<bool> * cancel;
    const std::vector<Piece> * pieces;
    int64_t total;
    int64_t block_begin;
    int64_t block_length;
    int * count;
};

void emit_segments(whisper_context * ctx, whisper_state * state, int n_new, void * user) {
    auto * d = static_cast<CallbackData *>(user);
    const int n = whisper_full_n_segments_from_state(state);
    const whisper_token eot = whisper_token_eot(ctx);
    for (int i = n - n_new; i < n; ++i) {
        Segment seg;
        // whisper counts in units of 10 ms
        const int64_t s0 = whisper_full_get_segment_t0_from_state(state, i) * kRate / 100;
        const int64_t s1 = whisper_full_get_segment_t1_from_state(state, i) * kRate / 100;
        seg.t0_ms = to_ms(to_source(*d->pieces, s0));
        seg.t1_ms = to_ms(to_source(*d->pieces, std::max(s0, s1 - 1)));
        seg.no_speech = whisper_full_get_segment_no_speech_prob_from_state(state, i);

        float p_sum = 0;
        int p_count = 0;
        const int n_tokens = whisper_full_n_tokens_from_state(state, i);
        for (int j = 0; j < n_tokens; ++j) {
            const whisper_token_data data = whisper_full_get_token_data_from_state(state, i, j);
            if (data.id >= eot) {
                continue;  // timestamps and other control tokens
            }
            const char * raw = whisper_full_get_token_text_from_state(ctx, state, i, j);
            if (!raw || !*raw) {
                continue;
            }
            const std::string text = raw;
            const int64_t w0 = to_ms(to_source(*d->pieces, std::max<int64_t>(0, data.t0) * kRate / 100));
            const int64_t w1 = to_ms(to_source(*d->pieces, std::max<int64_t>(data.t0, data.t1 - 1) * kRate / 100));
            if (seg.words.empty() || text[0] == ' ') {
                seg.words.push_back({w0, std::max(w0, w1), text});
            } else {
                // Later pieces of a word, and the punctuation behind it. A piece may
                // even be half a letter, so the bytes are simply joined.
                seg.words.back().text += text;
                seg.words.back().t1_ms = std::max(seg.words.back().t1_ms, w1);
            }
            p_sum += data.p;
            ++p_count;
        }
        if (seg.words.empty()) {
            continue;
        }
        seg.confidence = p_count > 0 ? p_sum / p_count : 0;
        ++*d->count;
        if (d->sink->on_segment) {
            d->sink->on_segment(seg);
        }
    }
}

} // namespace

SttResult SttEngine::transcribe(const SttConfig & config, const SttSink & sink) {
    std::lock_guard<std::mutex> lock(mutex_);
    SttResult result;
    cancel_ = false;
    if (!ctx_) {
        return result;
    }
    WavReader wav;
    if (!wav.open(config.audio_path)) {
        MLOGE("not a 16 kHz mono 16-bit WAV file");
        return result;
    }
    const bool have_vad = !config.vad_model_path.empty() && ensure_vad_locked(config.vad_model_path);

    const int fast = (int) cpu_topology().fast_cores.size();
    const int threads = config.threads > 0 ? config.threads : std::max(1, std::min(fast > 4 ? fast - 1 : fast, 6));
    const int64_t total = wav.samples();
    std::string language = whisper_is_multilingual(ctx_) ? config.language : "en";

    std::vector<float> pcm;
    std::vector<Span> speech;
    int64_t pos = 0;
    while (pos < total) {
        if (cancel_) {
            result.cancelled = true;
            return result;
        }
        if (wav.read(pos, kBlock, pcm) <= 0) {
            break;
        }
        if (!have_vad || !speech_in_block_locked(pcm, speech)) {
            speech.assign(1, Span{0, (int64_t) pcm.size()});
        }
        const bool last = pos + (int64_t) pcm.size() >= total;
        const int64_t cut = last ? (int64_t) pcm.size() : cut_point(speech, (int64_t) pcm.size());

        // Join what is speech and leave the silence out: faster, and it keeps
        // whisper from inventing sentences where nobody talks.
        std::vector<float> joined;
        std::vector<Piece> pieces;
        std::vector<Span> absolute;
        for (const Span & s : speech) {
            const int64_t begin = std::min(s.begin, cut);
            const int64_t end = std::min(s.end, cut);
            if (end - begin < kMinSpeech) {
                continue;
            }
            if (!joined.empty()) {
                joined.insert(joined.end(), (size_t) kGap, 0.0f);
            }
            pieces.push_back({(int64_t) joined.size(), pos + begin, end - begin});
            absolute.push_back({pos + begin, pos + end});
            joined.insert(joined.end(), pcm.begin() + begin, pcm.begin() + end);
        }
        if (sink.on_speech) {
            sink.on_speech(absolute);
        }

        if (!pieces.empty()) {
            if ((int64_t) joined.size() < kRate + kGap) {
                joined.resize((size_t) (kRate + kGap), 0.0f);  // whisper refuses less than a second
            }
            CallbackData data{ctx_, &sink, &cancel_, &pieces, total, pos, cut, &result.segments};

            whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
            params.n_threads = threads;
            params.language = language.empty() ? "auto" : language.c_str();
            params.translate = config.translate;
            params.no_context = true;
            params.token_timestamps = true;
            params.suppress_blank = true;
            params.suppress_nst = true;
            params.print_progress = false;
            params.print_realtime = false;
            params.print_special = false;
            params.print_timestamps = false;
            params.greedy.best_of = 1;
            params.temperature_inc = 0.4f;  // at most two retries for a difficult window
            params.initial_prompt = config.initial_prompt.empty() ? nullptr : config.initial_prompt.c_str();
            params.new_segment_callback = [](whisper_context * ctx, whisper_state * state, int n_new, void * user) {
                emit_segments(ctx, state, n_new, user);
            };
            params.new_segment_callback_user_data = &data;
            params.progress_callback = [](whisper_context *, whisper_state *, int percent, void * user) {
                auto * d = static_cast<CallbackData *>(user);
                if (d->sink->on_progress && d->total > 0) {
                    const double done = d->block_begin + d->block_length * (std::min(percent, 100) / 100.0);
                    d->sink->on_progress((float) (done / d->total));
                }
            };
            params.progress_callback_user_data = &data;
            params.abort_callback = [](void * user) { return static_cast<std::atomic<bool> *>(user)->load(); };
            params.abort_callback_user_data = &cancel_;
            params.encoder_begin_callback = [](whisper_context *, whisper_state *, void * user) {
                return !static_cast<std::atomic<bool> *>(user)->load();
            };
            params.encoder_begin_callback_user_data = &cancel_;

            const int code = whisper_full(ctx_, params, joined.data(), (int) joined.size());
            if (cancel_) {
                result.cancelled = true;
                return result;
            }
            if (code != 0) {
                MLOGE("whisper_full failed: %d", code);
                return result;
            }
            if (result.language.empty()) {
                const char * name = whisper_lang_str(whisper_full_lang_id(ctx_));
                result.language = name ? name : "";
            }
            if (language.empty()) {
                language = result.language;  // one conversation, one language
            }
        }
        pos += cut;
        if (sink.on_progress && total > 0) {
            sink.on_progress((float) ((double) pos / total));
        }
    }
    result.ok = true;
    return result;
}

bool SttEngine::detect_speech(const std::string & audio_path, const std::string & vad_model_path, std::vector<Span> & out) {
    std::lock_guard<std::mutex> lock(mutex_);
    out.clear();
    WavReader wav;
    if (!wav.open(audio_path) || !ensure_vad_locked(vad_model_path)) {
        return false;
    }
    std::vector<float> pcm;
    std::vector<Span> speech;
    for (int64_t pos = 0; pos < wav.samples();) {
        if (wav.read(pos, kBlock, pcm) <= 0) {
            break;
        }
        if (!speech_in_block_locked(pcm, speech)) {
            return false;
        }
        for (const Span & s : speech) {
            const Span shifted{pos + s.begin, pos + s.end};
            if (!out.empty() && shifted.begin <= out.back().end) {
                out.back().end = std::max(out.back().end, shifted.end);
            } else {
                out.push_back(shifted);
            }
        }
        pos += (int64_t) pcm.size();
    }
    return true;
}

} // namespace mneme
