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

    // The quiet is looked for 78 moments to each side. A second of voice next to a machine
    // that stops for a second: half of the voice has enough of that quiet within reach,
    // or one moment less than half.
    for (int64_t off : {0, 1}) {
        Stretch after(64, 5.0e-6f);
        Stretch before(64, 5.0e-6f);
        for (int64_t m = 300; m < 331; ++m) {
            after.loud[(size_t) m] = before.loud[(size_t) m] = 1.0e-5f;
            after.chance[(size_t) m] = before.chance[(size_t) m] = 0.9f;
        }
        for (int64_t m = 0; m < 32; ++m) {
            after.loud[(size_t) (378 + off + m)] = 6.3e-7f;
            before.loud[(size_t) (221 - off + m)] = 6.3e-7f;
        }
        const float quiet = off == 0 ? 6.3e-7f : 5.0e-6f;
        check(after.among(0, 64).quiet == quiet && before.among(0, 64).quiet == quiet,
              off == 0 ? "the quiet within 78 moments of a voice is its quiet" : "one moment further it is not");
    }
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
    // The parts are half a minute long, from the first word on, and each goes by most of
    // its moments: the machine is switched on ten seconds before the end of one, or eighteen.
    for (double on : {120.0, 112.0}) {
        Stretch part(300);
        part.sound(on, 250, 5.0e-6f);
        part.talk(10, on, 1.0e-5f, 6.3e-7f);
        part.talk(on, 250, 1.0e-5f, 5.0e-6f);
        check(about(part.clear(seconds({10, 250}), {}), {10, on > 115 ? 132.0 : 102.0}),
              on > 115 ? "a part that is mostly clear of the noise is added whole" : "and one that is mostly in it is left out whole");
    }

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

// What one talk is, and how sure the detector has to be of it.
static void what_a_talk_is() {
    // Somebody across a quiet room who speaks slowly: eight phrases of two seconds, 4.5 s apart.
    Stretch slow(60);
    for (int i = 0; i < 8; ++i) {
        slow.talk(5 + 6.5 * i, 7 + 6.5 * i, 1.0e-5f, 6.3e-7f);
    }
    check(slow.clear(seconds({4, 53.5}), {}) == seconds({4, 53.5}), "whoever speaks slowly is given too, pauses and all");

    // Every moment of these is one the detector is sure of.
    const auto solid = [](Stretch & s, double from, double to) {
        for (int64_t m = Stretch::at(from); m < Stretch::at(to); ++m) {
            s.loud[(size_t) m] = 1.0e-5f;
            s.chance[(size_t) m] = 0.9f;
        }
    };
    Stretch three(60);
    for (int i = 0; i < 3; ++i) {
        solid(three, 5 + 5.9 * i, 6 + 5.9 * i);
    }
    check(about(three.clear(seconds({4, 19}), {}), {4, 19}), "three times a second of voice, 4.9 s apart, are one talk");
    Stretch stray(60);
    solid(stray, 20, 21.5);
    check(about(stray.clear(seconds({10, 30}), {}), {18, 23.5}), "a phrase of a second and a half is given, with two seconds on each side");
    solid(stray, 15.1, 15.14);
    check(about(stray.clear(seconds({10, 30}), {}), {13.1, 23.5}), "one sure moment 4.9 s before it does not take it away");

    // Five seconds without a moment the detector is sure of: another talk begins. With
    // two seconds kept on each side, a second at least is left out, or nothing.
    for (double second : {12.97, 13.0}) {
        Stretch two(30);
        solid(two, 5, 8);
        solid(two, second, 16);
        const std::vector<Span> out = two.clear(seconds({0, 30}), {});
        if (second < 12.99) {
            check(about(out, {3, 18}), "after 4.99 s it is still the same talk, and the pause stays in");
        } else {
            check(about(out, {3, 9.98, 11.01, 18}) && out.size() == 2 && out[1].begin - out[0].end >= kRate,
                  "after 5.02 s another one begins, and a second of the pause is left out");
        }
    }

    // Sure of one moment in four, where somebody talks.
    for (int of_ten : {3, 2}) {
        Stretch thin(60);
        for (int64_t m = Stretch::at(10); m < Stretch::at(30); ++m) {
            thin.loud[(size_t) m] = m % 10 < of_ten ? 1.0e-5f : 6.3e-7f;
            thin.chance[(size_t) m] = m % 10 < of_ten ? 0.9f : 0.05f;
        }
        check(thin.clear(seconds({0, 60}), {}).empty() == (of_ten < 3),
              of_ten < 3 ? "sure of two moments in ten: that is no voice" : "sure of three moments in ten: a voice");
    }
    // Of a pause, a second counts: a word of a third of a second every four seconds is a
    // talk, a sixth of a second every four seconds is not.
    for (int length : {11, 5}) {
        Stretch words(120);
        for (int i = 0; i < 20; ++i) {
            for (int64_t m = Stretch::at(10 + 4.0 * i); m < Stretch::at(10 + 4.0 * i) + length; ++m) {
                words.loud[(size_t) m] = 1.0e-5f;
                words.chance[(size_t) m] = 0.9f;
            }
        }
        const std::vector<Span> out = words.clear(seconds({0, 120}), {});
        check(length < 11 ? out.empty() : about(out, {8, 88.3}),
              length < 11 ? "a sixth of a second now and then is not" : "short words with long pauses are a talk, from the first to the last");
    }

    // Next to a voice it knew: less than a second is not left out, more is.
    Stretch beside(60);
    beside.talk(10, 20, 1.0e-3f, 6.3e-7f);
    beside.talk(30, 40, 1.0e-3f, 6.3e-7f);
    const std::vector<Span> known = seconds({10, 20, 30, 40});
    beside.talk(22.3, 27.7, 1.0e-5f, 6.3e-7f);
    check(joined(known, beside.clear(seconds({10, 40}), known)) == seconds({10, 40}), "a third of a second is not cut out next to a known voice");
    Stretch apart(60);
    apart.talk(10, 20, 1.0e-3f, 6.3e-7f);
    apart.talk(30, 40, 1.0e-3f, 6.3e-7f);
    apart.talk(23.5, 26.5, 1.0e-5f, 6.3e-7f);
    check(about(joined(known, apart.clear(seconds({10, 40}), known)), {10, 20, 21.5, 28.5, 30, 40}), "a second and a half is");
    // Nor at the end of what it hears with help.
    Stretch ending(60);
    ending.talk(10, 20, 1.0e-5f, 6.3e-7f);
    check(ending.clear(seconds({9.5, 22.6}), {}) == seconds({9.5, 22.6}) && about(ending.clear(seconds({9.5, 23.4}), {}), {9.5, 22}),
          "nor where nobody is heard any more");

    // One voice, clear of the noise, that the detector hears in scraps as the sound is,
    // and all of it with help: the scraps do not hide the talk between them.
    Stretch scraps(60);
    scraps.talk(10, 40, 1.0e-5f, 6.3e-7f);
    std::vector<Span> heard;
    for (double t = 10; t < 40; t += 2) {
        heard.push_back(Span{(int64_t) (t * kRate), (int64_t) ((t + 0.9) * kRate)});
    }
    check(hard_of_hearing(heard, seconds({10, 40}), 60 * kRate) && joined(heard, scraps.clear(seconds({10, 40}), heard)) == seconds({10, 40}),
          "a talk that it heard in scraps is given whole when it is sure of it with help");
    // Also when it is sure of four moments in ten between the scraps: under a known
    // voice somebody talks, that is no pause.
    Stretch unsure(60);
    for (int64_t m = Stretch::at(10); m < Stretch::at(40); ++m) {
        unsure.loud[(size_t) m] = m % 10 < 6 ? 1.0e-5f : 6.3e-7f;
        unsure.chance[(size_t) m] = m % 10 < 4 ? 0.9f : 0.05f;
    }
    check(joined(heard, unsure.clear(seconds({10, 40}), heard)) == seconds({10, 40}), "the known scraps do not count as pauses of it");
    // The fainter end of a sentence is not lost behind one louder word.
    Stretch end(60);
    end.talk(10, 19.9, 1.0e-5f, 6.3e-7f);
    const std::vector<Span> word = seconds({20.0, 20.4});
    const std::vector<Span> with = joined(word, end.clear(seconds({9, 23.5}), word));
    const std::vector<Span> without = end.clear(seconds({9, 23.5}), {});
    check(with.size() == 1 && without.size() == 1 && with[0] == without[0] && about(without, {9, 21.9}),
          "a known word of 0.4 s does not take away the two seconds kept after a voice");
    // But the known voices give no word for what is heard between them: somebody near
    // the phone, a word every two seconds, in a noise that the detector takes for a voice.
    Stretch noise(60, 2.0e-5f);
    for (int64_t m = 0; m < noise.moments(); ++m) {
        noise.chance[(size_t) m] = 0.9f;
    }
    for (double t = 10; t < 40; t += 2) {
        noise.talk(t, t + 0.9, 1.0e-3f, 2.0e-5f);
    }
    check(noise.clear(seconds({10, 40}), heard).empty(), "a noise between the words of a loud voice is still a noise");
}

// The numbers of the rule, to the moment.
static void to_the_moment() {
    const int64_t M = kMoment;
    const auto at = [](std::initializer_list<int64_t> edges) {
        std::vector<Span> out;
        for (auto it = edges.begin(); it != edges.end(); it += 2) {
            out.push_back(Span{*it, *(it + 1)});
        }
        return out;
    };
    const auto solid = [](Stretch & s, int64_t from, int64_t to) {
        for (int64_t m = from; m < to; ++m) {
            s.loud[(size_t) m] = 1.0e-5f;
            s.chance[(size_t) m] = 0.9f;
        }
    };
    const std::vector<Span> whole = at({0, 2000 * M});
    // A second of sure voice in all: 31 moments.
    Stretch few(64);
    solid(few, 300, 330);
    check(few.clear(whole, {}).empty(), "thirty moments of a voice are too few");
    solid(few, 330, 331);
    check(few.clear(whole, {}) == at({238 * M, 393 * M}), "thirty-one are a voice, with 62 moments on each side");
    // Sure is half and half, or more. And a moment without any sound is nobody's:
    // two of them do not make one talk of two that are six seconds apart.
    Stretch half(64);
    for (int64_t m = 300; m < 331; ++m) {
        half.loud[(size_t) m] = 1.0e-5f;
        half.chance[(size_t) m] = 0.5f;
    }
    check(half.clear(whole, {}) == at({238 * M, 393 * M}), "half and half is sure enough");
    Stretch empty(64);
    solid(empty, 300, 400);
    solid(empty, 600, 700);
    for (int64_t m = 500; m < 502; ++m) {
        empty.loud[(size_t) m] = 0.0f;
        empty.chance[(size_t) m] = 0.9f;
    }
    check(empty.clear(whole, {}) == at({238 * M, 462 * M, 538 * M, 762 * M}), "a moment without any sound is not a voice, whatever the detector says");
    // One moment in four, exactly: thirteen words of four moments, thirteen moments apart.
    for (int64_t late : {0, 1}) {
        Stretch fourth(64);
        for (int i = 0; i < 13; ++i) {
            solid(fourth, 300 + 17 * i + (i == 12 ? late : 0), 304 + 17 * i + (i == 12 ? late : 0));
        }
        check(late ? fourth.clear(whole, {}).empty() : fourth.clear(whole, {}) == at({238 * M, 570 * M}),
              late ? "52 of 209 are not" : "52 moments of 208 are one in four");
    }
    // Five seconds: 156 moments from one sure moment to the next. A short word that far
    // after a talk belongs to it; a moment later it is by itself, and too short.
    for (int64_t apart : {156, 157}) {
        Stretch word(64);
        solid(word, 300, 400);
        solid(word, 399 + apart, 399 + apart + 20);
        check(word.clear(whole, {}) == at({238 * M, (apart == 156 ? 399 + apart + 20 + 62 : 462) * M}),
              apart == 156 ? "a short word 4.99 s after a talk belongs to it" : "and 5.02 s after it does not");
    }
    // Only the moments that lie outside the known voices altogether.
    check(few.clear(whole, at({200 * M, 300 * M + 256})).empty() && few.clear(whole, at({330 * M + 256, 400 * M})).empty(),
          "a moment that is half a known voice's does not count");
    check(few.clear(whole, at({200 * M, 300 * M, 331 * M, 400 * M})) == at({300 * M, 331 * M}), "right between two known voices they all do");
    // Less than 32 moments of a voice are not left out, 32 are.
    Stretch edge(64);
    solid(edge, 300, 400);
    const int64_t begin = 238 * M;
    const int64_t end = 462 * M;
    check(edge.clear(at({0, end + 16383}), {}) == at({begin, end + 16383}) && edge.clear(at({0, end + 16384}), {}) == at({begin, end}),
          "16383 samples before the end of a voice are not left out, 16384 are");
    check(edge.clear(at({begin - 16383, 2000 * M}), {}) == at({begin - 16383, end}) && edge.clear(at({begin - 16384, 2000 * M}), {}) == at({begin, end}),
          "nor after its beginning");
    check(edge.clear(whole, at({0, begin - 16383, end + 16383, 2000 * M})) == at({begin - 16383, end + 16383}) &&
              edge.clear(whole, at({0, begin - 16384, end + 16384, 2000 * M})) == at({begin, end}),
          "nor next to known voices");
    // Of a pause, 31 moments count.
    Stretch many(64);
    Stretch fewer(64);
    for (int i = 0; i < 20; ++i) {
        solid(many, 300 + 43 * i, 310 + 43 * i);  // 20 words of 10 moments, pauses of 33: 800 >= 200 + 19 * 31
    }
    for (int i = 0; i < 9; ++i) {
        solid(fewer, 300 + 42 * i, 309 + 42 * i);  // 9 words of 9 moments, pauses of 33: 324 < 81 + 8 * 31
    }
    check(!many.clear(whole, {}).empty() && fewer.clear(whole, {}).empty(), "of a pause, thirty-one moments count");
    // Also of one that lies where a long talk is divided: seventy words of a third of a
    // second, four seconds apart, are one talk from the first to the last.
    Stretch even(300);
    for (int i = 0; i < 70; ++i) {
        solid(even, 312 + 125 * i, 323 + 125 * i);
    }
    check(even.clear(at({0, 9375 * M}), {}) == at({250 * M, (312 + 125 * 69 + 11 + 62) * M}), "a pause where a long talk is divided does not count twice");
    // 938 moments are asked together, 939 in two parts.
    for (int64_t length : {938, 939}) {
        Stretch s(64);
        for (int64_t m = 878; m < 1500; ++m) {
            s.loud[(size_t) m] = 5.0e-6f;
        }
        for (int64_t m = 315; m < 315 + length; ++m) {
            s.loud[(size_t) m] = m % 10 < 6 ? 1.0e-5f : m < 878 ? 6.3e-7f : 5.0e-6f;
            s.chance[(size_t) m] = m % 10 < 6 ? 0.9f : 0.05f;
        }
        check(s.clear(whole, {}) == at({253 * M, (315 + (length == 938 ? 938 : 469) + 62) * M}),
              length == 938 ? "a talk of 938 moments, mostly clear of the noise, is given whole" : "one of 939 is asked in two halves");
    }
    // One talk across a place where nobody is heard.
    Stretch across(64);
    solid(across, 300, 320);
    solid(across, 330, 350);
    check(across.clear(at({0, 320 * M, 330 * M, 2000 * M}), {}) == at({238 * M, 320 * M, 330 * M, 412 * M}), "twenty moments in each of two voices are one talk");
    // Less than a second is not cut out of a voice where a long talk is divided, either.
    // In a noise 3 dB below the voice, then in a quiet room with a pause of 4.8 s, then
    // in the noise again: two parts, and of each only the piece in the quiet room.
    Stretch divided(64);
    const auto said = [&divided](int64_t from, int64_t to, float between) {
        for (int64_t m = from; m < to; ++m) {
            divided.loud[(size_t) m] = m % 10 < 6 ? 1.0e-5f : between;
            divided.chance[(size_t) m] = m % 10 < 6 ? 0.9f : 0.05f;
        }
    };
    said(100, 540, 5.0e-6f);
    said(620, 800, 6.3e-7f);
    said(950, 1130, 6.3e-7f);
    said(1210, 1710, 5.0e-6f);
    check(divided.clear(at({100 * M, 540 * M, 620 * M, 1130 * M, 1210 * M, 1710 * M}), {}) == at({620 * M, 1130 * M}),
          "nor where a long talk is divided");
    // What is given of a part of a long talk ends two seconds after its last word, not
    // where the part does: here a pause of 4.5 s lies there, and a noise begins in it.
    Stretch ending(64);
    for (int64_t m = 760; m < 1400; ++m) {
        ending.loud[(size_t) m] = 5.0e-6f;
    }
    for (int64_t m = 300; m < 1301; ++m) {
        if (m < 700 || m >= 840) {
            ending.loud[(size_t) m] = m % 10 < 6 ? 1.0e-5f : m < 700 ? 6.3e-7f : 5.0e-6f;
            ending.chance[(size_t) m] = m % 10 < 6 ? 0.9f : 0.05f;
        }
    }
    check(ending.clear(whole, {}) == at({238 * M, (695 + 1 + 62) * M}), "a part of a talk ends two seconds after its last word");
    // Where a long talk is divided, to the moment. After the place: 31 sure moments in four
    // words, and with all of the pause before them 125 moments in which somebody talks.
    const auto syllables = [](Stretch & s, int64_t from, int64_t to) {
        for (int64_t m = from; m < to; ++m) {
            s.loud[(size_t) m] = m % 10 < 6 ? 1.0e-5f : 6.3e-7f;
            s.chance[(size_t) m] = m % 10 < 6 ? 0.9f : 0.05f;
        }
    };
    const auto four_words = [&solid](Stretch & s, int64_t first, int64_t one, int64_t two, int64_t three) {
        solid(s, first, first + 7);
        first += 7 + one;
        solid(s, first, first + 6);
        first += 6 + two;
        solid(s, first, first + 6);
        first += 6 + three;
        solid(s, first, first + 12);
    };
    Stretch after(64);  // divided right after a sure moment: of the pause of 150 a second counts after it
    syllables(after, 300, 764);
    solid(after, 764, 770);
    four_words(after, 920, 144, 144, 1);
    check(after.clear(whole, {}) == at({238 * M, 832 * M}), "a pause that begins where a long talk is divided counts a second after the place");
    Stretch within(64);  // divided 69 moments into a pause: nothing of it counts after the place
    syllables(within, 300, 701);
    four_words(within, 851, 119, 119, 120);
    check(within.clear(whole, {}) == at({238 * M, 1302 * M}), "and one that began a second before the place counts nothing after it");
    // Nor is a known voice right before the place a pause. The words after it lie in two
    // voices here, too few in each to be asked by themselves: they go with their half.
    Stretch behind(64);
    syllables(behind, 300, 746);
    solid(behind, 746, 750);
    four_words(behind, 898, 155, 155, 1);
    check(behind.clear(at({0, 1100 * M, 1101 * M, 2000 * M}), at({750 * M, 770 * M})) == at({238 * M, 750 * M, 770 * M, 812 * M}),
          "a known voice right before the place is no pause either");
    // A quiet voice of three seconds inside a long talk next to a machine, right where the
    // long talk is divided: it is asked as a whole, not in the two halves, and given with
    // the two seconds on each side.
    Stretch inside(64);
    for (int64_t m = 300; m < 1300; ++m) {
        const bool quiet = m >= 750 && m < 850;
        inside.loud[(size_t) m] = m % 10 < 6 ? 1.0e-5f : quiet ? 6.3e-7f : 5.0e-6f;
        inside.chance[(size_t) m] = m % 10 < 6 ? 0.9f : 0.05f;
    }
    solid(inside, 1296, 1300);
    inside.loud[749] = inside.loud[850] = 6.3e-7f;
    inside.chance[749] = inside.chance[850] = 0.02f;
    check(inside.clear(at({0, 749 * M, 750 * M, 850 * M, 851 * M, 2000 * M}), {}) == at({688 * M, 749 * M, 750 * M, 850 * M, 851 * M, 908 * M}),
          "a quiet voice is not lost where a long talk in a noise is divided");
    // A second of sure voice in a quiet room, and after one moment without anybody a long
    // talk next to a machine: 31 moments are asked by themselves, 30 go with the whole.
    for (int64_t sure : {31, 30}) {
        Stretch s(64);
        solid(s, 300, 300 + sure);
        for (int64_t m = 332; m < 1000; ++m) {
            s.loud[(size_t) m] = m % 10 < 6 ? 1.0e-5f : 5.0e-6f;
            s.chance[(size_t) m] = m % 10 < 6 ? 0.9f : 0.05f;
        }
        const std::vector<Span> out = s.clear(at({0, 331 * M, 332 * M, 2000 * M}), {});
        check(sure == 31 ? out == at({238 * M, 331 * M, 332 * M, 393 * M}) : out.empty(),
              sure == 31 ? "thirty-one sure moments of a side are asked by themselves" : "thirty go with the talk as a whole");
    }
    // A few moments now and then between a talk in a quiet room and one next to a machine,
    // in a voice of their own. The talk is 1296 moments long, so its first half ends
    // in the middle of them, right before moment 948: each half of them goes with its own
    // half of the talk, from the first moment the detector is sure of in it to the last.
    // In moment 948 itself it is sure, or not before 970.
    for (int64_t pairs : {748, 720}) {
        for (bool quiet_first : {true, false}) {
            Stretch s(64);
            const auto said = [&s](int64_t from, int64_t to, bool noisy) {
                for (int64_t m = from - 60; noisy && m < to + 60; ++m) {
                    s.loud[(size_t) m] = 5.0e-6f;
                }
                for (int64_t m = from; m < to; ++m) {
                    s.loud[(size_t) m] = m % 10 < 6 ? 1.0e-5f : noisy ? 5.0e-6f : 6.3e-7f;
                    s.chance[(size_t) m] = m % 10 < 6 ? 0.9f : 0.05f;
                }
            };
            said(300, 700, !quiet_first);
            said(1200, 1600, quiet_first);
            for (int64_t m = pairs; m < 1180; m += 50) {
                solid(s, m, m + 2);
            }
            const int64_t last = pairs == 748 ? 899 : 921;   // the last such moment of the first half
            const int64_t first = pairs == 748 ? 948 : 970;  // and the first one of the second
            const std::vector<Span> out = s.clear(at({0, 710 * M, 711 * M, 1185 * M, 1186 * M, 2000 * M}), {});
            check(out == (quiet_first ? at({238 * M, 710 * M, 711 * M, (last + 1 + 62) * M}) : at({(first - 62) * M, 1185 * M, 1186 * M, 1658 * M})),
                  pairs == 748 ? (quiet_first ? "what is too little to be asked by itself goes with its half of a long talk" : "with the one before it or with the one after it")
                               : (quiet_first ? "up to the last moment the detector is sure of in that half" : "and from the first one"));
        }
    }
    // In a quiet room, a known word, three and a half seconds next to a machine, a known
    // word, and the quiet room again, all one voice: the two seconds after the first talk
    // and before the second leave a fifth of a second of the noise between them, and that
    // little is not cut out. With three seconds of it they meet, and it is given once.
    for (int64_t noisy : {110, 90}) {
        Stretch s(64);
        syllables(s, 300, 460);
        solid(s, 460, 500);
        for (int64_t m = 510; m < 510 + noisy; ++m) {
            s.loud[(size_t) m] = m % 10 < 6 ? 1.0e-5f : 5.0e-6f;
            s.chance[(size_t) m] = m % 10 < 6 ? 0.9f : 0.05f;
        }
        solid(s, 520 + noisy, 560 + noisy);
        syllables(s, 560 + noisy, 760 + noisy);
        for (int64_t m : {(int64_t) 500, 510 + noisy}) {
            for (int64_t i = m; i < m + 10; ++i) {
                s.loud[(size_t) i] = 1.0e-3f;
                s.chance[(size_t) i] = 0.9f;
            }
        }
        const int64_t last = 760 + noisy - 5;  // the last moment of a syllable
        check(s.clear(whole, at({500 * M, 510 * M, (510 + noisy) * M, (520 + noisy) * M})) ==
                  at({238 * M, 500 * M, 510 * M, (510 + noisy) * M, (520 + noisy) * M, (last + 1 + 62) * M}),
              noisy == 110 ? "less than a second is not cut out between what is given before it and after it" : "and where the two meet, it is given once");
    }
    // A moment that a known voice begins or ends in is no pause either. Ten words of a loud
    // voice, each beginning and ending half a moment in, and between them somebody the
    // detector is sure of in four moments of seventeen: 40 of 157 when those moments are
    // left out, of 166 with the ones at either end.
    Stretch ends(64);
    std::vector<Span> loud_words;
    for (int64_t t = 300; t < 720; t += 42) {
        for (int64_t m = t; m < t + 24; ++m) {
            ends.loud[(size_t) m] = 1.0e-3f;
            ends.chance[(size_t) m] = 0.9f;
        }
        for (int64_t m = t + 24; m < t + 28; ++m) {
            ends.loud[(size_t) m] = 1.0e-5f;
            ends.chance[(size_t) m] = 0.9f;
        }
        loud_words.push_back(Span{t * M - 256, (t + 23) * M + 256});
    }
    check(!ends.clear(at({299 * M, 720 * M}), loud_words).empty(), "a moment that a known voice begins or ends in is no pause either");
    // The known voices do not speak for the noise between them, however much of them there is.
    Stretch loud(64, 2.0e-5f);
    for (float & c : loud.chance) {
        c = 0.9f;
    }
    std::vector<Span> words;
    for (int64_t t = 300; t + 62 <= 1200; t += 62) {
        for (int64_t m = t; m < t + 47; ++m) {
            loud.loud[(size_t) m] = m % 10 < 6 ? 1.0e-3f : 2.0e-5f;
            loud.chance[(size_t) m] = m % 10 < 6 ? 0.9f : 0.05f;
        }
        words.push_back(Span{t * M, (t + 47) * M});
    }
    check(loud.clear(at({300 * M, 1200 * M}), words).empty(), "a noise between the long words of a loud voice is still a noise");
}

// A talk that reaches over more than one piece of sound: over a moment in which the
// detector hears nobody, or over a known voice.
static void piece_by_piece() {
    // Somebody across a quiet room, and after four seconds the same talker next to a
    // machine that is 3 dB below the voice, and that runs a little longer than the talk.
    // Seven seconds and fifteen, fifteen and seven.
    for (double quiet : {7.0, 15.0}) {
        const double noisy = 22 - quiet;
        Stretch s(120);
        s.talk(10, 10 + quiet, 1.0e-5f, 6.3e-7f);
        s.sound(11 + quiet, 17 + quiet + noisy, 5.0e-6f);
        s.talk(14 + quiet, 14 + quiet + noisy, 1.0e-5f, 5.0e-6f);
        const std::vector<Span> voices = seconds({9.8, 10.2 + quiet, 13.8 + quiet, 14.2 + quiet + noisy});
        const std::vector<Span> out = s.clear(voices, {});
        check(out.size() == 1 && out[0] == voices[0],
              quiet < 12 ? "a talk in a quiet room is not lost with the longer one in a noise after it"
                         : "and a talk in a noise is not carried in by the longer one before it");
        // The same when one louder word lies between them, and the detector hears one voice.
        Stretch w(120);
        w.talk(10, 10 + quiet, 1.0e-5f, 6.3e-7f);
        w.talk(10.5 + quiet, 11.5 + quiet, 1.0e-3f, 6.3e-7f);
        w.sound(11.5 + quiet, 15 + quiet + noisy, 5.0e-6f);
        w.talk(12 + quiet, 12 + quiet + noisy, 1.0e-5f, 5.0e-6f);
        const std::vector<Span> word = seconds({10.5 + quiet, 11.5 + quiet});
        const std::vector<Span> given = w.clear(seconds({9.8, 12.2 + quiet + noisy}), word);
        check(!given.empty() && given[0].begin == (int64_t) (9.8 * kRate) && given[0].end == word[0].begin && seconds(given) < quiet + 1.5,
              quiet < 12 ? "nor when a known word lies between the two" : "nor then");
    }
    // The other way round: next to the machine first, one louder word that the detector
    // knew, and then the quiet room, all one voice to it with help. Thirteen seconds and
    // fifteen, forty and ten.
    for (double noisy : {13.0, 40.0}) {
        const double quiet = noisy < 20 ? 15 : 10;
        Stretch w(120);
        w.sound(10, 10 + noisy, 5.0e-6f);
        w.talk(10, 10 + noisy, 1.0e-5f, 5.0e-6f);
        w.talk(10.5 + noisy, 11.5 + noisy, 1.0e-3f, 6.3e-7f);
        w.talk(12 + noisy, 12 + noisy + quiet, 1.0e-5f, 6.3e-7f);
        const std::vector<Span> word = seconds({10.5 + noisy, 11.5 + noisy});
        const std::vector<Span> given = w.clear(seconds({9.8, 12.2 + noisy + quiet}), word);
        check(!given.empty() && given[0].begin >= (int64_t) ((9.9 + noisy) * kRate) && given.back().end == (int64_t) ((12.2 + noisy + quiet) * kRate) &&
                  seconds(given) < quiet + 1.5,
              noisy < 20 ? "a talk in a noise is not carried in by the longer one after a known word" : "nor a longer one by the shorter");
    }
    // In a quiet room, next to the machine, and in the quiet room again, four seconds
    // apart: what lies between two talks that are given is not given with them.
    Stretch three(120);
    three.talk(10, 20, 1.0e-5f, 6.3e-7f);
    three.sound(21, 43, 5.0e-6f);
    three.talk(24, 40, 1.0e-5f, 5.0e-6f);
    three.talk(44, 54, 1.0e-5f, 6.3e-7f);
    check(three.clear(seconds({9.8, 20.2, 23.8, 40.2, 43.8, 54.2}), {}) == seconds({9.8, 20.2, 43.8, 54.2}),
          "a talk in a noise between two in a quiet room is not given with them");
    // A moment now and then in what the detector hears after a phrase does not take the
    // phrase away.
    Stretch lone(60);
    lone.talk(5, 10, 1.0e-5f, 6.3e-7f);
    for (int i = 0; i < 8; ++i) {
        lone.loud[(size_t) Stretch::at(12.5 + i)] = 1.0e-5f;
        lone.chance[(size_t) Stretch::at(12.5 + i)] = 0.9f;
    }
    check(lone.clear(seconds({4.8, 10.2, 12, 24}), {}) == seconds({4.8, 10.2}), "a moment now and then after a phrase does not take it away");
    // What the detector hears next, without being sure of it, goes with a voice for two
    // seconds: the end of a sentence after a breath. The moment without anybody stays out.
    Stretch next(60);
    next.talk(10, 20, 1.0e-5f, 6.3e-7f);
    check(about(next.clear(seconds({9.8, 20.2, 20.7, 30}), {}), {9.8, 20.2, 20.7, 22}), "what the detector hears next goes with a voice for two seconds");
    next.talk(20.7, 30, 1.0e-5f, 6.3e-7f);
    check(next.clear(seconds({9.8, 20.2, 20.7, 30}), {}) == seconds({9.8, 20.2, 20.7, 30}), "and all of it when the detector is sure of it too");
    // A short answer after a sentence, half a second in all: too little to be asked by
    // itself, it goes with the sentence.
    Stretch answer(60);
    answer.talk(10, 14, 1.0e-5f, 6.3e-7f);
    answer.talk(17, 17.2, 1.0e-5f, 6.3e-7f);
    check(answer.clear(seconds({9.8, 14.2, 16.8, 17.5}), {}) == seconds({9.8, 14.2, 16.8, 17.5}), "a short answer goes with the sentence before it");
    answer.sound(16, 18, 1.0e-5f);
    answer.talk(17, 17.2, 1.0e-5f, 1.0e-5f);
    check(answer.clear(seconds({9.8, 14.2, 16.8, 17.5}), {}) == seconds({9.8, 14.2, 16.8, 17.5}), "of which nobody can say whether it stands clear of a noise");
}

// The rule where one token of it could be changed without a check failing: what one talk is to the
// next, what divides a talk, the first moment of a stretch, and the edges of the last step. In moments.
static void the_rule_at_its_edges() {
    const int64_t M = kMoment;
    const auto at = [M](std::initializer_list<int64_t> edges) {
        std::vector<Span> out;
        for (auto it = edges.begin(); it != edges.end(); it += 2) {
            out.push_back(Span{*it * M, *(it + 1) * M});
        }
        return out;
    };
    const float quiet = 6.3e-7f, near = 1.0e-3f, hum = 5.0e-6f;   // a machine 3 dB below the voice
    const auto solid = [](Stretch & s, int64_t from, int64_t to, float level = 1.0e-5f) {
        for (int64_t m = from; m < to; ++m) {
            s.loud[(size_t) m] = level;
            s.chance[(size_t) m] = 0.9f;
        }
    };
    const auto words = [](Stretch & s, int64_t from, int64_t to, float between) {
        for (int64_t m = from; m < to; ++m) {
            const bool word = m % 10 < 6;
            s.loud[(size_t) m] = word ? 1.0e-5f : between;
            s.chance[(size_t) m] = word ? 0.9f : 0.05f;
        }
    };
    const auto machine = [hum](Stretch & s, int64_t from, int64_t to) { std::fill(s.loud.begin() + from, s.loud.begin() + to, hum); };
    const std::vector<Span> whole = at({0, 2000});

    // Two sides of twenty moments are given with their talk. Twenty by themselves, nine seconds later, are not.
    Stretch next(64);
    solid(next, 300, 320);
    solid(next, 330, 350);
    solid(next, 600, 620);
    check(next.clear(at({0, 320, 330, 2000}), {}) == at({238, 320, 330, 412}), "what was found of one talk does not stand for the next");
    // Only a known voice or a place where nobody is heard divides a talk. Of these hundred moments in one
    // voice, sixty are next to a machine.
    Stretch pause(64);
    solid(pause, 300, 340);
    machine(pause, 345, 500);
    solid(pause, 380, 440);
    check(pause.clear(whole, {}).empty(), "a pause inside a voice does not divide a talk");
    Stretch after(64);
    solid(after, 300, 320);
    solid(after, 330, 520, near);
    solid(after, 520, 560);
    check(after.clear(whole, at({330, 520})) == at({520, 622}), "a known voice of more than five seconds ends a talk");
    // A stretch that begins with a talk: its first moment counts, it ends like any other, and what is
    // given of it ends at a side in a noise.
    Stretch first(64);
    solid(first, 0, 31);
    check(first.clear(whole, {}) == at({0, 93}), "the first moment of a stretch is one of the thirty-one");
    solid(first, 31, 40);
    solid(first, 300, 320);
    check(first.clear(whole, {}) == at({0, 102}), "a talk that begins with the stretch ends after five seconds too");
    Stretch start(64);
    solid(start, 0, 40);
    machine(start, 150, 500);
    words(start, 160, 460, hum);
    solid(start, 520, 560);
    check(start.clear(at({0, 100, 101, 505, 506, 2000}), {}) == at({0, 100, 101, 102, 458, 505, 506, 622}),
          "and what is given from its first moment ends at a side in a noise");
    // A single moment in a voice of its own goes with its talk, after it or before it.
    Stretch one(64);
    solid(one, 300, 335);
    solid(one, 345, 346);
    check(one.clear(at({0, 340, 341, 2000}), {}) == at({238, 340, 341, 408}), "a single moment after a talk goes with it");
    check(one.clear(at({0, 340, 345, 346, 347, 2000}), {}) == at({238, 340, 345, 346, 347, 408}), "in a voice of one moment too");
    Stretch early(64);
    solid(early, 290, 291);
    solid(early, 300, 335);
    check(early.clear(at({0, 295, 296, 2000}), {}) == at({228, 295, 296, 397}), "and one before it");
    // What ends what is given: a second next to a machine, and a half of a long talk of which the
    // detector is not sure enough.
    Stretch second(64);
    solid(second, 300, 340);
    machine(second, 350, 560);
    solid(second, 440, 471);
    solid(second, 580, 620);
    check(second.clear(at({0, 430, 431, 480, 481, 2000}), {}) == at({238, 430, 518, 682}), "a second next to a machine ends what is given");
    Stretch tail(64);
    words(tail, 300, 800, quiet);
    for (int64_t m : {900, 1050, 1200, 1299, 1399}) {
        solid(tail, m, m + 1);
    }
    check(tail.clear(at({0, 1350, 1351, 2000}), {}) == at({238, 858}), "moments now and then in the other half of a long talk do not move its end");
    // A pause that began before a known voice has counted there: these scraps are a talk, and the
    // moments right after the known voices of the next stretch are not under them.
    Stretch behind(64);
    words(behind, 300, 736, quiet);
    solid(behind, 736, 740);
    solid(behind, 750, 770, near);
    solid(behind, 889, 896);
    solid(behind, 1051, 1057);
    solid(behind, 1212, 1218);
    solid(behind, 1228, 1240);
    check(behind.clear(at({0, 1100, 1101, 2000}), at({750, 770})) == at({238, 750, 770, 1100, 1101, 1302}),
          "a pause that began before a known voice does not begin again behind it");
    Stretch further(64);
    words(further, 300, 712, quiet);
    solid(further, 712, 716);
    solid(further, 735, 770, near);
    for (int64_t from : {818, 861, 975, 1041, 1186, 1228}) {
        solid(further, from, from + (from == 818 ? 7 : from == 1041 ? 5 : from > 1100 ? 12 : 10));
    }
    check(further.clear(at({0, 1100, 1101, 2000}), at({735, 770})) == at({238, 735, 770, 1100, 1101, 1302}),
          "however far back the pause began");
    Stretch comb(64);
    std::vector<Span> teeth;
    for (int64_t t = 300; t <= 678; t += 42) {
        solid(comb, t, t + 24, near);
        solid(comb, t + 24, t + 28);
        teeth.push_back(Span{t * M, (t + 24) * M});
    }
    check(comb.clear(at({300, 720}), teeth).empty(), "the moment right after a known voice is not under it");
    // A moment between two voices is nobody's, whatever the detector says: the pause goes on.
    Stretch nobody(64);
    for (int64_t m : {300, 333, 366, 399}) {
        solid(nobody, m, m + 1);
    }
    solid(nobody, 445, 446);
    solid(nobody, 480, 518);
    check(nobody.clear(at({0, 410, 480, 2000}), {}) == at({238, 410, 480, 580}), "a moment in which nobody is heard does not end a pause");
    // A moment without any sound, of which the detector is sure, is not the last moment of a side: one
    // moment in four, exactly, are counted up to the last one with a voice in it.
    Stretch fourth(64);
    for (int i = 0; i < 13; ++i) {
        solid(fourth, 300 + 17 * i, 304 + 17 * i);
    }
    fourth.loud[509] = 0.0f;
    fourth.chance[509] = 0.9f;
    solid(fourth, 600, 601);
    check(fourth.clear(at({0, 520, 521, 2000}), {}) == at({238, 520, 521, 570}), "a moment without any sound is not the last of a side");
    // Nor is it the first or the last moment of what is given: a talk next to a machine and one in the quiet,
    // in one voice, with such a moment between them.
    Stretch late(96), soon(96);
    machine(late, 222, 880);
    words(late, 300, 860, hum);
    late.loud[920] = 0.0f;
    late.chance[920] = 0.9f;
    words(late, 1000, 1501, quiet);
    check(late.clear(at({0, 3000}), {}) == at({938, 1563}), "what is given begins with the first moment the detector is sure of a voice in");
    words(soon, 300, 800, quiet);
    soon.loud[880] = 0.0f;
    soon.chance[880] = 0.9f;
    machine(soon, 890, 1520);
    words(soon, 940, 1501, hum);
    check(soon.clear(at({0, 3000}), {}) == at({238, 858}), "and ends with the last");
    // The noise next to a voice is looked for after it too, and how far above it a voice has to stand
    // is 6 dB here and for the caller to say.
    Stretch stops(64);
    machine(stops, 200, 300);
    solid(stops, 300, 331);
    check(stops.clear(whole, {}) == at({238, 393}), "the quiet after a voice is its quiet too");
    Stretch under(64, 2.8e-6f), over(64, 2.4e-6f), more(64, 2.0e-6f);
    solid(under, 300, 331);
    solid(over, 300, 331);
    solid(more, 300, 331);
    check(under.clear(whole, {}).empty(), "a voice 5.5 dB above a steady noise is in it");
    check(over.clear(whole, {}) == at({238, 393}), "one 6.2 dB above it is clear of it");
    check(more.clear(whole, {}) == at({238, 393}) && clear_of_noise(whole, {}, more.loud.data(), more.chance.data(), more.moments(), 9).empty(),
          "and one 7 dB above it is, unless 9 are asked for");
    // The last step on the right: what is wanted ends with the voice, and less than a second up to there is given too.
    for (int64_t from : {330, 300}) {
        Stretch right(64);
        solid(right, from, from + 31);
        solid(right, 410, 440, near);
        check(right.clear(at({0, 400, 410, 2000}), at({410, 440})) == at({from - 62, 400}),
              from == 330 ? "what is wanted ends where the voice does, short of a known voice" : "and less than a second up to there is given with it");
    }
    // Spans that reach past either end of the stretch, which the engine does not pass: nothing outside it
    // is read or written. The second run of these checks, with every read and write watched, sees that.
    Stretch past(64);
    solid(past, 0, 31);
    solid(past, 1969, 2000);
    const std::vector<Span> beyond = past.clear(at({-70, 2100}), at({-70, -10, 2040, 2100}));
    check(!beyond.empty() && beyond.front().begin >= -10 * M && beyond.back().end <= 2040 * M, "spans that reach past the stretch are followed no further than it");
    // Ties. Moments 238 to 393 are wanted, and a voice or a known voice begins or ends exactly there.
    Stretch tie(64);
    solid(tie, 300, 331);
    check(tie.clear(at({0, 380, 393, 410}), {}) == at({238, 380}), "a voice that begins where what is wanted ends is not given");
    check(tie.clear(at({0, 400, 405, 420}), {}) == at({238, 400}), "nor one that begins after it");
    check(tie.clear(at({220, 238, 250, 2000}), {}) == at({250, 393}), "nor one that ends where it begins");
    check(tie.clear(at({225, 2000}), at({238, 260})) == at({260, 393}), "nor what lies before a known voice that begins there");
    check(tie.clear(at({0, 400}), at({370, 393})) == at({238, 370}), "nor what lies after one that ends there");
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
    what_a_talk_is();
    to_the_moment();
    piece_by_piece();
    the_rule_at_its_edges();
    stretches();
    std::printf(failures == 0 ? "all passed\n" : "%d failed\n", failures);
    return failures == 0 ? 0 : 1;
}
