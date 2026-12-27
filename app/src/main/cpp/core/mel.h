#pragma once

#include <cstdint>
#include <vector>

namespace mneme {

// Turns sound into what the speech model sees: every 10 ms the strength of 128
// pitches, as logarithms, each pitch brought to mean 0 and deviation 1 over the
// piece. That last step is why a quiet voice from across the room looks almost
// like a loud one.
class MelFrontend {
public:
    static constexpr int kFft = 512;
    static constexpr int kHop = 160;

    MelFrontend() = default;
    // filters: [mels][kFft / 2 + 1], window: centred in the kFft samples
    MelFrontend(const float * filters, int mels, const float * window, int window_length, float pre_emphasis);

    int mels() const { return mels_; }
    static int frames(int64_t samples) { return (int) (samples / kHop); }

    // out: [frames][mels]
    void compute(const float * pcm, int64_t samples, std::vector<float> & out) const;

private:
    void power(const float * frame, float * out) const;

    struct Filter {
        int first = 0;
        std::vector<float> weights;
    };

    int mels_ = 0;
    float pre_emphasis_ = 0;
    std::vector<float> window_;
    std::vector<Filter> filters_;
    std::vector<float> cos_, sin_;      // for the complex transform of half the length
    std::vector<float> half_cos_, half_sin_;
    std::vector<int> reversed_;
};

} // namespace mneme
