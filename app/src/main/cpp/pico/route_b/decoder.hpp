#pragma once

#include "kernel.hpp"

namespace pico::b::detail {

inline constexpr int Channels = 16;
inline constexpr int Bins = 2 * PA_BLOCK;
static_assert(Decoder == PA_BLOCK && Bins == 256);

struct alignas(64) Bus {
    float samples[Channels][PA_BLOCK];
};

struct alignas(64) Spectrum {
    float real[Bins];
    float imag[Bins];
};

struct BinauralDecoder {
    void prepare(const float (&filters)[2][Channels][Decoder]);
    void clear();
    void process(const Bus& input, float* stereo);

private:
    Spectrum plus[Channels / 2], minus[Channels / 2];
    Spectrum signal, sum, difference;
    float tail[2][PA_BLOCK];
};

} // namespace pico::b::detail
