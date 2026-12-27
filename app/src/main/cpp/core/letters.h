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

} // namespace mneme
