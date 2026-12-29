#pragma once

#include <cstdint>
#include <vector>

namespace mneme {

struct Span {
    int64_t begin = 0;  // samples
    int64_t end = 0;
};

inline bool operator==(const Span & one, const Span & other) {
    return one.begin == other.begin && one.end == other.end;
}

inline bool operator!=(const Span & one, const Span & other) {
    return !(one == other);
}

// The voice detector judges a sound in steps of this many samples: 32 ms.
constexpr int64_t kMoment = 512;

// How loud every moment of a sound is: its mean power, evened out over a third of a second.
std::vector<float> loudness(const float * pcm, int64_t count);

// The voice detector hears a voice at one loudness and is deaf to the same voice at
// another. In a steady noise, or from the other end of a room, it wakes up when the sound
// is turned up until its loud moments are close to full scale; a recording that is faint
// it does not hear at all. Over a noise without a voice it stays quiet at any loudness.
// So it listens more than once: these are the numbers to multiply the samples with for
// the other times, and what it hears at any loudness counts.
std::vector<float> gains_for_detector(const std::vector<float> & loud);

// The stretches that are in one list or in the other. Both are in order, and so is the result.
std::vector<Span> joined(const std::vector<Span> & one, const std::vector<Span> & other);

// The detector, listening to a sound as it is, misses a good part of the voices it hears
// when the sound is turned up or down for it: less than two thirds of them are left.
// Only what lies before `until` counts.
bool hard_of_hearing(const std::vector<Span> & plain, const std::vector<Span> & helped, int64_t until);

// Of what the detector hears only with help, `voices` without those `known` to it as the
// sound is: what lies within two seconds of the moments in which it is sure of a voice,
// whatever lies in between. The end of a sentence is fainter than its middle, and the
// detector is less sure of it.
// But turned up, it does not let go of a noise for as long as the noise lasts, so how long
// it hears somebody says little. The moments it is sure of are one talk as long as no five
// seconds pass without one. A talk is given when the detector is sure of a second of it in
// all, of one moment in four in which somebody talks (of a pause, a second counts, and
// under a known voice there is none), and when that voice stands `db` above the noise next
// to it. Where a known voice or a moment without anybody divides a talk, each side is
// asked by itself: one that is clear of the noise is given, one that is in it is left out,
// and one of which the detector is not sure enough goes with the talk as a whole. A talk
// and a side of it that are longer than half a minute are asked in equal parts of half a
// minute at most, each by most of its moments: somebody can go on from a quiet room into a
// loud one. The voices that were known do not speak for what is heard next to them. And
// less than a second of a voice is not left out between what is given and a known voice,
// the place where nobody is heard any more, or what else is given.
std::vector<Span> clear_of_noise(const std::vector<Span> & voices, const std::vector<Span> & known, const float * each,
                                 const float * chance, int64_t moments, float db);

// What a whole recording is like.
struct Room {
    float quiet = 0;       // the power of its quiet moments
    float voice = 0;       // the power where the detector is sure of a voice; 0 when it is sure of none
    int64_t moments = 0;
    int64_t silent = 0;    // moments without any sound at all
    int64_t sure = 0;      // moments in which the detector is sure of a voice

    // Quiet between the words: the voices stand out of it by `db` or more. Only then can
    // the detector be believed when it says that nobody speaks. In a steady noise, or in a
    // recording that is faint and rough, it hears nobody at all while people talk.
    bool clear(float db) const;

    // The noise is about as loud as the voices: they stand out of it by less than `db`.
    // Not known, and so false, when the detector is sure of no voice, and in a recording so
    // faint that its quiet moments are a sample here and there: that is no noise, and the
    // voices next to it are as faint only because so little is left of them too.
    bool drowned(float db) const;
};

// Looks at a recording before the first word is written.
class Survey {
public:
    // One more stretch of it: how loud each moment is, and how likely the detector
    // thinks it is that somebody speaks in it.
    void add(const float * loud, const float * chance, int64_t moments);
    Room room() const;

private:
    std::vector<float> all_;   // every moment that has a sound
    std::vector<float> sure_;  // those in which the detector is sure of a voice
    int64_t moments_ = 0;
    int64_t silent_ = 0;
};

// True for a moment without any sound: a file that was padded, a microphone that was shut off.
bool is_silent(float loud);

// How loud every moment of a sound is by itself: its mean power, not evened out. Between
// the syllables of a voice it falls to whatever else there is to hear. A noise never lets it.
std::vector<float> powers(const float * pcm, int64_t count);

// The voices that the detector is sure of in the moments from `first` up to `last`, of so
// many, and the noise next to them. `each` is how loud every moment is by itself: each
// moment of a voice is set against the quiet tenth of the five seconds around it, and of
// both the middle is taken. The quiet of a room that somebody left a minute earlier says
// nothing about them. No voice is known from less than a second.
Room among_voices(const float * each, const float * chance, int64_t moments, int64_t first, int64_t last);

// The moments of a stretch in which a voice may hide from the detector. Where it cannot
// be believed, that is everything with a sound in it. `lasting`: in a clear recording,
// also the places where a sound that does not stop covers the quiet: a machine, music, a street.
std::vector<char> may_hide_a_voice(const std::vector<float> & loud, const Room & room, float clear_db, bool everywhere,
                                   bool lasting);

// The stretches of sound around the moments that count, with `keep` samples kept on each
// side of them. A silence is left out only when it is longer than `silence`.
std::vector<Span> around(const std::vector<char> & counts, int64_t samples, int64_t keep, int64_t silence);

} // namespace mneme
