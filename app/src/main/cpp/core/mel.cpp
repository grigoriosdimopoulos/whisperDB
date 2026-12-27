#include "mel.h"

#include <cmath>
#include <cstring>

namespace mneme {

namespace {

constexpr int kHalf = MelFrontend::kFft / 2;
constexpr double kPi = 3.14159265358979323846;
constexpr double kGuard = 1.0 / (1 << 24);  // keeps the logarithm of silence finite
constexpr double kDeviationGuard = 1e-5;

} // namespace

MelFrontend::MelFrontend(const float * filters, int mels, const float * window, int window_length, float pre_emphasis)
    : mels_(mels), pre_emphasis_(pre_emphasis), window_(kFft, 0.0f) {
    std::memcpy(window_.data() + (kFft - window_length) / 2, window, sizeof(float) * (size_t) window_length);

    filters_.resize((size_t) mels);
    for (int m = 0; m < mels; ++m) {
        const float * row = filters + (size_t) m * (kHalf + 1);
        int first = 0;
        int last = kHalf;
        while (first <= last && row[first] == 0.0f) {
            ++first;
        }
        while (last >= first && row[last] == 0.0f) {
            --last;
        }
        filters_[(size_t) m].first = first;
        filters_[(size_t) m].weights.assign(row + first, row + last + 1);
    }

    int bits = 0;
    while ((1 << bits) < kHalf) {
        ++bits;
    }
    reversed_.resize(kHalf);
    for (int i = 0; i < kHalf; ++i) {
        int r = 0;
        for (int b = 0; b < bits; ++b) {
            r |= ((i >> b) & 1) << (bits - 1 - b);
        }
        reversed_[(size_t) i] = r;
    }
    for (int i = 0; i < kHalf / 2; ++i) {
        cos_.push_back((float) std::cos(2 * kPi * i / kHalf));
        sin_.push_back((float) -std::sin(2 * kPi * i / kHalf));
    }
    for (int i = 0; i <= kHalf; ++i) {
        half_cos_.push_back((float) std::cos(2 * kPi * i / kFft));
        half_sin_.push_back((float) -std::sin(2 * kPi * i / kFft));
    }
}

// The strength of every frequency in 512 real samples, by way of a complex
// transform of 256 pairs.
void MelFrontend::power(const float * frame, float * out) const {
    float re[kHalf];
    float im[kHalf];
    for (int i = 0; i < kHalf; ++i) {
        const int r = reversed_[(size_t) i];
        re[r] = frame[2 * i];
        im[r] = frame[2 * i + 1];
    }
    for (int size = 2; size <= kHalf; size *= 2) {
        const int half = size / 2;
        const int step = kHalf / size;
        for (int begin = 0; begin < kHalf; begin += size) {
            for (int k = 0; k < half; ++k) {
                const float wr = cos_[(size_t) (k * step)];
                const float wi = sin_[(size_t) (k * step)];
                const int a = begin + k;
                const int b = a + half;
                const float tr = re[b] * wr - im[b] * wi;
                const float ti = re[b] * wi + im[b] * wr;
                re[b] = re[a] - tr;
                im[b] = im[a] - ti;
                re[a] += tr;
                im[a] += ti;
            }
        }
    }
    for (int k = 0; k <= kHalf; ++k) {
        const int a = k % kHalf;
        const int b = (kHalf - k) % kHalf;
        const float er = 0.5f * (re[a] + re[b]);
        const float ei = 0.5f * (im[a] - im[b]);
        const float odd_r = 0.5f * (im[a] + im[b]);
        const float odd_i = -0.5f * (re[a] - re[b]);
        const float wr = half_cos_[(size_t) k];
        const float wi = half_sin_[(size_t) k];
        const float xr = er + odd_r * wr - odd_i * wi;
        const float xi = ei + odd_r * wi + odd_i * wr;
        out[k] = xr * xr + xi * xi;
    }
}

void MelFrontend::compute(const float * pcm, int64_t samples, std::vector<float> & out) const {
    const int n = frames(samples);
    out.assign((size_t) n * (size_t) mels_, 0.0f);
    float frame[kFft];
    float strength[kHalf + 1];
    for (int t = 0; t < n; ++t) {
        const int64_t first = (int64_t) t * kHop - kHalf;
        for (int i = 0; i < kFft; ++i) {
            const int64_t at = first + i;
            float v = 0;
            if (at >= 0 && at < samples && window_[(size_t) i] != 0.0f) {
                v = (at > 0 ? pcm[at] - pre_emphasis_ * pcm[at - 1] : pcm[at]) * window_[(size_t) i];
            }
            frame[i] = v;
        }
        power(frame, strength);
        float * row = out.data() + (size_t) t * (size_t) mels_;
        for (int m = 0; m < mels_; ++m) {
            const Filter & f = filters_[(size_t) m];
            double sum = 0;
            for (size_t k = 0; k < f.weights.size(); ++k) {
                sum += (double) f.weights[k] * strength[(size_t) f.first + k];
            }
            row[m] = (float) std::log(sum + kGuard);
        }
    }
    if (n < 2) {
        return;
    }
    for (int m = 0; m < mels_; ++m) {
        double sum = 0;
        for (int t = 0; t < n; ++t) {
            sum += out[(size_t) t * (size_t) mels_ + (size_t) m];
        }
        const double mean = sum / n;
        double squares = 0;
        for (int t = 0; t < n; ++t) {
            const double d = out[(size_t) t * (size_t) mels_ + (size_t) m] - mean;
            squares += d * d;
        }
        const double scale = 1.0 / (std::sqrt(squares / (n - 1)) + kDeviationGuard);
        for (int t = 0; t < n; ++t) {
            float & v = out[(size_t) t * (size_t) mels_ + (size_t) m];
            v = (float) ((v - mean) * scale);
        }
    }
}

} // namespace mneme
