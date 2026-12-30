#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "lexicon.h"

namespace mneme {

// How to write down what was heard.
struct ReadOptions {
    std::string language;               // "el", "en", ... or empty: the model decides
    int beams = 4;                      // how many readings are followed side by side
    const Lexicon * lexicon = nullptr;  // the words that exist
    SpellingPrice price;                // how much more likely an unknown word has to be than a known one
};

struct Reading {
    std::string text;
    std::vector<int32_t> tokens;
    std::vector<float> logp;  // of each token
    float acoustic = 0;       // their sum
    float price = 0;          // paid for words that no dictionary has
    float score = 0;          // what the readings are compared by
};

struct HeardWord {
    std::string text;       // with the punctuation behind it, without spaces
    int64_t t0_ms = 0;      // from the start of the piece
    int64_t t1_ms = 0;
    float confidence = 0;   // probability of its least certain part, less for a word that no dictionary has
    bool strange = false;   // no dictionary has it
};

// Cohere Transcribe 2, a speech model that knows Greek: an encoder of 24 or 48
// conformer blocks listens to up to 35 seconds at once, and a small decoder
// writes the text. Our own implementation on ggml, because the search has to
// ask the dictionary while it writes. The network follows Cohere's release and
// its port in handy-computer/transcribe.cpp (MIT), whose GGUF files it reads.
class CohereModel {
public:
    static constexpr int kRate = 16000;

    CohereModel();
    ~CohereModel();
    CohereModel(const CohereModel &) = delete;
    CohereModel & operator=(const CohereModel &) = delete;

    // Looks only at the beginning of the file.
    static bool recognises(const std::string & path);

    bool load(const std::string & path, int threads, std::string & error);
    std::string name() const;
    bool speaks(const std::string & language) const;
    int max_samples() const;  // how much sound fits into one piece

    // Makes long computations stop early.
    void watch(const std::atomic<bool> * cancel);

    bool listen(const float * pcm, int64_t samples);
    // The readings of the last piece, best first.
    bool read(const ReadOptions & options, std::vector<Reading> & out);
    // When each word was said.
    bool words(const Reading & reading, const ReadOptions & options, std::vector<HeardWord> & out);

    // The last piece failed because what was computed for it are no numbers any more: the file is
    // damaged, or this processor does something wrong. The sound has nothing to do with it.
    bool broken() const;

    // The output of the encoder for the last piece, for comparison with the reference.
    bool encoded(std::vector<float> & out, int & frames, int & width) const;

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

} // namespace mneme
