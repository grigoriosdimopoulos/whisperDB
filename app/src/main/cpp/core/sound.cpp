#include "sound.h"

#include <algorithm>
#include <cmath>

namespace mneme {

namespace {

constexpr int kEven = 4;                  // moments on each side that are evened out: 0.3 s in all
constexpr float kNoSound = 1e-10f;        // 100 dB below full scale: only a file's own silence is that quiet
constexpr float kNoNoise = 3.7e-9f;       // 84 dB below: quieter than two steps of a recording's 16 bits, nothing is told from a noise
constexpr float kSure = 0.5f;             // the detector is sure of a voice
constexpr int64_t kFewSure = 31;          // a second of that says nothing about a recording
constexpr int kNear = 78;                 // moments on each side in which a quiet one is looked for: 2.5 s
constexpr int64_t kBeside = 62;           // moments kept on each side of those in which the detector is sure: two seconds
constexpr int64_t kApart = 156;           // moments without a sure one after which another talk begins: five seconds
constexpr int64_t kLeast = kApart - 2 * kBeside;  // moments of a voice that are left out at least, or none: a second
constexpr int64_t kLong = 938;            // moments of one talk that are asked together at most: half a minute
constexpr int64_t kOften = 4;             // of the moments in which somebody talks, the detector is sure of one in so many at least
constexpr int64_t kPause = 31;            // moments of a pause that count among them: a second
constexpr float kAboveQuiet = 6.3f;       // 8 dB over the quiet moments of the recording: something sounds
constexpr float kHot[] = {0.04f, 0.16f};  // loud moments at -14 dB and at -8 dB: there the detector hears best
constexpr float kMostGain = 1e8f;         // 80 dB
constexpr float kSame = 1.19f;            // 1.5 dB more or less is the same loudness to it

// The value below which the given share of the numbers lies. Rearranges them.
float share_point(std::vector<float> & values, double share) {
    if (values.empty()) {
        return 0;
    }
    const size_t at = std::min(values.size() - 1, (size_t) (share * (double) values.size()));
    std::nth_element(values.begin(), values.begin() + (std::ptrdiff_t) at, values.end());
    return values[at];
}

} // namespace

std::vector<float> loudness(const float * pcm, int64_t count) {
    const int64_t moments = (count + kMoment - 1) / kMoment;
    std::vector<double> power((size_t) moments, 0.0);
    for (int64_t m = 0; m < moments; ++m) {
        const int64_t begin = m * kMoment;
        const int64_t end = std::min(count, begin + kMoment);
        double sum = 0;
        for (int64_t i = begin; i < end; ++i) {
            sum += (double) pcm[i] * pcm[i];
        }
        power[(size_t) m] = sum / (double) (end - begin);
    }
    std::vector<float> out((size_t) moments);
    double sum = 0;
    int64_t from = 0;
    int64_t to = 0;  // the moments [from, to) are in the sum
    for (int64_t m = 0; m < moments; ++m) {
        const int64_t first = std::max<int64_t>(0, m - kEven);
        const int64_t last = std::min(moments, m + kEven + 1);
        for (; to < last; ++to) {
            sum += power[(size_t) to];
        }
        for (; from < first; ++from) {
            sum -= power[(size_t) from];
        }
        out[(size_t) m] = (float) std::max(0.0, sum / (double) (to - from));
    }
    return out;
}

std::vector<float> gains_for_detector(const std::vector<float> & loud) {
    // The loud moments decide, and one bang is not among them.
    std::vector<float> values = loud;
    const float top = share_point(values, 0.99);
    std::vector<float> gains;
    if (is_silent(top)) {
        return gains;
    }
    for (float level : kHot) {
        const float gain = std::sqrt(std::min(kMostGain, level / top));
        bool heard = gain < kSame && gain > 1 / kSame;  // it has listened to the sound as it is
        for (float other : gains) {
            heard = heard || (gain < other * kSame && gain > other / kSame);
        }
        if (!heard) {
            gains.push_back(gain);
        }
    }
    return gains;
}

std::vector<Span> joined(const std::vector<Span> & one, const std::vector<Span> & other) {
    std::vector<Span> out;
    out.reserve(one.size() + other.size());
    size_t a = 0;
    size_t b = 0;
    while (a < one.size() || b < other.size()) {
        const bool first = b >= other.size() || (a < one.size() && one[a].begin <= other[b].begin);
        const Span & next = first ? one[a++] : other[b++];
        if (!out.empty() && next.begin <= out.back().end) {
            out.back().end = std::max(out.back().end, next.end);
        } else {
            out.push_back(next);
        }
    }
    return out;
}

bool hard_of_hearing(const std::vector<Span> & plain, const std::vector<Span> & helped, int64_t until) {
    const auto length = [until](const std::vector<Span> & spans) {
        int64_t sum = 0;
        for (const Span & s : spans) {
            sum += std::max<int64_t>(0, std::min(s.end, until) - s.begin);
        }
        return sum;
    };
    return length(plain) * 3 < length(helped) * 2;
}

std::vector<float> powers(const float * pcm, int64_t count) {
    const int64_t moments = (count + kMoment - 1) / kMoment;
    std::vector<float> out((size_t) moments);
    for (int64_t m = 0; m < moments; ++m) {
        const int64_t begin = m * kMoment;
        const int64_t end = std::min(count, begin + kMoment);
        double sum = 0;
        for (int64_t i = begin; i < end; ++i) {
            sum += (double) pcm[i] * pcm[i];
        }
        out[(size_t) m] = (float) (sum / (double) (end - begin));
    }
    return out;
}

Room among_voices(const float * each, const float * chance, int64_t moments, int64_t first, int64_t last) {
    Room room;
    std::vector<float> voices;
    std::vector<float> noises;
    std::vector<float> around;
    for (int64_t m = std::max<int64_t>(0, first); m < std::min(moments, last); ++m) {
        ++room.moments;
        if (is_silent(each[m])) {
            ++room.silent;
            continue;
        }
        if (chance[m] < kSure) {
            continue;
        }
        around.clear();
        for (int64_t n = std::max<int64_t>(0, m - kNear); n < std::min(moments, m + kNear + 1); ++n) {
            if (!is_silent(each[n])) {
                around.push_back(each[n]);
            }
        }
        voices.push_back(each[m]);
        noises.push_back(share_point(around, 0.10));
    }
    room.sure = (int64_t) voices.size();
    if (room.sure >= kFewSure) {
        room.voice = share_point(voices, 0.50);
        room.quiet = share_point(noises, 0.50);
    }
    return room;
}

namespace {

// What of `all` lies outside `out`. Both are in order, and no two spans of one touch.
std::vector<Span> outside(const std::vector<Span> & all, const std::vector<Span> & out) {
    std::vector<Span> left;
    size_t o = 0;
    for (const Span & span : all) {
        int64_t at = span.begin;
        while (o < out.size() && out[o].end <= at) {
            ++o;
        }
        for (size_t k = o; k < out.size() && out[k].begin < span.end; ++k) {
            if (out[k].begin > at) {
                left.push_back(Span{at, out[k].begin});
            }
            at = std::max(at, out[k].end);
        }
        if (at < span.end) {
            left.push_back(Span{at, span.end});
        }
    }
    return left;
}

} // namespace

std::vector<Span> clear_of_noise(const std::vector<Span> & voices, const std::vector<Span> & known, const float * each,
                                 const float * chance, int64_t moments, float db) {
    const size_t all = (size_t) std::max<int64_t>(0, moments);
    // The moments in which the detector is sure of a voice it did not know, and for each
    // the piece of sound between known voices that it lies in. The moments of the known
    // voices do not count: they would speak for whatever is heard next to them.
    std::vector<float> sure(all, 0.0f);
    std::vector<int> piece_of(all, -1);
    int pieces = 0;
    for (const Span & piece : outside(voices, known)) {
        const int64_t end = std::min(moments, piece.end / kMoment);
        for (int64_t m = std::max<int64_t>(0, (piece.begin + kMoment - 1) / kMoment); m < end; ++m) {
            piece_of[(size_t) m] = pieces;
            if (chance[m] >= kSure && !is_silent(each[m])) {
                sure[(size_t) m] = chance[m];
            }
        }
        ++pieces;
    }
    // Under a known voice somebody talks: those moments are no pause.
    std::vector<char> taken(all, 0);
    for (const Span & old : known) {
        const int64_t end = std::min(moments, (old.end + kMoment - 1) / kMoment);
        for (int64_t m = std::max<int64_t>(0, old.begin / kMoment); m < end; ++m) {
            taken[(size_t) m] = 1;
        }
    }
    // The moments [first, last]: is the detector sure of a voice there, and does it stand
    // clear of the noise?
    enum { kNoTalk, kInNoise, kClear };
    const auto judge = [&](int64_t first, int64_t last) {
        // In how many of them somebody talks, for all the detector knows: of a pause, a
        // second counts. Whoever speaks slowly is not less of a voice for that. A pause
        // that began before these moments has counted there.
        int64_t talking = 0;
        int64_t pause = 0;
        for (int64_t m = first - 1; m >= 0 && pause <= kPause && sure[(size_t) m] == 0; --m) {
            pause += !taken[(size_t) m];
        }
        for (int64_t m = first; m <= last; ++m) {
            if (taken[(size_t) m]) {
                continue;
            }
            pause = sure[(size_t) m] > 0 ? 0 : pause + 1;
            talking += pause <= kPause;
        }
        const Room room = among_voices(each, sure.data(), moments, first, last + 1);
        // Sure of a voice: for a second in all, and not just for a moment now and then.
        if (room.voice == 0 || room.sure * kOften < talking) {
            return (int) kNoTalk;
        }
        return (int) (room.drowned(db) ? kInNoise : kClear);
    };
    // What lies within two seconds of them is wanted, from the first to the last.
    std::vector<Span> wanted;
    const auto want = [&](int64_t first, int64_t last) {
        wanted.push_back(Span{(first - kBeside) * kMoment, (last + 1 + kBeside) * kMoment});
    };
    // Moments that are longer than half a minute are asked in equal parts of half a minute
    // at most: the number of parts, and the first moment of each.
    const auto parts_of = [](int64_t first, int64_t last) { return (last - first) / kLong + 1; };
    const auto part = [](int64_t first, int64_t last, int64_t parts, int64_t p) { return first + (last + 1 - first) * p / parts; };
    // One talk: the moments in which the detector is sure, as long as no five seconds pass
    // without one, whatever lies in between: a pause, a known voice, a moment in which it
    // hears nobody. So what is left out between two talks is a second at least.
    // Where it reaches over more than one piece of sound, each side is asked by itself: a
    // talk in a quiet room is not lost with the noisy one after it, and a noisy one is not
    // carried in by the quiet one before it. A side of which the detector is not sure
    // enough by itself goes with the talk as a whole: a short answer, the fainter end of
    // a sentence. A talk and a side that are longer than half a minute are asked in parts,
    // each by most of its moments: somebody may have begun in a quiet room and gone on in
    // a loud one.
    struct Side {
        int64_t first;
        int64_t last;
        int piece;
    };
    std::vector<Side> sides;
    std::vector<int> whole;  // every part of the talk as a whole: clear of the noise? -1 when not asked yet
    const auto talk = [&](int64_t first, int64_t last) {
        const int64_t parts = parts_of(first, last);
        whole.assign((size_t) parts, -1);
        sides.clear();
        for (int64_t m = first; m <= last; ++m) {
            if (sure[(size_t) m] == 0) {
                continue;
            }
            if (sides.empty() || piece_of[(size_t) m] != sides.back().piece) {
                sides.push_back(Side{m, m, piece_of[(size_t) m]});
            }
            sides.back().last = m;
        }
        // What is given without a break is wanted in one: from the first sure moment to the last.
        int64_t from = -1;
        int64_t to = -1;
        const auto say = [&](int64_t lo, int64_t hi, bool given) {
            while (lo <= hi && sure[(size_t) lo] == 0) {
                ++lo;
            }
            while (hi >= lo && sure[(size_t) hi] == 0) {
                --hi;
            }
            if (lo > hi) {
                return;
            }
            if (given) {
                from = from < 0 ? lo : from;
                to = hi;
            } else if (from >= 0) {
                want(from, to);
                from = -1;
            }
        };
        for (const Side & side : sides) {
            const int64_t cuts = parts_of(side.first, side.last);
            for (int64_t c = 0; c < cuts; ++c) {
                const int64_t lo = part(side.first, side.last, cuts, c);
                const int64_t hi = part(side.first, side.last, cuts, c + 1) - 1;
                const int own = judge(lo, hi);
                if (own != kNoTalk) {
                    say(lo, hi, own == kClear);
                    continue;
                }
                // Not sure enough of it by itself: each part of the talk speaks for what it holds of it.
                for (int64_t p = 0; p < parts; ++p) {
                    const int64_t begin = part(first, last, parts, p);
                    const int64_t end = part(first, last, parts, p + 1) - 1;
                    if (end < lo || begin > hi) {
                        continue;
                    }
                    if (whole[(size_t) p] < 0) {
                        whole[(size_t) p] = judge(begin, end) == kClear;
                    }
                    say(std::max(lo, begin), std::min(hi, end), whole[(size_t) p] == 1);
                }
            }
        }
        if (from >= 0) {
            want(from, to);
        }
    };
    int64_t first = -1;
    int64_t last = -1;
    for (int64_t m = 0; m < moments; ++m) {
        if (sure[(size_t) m] == 0) {
            continue;
        }
        if (first >= 0 && m - last > kApart) {
            talk(first, last);
            first = -1;
        }
        if (first < 0) {
            first = m;
        }
        last = m;
    }
    if (first >= 0) {
        talk(first, last);
    }
    // Of what is wanted, only what the detector hears with help. And less than a second of
    // a voice is not left out next to it, up to a known voice, to where nobody is heard or
    // to what else is given: to cut that little out of a talk only breaks it.
    std::vector<Span> given;
    size_t w = 0;
    for (const Span & voice : voices) {
        while (w < wanted.size() && wanted[w].end <= voice.begin) {
            ++w;
        }
        for (size_t i = w; i < wanted.size() && wanted[i].begin < voice.end; ++i) {
            Span part{std::max(wanted[i].begin, voice.begin), std::min(wanted[i].end, voice.end)};
            // The known voice that begins last before the part does, and the one that ends first after it.
            const auto after = std::upper_bound(known.begin(), known.end(), part.begin,
                                                [](int64_t at, const Span & old) { return at < old.begin; });
            if (after == known.begin() || (after - 1)->end <= part.begin) {
                int64_t edge = after == known.begin() ? voice.begin : std::max(voice.begin, (after - 1)->end);
                if (!given.empty()) {
                    edge = std::max(edge, given.back().end);
                }
                if (part.begin - edge < kLeast * kMoment) {
                    part.begin = edge;
                }
            }
            const auto next = std::lower_bound(known.begin(), known.end(), part.end,
                                               [](const Span & old, int64_t at) { return old.end < at; });
            if (next == known.end() || next->begin >= part.end) {
                const int64_t edge = next == known.end() ? voice.end : std::min(voice.end, next->begin);
                if (edge - part.end < kLeast * kMoment) {
                    part.end = edge;
                }
            }
            if (!given.empty() && part.begin <= given.back().end) {
                given.back().end = std::max(given.back().end, part.end);
            } else {
                given.push_back(part);
            }
        }
    }
    return outside(given, known);
}

bool is_silent(float loud) {
    return loud < kNoSound;
}

bool Room::clear(float db) const {
    return voice > 0 && quiet > 0 && voice >= quiet * std::pow(10.0f, db / 10.0f);
}

bool Room::drowned(float db) const {
    return voice > 0 && quiet > kNoNoise && voice < quiet * std::pow(10.0f, db / 10.0f);
}

void Survey::add(const float * loud, const float * chance, int64_t moments) {
    for (int64_t m = 0; m < moments; ++m) {
        ++moments_;
        if (is_silent(loud[m])) {
            ++silent_;
            continue;
        }
        all_.push_back(loud[m]);
        if (chance && chance[m] >= kSure) {
            sure_.push_back(loud[m]);
        }
    }
}

Room Survey::room() const {
    Room room;
    room.moments = moments_;
    room.silent = silent_;
    room.sure = (int64_t) sure_.size();
    std::vector<float> values = all_;
    room.quiet = share_point(values, 0.10);
    if ((int64_t) sure_.size() >= kFewSure) {
        values = sure_;
        room.voice = share_point(values, 0.50);
    }
    return room;
}

std::vector<char> may_hide_a_voice(const std::vector<float> & loud, const Room & room, float clear_db, bool everywhere,
                                   bool lasting) {
    const int moments = (int) loud.size();
    std::vector<char> out((size_t) moments, 0);
    if (everywhere || !room.clear(clear_db)) {
        for (int m = 0; m < moments; ++m) {
            out[(size_t) m] = !is_silent(loud[(size_t) m]);
        }
        return out;
    }
    if (!lasting) {
        return out;
    }
    // Where it never gets as quiet as this recording can be, for seconds on end, something
    // sounds all the time. The detector may hear nobody there for the wrong reason.
    const float covered = room.quiet * kAboveQuiet;
    std::vector<char> never_quiet((size_t) moments, 0);
    int last_quiet = -1 - 2 * kNear;  // the last moment up to here that was quiet
    std::vector<int> next_quiet((size_t) moments, moments + 2 * kNear);
    for (int m = moments - 1, next = moments + 2 * kNear; m >= 0; --m) {
        if (loud[(size_t) m] <= covered) {
            next = m;
        }
        next_quiet[(size_t) m] = next;
    }
    for (int m = 0; m < moments; ++m) {
        if (loud[(size_t) m] <= covered) {
            last_quiet = m;
        }
        never_quiet[(size_t) m] = m - last_quiet > kNear && next_quiet[(size_t) m] - m > kNear;
    }
    // The sound began as long before, and goes on as long after.
    int reach = -1;
    for (int m = 0; m < moments; ++m) {
        if (never_quiet[(size_t) m]) {
            for (int i = std::max(std::max(0, m - kNear), reach + 1); i <= std::min(moments - 1, m + kNear); ++i) {
                out[(size_t) i] = !is_silent(loud[(size_t) i]);
            }
            reach = std::min(moments - 1, m + kNear);
        }
    }
    return out;
}

std::vector<Span> around(const std::vector<char> & counts, int64_t samples, int64_t keep, int64_t silence) {
    std::vector<Span> out;
    for (size_t i = 0; i < counts.size(); ++i) {
        if (!counts[i]) {
            continue;
        }
        const int64_t begin = std::max<int64_t>(0, (int64_t) i * kMoment - keep);
        const int64_t end = std::min(samples, ((int64_t) i + 1) * kMoment + keep);
        if (out.empty() || begin - out.back().end > silence) {
            out.push_back({out.empty() && begin < silence ? 0 : begin, end});
        } else {
            out.back().end = std::max(out.back().end, end);
        }
    }
    if (!out.empty() && samples - out.back().end < silence) {
        out.back().end = samples;
    }
    return out;
}

} // namespace mneme
