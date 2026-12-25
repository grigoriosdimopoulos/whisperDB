#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <mutex>
#include <string>
#include <vector>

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

struct Span {
    int64_t begin = 0;  // samples
    int64_t end = 0;
};

struct Word {
    int64_t t0_ms = 0;
    int64_t t1_ms = 0;
    std::string text;
};

struct Segment {
    int64_t t0_ms = 0;
    int64_t t1_ms = 0;
    float   no_speech = 0;
    float   confidence = 0;  // mean token probability
    std::vector<Word> words;
};

struct SttConfig {
    std::string audio_path;
    std::string vad_model_path;
    std::string language;        // "el", "en", ... or empty to detect
    std::string initial_prompt;  // names and terms to expect
    bool translate = false;
    int  threads = 0;
};

struct SttSink {
    std::function<void(float fraction)> on_progress;
    std::function<void(const Segment &)> on_segment;
    std::function<void(const std::vector<Span> &)> on_speech;  // speech spans, in file samples
};

struct SttResult {
    bool ok = false;
    bool cancelled = false;
    std::string language;
    int  segments = 0;
};

class SttEngine {
public:
    SttEngine() = default;
    ~SttEngine();
    SttEngine(const SttEngine &) = delete;
    SttEngine & operator=(const SttEngine &) = delete;

    bool load(const std::string & path);
    void unload();
    bool loaded();
    std::string description();
    bool multilingual();

    SttResult transcribe(const SttConfig & config, const SttSink & sink);

    // Only the speech detection, without a whisper model.
    bool detect_speech(const std::string & audio_path, const std::string & vad_model_path, std::vector<Span> & out);

    void cancel() { cancel_.store(true); }

private:
    bool ensure_vad_locked(const std::string & path);
    bool speech_in_block_locked(const std::vector<float> & pcm, std::vector<Span> & out);

    std::mutex mutex_;
    std::atomic<bool> cancel_{false};
    whisper_context * ctx_ = nullptr;
    whisper_vad_context * vad_ = nullptr;
    std::string vad_path_;
};

} // namespace mneme
