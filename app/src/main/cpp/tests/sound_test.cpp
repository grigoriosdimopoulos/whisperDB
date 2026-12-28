// Tests of what is listened to in a recording and what is left out. Exit code 0 = all passed.
#include "sound.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <initializer_list>
#include <vector>

using namespace mneme;

static int failures = 0;

static void check(bool ok, const char * what) {
    std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    failures += ok ? 0 : 1;
}

namespace {

constexpr int64_t kRate = 16000;

// The same noise every time.
struct Noise {
    uint32_t state = 12345;
    float next() {
        state = state * 1664525u + 1013904223u;
        return ((state >> 8) & 0xFFFF) / 32768.0f - 1.0f;
    }
};

// Something like a voice: a tone that comes and goes in syllables.
void say(std::vector<float> & pcm, double from_s, double to_s, float level) {
    for (int64_t i = (int64_t) (from_s * kRate); i < (int64_t) (to_s * kRate) && i < (int64_t) pcm.size(); ++i) {
        const double t = (double) i / kRate;
        const double syllable = 0.5 + 0.5 * std::sin(2 * M_PI * 4 * t);
        pcm[(size_t) i] += (float) (level * syllable * std::sin(2 * M_PI * 180 * t));
    }
}

void hiss(std::vector<float> & pcm, float level) {
    Noise noise;
    for (float & sample : pcm) {
        sample += level * noise.next();
    }
}

// What the detector would say: sure of a voice in these seconds, of nobody elsewhere.
std::vector<float> detector(size_t moments, double from_s, double to_s, float chance) {
    std::vector<float> out(moments, 0.0f);
    for (size_t m = 0; m < moments; ++m) {
        const double t = (double) m * kMoment / kRate;
        if (t >= from_s && t < to_s) {
            out[m] = chance;
        }
    }
    return out;
}

double share(const std::vector<char> & mask) {
    double sum = 0;
    for (char c : mask) {
        sum += c != 0;
    }
    return mask.empty() ? 0 : sum / (double) mask.size();
}

bool near(int64_t sample, int64_t seconds_in) {
    return std::llabs((long long) (sample - seconds_in * kRate)) <= (long long) kMoment;
}

double seconds(const std::vector<Span> & spans) {
    double sum = 0;
    for (const Span & s : spans) {
        sum += (double) (s.end - s.begin) / kRate;
    }
    return sum;
}

Room room_of(const std::vector<float> & loud, const std::vector<float> & chance) {
    Survey survey;
    survey.add(loud.data(), chance.data(), (int64_t) loud.size());
    return survey.room();
}

} // namespace

static void levels() {
    std::vector<float> pcm(10 * kRate, 0.0f);
    for (int64_t i = 2 * kRate; i < 4 * kRate; ++i) {
        pcm[(size_t) i] = 0.5f;
    }
    const std::vector<float> loud = loudness(pcm.data(), (int64_t) pcm.size());
    check(loud.size() == (size_t) ((10 * kRate + kMoment - 1) / kMoment), "one number for every moment, also the last short one");
    check(std::fabs(loud[(size_t) (3 * kRate / kMoment)] - 0.25f) < 1e-4f, "the power of a steady sound");
    check(is_silent(loud[(size_t) (8 * kRate / kMoment)]) && is_silent(loud.back()), "nothing after a loud sound is still nothing");
    check(!is_silent(loud[(size_t) (3 * kRate / kMoment)]), "a sound is not silence");
    check(loudness(pcm.data(), 0).empty(), "no sound, no moments");

    std::vector<float> faint(5 * kRate, 0.0f);
    hiss(faint, 3e-5f);  // one step of a 16-bit recording
    check(!is_silent(loudness(faint.data(), (int64_t) faint.size())[40]), "the faintest hiss a recording can hold is a sound");
}

static void clear_recordings() {
    // A talk in a quiet room: a minute, a voice in the middle 20 seconds.
    std::vector<float> pcm(60 * kRate, 0.0f);
    hiss(pcm, 0.001f);
    say(pcm, 20, 40, 0.2f);
    const std::vector<float> loud = loudness(pcm.data(), (int64_t) pcm.size());
    const std::vector<float> chance = detector(loud.size(), 20, 40, 0.9f);
    const Room room = room_of(loud, chance);
    const auto at = [](double second) { return (size_t) (second * kRate / kMoment); };
    check(room.clear(20), "voices far above the quiet: the detector is believed");
    check(!room.drowned(5), "and no noise drowns them");
    std::vector<char> hidden = may_hide_a_voice(loud, room, 20, false, true);
    bool quiet_left_out = true;
    for (size_t m = 0; m < hidden.size(); ++m) {
        const double t = (double) m * kMoment / kRate;
        quiet_left_out = quiet_left_out && (!hidden[m] || (t > 17 && t < 43));
    }
    check(quiet_left_out, "then the quiet is not listened to behind its back");
    check(share(may_hide_a_voice(loud, room, 20, false, false)) == 0, "and whisper is given nothing but what the detector heard");
    check(share(may_hide_a_voice(loud, room, 20, true, true)) > 0.99, "unless everything is asked for");

    // The same talk, and then a machine runs for 15 seconds while the detector hears nobody.
    std::vector<float> machine = pcm;
    Noise noise;
    for (int64_t i = 42 * kRate; i < 57 * kRate; ++i) {
        machine[(size_t) i] += 0.05f * noise.next();
    }
    const std::vector<float> loud2 = loudness(machine.data(), (int64_t) machine.size());
    const Room room2 = room_of(loud2, chance);
    hidden = may_hide_a_voice(loud2, room2, 20, false, true);
    bool whole = true;
    for (size_t m = at(42) + 1; m < at(57) - 1; ++m) {
        whole = whole && hidden[m];
    }
    check(room2.clear(20) && whole, "a sound that does not stop may hide a voice, all of it is listened to");
    check(!hidden[at(5)] && !hidden[at(12)] && !hidden[at(59.5)], "the quiet around it stays with the detector");
    check(share(may_hide_a_voice(loud2, room2, 20, false, false)) == 0, "whisper is not given what it would make things up over");

    // A door slams: half a second is no lasting sound.
    std::vector<float> slam = pcm;
    for (int64_t i = 50 * kRate; i < 50 * kRate + kRate / 2; ++i) {
        slam[(size_t) i] += 0.5f * noise.next();
    }
    const std::vector<float> loud3 = loudness(slam.data(), (int64_t) slam.size());
    hidden = may_hide_a_voice(loud3, room_of(loud3, chance), 20, false, true);
    check(!hidden[at(48)] && !hidden[at(50.2)] && !hidden[at(52)], "a door that slams hides nobody");
}

static void rough_recordings() {
    // A voice in a steady noise that is almost as loud: the detector hears nobody at all.
    std::vector<float> pcm(60 * kRate, 0.0f);
    hiss(pcm, 0.05f);
    say(pcm, 5, 55, 0.08f);
    const std::vector<float> loud = loudness(pcm.data(), (int64_t) pcm.size());
    const std::vector<float> nobody(loud.size(), 0.0f);
    const Room room = room_of(loud, nobody);
    check(!room.clear(20), "the detector is sure of nobody: it is not believed");
    check(share(may_hide_a_voice(loud, room, 20, false, true)) > 0.99, "so the whole recording is listened to");

    // The detector is sure of a few words, but the noise is close below them.
    const std::vector<float> some = detector(loud.size(), 10, 14, 0.8f);
    check(!room_of(loud, some).clear(20), "a voice that hardly rises above the noise proves nothing");
    check(room_of(loud, some).drowned(5) && !room_of(loud, some).drowned(2), "there the noise is as loud as the voices");
    check(!room.drowned(5), "where the detector is sure of nobody, that is not known");

    // A second of being sure says nothing about an hour.
    std::vector<float> quiet(60 * kRate, 0.0f);
    hiss(quiet, 0.001f);
    say(quiet, 30, 30.5, 0.2f);
    const std::vector<float> loud2 = loudness(quiet.data(), (int64_t) quiet.size());
    check(!room_of(loud2, detector(loud2.size(), 30, 30.5, 0.9f)).clear(20), "half a second of a voice is too little to believe the detector");

    // Silence in the file is never listened to.
    std::vector<float> padded(30 * kRate, 0.0f);
    for (int64_t i = 10 * kRate; i < 20 * kRate; ++i) {
        padded[(size_t) i] = 0.05f * std::sin((float) i);
    }
    const std::vector<float> loud3 = loudness(padded.data(), (int64_t) padded.size());
    const std::vector<float> nobody3(loud3.size(), 0.0f);
    const Room room3 = room_of(loud3, nobody3);
    const std::vector<char> hidden = may_hide_a_voice(loud3, room3, 20, true, true);
    check(room3.silent > 0 && !hidden[(size_t) (3 * kRate / kMoment)] && !hidden[(size_t) (27 * kRate / kMoment)] &&
          hidden[(size_t) (15 * kRate / kMoment)], "a file's own silence is left out, even when everything is asked for");

    // Nothing at all.
    const std::vector<float> none(20 * kRate, 0.0f);
    const std::vector<float> loud4 = loudness(none.data(), (int64_t) none.size());
    const std::vector<float> nobody4(loud4.size(), 0.0f);
    const Room room4 = room_of(loud4, nobody4);
    check(!room4.clear(20) && room4.silent == room4.moments && share(may_hide_a_voice(loud4, room4, 20, true, true)) == 0,
          "a recording without any sound");
}

// How loud the loud moments of a sound are once it is multiplied: all but a hundredth of them are quieter.
static float loud_moments(const std::vector<float> & pcm, float gain) {
    std::vector<float> louder(pcm.size());
    for (size_t i = 0; i < pcm.size(); ++i) {
        louder[i] = pcm[i] * gain;
    }
    std::vector<float> loud = loudness(louder.data(), (int64_t) louder.size());
    std::sort(loud.begin(), loud.end());
    return loud.empty() ? 0 : loud[std::min(loud.size() - 1, (size_t) (0.99 * (double) loud.size()))];
}

static std::vector<float> gains_of(const std::vector<float> & pcm) {
    return gains_for_detector(loudness(pcm.data(), (int64_t) pcm.size()));
}

static void loudness_for_the_detector() {
    // A talk recorded far too quietly: 60 dB below a normal one.
    std::vector<float> faint(40 * kRate, 0.0f);
    hiss(faint, 2e-5f);
    say(faint, 2, 38, 2e-4f);
    std::vector<float> gains = gains_of(faint);
    check(gains.size() == 2 && gains[0] > 300 && gains[1] > gains[0] * 1.9f && gains[1] < gains[0] * 2.1f,
          "the detector hears a faint recording two more times, much louder");
    check(gains.size() == 2 && loud_moments(faint, gains[0]) > 0.03f && loud_moments(faint, gains[0]) < 0.05f &&
              loud_moments(faint, gains[1]) > 0.12f && loud_moments(faint, gains[1]) < 0.2f,
          "with its loud moments near full scale, where it hears best");

    // One bang in a faint talk does not keep it faint.
    std::vector<float> bang = faint;
    for (int64_t i = 5 * kRate; i < 5 * kRate + kRate / 10; ++i) {
        bang[(size_t) i] = 0.9f;
    }
    const std::vector<float> after = gains_of(bang);
    check(after.size() == 2 && gains.size() == 2 && after[0] > gains[0] * 0.8f, "one bang does not keep a faint talk faint");

    // A talk of normal loudness is heard louder too: in a noise the detector wakes up only then.
    std::vector<float> normal(40 * kRate, 0.0f);
    hiss(normal, 0.001f);
    say(normal, 2, 38, 0.2f);
    gains = gains_of(normal);
    check(gains.size() == 2 && gains[0] > 1.5f && gains[0] < 4 && gains[1] > 3 && gains[1] < 8, "a talk of normal loudness is turned up a little");

    // A loud one is turned down, and not listened to twice at the same loudness.
    std::vector<float> loud(40 * kRate, 0.0f);
    say(loud, 2, 38, 0.9f);
    gains = gains_of(loud);
    check(gains.size() == 1 && gains[0] > 0.4f && gains[0] < 0.6f, "a loud one is turned down, and no loudness is listened to twice");

    // What hardly has a sound is not turned up without end.
    std::vector<float> hardly(40 * kRate, 0.0f);
    hiss(hardly, 2.2e-5f);
    gains = gains_of(hardly);
    check(gains.size() == 1 && gains[0] > 9000 && gains[0] < 11000, "there is a most that a sound is turned up");

    check(gains_for_detector(loudness(faint.data(), 0)).empty(), "nothing to turn up");
    const std::vector<float> none(20 * kRate, 0.0f);
    check(gains_of(none).empty(), "silence is not turned up");
}

static bool same(const std::vector<Span> & spans, std::initializer_list<int64_t> ends) {
    if (spans.size() * 2 != ends.size()) {
        return false;
    }
    size_t i = 0;
    for (auto it = ends.begin(); it != ends.end(); ++i) {
        const int64_t begin = *it++;
        const int64_t end = *it++;
        if (spans[i].begin != begin || spans[i].end != end) {
            return false;
        }
    }
    return true;
}

static void heard_at_any_loudness() {
    const auto spans = [](std::initializer_list<int64_t> ends) {
        std::vector<Span> out;
        for (auto it = ends.begin(); it != ends.end();) {
            Span s;
            s.begin = *it++;
            s.end = *it++;
            out.push_back(s);
        }
        return out;
    };
    check(joined({}, {}).empty(), "nobody at either loudness");
    check(same(joined(spans({0, 10, 20, 30}), {}), {0, 10, 20, 30}) && same(joined({}, spans({5, 12})), {5, 12}), "heard at one loudness only");
    check(same(joined(spans({0, 10, 20, 30}), spans({5, 12, 40, 50})), {0, 12, 20, 30, 40, 50}), "what is heard at either loudness counts");
    check(same(joined(spans({0, 10}), spans({10, 20})), {0, 20}), "voices that touch are one stretch");
    check(same(joined(spans({10, 20, 30, 40}), spans({0, 100})), {0, 100}), "a long stretch takes in the short ones");
    check(same(joined(spans({0, 100}), spans({10, 20, 90, 120, 130, 140})), {0, 120, 130, 140}), "and reaches as far as the furthest of them");

    // Whisper is given what the detector hears with help only where it hears much less without.
    check(!hard_of_hearing({}, {}, 1000), "nobody either way: nothing was missed");
    check(hard_of_hearing({}, spans({0, 10}), 1000), "deaf to a voice that is there when turned up");
    check(!hard_of_hearing(spans({0, 68}), spans({0, 75}), 1000), "a little less is as good as the same");
    check(!hard_of_hearing(spans({0, 30, 40, 80}), spans({0, 100}), 1000) && hard_of_hearing(spans({0, 30, 40, 70}), spans({0, 100}), 1000),
          "less than two thirds is too little");
    // Ten of thirty before the cut, and somebody next to the phone after it.
    check(!hard_of_hearing(spans({0, 10, 40, 90}), spans({0, 30, 40, 90}), 1000) && hard_of_hearing(spans({0, 10, 40, 90}), spans({0, 30, 40, 90}), 35),
          "what comes after the cut belongs to the next stretch");
    check(hard_of_hearing(spans({0, 10, 28, 60}), spans({0, 60}), 30) && !hard_of_hearing(spans({0, 21, 28, 60}), spans({0, 60}), 30),
          "a voice across the cut counts as far as the cut");
}

// A stretch of a recording as the engine sees it: how loud each moment is by itself, and how
// sure the detector is of a voice in it. Somebody talks in syllables: six moments of ten.
struct Stretch {
    std::vector<float> loud;
    std::vector<float> chance;
    explicit Stretch(double seconds, float quiet = 6.3e-7f)
        : loud((size_t) (seconds * kRate / kMoment), quiet), chance(loud.size(), 0.02f) {}
    int64_t moments() const { return (int64_t) loud.size(); }
    static int64_t at(double seconds) { return (int64_t) (seconds * kRate) / kMoment; }
    void sound(double from, double to, float level) {
        for (int64_t m = at(from); m < at(to) && m < moments(); ++m) {
            loud[(size_t) m] = level;
        }
    }
    void talk(double from, double to, float level, float between, float sure = 0.9f) {
        for (int64_t m = at(from); m < at(to) && m < moments(); ++m) {
            const bool word = m % 10 < 6;
            loud[(size_t) m] = word ? level : between;
            chance[(size_t) m] = word ? sure : 0.05f;
        }
    }
    Room among(double from, double to) const { return among_voices(loud.data(), chance.data(), moments(), at(from), at(to)); }
    std::vector<Span> clear(const std::vector<Span> & voices, const std::vector<Span> & known) const {
        return clear_of_noise(voices, known, loud.data(), chance.data(), moments(), 6);
    }
};

static std::vector<Span> seconds(std::initializer_list<double> edges) {
    std::vector<Span> out;
    for (auto it = edges.begin(); it != edges.end(); it += 2) {
        out.push_back(Span{(int64_t) (*it * kRate), (int64_t) (*(it + 1) * kRate)});
    }
    return out;
}

// Voices at -30 dB in a noise at -33 dB for most of a stretch, after a quiet room at -62 dB.
static void the_noise_next_to_the_voices() {
    Stretch s(240);
    s.sound(40, 240, 5.0e-4f);
    s.talk(40, 240, 1.0e-3f, 5.0e-4f);
    Survey whole;
    whole.add(s.loud.data(), s.chance.data(), s.moments());
    check(!whole.room().drowned(5) && whole.room().clear(20), "against the quiet room of before, the voices look clear");
    const Room next = s.among(0, 240);
    check(next.drowned(5) && !next.clear(20) && next.moments == s.moments() && next.silent == 0,
          "against the noise next to them, they are drowned");
    check(s.among(0, 40).voice == 0 && !s.among(0, 40).drowned(5), "where nobody talks, nothing is said about voices");
    check(s.among(40, 40.9).voice == 0 && s.among(40, 42).voice > 0, "nor from less than a second of them");

    // The same voices in a quiet room, with pauses: nothing drowns them.
    Stretch calm(240);
    calm.talk(40, 240, 1.0e-3f, 6.3e-7f);
    check(!calm.among(0, 240).drowned(5) && calm.among(0, 240).clear(20), "voices with quiet between the words are not");

    // Half a minute of it in the noise, and quiet as soon as the machine stops: a tenth
    // of all that is quiet, and still it is the noise that the voices are set against.
    Stretch brief(60);
    brief.sound(10, 40, 5.0e-4f);
    brief.talk(10, 40, 1.0e-3f, 5.0e-4f);
    check(brief.among(0, 60).drowned(5), "the quiet after a noise does not speak for the voices in it");

    // Somebody who does not pause for seconds: the faint syllables are no noise.
    Stretch fluent(60);
    for (int64_t m = Stretch::at(5); m < Stretch::at(55); ++m) {
        fluent.loud[(size_t) m] = m % 10 < 6 ? 1.0e-3f : 1.0e-4f;
        fluent.chance[(size_t) m] = 0.9f;
    }
    check(!fluent.among(0, 60).drowned(5), "nor is somebody drowned who talks without a pause");
}

// A talk from the next room, recorded so faintly that the quiet between the words is a
// sample here and there: -93 dB, next to voices at -90 dB.
static void too_faint_to_tell_a_noise() {
    Room faint;
    faint.voice = 1.0e-9f;
    faint.quiet = 5.0e-10f;
    check(!faint.drowned(5) && !faint.clear(20), "nothing is left of a faint recording's quiet: no noise drowns its voices");
    Room noisy;
    noisy.voice = 1.0e-6f;
    noisy.quiet = 5.0e-7f;
    check(noisy.drowned(5), "a noise three decibels below the voices does");
    noisy.quiet = 5.0e-9f;
    noisy.voice = 1.0e-8f;
    check(noisy.drowned(5), "also in a faint recording, as long as the noise is one");

    Stretch s(60, 0.0f);
    for (int64_t m = 0; m < s.moments(); ++m) {
        const bool word = m % 10 < 6;
        s.loud[(size_t) m] = word ? 1.0e-9f : m % 10 < 8 ? 5.0e-10f : 0.0f;
        s.chance[(size_t) m] = word ? 0.9f : 0.05f;
    }
    check(s.among(0, 60).silent == s.moments() / 10 * 2 && !s.among(0, 60).drowned(5), "moments without any sound are no noise either");
    check(s.clear(seconds({0, 60}), {}) == seconds({0, 60}), "and Whisper is given such a voice when the detector is sure of it");
}

// What the detector hears only with help, and what of it Whisper is given.
// The same spans, give or take the fifth of a second that a syllable and a moment are long.
static bool about(const std::vector<Span> & spans, std::initializer_list<double> at) {
    if (spans.size() * 2 != at.size()) {
        return false;
    }
    size_t i = 0;
    for (double second : at) {
        const int64_t is = i % 2 == 0 ? spans[i / 2].begin : spans[i / 2].end;
        if (std::llabs(is - (int64_t) (second * kRate)) > kRate / 5) {
            return false;
        }
        ++i;
    }
    return true;
}

static void only_what_is_clear_of_its_own_noise() {
    // One stretch: a talk in a quiet room, the same talk after somebody turned a machine on,
    // and a sound the detector is not sure of.
    Stretch s(300);
    s.talk(10, 100, 1.0e-3f, 6.3e-7f);
    s.sound(100, 240, 5.0e-4f);
    s.talk(120, 240, 1.0e-3f, 5.0e-4f);
    s.talk(260, 280, 1.0e-3f, 6.3e-7f, 0.3f);
    const std::vector<Span> voices = seconds({10, 100, 120, 240, 260, 280});
    check(s.clear(voices, {}) == seconds({10, 100}), "of three voices, the one that is sure and clear of its noise is kept");
    Survey whole;
    whole.add(s.loud.data(), s.chance.data(), s.moments());
    check(!whole.room().drowned(5), "which the stretch as a whole does not tell");
    check(s.clear(seconds({210, 240}), {}).empty(), "half a minute in a noise is drowned, however quiet it is afterwards");
    check(about(s.clear(seconds({10, 240}), {}), {10, 102}), "one voice to the detector, from the quiet room into the noise: what is clear of it is kept");
    check(s.clear({}, {}).empty() && s.clear(voices, voices).empty() && Stretch(0).clear(voices, {}).empty(), "nobody new, nobody clear");

    // Somebody near the phone, with long pauses, in a noise 17 dB below. Turned up, the
    // detector does not let go of the noise in the pauses, or even takes it for a voice.
    for (float fooled : {0.3f, 0.9f}) {
        Stretch pauses(300, 2.0e-5f);
        for (int64_t m = 0; m < pauses.moments(); ++m) {
            pauses.chance[(size_t) m] = fooled;
        }
        pauses.talk(10, 60, 1.0e-3f, 2.0e-5f);
        pauses.talk(120, 170, 1.0e-3f, 2.0e-5f);
        pauses.talk(230, 280, 1.0e-3f, 2.0e-5f);
        const std::vector<Span> known = seconds({10, 60, 120, 170, 230, 280});
        check(hard_of_hearing(known, seconds({10, 280}), 300 * kRate) && pauses.clear(seconds({10, 280}), known).empty(),
              fooled < 0.5f ? "the voices it knew do not speak for the pauses it is not sure of" : "nor for a noise it takes for a voice");
    }

    // The same noise, and in the long pause one sentence from across the room, 7 dB over it.
    // Turned up, the detector hears one voice from the first word to the last.
    Stretch sentence(300, 2.0e-5f);
    for (int64_t m = 0; m < sentence.moments(); ++m) {
        sentence.chance[(size_t) m] = 0.3f;
    }
    sentence.talk(10, 60, 1.0e-3f, 2.0e-5f);
    sentence.talk(140, 142, 1.0e-4f, 2.0e-5f);
    sentence.talk(230, 280, 1.0e-3f, 2.0e-5f);
    const std::vector<Span> both = seconds({10, 60, 230, 280});
    check(about(sentence.clear(seconds({10, 280}), both), {138, 144}), "of a noise it does not let go of, what is within two seconds of a sure voice is added");
    // Something ticks twice a second for a minute, and the detector is sure of every tick.
    for (int64_t m = Stretch::at(70); m < Stretch::at(130); m += 15) {
        sentence.loud[(size_t) m] = 1.0e-3f;
        sentence.chance[(size_t) m] = 0.9f;
    }
    check(about(sentence.clear(seconds({10, 280}), both), {138, 144}), "sure for a moment now and then is not sure of a voice");

    // One talk without a pause, two minutes in a quiet room and two more next to a machine.
    Stretch moving(300);
    moving.sound(130, 250, 5.0e-6f);
    moving.talk(10, 130, 1.0e-5f, 6.3e-7f);
    moving.talk(130, 250, 1.0e-5f, 5.0e-6f);
    check(about(moving.clear(seconds({10, 250}), {}), {10, 132}), "a long talk is asked in parts, and added as far as it is clear of the noise");

    // Two sentences from across the room with a breath between them, and a third after a
    // while: a breath is not cut out of a talk.
    Stretch breath(60);
    breath.talk(5, 10, 1.0e-5f, 6.3e-7f);
    breath.talk(12.2, 20, 1.0e-5f, 6.3e-7f);
    breath.talk(27, 32, 1.0e-5f, 6.3e-7f);
    check(about(breath.clear(seconds({5, 32}), {}), {5, 22, 25, 32}), "a pause of two seconds stays in, of a long one two seconds on each side");

    // Somebody near the phone says a word now and then, and somebody talks across the room.
    Stretch far(300);
    far.talk(10, 20, 1.0e-3f, 6.3e-7f);
    far.talk(30, 180, 1.0e-5f, 6.3e-7f);
    far.talk(190, 200, 1.0e-3f, 6.3e-7f);
    far.talk(201, 248, 1.0e-5f, 6.3e-7f);
    far.talk(256, 300, 1.0e-5f, 6.3e-7f);
    const std::vector<Span> near = seconds({10, 20, 190, 200});
    check(far.clear(seconds({10, 20, 30, 180, 190, 200, 201, 248, 256, 300}), near) == seconds({30, 180, 201, 248, 256, 300}),
          "a talker across the room is added, up to the end of the stretch");
    check(about(far.clear(seconds({10, 250}), near), {28, 182, 200, 250}), "also when the detector hears all of them as one voice");
    check(about(joined(near, far.clear(seconds({10, 250}), near)), {10, 20, 28, 182, 190, 250}), "and the two are joined again for Whisper");

    // Turned up, it hears the same voices a little longer at both ends: nothing new.
    check(far.clear(seconds({9.8, 20.5, 189.6, 200.4}), near).empty(), "a voice that is only heard a little longer is the same voice");
    // At the very beginning and at the very end of a stretch.
    Stretch edges(60);
    edges.talk(0, 20, 1.0e-5f, 6.3e-7f);
    edges.talk(40, 60, 1.0e-5f, 6.3e-7f);
    std::vector<Span> beyond = seconds({0, 20, 40, 60});
    beyond[1].end += 5000;
    check(edges.clear(beyond, {}) == beyond, "voices at both ends of a stretch are asked too");
}

static void every_moment_by_itself() {
    std::vector<float> pcm((size_t) (2 * kMoment + 100), 0.0f);
    for (int64_t i = kMoment; i < 2 * kMoment; ++i) {
        pcm[(size_t) i] = i % 2 ? 0.5f : -0.5f;
    }
    pcm[(size_t) (2 * kMoment + 99)] = 1.0f;
    const std::vector<float> each = powers(pcm.data(), (int64_t) pcm.size());
    check(each.size() == 3 && each[0] == 0.0f && std::fabs(each[1] - 0.25f) < 1e-6f && std::fabs(each[2] - 0.01f) < 1e-6f,
          "how loud a moment is does not depend on the moments next to it");
    const std::vector<float> even = loudness(pcm.data(), (int64_t) pcm.size());
    check(even.size() == each.size() && even[0] > 0.0f && even[1] < 0.25f, "which its evened-out loudness does");
    check(powers(pcm.data(), 0).empty(), "nothing has no moments");
}

static void stretches() {
    const int64_t samples = 60 * kRate;
    std::vector<char> counts((size_t) (samples / kMoment), 0);
    const auto mark = [&](double from_s, double to_s) {
        for (int64_t m = (int64_t) (from_s * kRate / kMoment); m < (int64_t) (to_s * kRate / kMoment); ++m) {
            counts[(size_t) m] = 1;
        }
    };
    check(around(counts, samples, kRate, 4 * kRate).empty(), "nothing counts, nothing is listened to");
    mark(10, 12);
    mark(14, 15);   // two seconds of silence are not worth leaving out
    mark(30, 31);   // fifteen are
    std::vector<Span> out = around(counts, samples, kRate, 4 * kRate);
    check(out.size() == 2 && near(out[0].begin, 9) && near(out[0].end, 16) && near(out[1].begin, 29) && near(out[1].end, 32),
          "a second is kept on each side, a short silence stays in, a long one is left out");
    mark(2, 3);
    mark(58, 59);
    out = around(counts, samples, kRate, 4 * kRate);
    check(out.size() == 4 && out.front().begin == 0 && out.back().end == samples, "a short silence at either end stays in too");
    std::fill(counts.begin(), counts.end(), 1);
    out = around(counts, samples, kRate, 4 * kRate);
    check(out.size() == 1 && out[0].begin == 0 && out[0].end == samples && std::fabs(seconds(out) - 60) < 1e-9, "everything counts: one stretch");
}

int main() {
    levels();
    clear_recordings();
    rough_recordings();
    loudness_for_the_detector();
    heard_at_any_loudness();
    every_moment_by_itself();
    the_noise_next_to_the_voices();
    too_faint_to_tell_a_noise();
    only_what_is_clear_of_its_own_noise();
    stretches();
    std::printf(failures == 0 ? "all passed\n" : "%d failed\n", failures);
    return failures == 0 ? 0 : 1;
}
