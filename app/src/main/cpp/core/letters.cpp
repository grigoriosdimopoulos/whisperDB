#include "letters.h"

#include <array>

namespace mneme {

namespace {

// The place of a letter in this row is its code. The word graphs in
// assets/lexicon are written with the same row (scripts/build-lexicon.py).
constexpr const char32_t * kAlphabet = U"αάβγδεέζηήθιίϊΐκλμνξοόπρσςτυύϋΰφχψωώabcdefghijklmnopqrstuvwxyz";

struct Tables {
    std::array<uint8_t, 0x400> code{};  // for U+0000 to U+03FF, small letters only

    Tables() {
        for (int i = 0; kAlphabet[i]; ++i) {
            code[kAlphabet[i]] = (uint8_t) (i + 1);
        }
    }
};

const Tables & tables() {
    static const Tables t;
    return t;
}

char32_t without_accent(char32_t c) {
    switch (c) {
        case U'ά': return U'α';
        case U'έ': return U'ε';
        case U'ή': return U'η';
        case U'ί': return U'ι';
        case U'ό': return U'ο';
        case U'ύ': return U'υ';
        case U'ώ': return U'ω';
        case U'ΐ': return U'ϊ';
        case U'ΰ': return U'ϋ';
        default:   return c;
    }
}

bool is_letter(char32_t c) {
    if (c < 0x80) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }
    if (c < 0x370) {
        return c == 0xAA || c == 0xB5 || c == 0xBA || (c >= 0xC0 && c != 0xD7 && c != 0xF7 && c < 0x2C2);
    }
    if (c < 0x400) {
        return c != 0x37E && c != 0x375 && c != 0x384 && c != 0x385 && c != 0x387;
    }
    if (c < 0x2000) {
        return true;  // Cyrillic, Hebrew, Arabic, polytonic Greek and so on
    }
    return c >= 0x2C00 && !(c >= 0x2E00 && c < 0x3041) && c < 0xFE00;
}

} // namespace

char32_t utf8_next(const std::string & s, size_t & i) {
    const auto byte = [&](size_t k) { return static_cast<unsigned char>(s[k]); };
    const unsigned char c = byte(i);
    int more = 0;
    char32_t out = c;
    if (c >= 0xF0) {
        more = 3;
        out = c & 0x07;
    } else if (c >= 0xE0) {
        more = 2;
        out = c & 0x0F;
    } else if (c >= 0xC0) {
        more = 1;
        out = c & 0x1F;
    } else if (c >= 0x80) {
        ++i;
        return 0xFFFD;
    }
    if (i + more >= s.size() + (more == 0 ? 1 : 0)) {
        ++i;
        return more == 0 ? out : 0xFFFD;
    }
    for (int k = 1; k <= more; ++k) {
        if ((byte(i + k) & 0xC0) != 0x80) {
            ++i;
            return 0xFFFD;
        }
        out = (out << 6) | (byte(i + k) & 0x3F);
    }
    i += more + 1;
    return out;
}

void utf8_append(std::string & s, char32_t c) {
    if (c < 0x80) {
        s += (char) c;
    } else if (c < 0x800) {
        s += (char) (0xC0 | (c >> 6));
        s += (char) (0x80 | (c & 0x3F));
    } else if (c < 0x10000) {
        s += (char) (0xE0 | (c >> 12));
        s += (char) (0x80 | ((c >> 6) & 0x3F));
        s += (char) (0x80 | (c & 0x3F));
    } else {
        s += (char) (0xF0 | (c >> 18));
        s += (char) (0x80 | ((c >> 12) & 0x3F));
        s += (char) (0x80 | ((c >> 6) & 0x3F));
        s += (char) (0x80 | (c & 0x3F));
    }
}

char32_t to_lower(char32_t c) {
    if (c < 0x80) {
        return c >= 'A' && c <= 'Z' ? c + 32 : c;
    }
    if (c >= 0xC0 && c <= 0xDE) {
        return c == 0xD7 ? c : c + 32;
    }
    if (c >= 0x100 && c <= 0x17F) {
        if (c == 0x130 || c == 0x131 || c == 0x138 || c == 0x149 || c == 0x17F) {
            return c;
        }
        if (c == 0x178) {
            return 0xFF;
        }
        // In two stretches of this block the capital letters have the odd numbers.
        const bool odd = (c >= 0x139 && c <= 0x148) || (c >= 0x179 && c <= 0x17E);
        return (c & 1) == (odd ? 1u : 0u) ? c + 1 : c;
    }
    if (c >= 0x370 && c <= 0x3FF) {
        switch (c) {
            case 0x386: return 0x3AC;
            case 0x388: return 0x3AD;
            case 0x389: return 0x3AE;
            case 0x38A: return 0x3AF;
            case 0x38C: return 0x3CC;
            case 0x38E: return 0x3CD;
            case 0x38F: return 0x3CE;
            default:    return (c >= 0x391 && c <= 0x3AB && c != 0x3A2) ? c + 32 : c;
        }
    }
    if (c >= 0x400 && c <= 0x40F) {
        return c + 80;
    }
    if (c >= 0x410 && c <= 0x42F) {
        return c + 32;
    }
    if (c >= 0x1EA0 && c <= 0x1EF9) {
        return (c & 1) == 0 ? c + 1 : c;  // Vietnamese
    }
    return c;
}

Letter letter_of(char32_t c) {
    Letter out;
    if (c >= '0' && c <= '9') {
        out.script = Script::Digit;
        return out;
    }
    if (!is_letter(c)) {
        return out;
    }
    const char32_t low = to_lower(c);
    out.upper = low != c;
    out.script = (c >= 0x370 && c <= 0x3FF) || (c >= 0x1F00 && c <= 0x1FFF) ? Script::Greek : Script::Other;
    if (low < 0x400) {
        const char32_t plain = without_accent(low);
        out.accent = plain != low;
        out.code = tables().code[low];
        out.plain = tables().code[plain];
    }
    return out;
}

int alphabet(char32_t c) {
    if (!is_letter(c)) {
        return 0;
    }
    if (c < 0x80) {
        return LATIN;
    }
    if ((c >= 0x370 && c < 0x400) || (c >= 0x1F00 && c < 0x2000)) {
        return GREEK;
    }
    if (c < 0x370) {
        return 3;
    }
    if (c >= 0x2C00 && c < 0xAC00) {
        return 4;  // Chinese and Japanese are written with several of these blocks at once
    }
    if (c >= 0xAC00 && c < 0xD800) {
        return 5;  // Korean
    }
    return c < 0x530 ? 6 : 16 + (int) (c >> 8);  // Cyrillic, and then one block for every other alphabet
}

bool wants_another_language(const std::string & text) {
    for (const char * word : {"ετάφρ", "έφρασ", "εταφρ", "εφρασ", "ranslat"}) {
        if (text.find(word) != std::string::npos) {
            return true;
        }
    }
    // «στα ρωσικά», «στα κινέζικα»
    const std::string in = "στα ";
    for (size_t at = text.find(in); at != std::string::npos; at = text.find(in, at + 1)) {
        const size_t from = at + in.size();
        const std::string word = text.substr(from, text.find_first_of(" ,.;?!:\n", from) - from);
        for (const std::string ending : {"ικά", "ικα"}) {
            if (word.size() > ending.size() && word.compare(word.size() - ending.size(), ending.size(), ending) == 0) {
                return true;
            }
        }
    }
    return false;
}

} // namespace mneme
