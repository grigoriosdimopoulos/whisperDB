#include "lexicon.h"

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <map>

namespace mneme {

namespace {

constexpr char kMagic[4] = {'M', 'N', 'W', '1'};

} // namespace

bool WordGraph::load(const std::string & path) {
    edges_.clear();
    FILE * f = std::fopen(path.c_str(), "rb");
    if (!f) {
        return false;
    }
    char magic[4];
    uint32_t count = 0;
    bool ok = std::fread(magic, 1, 4, f) == 4 && std::memcmp(magic, kMagic, 4) == 0 &&
              std::fread(&count, 4, 1, f) == 1 && count > 1 && count < (1u << 24);
    if (ok) {
        edges_.resize(count);
        ok = std::fread(edges_.data(), 4, count, f) == count;
    }
    std::fclose(f);
    // Every edge must lead to a place inside the file.
    for (size_t i = 0; ok && i < edges_.size(); ++i) {
        ok = (edges_[i] >> 8) < edges_.size();
    }
    if (ok && (edges_.back() & kLast) == 0) {
        ok = false;
    }
    if (!ok) {
        edges_.clear();
    }
    return ok;
}

void WordGraph::build(const std::vector<std::string> & words) {
    struct Node {
        std::map<uint8_t, int> next;
        bool end = false;
    };
    std::vector<Node> nodes(1);
    for (const std::string & word : words) {
        int at = 0;
        bool usable = !word.empty();
        std::vector<uint8_t> codes;
        for (const Letter & l : Lexicon::letters(word)) {
            usable = usable && l.code != 0;
            codes.push_back(l.code);
        }
        if (!usable) {
            continue;
        }
        for (uint8_t code : codes) {
            const auto it = nodes[(size_t) at].next.find(code);
            if (it != nodes[(size_t) at].next.end()) {
                at = it->second;
            } else {
                nodes[(size_t) at].next[code] = (int) nodes.size();
                at = (int) nodes.size();
                nodes.emplace_back();
            }
        }
        nodes[(size_t) at].end = true;
    }
    edges_.clear();
    if (nodes.size() < 2) {
        return;
    }
    // The first edge is only the way in: it leads to the node of all beginnings.
    std::vector<uint32_t> place(nodes.size(), 0);
    uint32_t at = 1;
    for (size_t n = 0; n < nodes.size(); ++n) {
        if (!nodes[n].next.empty()) {
            place[n] = at;
            at += (uint32_t) nodes[n].next.size();
        }
    }
    edges_.push_back(kLast | place[0] << 8);
    for (const Node & node : nodes) {
        size_t left = node.next.size();
        for (const auto & [code, child] : node.next) {
            const bool end = nodes[(size_t) child].end;
            edges_.push_back(code | (end ? kEnd : 0) | (--left == 0 ? kLast : 0) | place[(size_t) child] << 8);
        }
    }
}

int32_t WordGraph::next(int32_t at, uint8_t code) const {
    if (at < 0 || edges_.empty() || code == 0) {
        return kNowhere;
    }
    uint32_t i = edges_[(size_t) at] >> 8;
    if (i == 0) {
        return kNowhere;
    }
    for (;; ++i) {
        const uint32_t e = edges_[i];
        if ((e & kLetter) == code) {
            return (int32_t) i;
        }
        if (e & kLast) {
            return kNowhere;
        }
    }
}

bool Lexicon::add_file(const std::string & path) {
    if ((int) graphs_.size() + 1 >= Spelling::kGraphs) {
        return false;
    }
    auto graph = std::make_unique<WordGraph>();
    if (!graph->load(path)) {
        return false;
    }
    graphs_.push_back(std::move(graph));
    return true;
}

void Lexicon::set_names(const std::vector<std::string> & names) {
    std::vector<std::string> words;
    for (const std::string & name : names) {
        std::string word;
        const auto flush = [&] {
            if (!word.empty()) {
                words.push_back(word);
            }
            word.clear();
        };
        for (size_t i = 0; i < name.size();) {
            const char32_t c = utf8_next(name, i);
            if (letter_of(c).code != 0) {
                utf8_append(word, c);
            } else {
                flush();
            }
        }
        flush();
    }
    names_.build(words);
}

const WordGraph * Lexicon::graph(int i) const {
    if (i < (int) graphs_.size()) {
        return graphs_[(size_t) i].get();
    }
    return i == Spelling::kGraphs - 1 && names_.edges() > 0 ? &names_ : nullptr;
}

Lexicon::Letters Lexicon::letters(const std::string & text) {
    Letters out;
    for (size_t i = 0; i < text.size();) {
        out.push_back(letter_of(utf8_next(text, i)));
    }
    return out;
}

bool Lexicon::alive(const Spelling & s) const {
    return std::any_of(s.at.begin(), s.at.end(), [](int32_t at) { return at != WordGraph::kNowhere; });
}

bool Lexicon::complete(const Spelling & s) const {
    for (int g = 0; g < Spelling::kGraphs; ++g) {
        const WordGraph * words = graph(g);
        if (words && words->ends_word(s.at[(size_t) g])) {
            return true;
        }
    }
    return false;
}

float Lexicon::close_word(Spelling & s, const SpellingPrice & price) const {
    float cost = 0;
    if (s.letters > 1 && !s.charged && s.small && s.greek && !s.other && !s.after_digit && !complete(s)) {
        cost = s.capital ? price.name : price.word;
    }
    s = Spelling();
    return cost;
}

float Lexicon::write(Spelling & s, const Letters & piece, const SpellingPrice & price) const {
    float cost = 0;
    for (const Letter & l : piece) {
        if (l.script == Script::None || l.script == Script::Digit) {
            cost += close_word(s, price);
            s.digit = l.script == Script::Digit;
            continue;
        }
        if (s.letters == 0) {
            const bool after_digit = s.digit;
            s = Spelling();
            s.after_digit = after_digit;
            s.capital = l.upper;
            for (int g = 0; g < Spelling::kGraphs; ++g) {
                s.at[(size_t) g] = graph(g) ? WordGraph::kStart : WordGraph::kNowhere;
            }
        } else if (!l.upper) {
            s.small = true;
        }
        s.letters = (uint8_t) std::min(200, s.letters + 1);
        (l.script == Script::Greek ? s.greek : s.other) = true;
        // "ο άνθρωπός μου": the second stress mark belongs to the word behind.
        const uint8_t code = l.accent && s.accent ? l.plain : l.code;
        s.accent = s.accent || l.accent;
        for (int g = 0; g < Spelling::kGraphs; ++g) {
            const WordGraph * words = graph(g);
            s.at[(size_t) g] = words ? words->next(s.at[(size_t) g], code) : WordGraph::kNowhere;
        }
    }
    if (s.letters > 1 && !s.charged && s.greek) {
        if (s.other) {
            cost += price.word;  // letters of two alphabets in one word
            s.charged = true;
        } else if (s.small && !s.after_digit && !alive(s)) {
            cost += s.capital ? price.name : price.word;
            s.charged = true;
        }
    }
    return cost;
}

float Lexicon::finish(Spelling & s, const SpellingPrice & price) const {
    return close_word(s, price);
}

bool Lexicon::knows(const std::string & word) const {
    Spelling s;
    write(s, letters(word), SpellingPrice{});
    return s.letters > 0 && complete(s);
}

bool Lexicon::strange(const std::string & text) const {
    Spelling s;
    const float cost = write(s, letters(text), {1, 1});
    return cost + finish(s, {1, 1}) > 0;
}

} // namespace mneme
