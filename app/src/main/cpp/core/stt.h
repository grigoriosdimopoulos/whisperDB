#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "cohere.h"
#include "lexicon.h"
#include "sound.h"

struct whisper_context;
struct whisper_vad_context;

namespace mneme {

// Reads 16-bit mono 16 kHz WAV files piece by piece, so a three hour meeting
// never has to fit in memory.
class WavReader {
public:
    ~WavReader();
    bool open(const std::string & path);
    int64_t samples() const { return samples_; }
    // Reads up to `count` samples starting at `first`; returns how many it got.
    int64_t read(int64_t first, int64_t count, std::vector<float> & out);

private:
    void * file_ = nullptr;
    int64_t data_offset_ = 0;
    int64_t samples_ = 0;
};

struct Word {
    int64_t t0_ms = 0;
    int64_t t1_ms = 0;
    std::string text;       // with a space in front of it
    float confidence = 1;   // how sure the model was of its least certain part
    bool strange = false;   // no dictionary has it
};

struct Segment {
    int64_t t0_ms = 0;
    int64_t t1_ms = 0;
    float   no_speech = 0;
    float   confidence = 0;  // mean token probability
    std::vector<Word> words;
    int     piece = 0;       // the piece of sound it was heard in (Cohere only)
    int     reading = 0;     // 0 for what was written down, above that for what could have been: see SttConfig::doubts
    float   score = 0;       // how likely the model finds this reading of the piece, in nats
};

struct SttConfig {
    std::string audio_path;
    std::string vad_model_path;
    std::string language;        // "el", "en", ... or empty to detect
    std::vector<std::string> names;          // people who may be mentioned
    std::vector<std::string> lexicon_paths;  // word graphs, see scripts/build-lexicon.py
    int  threads = 0;            // 0: as many as this phone has fast cores to spare
    int  beams = 4;              // readings of the sound that are followed side by side
    SpellingPrice price{8, 2};   // what an unknown word costs, in nats
    // Where the recording has been cut already, in samples and in order: each piece is heard by itself, and nothing
    // between them. Empty: all of it, cut wherever it is quiet.
    std::vector<Span> pieces;
    bool doubts = false;         // hand out the other readings of every piece as well, for somebody else to choose from (Cohere only)
    int64_t ticket = 0;          // who asked: cancel(ticket) stops this work and no other. 0: nobody in particular
};

struct SttSink {
    std::function<void(float fraction)> on_progress;
    std::function<void(const Segment &)> on_segment;
    std::function<void(const std::vector<Span> &)> on_speech;  // speech spans, in file samples
    std::function<void()> on_again;  // not a word was understood: all of it is listened to once more, from the start
};

// What became of the sound of a recording: for telling the truth when no words came out of it.
struct Heard {
    int64_t total_ms = 0;     // its length
    int64_t listened_ms = 0;  // how much of it the model was given
    int64_t voice_ms = 0;     // where the detector heard a voice
    int64_t silent_ms = 0;    // without any sound at all
    int pieces = 0;           // how many pieces the model was given
    int wordless = 0;         // and for how many of them it wrote nothing (Cohere only)
    int words = 0;
    float quiet_db = 0;       // how loud its quiet moments are, in dB below full scale
    float voice_db = 0;       // and its voices, where the detector is sure of one; 0 when it is sure of none
    bool clear = false;       // quiet between the words: the detector was believed
    bool twice = false;       // nothing was understood at first, so all of it was listened to
    bool drowned = false;     // in most of it the noise is about as loud as the voices
};

struct SttResult {
    bool ok = false;
    bool cancelled = false;
    std::string problem;  // why not, beginning with one word: sound, unloaded, or one of CohereModel::problem
    std::string language;
    int  segments = 0;
    Heard heard;
};

// Cuts a part of the sound into pieces of at most `longest` samples, each at a quiet moment.
void cut_pieces(const std::vector<float> & pcm, const Span & part, int64_t longest, std::vector<Span> & out);

// Writes down speech, with whichever of the two kinds of model was loaded:
// Cohere Transcribe 2 (.gguf) or Whisper (.bin).
class SttEngine {
public:
    SttEngine() = default;
    ~SttEngine();
    SttEngine(const SttEngine &) = delete;
    SttEngine & operator=(const SttEngine &) = delete;

    // `light` and what `error` says: see CohereModel::load. Whisper has only one way.
    bool load(const std::string & path, bool light, std::string & error);
    void unload();
    bool loaded();
    std::string description();
    bool multilingual();

    SttResult transcribe(const SttConfig & config, const SttSink & sink);

    // Only a look at a recording, without a hearing model: where the detector hears
    // voices, and what its sound is like.
    bool detect_speech(const std::string & audio_path, const std::string & vad_model_path, std::vector<Span> & out,
                       Heard * heard = nullptr);

    // Stops whatever is being written down right now.
    void cancel() { cancel_.store(true); }
    // Stops the work that was or will be started with this ticket, and no other: the wish
    // may arrive before the work has begun, or after the next one has.
    void cancel(int64_t ticket);

private:
    struct Stretch;
    void transcribe_whisper_locked(const SttConfig & config, const SttSink & sink, WavReader & wav,
                                   const std::vector<Stretch> & stretches, SttResult & result);
    void transcribe_cohere_locked(const SttConfig & config, const SttSink & sink, WavReader & wav,
                                  const std::vector<Stretch> & stretches, const Room & room, SttResult & result);
    bool survey_locked(WavReader & wav, const std::vector<Span> & pieces, bool with_detector, bool cut_between_voices,
                       const std::function<void(float)> & on_progress, std::vector<Stretch> & stretches, Room & room,
                       Heard & heard);
    void unload_model_locked();
    bool ensure_vad_locked(const std::string & path);
    void ensure_lexicon_locked(const SttConfig & config);
    bool speech_in_block_locked(const std::vector<float> & pcm, std::vector<Span> & out);

    std::mutex mutex_;
    std::atomic<bool> cancel_{false};
    std::mutex tickets_mutex_;
    std::vector<int64_t> cancelled_tickets_;  // wishes that came before their work
    int64_t running_ticket_ = 0;
    whisper_context * ctx_ = nullptr;
    std::unique_ptr<CohereModel> cohere_;
    whisper_vad_context * vad_ = nullptr;
    std::string vad_path_;
    std::unique_ptr<Lexicon> lexicon_;
    std::vector<std::string> lexicon_paths_;
};

} // namespace mneme
