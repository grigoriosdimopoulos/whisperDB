#include "wording.h"

#include <algorithm>
#include <cmath>
#include <utility>

namespace mneme {

namespace {

// In nats: how much more likely a word that nobody knows has to be than one that exists. What begins with a capital
// letter may be a name.
constexpr SpellingPrice kPrice{8, 2};

// A word that has only begun looks better than it will be in the end.
constexpr float kDoubt = 1;

// How often one word is begun again.
constexpr int kTries = 3;

// The length of the text without the beginning of a letter at its end.
size_t whole_letters(const std::string & s) {
    for (size_t back = 1; back <= 3 && back <= s.size(); ++back) {
        const auto c = (unsigned char) s[s.size() - back];
        if (c < 0x80) {
            break;
        }
        if (c >= 0xC0) {
            const size_t length = c >= 0xF0 ? 4 : c >= 0xE0 ? 3 : 2;
            return length > back ? s.size() - back : s.size();
        }
    }
    return s.size();
}

} // namespace

Wording::Wording(const Lexicon & known, std::function<std::string(int32_t)> piece, bool rewind)
    : known_(known), piece_(std::move(piece)), rewind_(rewind) {}

Lexicon::Letters Wording::read(State & state, const std::string & piece) {
    const std::string text = state.broken + piece;
    const size_t whole = whole_letters(text);
    state.broken = text.substr(whole);
    return Lexicon::letters(text.substr(0, whole));
}

float Wording::price(State & state, const std::string & piece) const {
    const Lexicon::Letters letters = read(state, piece);
    const float cost = known_.write(state.spelling, letters, kPrice);
    // Homer's letters stand in no dictionary of today, and that is no mistake.
    if (std::any_of(letters.begin(), letters.end(), [](const Letter & l) { return l.script == Script::Greek && l.code == 0; })) {
        state.spelling.charged = true;
        return 0;
    }
    return cost;
}

int Wording::weigh(std::vector<Candidate> & next) {
    choices_.clear();
    if (next.empty()) {
        return 0;
    }
    const auto less = [](const Candidate & a, const Candidate & b) { return a.logit < b.logit; };
    const Candidate wish = *std::max_element(next.begin(), next.end(), less);
    double sum = 0;
    for (const Candidate & c : next) {
        sum += std::exp((double) (c.logit - wish.logit));
    }
    const float all = wish.logit + (float) std::log(sum);
    bool dear = false;
    for (Candidate & c : next) {
        State after = state_;
        const float cost = price(after, piece_(c.token));
        dear = dear || (c.token == wish.token && cost > 0);
        c.logit -= all + cost;
    }
    std::stable_sort(next.begin(), next.end(), [&](const Candidate & a, const Candidate & b) { return less(b, a); });

    int back = 0;
    if (dear && rewind_ && tries_ < kTries) {
        float most = worth_ + next.front().logit + kDoubt;
        size_t from = word_.size();
        for (size_t i = 0; i < word_.size(); ++i) {
            const Step & step = word_[i];
            if (!step.others.empty() && step.worth + step.others.front().logit > most) {
                most = step.worth + step.others.front().logit;
                from = i;
            }
        }
        if (from < word_.size()) {
            ++tries_;
            back = (int) (word_.size() - from);
            state_ = word_[from].before;
            worth_ = word_[from].worth;
            next = std::move(word_[from].others);
            word_.resize(from);
        }
    }
    choices_ = next;
    return back;
}

std::string Wording::write(int32_t token) {
    Step step;
    step.before = state_;
    step.worth = worth_;
    step.text = piece_(token);
    for (const Candidate & c : choices_) {
        if (c.token == token) {
            worth_ += c.logit;
        } else {
            step.others.push_back(c);
        }
    }
    choices_.clear();

    State before = state_;
    const Lexicon::Letters letters = read(before, step.text);
    price(state_, step.text);
    std::string out;
    if (std::any_of(letters.begin(), letters.end(), [](const Letter & l) { return l.script == Script::None || l.script == Script::Digit; })) {
        // The word before this one is finished.
        out = rest();
        worth_ -= step.worth;
        step.worth = 0;
        tries_ = 0;
    }
    if (state_.spelling.letters > 0 && state_.spelling.greek) {
        word_.push_back(std::move(step));
    } else {
        out += rest() + step.text;
        worth_ = 0;
        tries_ = 0;
    }
    return out;
}

std::string Wording::rest() {
    std::string out;
    for (const Step & step : word_) {
        out += step.text;
    }
    word_.clear();
    return out;
}

} // namespace mneme
