#pragma once

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "lexicon.h"

namespace mneme {

// Something that could be written next, and how much the model wants it.
struct Candidate {
    int32_t token = 0;
    float   logit = 0;
};

// Keeps a small model from making up Greek words. It writes a word in two or three pieces, and now and then it begins
// one that it cannot end: «τα πράγματα έχουν πη…». So a piece that makes a word which nobody knows is dear, and where
// the model wants nothing else, the word is taken back and written differently. That is why no word is shown before it
// is finished.
class Wording {
public:
    // known: the words that exist, and those that were said. piece: the text of a token; what ends the answer is a
    // new line here. rewind: whether the model can take back what it has written.
    Wording(const Lexicon & known, std::function<std::string(int32_t)> piece, bool rewind);

    // Puts a price on what could be written next. When it is better to write the word differently, this returns how
    // many tokens have to be taken back for that, and next holds what can be written in their place.
    int weigh(std::vector<Candidate> & next);

    // One of those was chosen. Returns the text that stays as it is from now on.
    std::string write(int32_t token);

    // The word that stands at the end of the answer.
    std::string rest();

private:
    struct State {
        Spelling    spelling;
        std::string broken;  // the first byte of a letter whose second one comes with the next token
    };
    // One token of the word that is being written.
    struct Step {
        State before;
        float worth = 0;                 // how likely the word was up to here, as a logarithm
        std::vector<Candidate> others;   // what could be written instead, the best first
        std::string text;
    };

    // The letters that are whole now. The beginning of one at the end waits for the next piece.
    static Lexicon::Letters read(State & state, const std::string & piece);
    float price(State & state, const std::string & piece) const;

    const Lexicon & known_;
    std::function<std::string(int32_t)> piece_;
    bool rewind_;

    State state_;
    float worth_ = 0;
    std::vector<Step> word_;
    std::vector<Candidate> choices_;  // what weigh() left
    int tries_ = 0;
};

} // namespace mneme
