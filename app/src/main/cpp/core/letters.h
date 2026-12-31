#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

namespace mneme {

// Reads one character of UTF-8 and moves i behind it. A broken byte counts as
// one unknown character.
char32_t utf8_next(const std::string & s, size_t & i);

void utf8_append(std::string & s, char32_t c);

enum class Script : uint8_t { None, Digit, Greek, Other };

// One character as the spelling of a word sees it.
struct Letter {
    Script  script = Script::None;
    bool    upper = false;
    bool    accent = false;  // carries the stress mark
    uint8_t code = 0;        // 1..63 for Greek and Latin letters, without regard to case; 0 = not in our alphabet
    uint8_t plain = 0;       // the same letter without the stress mark
};

Letter letter_of(char32_t c);

// Small letters, for the alphabets that the speech model writes.
char32_t to_lower(char32_t c);

// Which alphabet a letter belongs to: 0 for what is no letter, then one of these two, or a greater number for all
// others: the same one for letters that are written together, like the Cyrillic ones.
constexpr int GREEK = 1;
constexpr int LATIN = 2;  // a to z; letters with marks like é and ş count as others
int alphabet(char32_t c);

/** Whether somebody wants to read another language: «μετάφρασε…», «πώς λένε καλημέρα στα ρωσικά;». */
bool wants_another_language(const std::string & text);

} // namespace mneme
