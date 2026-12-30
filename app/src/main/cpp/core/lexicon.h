#pragma once

#include <array>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "letters.h"

namespace mneme {

// Many words as one graph of letters. Words share their beginnings and their
// endings, so the 830,000 word forms of a Greek dictionary take a few hundred
// kilobytes, and a word can be followed letter by letter while it is written.
class WordGraph {
public:
    static constexpr int32_t kNowhere = -1;
    static constexpr int32_t kStart = 0;

    bool load(const std::string & path);
    void build(const std::vector<std::string> & words);  // a handful of names

    size_t edges() const { return edges_.size(); }

    // Where the word stands after one more letter.
    int32_t next(int32_t at, uint8_t code) const;
    bool ends_word(int32_t at) const { return at > 0 && (edges_[(size_t) at] & kEnd) != 0; }

private:
    // One edge: letter (6 bits), "a word may end here", "last edge of its
    // node", and where the edges of the next node begin.
    static constexpr uint32_t kLetter = 0x3F;
    static constexpr uint32_t kEnd = 0x40;
    static constexpr uint32_t kLast = 0x80;

    std::vector<uint32_t> edges_;
};

// How far a word has been written, and whether it can still become one.
struct Spelling {
    static constexpr int kGraphs = 3;
    std::array<int32_t, kGraphs> at{{0, 0, 0}};
    uint8_t letters = 0;
    bool capital = false;     // begins with a capital letter
    bool small = false;       // has a small letter behind the first one; words all in capitals carry no accents
    bool accent = false;      // the stress mark has been written
    bool greek = false;
    bool other = false;       // has letters of another alphabet
    bool after_digit = false; // the ending of a number: 5ος
    bool digit = false;       // the character before was a digit
    bool charged = false;     // the price has been paid for this word
};

struct SpellingPrice {
    float word = 0;  // nats, for a word that no dictionary has
    float name = 0;  // the same when it begins with a capital letter
};

// The words that exist. While the speech model writes, every step asks here
// what it costs to go on with a certain piece of text.
class Lexicon {
public:
    bool add_file(const std::string & path);
    void set_names(const std::vector<std::string> & names);
    bool empty() const { return graphs_.empty() && names_.edges() == 0; }

    bool knows(const std::string & word) const;
    // A piece of text, with its spaces and commas, that has a word in it which no dictionary has.
    bool strange(const std::string & text) const;

    // Text cut into letters once, because the pieces of a model never change.
    using Letters = std::vector<Letter>;
    static Letters letters(const std::string & text);

    // Adds a piece of text to what has been written and returns its price.
    float write(Spelling & s, const Letters & piece, const SpellingPrice & price) const;
    // The text ends here.
    float finish(Spelling & s, const SpellingPrice & price) const;

private:
    const WordGraph * graph(int i) const;
    bool alive(const Spelling & s) const;
    bool complete(const Spelling & s) const;
    float close_word(Spelling & s, const SpellingPrice & price) const;

    std::vector<std::unique_ptr<WordGraph>> graphs_;
    WordGraph names_;
};

} // namespace mneme
