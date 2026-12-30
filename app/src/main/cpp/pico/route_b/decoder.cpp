#include "decoder.hpp"

#include <cstring>
#if defined(__AVX512F__)
#include <immintrin.h>
#elif defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace pico::b::detail {
namespace {

struct Complex {
    float re, im;
};

inline Complex operator+(Complex a, Complex b) {
    return {a.re + b.re, a.im + b.im};
}

inline Complex operator-(Complex a, Complex b) {
    return {a.re - b.re, a.im - b.im};
}

inline Complex operator*(Complex a, Complex b) {
    return {a.re * b.re - a.im * b.im, a.re * b.im + a.im * b.re};
}

inline Complex get(const Spectrum& data, int i) {
    return {data.real[i], data.imag[i]};
}

inline void put(Spectrum& data, int i, Complex value) {
    data.real[i] = value.re;
    data.imag[i] = value.im;
}

struct Twiddles {
    Complex small[4][4];
    Spectrum grid;

    constexpr Twiddles() : small{}, grid{} {
        // exp(-2 pi i / 256). Generate both tables at compile time.
        constexpr double c = 0.99969881869620422012;
        constexpr double s = -0.02454122852291228803;
        Complex roots[Bins]{};
        double re = 1, im = 0;
        for (int i = 0; i < Bins; ++i) {
            roots[i] = {float(re), float(im)};
            double next = c * re - s * im;
            im = s * re + c * im;
            re = next;
        }
        for (int i = 0; i < 4; ++i)
            for (int j = 0; j < 4; ++j)
                small[i][j] = roots[16 * i * j];
        for (int i = 0; i < 16; ++i) {
            for (int j = 0; j < 16; ++j) {
                grid.real[16 * i + j] = roots[i * j].re;
                grid.imag[16 * i + j] = roots[i * j].im;
            }
        }
    }
};
constexpr Twiddles twiddle;

struct Quartet {
    Complex bin[4];
};

inline Quartet fft4(Complex a, Complex b, Complex c, Complex d) {
    const Complex even = a + c, odd = b + d;
    const Complex diff = a - c, side = {b.im - d.im, d.re - b.re};
    return {{even + odd, diff + side, even - odd, diff - side}};
}

// Sixteen independent columns, with contiguous lanes at each radix-4 stage.
// The forward transforms have only 128 real and 128 imaginary samples.
template<bool HalfInput, bool ApplyTwiddle>
inline void columns(const float* re, const float* im, Spectrum& out) {
    Spectrum stage;
    for (int row = 0; row < 4; ++row) {
        for (int lane = 0; lane < 16; ++lane) {
            int i = 16 * row + lane;
            Complex a{re[i], im[i]}, b{re[i + 64], im[i + 64]};
            Complex c{}, d{};
            if constexpr (!HalfInput) {
                c = {re[i + 128], im[i + 128]};
                d = {re[i + 192], im[i + 192]};
            }
            const auto bins = fft4(a, b, c, d);
            put(stage, i, bins.bin[0]);
            for (int k = 1; k < 4; ++k)
                put(stage, i + 64 * k, bins.bin[k] * twiddle.small[row][k]);
        }
    }
    for (int row = 0; row < 4; ++row) {
        for (int lane = 0; lane < 16; ++lane) {
            int i = 64 * row + lane;
            const auto bins = fft4(get(stage, i), get(stage, i + 16),
                                   get(stage, i + 32), get(stage, i + 48));
            for (int k = 0; k < 4; ++k) {
                int index = 16 * row + lane + 64 * k;
                Complex value = bins.bin[k];
                if constexpr (ApplyTwiddle)
                    value = value * get(twiddle.grid, index);
                put(out, index, value);
            }
        }
    }
}

inline void transpose(const float* __restrict src, float* __restrict dst) {
#if defined(__AVX512F__)
    __m512 rows[16];
    for (int i = 0; i < 16; i += 4) {
        const __m512 a = _mm512_load_ps(src + i * 16);
        const __m512 b = _mm512_load_ps(src + i * 16 + 16);
        const __m512 c = _mm512_load_ps(src + i * 16 + 32);
        const __m512 d = _mm512_load_ps(src + i * 16 + 48);
        const __m512 ab0 = _mm512_unpacklo_ps(a, b), ab1 = _mm512_unpackhi_ps(a, b);
        const __m512 cd0 = _mm512_unpacklo_ps(c, d), cd1 = _mm512_unpackhi_ps(c, d);
        rows[i]     = _mm512_shuffle_ps(ab0, cd0, 0x44);
        rows[i + 1] = _mm512_shuffle_ps(ab0, cd0, 0xee);
        rows[i + 2] = _mm512_shuffle_ps(ab1, cd1, 0x44);
        rows[i + 3] = _mm512_shuffle_ps(ab1, cd1, 0xee);
    }
    for (int i = 0; i < 4; ++i) {
        const __m512 a = _mm512_shuffle_f32x4(rows[i], rows[i + 4], 0x88);
        const __m512 b = _mm512_shuffle_f32x4(rows[i], rows[i + 4], 0xdd);
        const __m512 c = _mm512_shuffle_f32x4(rows[i + 8], rows[i + 12], 0x88);
        const __m512 d = _mm512_shuffle_f32x4(rows[i + 8], rows[i + 12], 0xdd);
        _mm512_store_ps(dst + 16 * i,       _mm512_shuffle_f32x4(a, c, 0x88));
        _mm512_store_ps(dst + 16 * i + 64,  _mm512_shuffle_f32x4(b, d, 0x88));
        _mm512_store_ps(dst + 16 * i + 128, _mm512_shuffle_f32x4(a, c, 0xdd));
        _mm512_store_ps(dst + 16 * i + 192, _mm512_shuffle_f32x4(b, d, 0xdd));
    }
#elif defined(__aarch64__)
    for (int i = 0; i < 16; i += 4) {
        for (int j = 0; j < 16; j += 4) {
            const float* in = src + i * 16 + j;
            float* out = dst + j * 16 + i;
            const auto a = vld1q_f32(in), b = vld1q_f32(in + 16);
            const auto c = vld1q_f32(in + 32), d = vld1q_f32(in + 48);
            const auto ab0 = vtrn1q_f32(a, b), ab1 = vtrn2q_f32(a, b);
            const auto cd0 = vtrn1q_f32(c, d), cd1 = vtrn2q_f32(c, d);
            vst1q_f32(out,      vcombine_f32(vget_low_f32(ab0), vget_low_f32(cd0)));
            vst1q_f32(out + 16, vcombine_f32(vget_low_f32(ab1), vget_low_f32(cd1)));
            vst1q_f32(out + 32, vcombine_f32(vget_high_f32(ab0), vget_high_f32(cd0)));
            vst1q_f32(out + 48, vcombine_f32(vget_high_f32(ab1), vget_high_f32(cd1)));
        }
    }
#else
    for (int i = 0; i < 16; ++i)
        for (int j = 0; j < 16; ++j)
            dst[16 * i + j] = src[16 * j + i];
#endif
}

template<bool HalfInput>
void fft(const float* re, const float* im, Spectrum& out) {
    Spectrum first, second;
    columns<HalfInput, true>(re, im, first);
    transpose(first.real, second.real);
    transpose(first.imag, second.imag);
    columns<false, false>(second.real, second.imag, out);
}

} // namespace

void BinauralDecoder::prepare(const float (&filters)[2][Channels][Decoder]) {
    // Pack adjacent HOA channels x,y into z = x + i*y. For L = a*x + b*y
    // and R = c*x + d*y (convolutions), 2(L+iR) = z*P + conj(z*M),
    // P = (a+d)+i(c-b), M = (a-d)-i(c+b). Fold inverse FFT gain into P,M.
    constexpr float scale = 0.5f / Bins;
    for (int pair = 0; pair < Channels / 2; ++pair) {
        for (int t = 0; t < Decoder; ++t) {
            float a = filters[0][2 * pair][t], b = filters[0][2 * pair + 1][t];
            float c = filters[1][2 * pair][t], d = filters[1][2 * pair + 1][t];
            put(sum, t, {(a + d) * scale, (c - b) * scale});
            put(difference, t, {(a - d) * scale, -(c + b) * scale});
        }
        fft<true>(sum.real, sum.imag, plus[pair]);
        fft<true>(difference.real, difference.imag, minus[pair]);
    }
}

void BinauralDecoder::clear() {
    std::memset(tail, 0, sizeof tail);
}

void BinauralDecoder::process(const Bus& input, float* stereo) {
    sum = {};
    difference = {};
    for (int pair = 0; pair < Channels / 2; ++pair) {
        fft<true>(input.samples[2 * pair], input.samples[2 * pair + 1], signal);
        for (int k = 0; k < Bins; ++k) {
            const Complex value = get(signal, k);
            put(sum, k, get(sum, k) + value * get(plus[pair], k));
            put(difference, k, get(difference, k) + value * get(minus[pair], k));
        }
    }
    // A forward FFT on the conjugate spectrum, then conjugate its output.
    // Time-domain conjugation of z*M reverses frequency indices as well.
    sum.real[0] += difference.real[0];
    sum.imag[0] = difference.imag[0] - sum.imag[0];
    for (int k = 1; k < Bins; ++k) {
        const Complex mirror = get(difference, Bins - k);
        sum.real[k] += mirror.re;
        sum.imag[k] = mirror.im - sum.imag[k];
    }
    fft<false>(sum.real, sum.imag, signal);
    for (int t = 0; t < PA_BLOCK; ++t) {
        stereo[2 * t]     = tail[0][t] + signal.real[t];
        stereo[2 * t + 1] = tail[1][t] - signal.imag[t];
        tail[0][t] = signal.real[PA_BLOCK + t];
        tail[1][t] = -signal.imag[PA_BLOCK + t];
    }
    // The linear convolution has exactly PA_BLOCK + Decoder - 1 samples.
    tail[0][PA_BLOCK - 1] = tail[1][PA_BLOCK - 1] = 0;
}

} // namespace pico::b::detail
