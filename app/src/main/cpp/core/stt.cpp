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
constexpr float kNobody = 0.03f;                // below it nobody speaks, not even at the other end of the room
constexpr int64_t kSilence = 4 * kRate;         // worth leaving out, with a second kept on each side
constexpr float kClearDb = 20;                  // voices this far above the quiet: the detector can be believed
// Voices not even this far above the noise next to them: it is as loud as they are. Measured
// on Greek read in rooms: in a noise up to 10 dB below the talker they stand 1 to 5 dB above
// it, from five meters away in a quiet room 7 to 10 dB, close to the phone 17 dB and more.
constexpr float kNoiseDb = 6;
constexpr float kLook = 0.03f;                  // the share of the work that the first look at a recording is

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

float decibels(float power) {
    return power > 0 ? std::max(-120.0f, 10.0f * std::log10(power)) : -120.0f;
}

// The sound at another loudness, for the detector.
void turned(const std::vector<float> & pcm, float gain, std::vector<float> & out) {
    out.resize(pcm.size());
    for (size_t i = 0; i < pcm.size(); ++i) {
        out[i] = std::max(-1.0f, std::min(1.0f, pcm[i] * gain));
    }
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
    unload_model_locked();
    if (vad_) {
        whisper_vad_free(vad_);
        vad_ = nullptr;
    }
    vad_path_.clear();
    lexicon_.reset();
    lexicon_paths_.clear();
}

void SttEngine::unload_model_locked() {
    if (ctx_) {
        whisper_free(ctx_);
        ctx_ = nullptr;
    }
    cohere_.reset();
}

bool SttEngine::loaded() {
    std::lock_guard<std::mutex> lock(mutex_);
    return ctx_ != nullptr || cohere_ != nullptr;
}

std::string SttEngine::description() {
    std::lock_guard<std::mutex> lock(mutex_);
    return cohere_ ? cohere_->name() : ctx_ ? whisper_model_type_readable(ctx_) : "";
}

bool SttEngine::multilingual() {
    std::lock_guard<std::mutex> lock(mutex_);
    return cohere_ || (ctx_ && whisper_is_multilingual(ctx_));
}

namespace {

// One fast core stays free for the interface.
int choose_threads(int wanted) {
    const int fast = (int) cpu_topology().fast_cores.size();
    return wanted > 0 ? wanted : std::max(1, std::min(fast > 4 ? fast - 1 : fast, 6));
}

} // namespace

bool SttEngine::load(const std::string & path, bool light, std::string & error) {
    std::lock_guard<std::mutex> lock(mutex_);
    unload_model_locked();
    if (CohereModel::recognises(path)) {
        auto model = std::make_unique<CohereModel>();
        if (!model->load(path, choose_threads(0), light, error)) {
            MLOGE("speech model: %s", error.c_str());
            return false;
        }
        model->watch(&cancel_);
        cohere_ = std::move(model);
        return true;
    }
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    ctx_ = whisper_init_from_file_with_params(path.c_str(), params);
    if (!ctx_) {
        error = "unreadable: whisper.cpp does not take it";
    }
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

void SttEngine::ensure_lexicon_locked(const SttConfig & config) {
    if (!lexicon_ || lexicon_paths_ != config.lexicon_paths) {
        lexicon_ = std::make_unique<Lexicon>();
        for (const std::string & path : config.lexicon_paths) {
            if (!lexicon_->add_file(path)) {
                MLOGW("cannot read the word list %s", path.c_str());
            }
        }
        lexicon_paths_ = config.lexicon_paths;
    }
    lexicon_->set_names(config.names);
}

bool SttEngine::speech_in_block_locked(const std::vector<float> & pcm, std::vector<Span> & out) {
    out.clear();
    whisper_vad_params params = whisper_vad_default_params();
    // The usual 0.5 is made for a microphone near the mouth. From three meters away it
    // loses a third of what people say, and Whisper then guesses at the scraps that are left.
    params.threshold = 0.12f;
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

// The quietest moment between two places: where nobody talks, or at least
// where a word is least likely to be cut in half.
int64_t quietest(const float * pcm, int64_t from, int64_t to) {
    constexpr int64_t kWindow = 3 * kRate / 10;
    constexpr int64_t kStep = kRate / 100;
    if (to - from <= kWindow) {
        return (from + to) / 2;
    }
    double sum = 0;
    for (int64_t i = from; i < from + kWindow; ++i) {
        sum += (double) pcm[i] * pcm[i];
    }
    double lowest = sum;
    int64_t best = from;
    for (int64_t at = from; at + kWindow + kStep <= to; at += kStep) {
        for (int64_t i = at; i < at + kStep; ++i) {
            sum += (double) pcm[i + kWindow] * pcm[i + kWindow] - (double) pcm[i] * pcm[i];
        }
        if (sum < lowest) {
            lowest = sum;
            best = at + kStep;
        }
    }
    return best + kWindow / 2;
}

// The place to end a block: the middle of the longest silence near its end.
int64_t cut_point(const std::vector<Span> & speech, const std::vector<float> & pcm) {
    const int64_t length = (int64_t) pcm.size();
    int64_t best_gap = 0;
    int64_t cut = 0;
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
    return best_gap > 0 ? cut : quietest(pcm.data(), length - std::min(length, 10 * kRate), length);
}

struct CallbackData {
    whisper_context * ctx;
    const SttSink * sink;
    std::atomic<bool> * cancel;
    const std::vector<Piece> * pieces;
    int64_t total;
    int64_t block_begin;
    int64_t block_length;
};

// Also true for a lone half of a letter.
bool has_letters(const std::string & text) {
    for (size_t i = 0; i < text.size();) {
        const char32_t c = utf8_next(text, i);
        if (c == 0xFFFD || letter_of(c).script != Script::None) {
            return true;
        }
    }
    return false;
}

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
            const float sure = has_letters(text) ? data.p : 1.0f;  // a doubtful comma is no doubtful word
            if (seg.words.empty() || text[0] == ' ') {
                seg.words.push_back({w0, std::max(w0, w1), text, sure});
            } else {
                // Later pieces of a word, and the punctuation behind it. A piece may
                // even be half a letter, so the bytes are simply joined.
                seg.words.back().text += text;
                seg.words.back().t1_ms = std::max(seg.words.back().t1_ms, w1);
                seg.words.back().confidence = std::min(seg.words.back().confidence, sure);
            }
            p_sum += data.p;
            ++p_count;
        }
        if (seg.words.empty()) {
            continue;
        }
        seg.confidence = p_count > 0 ? p_sum / p_count : 0;
        if (d->sink->on_segment) {
            d->sink->on_segment(seg);
        }
    }
}

} // namespace

// One stretch of a long recording, as it is going to be worked on.
struct SttEngine::Stretch {
    int64_t begin = 0;          // where it starts in the file
    int64_t length = 0;         // how much of the file is read for it
    int64_t cut = 0;            // how much of that is worked on: the rest opens the next stretch
    bool detected = false;      // the detector has listened to it
    std::vector<Span> speech;   // where the detector hears a voice, at whatever loudness
    std::vector<Span> plain;    // where it hears one in the sound as it is
    std::vector<Span> given;    // what Whisper is given of all that: see survey_locked
    bool drowned = false;       // the noise around the voices here is as loud as they are
    std::vector<float> chance;  // how likely a voice is, for every moment
    std::vector<float> loud;    // how loud every moment is
};

void SttEngine::cancel(int64_t ticket) {
    std::lock_guard<std::mutex> lock(tickets_mutex_);
    if (ticket == 0) {
        return;
    }
    if (ticket == running_ticket_) {
        cancel_.store(true);
    } else {
        if (cancelled_tickets_.size() >= 64) {
            cancelled_tickets_.erase(cancelled_tickets_.begin());
        }
        cancelled_tickets_.push_back(ticket);
    }
}

SttResult SttEngine::transcribe(const SttConfig & config, const SttSink & sink) {
    std::lock_guard<std::mutex> lock(mutex_);
    {
        std::lock_guard<std::mutex> tickets(tickets_mutex_);
        running_ticket_ = config.ticket;
        bool wished = false;
        if (config.ticket != 0) {
            // Tickets only grow: what was wished for an earlier one has nothing left to stop.
            for (auto it = cancelled_tickets_.begin(); it != cancelled_tickets_.end();) {
                wished = wished || *it == config.ticket;
                it = *it <= config.ticket ? cancelled_tickets_.erase(it) : it + 1;
            }
        }
        cancel_ = wished;
    }
    struct Finished {
        SttEngine & engine;
        ~Finished() {
            std::lock_guard<std::mutex> tickets(engine.tickets_mutex_);
            engine.running_ticket_ = 0;
        }
    } finished{*this};

    SttResult result;
    if (cancel_) {
        result.cancelled = true;
        return result;
    }
    if (!ctx_ && !cohere_) {
        result.problem = "unloaded: no model";
        return result;
    }
    WavReader wav;
    if (!wav.open(config.audio_path)) {
        result.problem = "sound: not a 16 kHz mono 16-bit WAV file";
        return result;
    }
    // First a look at all of it: where it will be cut, where the detector hears voices,
    // and whether the detector can be believed.
    const bool have_vad = !config.vad_model_path.empty() && ensure_vad_locked(config.vad_model_path);
    std::vector<Stretch> stretches;
    Room room;
    const bool looked = survey_locked(wav, config.pieces, have_vad, ctx_ != nullptr, [&](float fraction) {
        if (sink.on_progress) {
            sink.on_progress(kLook * fraction);
        }
    }, stretches, room, result.heard);
    ensure_lexicon_locked(config);
    if (looked) {
        SttSink counting = sink;
        counting.on_progress = [&](float fraction) {
            if (sink.on_progress) {
                sink.on_progress(kLook + (1 - kLook) * fraction);
            }
        };
        counting.on_segment = [&](const Segment & segment) {
            if (segment.reading == 0) {
                ++result.segments;
                result.heard.words += (int) segment.words.size();
            }
            if (cohere_ || lexicon_->empty()) {
                if (sink.on_segment) {
                    sink.on_segment(segment);
                }
                return;
            }
            // Whisper does not ask the dictionary while it writes, so its words are looked up here.
            Segment checked = segment;
            for (Word & w : checked.words) {
                w.strange = lexicon_->strange(w.text);
            }
            if (sink.on_segment) {
                sink.on_segment(checked);
            }
        };
        if (cohere_) {
            transcribe_cohere_locked(config, counting, wav, stretches, room, result);
        } else {
            transcribe_whisper_locked(config, counting, wav, stretches, result);
        }
    }
    if (cancel_ && !result.ok) {
        result.cancelled = true;
    } else if (!result.ok) {
        if (result.problem.empty()) {
            result.problem = "sound: the recording cannot be read";
        }
        MLOGE("nothing was written: %s", result.problem.c_str());
    }
    return result;
}

// Goes through the whole recording once before a word is written: where it will be cut,
// where the detector hears voices, and whether the detector can be believed at all.
bool SttEngine::survey_locked(WavReader & wav, const std::vector<Span> & pieces, bool with_detector,
                              bool cut_between_voices, const std::function<void(float)> & on_progress,
                              std::vector<Stretch> & stretches, Room & room, Heard & heard) {
    stretches.clear();
    const int64_t total = wav.samples();
    Survey survey;
    std::vector<float> pcm;
    std::vector<float> other;  // the same sound at another loudness
    std::vector<Span> more;
    size_t piece = 0;
    for (int64_t pos = 0; pos < total;) {
        if (cancel_) {
            return false;
        }
        int64_t block = kBlock;
        if (!pieces.empty()) {
            if (piece == pieces.size()) {
                break;
            }
            pos = pieces[piece].begin;
            block = pieces[piece].end - pos;
            ++piece;
        }
        if (block <= 0 || wav.read(pos, block, pcm) <= 0) {
            MLOGE("the recording cannot be read at %lld s", (long long) (pos / kRate));
            return false;
        }
        Stretch s;
        s.begin = pos;
        s.length = (int64_t) pcm.size();
        s.loud = loudness(pcm.data(), s.length);
        s.chance.assign(s.loud.size(), 0.0f);
        if (with_detector) {
            // The detector listens to the sound as it is, and again at the loudness at
            // which it hears best. Whoever it hears in one of them is there.
            std::vector<float> gains = gains_for_detector(s.loud);
            gains.insert(gains.begin(), 1.0f);
            for (size_t g = 0; g < gains.size() && !cancel_; ++g) {
                if (g > 0) {
                    turned(pcm, gains[g], other);
                }
                if (!speech_in_block_locked(g > 0 ? other : pcm, more)) {
                    continue;
                }
                const int known = std::min((int) s.chance.size(), whisper_vad_n_probs(vad_));
                const float * chance = whisper_vad_probs(vad_);
                for (int m = 0; m < known; ++m) {
                    s.chance[(size_t) m] = std::max(s.chance[(size_t) m], chance[m]);
                }
                s.speech = joined(s.speech, more);
                if (g == 0) {
                    s.plain = more;
                }
                s.detected = true;
            }
            if (cancel_) {
                return false;
            }
        }
        const bool last = !pieces.empty() || pos + s.length >= total;
        if (last) {
            s.cut = s.length;
        } else if (cut_between_voices && s.detected) {
            // Between the voices that Whisper was always given: a recording is cut where it was before.
            s.cut = cut_point(s.plain, pcm);
        } else {
            s.cut = quietest(pcm.data(), s.length - std::min(s.length, 10 * kRate), s.length);
        }
        s.cut = std::max<int64_t>(1, std::min(s.cut, s.length));
        const auto moments_before = [&s](int64_t cut) {
            return std::min<int64_t>((int64_t) s.loud.size(), (cut + kMoment - 1) / kMoment);
        };
        if (s.detected) {
            const std::vector<float> each = powers(pcm.data(), s.length);  // as many moments as in s.loud
            const float * chance = s.chance.data();
            const int64_t all = (int64_t) each.size();
            // Whisper is given what the detector hears in the sound as it is, as it always
            // was. Where that is most of the voices, nothing else: the same recording gives
            // the same text as before. Where the detector is hard of hearing, in a faint
            // recording, also what it hears only with help, but of that only where it is sure
            // of a voice that stands clear of the noise next to it. In a noise as loud as the
            // voices it hears, with help, one voice all through the noise, and Whisper, given
            // all of that, makes up whole sentences.
            s.given = s.plain;
            if (cut_between_voices && hard_of_hearing(s.plain, s.speech, s.cut)) {
                s.given = joined(s.plain, clear_of_noise(s.speech, s.plain, each.data(), chance, all, kNoiseDb));
                if (!last && s.given != s.plain) {
                    s.cut = std::max<int64_t>(1, std::min(cut_point(s.given, pcm), s.length));
                }
            }
            // Is the noise as loud as the voices? That is asked of every stretch by itself,
            // and of the noise next to its voices: people walk from a quiet room into a loud one.
            s.drowned = among_voices(each.data(), chance, all, 0, moments_before(s.cut)).drowned(kNoiseDb);
        }
        const int64_t moments = moments_before(s.cut);
        survey.add(s.loud.data(), s.detected ? s.chance.data() : nullptr, moments);
        for (const Span & voice : s.speech) {
            heard.voice_ms += to_ms(std::max<int64_t>(0, std::min(voice.end, s.cut) - std::min(voice.begin, s.cut)));
        }
        pos += s.cut;
        stretches.push_back(std::move(s));
        if (on_progress && total > 0) {
            on_progress((float) ((double) pos / total));
        }
    }
    room = survey.room();
    heard.total_ms = to_ms(total);
    heard.silent_ms = to_ms(room.silent * kMoment);
    heard.quiet_db = decibels(room.quiet);
    heard.voice_db = room.voice > 0 ? decibels(room.voice) : 0;
    heard.clear = room.clear(kClearDb);
    int64_t drowned = 0;
    for (const Stretch & s : stretches) {
        drowned += s.drowned ? s.cut : 0;
    }
    heard.drowned = total > 0 && drowned * 2 >= total;
    return true;
}

void SttEngine::transcribe_whisper_locked(const SttConfig & config, const SttSink & sink, WavReader & wav,
                                          const std::vector<Stretch> & stretches, SttResult & result) {
    const int threads = choose_threads(config.threads);
    std::string prompt;  // whisper spells names better when it has seen them, but reads only a short text
    for (size_t i = 0; i < std::min<size_t>(config.names.size(), 12); ++i) {
        prompt += (prompt.empty() ? "" : ", ") + config.names[i];
    }
    prompt += prompt.empty() ? "" : ".";
    const int64_t total = wav.samples();
    std::string language = whisper_is_multilingual(ctx_) ? config.language : "en";
    Heard & heard = result.heard;

    std::vector<float> pcm;
    for (const Stretch & s : stretches) {
        if (cancel_) {
            return;
        }
        if (wav.read(s.begin, s.length, pcm) != s.length) {
            MLOGE("the recording cannot be read at %lld s", (long long) (s.begin / kRate));
            return;
        }
        // Whisper is given only what the detector takes for a voice. Elsewhere it does not
        // stay silent: over a noise, or over nothing at all, it writes the credits of a film.
        // Which of the voices it is given is decided in survey_locked.
        const std::vector<Span> everything{Span{0, s.length}};
        const std::vector<Span> & speech = !s.detected ? everything : s.given;

        // Join what is speech and leave the silence out: faster, and it keeps
        // whisper from inventing sentences where nobody talks.
        std::vector<float> joined;
        std::vector<Piece> pieces;
        std::vector<Span> absolute;
        for (const Span & voice : speech) {
            const int64_t begin = std::min(voice.begin, s.cut);
            const int64_t end = std::min(voice.end, s.cut);
            if (end - begin < kMinSpeech) {
                continue;
            }
            if (!joined.empty()) {
                joined.insert(joined.end(), (size_t) kGap, 0.0f);
            }
            pieces.push_back({(int64_t) joined.size(), s.begin + begin, end - begin});
            absolute.push_back({s.begin + begin, s.begin + end});
            joined.insert(joined.end(), pcm.begin() + begin, pcm.begin() + end);
            heard.listened_ms += to_ms(end - begin);
        }
        if (sink.on_speech) {
            sink.on_speech(absolute);
        }

        if (!pieces.empty()) {
            ++heard.pieces;
            if ((int64_t) joined.size() < kRate + kGap) {
                joined.resize((size_t) (kRate + kGap), 0.0f);  // whisper refuses less than a second
            }
            CallbackData data{ctx_, &sink, &cancel_, &pieces, total, s.begin, s.cut};

            whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
            params.n_threads = threads;
            params.language = language.empty() ? "auto" : language.c_str();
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
            params.initial_prompt = prompt.empty() ? nullptr : prompt.c_str();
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
                return;
            }
            if (code != 0) {
                result.problem = "compute: whisper_full says " + std::to_string(code);
                return;
            }
            if (result.language.empty()) {
                const char * name = whisper_lang_str(whisper_full_lang_id(ctx_));
                result.language = name ? name : "";
            }
            if (language.empty()) {
                language = result.language;  // one conversation, one language
            }
        }
        if (sink.on_progress && total > 0) {
            sink.on_progress((float) ((double) (s.begin + s.cut) / total));
        }
    }
    result.ok = true;
}

namespace {

bool ends_sentence(const std::string & word) {
    for (const char * mark : {".", "!", "?", ";", "…", "·"}) {
        const size_t n = std::strlen(mark);
        if (word.size() >= n && word.compare(word.size() - n, n, mark) == 0) {
            return true;
        }
    }
    return false;
}

} // namespace

// Pieces of about the same length: a short rest at the end would have to be
// understood without what was said before it.
void cut_pieces(const std::vector<float> & pcm, const Span & part, int64_t longest, std::vector<Span> & out) {
    for (int64_t begin = part.begin; begin < part.end;) {
        const int64_t rest = part.end - begin;
        int64_t end = part.end;
        if (rest > longest) {
            const int64_t ideal = begin + rest / ((rest + longest - 1) / longest);
            end = quietest(pcm.data(), std::max(begin + longest / 3, ideal - 5 * kRate), std::min(begin + longest, ideal + 5 * kRate));
        }
        out.push_back({begin, end});
        begin = end;
    }
}

void SttEngine::transcribe_cohere_locked(const SttConfig & config, const SttSink & sink, WavReader & wav,
                                         const std::vector<Stretch> & stretches, const Room & room, SttResult & result) {
    ReadOptions options;
    options.language = cohere_->speaks(config.language) ? config.language : "";
    options.beams = config.beams;
    options.lexicon = lexicon_.get();
    options.price = config.price;
    Heard & heard = result.heard;

    const int64_t total = wav.samples();
    const int64_t longest = cohere_->max_samples();
    std::vector<float> pcm;
    int64_t greek = 0;
    int64_t letters = 0;

    int piece = 0;

    // Hands out one reading of a piece that begins at `offset`, sentence by sentence.
    const auto write = [&](const std::vector<HeardWord> & words, int64_t offset, int reading, float score) {
        Segment segment;
        const auto emit = [&] {
            if (!segment.words.empty()) {
                float sum = 0;
                for (const Word & w : segment.words) {
                    sum += w.confidence;
                }
                segment.t0_ms = segment.words.front().t0_ms;
                segment.t1_ms = segment.words.back().t1_ms;
                segment.confidence = sum / (float) segment.words.size();
                segment.piece = piece;
                segment.reading = reading;
                segment.score = score;
                if (sink.on_segment) {
                    sink.on_segment(segment);
                }
            }
            segment = Segment();
        };
        for (const HeardWord & w : words) {
            if (!segment.words.empty() && offset + w.t0_ms - segment.words.back().t1_ms > 1500) {
                emit();
            }
            segment.words.push_back({offset + w.t0_ms, offset + w.t1_ms, " " + w.text, w.confidence, w.strange});
            if (ends_sentence(w.text)) {
                emit();
            }
        }
        emit();
    };
    // The search compares readings by what a token of them costs on average, or the shortest would win.
    // Here it is what the whole piece costs, had they all been as long as the best one.
    const auto value = [](const Reading & r, const Reading & best) { return r.score * (float) (best.tokens.size() + 1); };

    // Writes the recording down. This model stays silent where nobody speaks, so it may
    // be given more than the detector asks for: everything that could hide a voice from
    // it, and with `everywhere` every second that has a sound in it.
    const auto listen = [&](bool everywhere) {
        for (const Stretch & s : stretches) {
            if (cancel_) {
                return false;
            }
            if (wav.read(s.begin, s.length, pcm) != s.length) {
                MLOGE("the recording cannot be read at %lld s", (long long) (s.begin / kRate));
                return false;
            }
            if (!everywhere && sink.on_speech) {
                std::vector<Span> absolute;
                for (const Span & voice : s.speech) {
                    if (std::min(voice.end, s.cut) - voice.begin >= kMinSpeech) {
                        absolute.push_back({s.begin + voice.begin, s.begin + std::min(voice.end, s.cut)});
                    }
                }
                sink.on_speech(absolute);
            }
            // Where the detector could not listen at all, nothing is known: all of it is listened to.
            std::vector<char> counts = may_hide_a_voice(s.loud, room, kClearDb, everywhere || !s.detected, true);
            for (size_t m = 0; m < counts.size(); ++m) {
                counts[m] = counts[m] || s.chance[m] >= kNobody;
            }
            std::vector<Span> pieces;
            for (Span & part : around(counts, s.length, kRate, kSilence)) {
                part.end = std::min(part.end, s.cut);
                cut_pieces(pcm, part, longest, pieces);
            }

            for (const auto & [begin, end] : pieces) {
                std::vector<HeardWord> words;
                std::vector<Reading> readings;
                const bool heard_it = cohere_->listen(pcm.data() + begin, end - begin) && cohere_->read(options, readings) &&
                                      cohere_->words(readings.front(), options, words);
                if (cancel_) {
                    return false;
                }
                // A piece too short to listen to is no failure.
                if (!heard_it && (!cohere_->problem().empty() || end - begin > kRate)) {
                    result.problem = cohere_->problem().empty() ? "compute: nothing came of a piece" : cohere_->problem();
                    result.problem += ", at " + std::to_string((s.begin + begin) / kRate) + " s";
                    return false;
                }
                heard.listened_ms += to_ms(end - begin);
                ++heard.pieces;
                heard.wordless += words.empty();
                write(words, to_ms(s.begin + begin), 0, readings.empty() ? 0 : value(readings.front(), readings.front()));
                for (const HeardWord & w : words) {
                    for (size_t i = 0; i < w.text.size();) {
                        const Script script = letter_of(utf8_next(w.text, i)).script;
                        greek += script == Script::Greek;
                        letters += script == Script::Greek || script == Script::Other;
                    }
                }
                for (size_t r = 1; config.doubts && !words.empty() && r < readings.size(); ++r) {
                    std::vector<HeardWord> other;
                    if (cohere_->words(readings[r], options, other)) {
                        write(other, to_ms(s.begin + begin), (int) r, value(readings[r], readings.front()));
                    }
                }
                ++piece;
                if (sink.on_progress) {
                    sink.on_progress((float) ((double) (s.begin + end) / total));
                }
            }
            if (sink.on_progress) {
                sink.on_progress((float) ((double) (s.begin + s.cut) / total));
            }
        }
        return true;
    };

    if (!listen(false)) {
        return;
    }
    if (heard.words == 0 && heard.listened_ms + heard.silent_ms + 2000 < heard.total_ms) {
        // Not one word. Before saying so, every second with a sound in it is listened to.
        heard.twice = true;
        heard.listened_ms = 0;
        heard.pieces = 0;
        heard.wordless = 0;
        if (sink.on_again) {
            sink.on_again();
        }
        if (!listen(true)) {
            return;
        }
    }
    result.language = !options.language.empty() ? options.language : letters == 0 ? "" : 2 * greek >= letters ? "el" : "en";
    result.ok = true;
}

bool SttEngine::detect_speech(const std::string & audio_path, const std::string & vad_model_path, std::vector<Span> & out,
                              Heard * heard) {
    std::lock_guard<std::mutex> lock(mutex_);
    out.clear();
    WavReader wav;
    if (!wav.open(audio_path) || !ensure_vad_locked(vad_model_path)) {
        return false;
    }
    cancel_ = false;
    std::vector<Stretch> stretches;
    Room room;
    Heard numbers;
    if (!survey_locked(wav, {}, true, false, nullptr, stretches, room, numbers)) {
        return false;
    }
    for (const Stretch & s : stretches) {
        if (!s.detected) {
            return false;
        }
        for (const Span & voice : s.speech) {
            const Span shifted{s.begin + std::min(voice.begin, s.cut), s.begin + std::min(voice.end, s.cut)};
            if (shifted.end <= shifted.begin) {
                continue;
            }
            if (!out.empty() && shifted.begin <= out.back().end) {
                out.back().end = std::max(out.back().end, shifted.end);
            } else {
                out.push_back(shifted);
            }
        }
    }
    if (heard) {
        *heard = numbers;
    }
    return true;
}

} // namespace mneme
