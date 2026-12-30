#include "kernel.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <new>

#if defined(__AVX512F__)
#include <immintrin.h>
#endif

namespace pico::a {
namespace {
constexpr int Block = PA_BLOCK;
constexpr int Size = 2 * Block;
static_assert(Size == 256 && Taps == 2 * Block && Latency == 3);
constexpr double Pi = 3.14159265358979323846;
constexpr float HeadSamples = double(PA_RATE) * 0.0875 / 343.0;

// Each SIMD lane is one butterfly column. Smaller FFTs at the bottom of
// the radix-4 decomposition run side by side in the same registers.
#if defined(__AVX512F__)
constexpr int Lanes = 16;
using Vec = __m512;
template<int Group, int I, int J>
inline Vec pairs(Vec a, Vec b) {
    if constexpr (Group == 4)
        return _mm512_shuffle_f32x4(a, b, _MM_SHUFFLE(J, I, J, I));
    return _mm512_shuffle_ps(a, b, _MM_SHUFFLE(J, I, J, I));
}
#else
constexpr int Lanes = 4;
using Vec = float __attribute__((vector_size(16)));
template<int Group, int I, int J>
inline Vec pairs(Vec a, Vec b) {
    static_assert(Group == 1);
    return __builtin_shufflevector(a, b, I, J, I + 4, J + 4);
}
#endif

inline Vec load(const float* p) {
    Vec v;
    std::memcpy(&v, p, sizeof(v));
    return v;
}

struct Complex { Vec re, im; };
struct Spectrum { Complex v[Size / Lanes]; };
struct Rotations { Complex w[3]; };

template<int Span>
struct Twiddles {
    Rotations column[std::max(1, Span / (4 * Lanes))];

    Twiddles() {
        for (int i = 0; i < std::max(Lanes, Span / 4); ++i) {
            for (int k = 1; k <= 3; ++k) {
                const double phase = -2 * Pi * k * (i % (Span / 4)) / Span;
                Complex& w = column[i / Lanes].w[k - 1];
                w.re[i % Lanes] = float(std::cos(phase));
                w.im[i % Lanes] = float(std::sin(phase));
            }
        }
    }
};

struct Plan {
    Twiddles<256> full;
    Twiddles<64> quarter;
    Twiddles<16> small;
};

template<int Group>
inline void transpose(Vec& a, Vec& b, Vec& c, Vec& d) {
    const Vec ab0 = pairs<Group, 0, 1>(a, b);
    const Vec ab1 = pairs<Group, 2, 3>(a, b);
    const Vec cd0 = pairs<Group, 0, 1>(c, d);
    const Vec cd1 = pairs<Group, 2, 3>(c, d);
    a = pairs<Group, 0, 2>(ab0, cd0);
    b = pairs<Group, 1, 3>(ab0, cd0);
    c = pairs<Group, 0, 2>(ab1, cd1);
    d = pairs<Group, 1, 3>(ab1, cd1);
}

template<int Group>
inline void transpose(Complex* z) {
    transpose<Group>(z[0].re, z[1].re, z[2].re, z[3].re);
    transpose<Group>(z[0].im, z[1].im, z[2].im, z[3].im);
}

template<bool Inverse>
inline Complex multiply(Complex a, Complex b) {
    if constexpr (Inverse) b.im = -b.im;
    return {a.re * b.re - a.im * b.im, a.re * b.im + a.im * b.re};
}

template<bool Inverse>
inline void butterfly(Complex& a, Complex& b, Complex& c, Complex& d) {
    const Complex even{a.re + c.re, a.im + c.im};
    const Complex odd{b.re + d.re, b.im + d.im};
    const Complex diff{a.re - c.re, a.im - c.im};
    Complex rot{b.im - d.im, d.re - b.re};
    if constexpr (Inverse) rot = {-rot.re, -rot.im};
    a = {even.re + odd.re, even.im + odd.im};
    c = {even.re - odd.re, even.im - odd.im};
    b = {diff.re + rot.re, diff.im + rot.im};
    d = {diff.re - rot.re, diff.im - rot.im};
}

template<bool Inverse>
inline void radix4(Complex& a, Complex& b, Complex& c, Complex& d, const Rotations& r) {
    if constexpr (!Inverse) butterfly<false>(a, b, c, d);
    b = multiply<Inverse>(b, r.w[0]);
    c = multiply<Inverse>(c, r.w[1]);
    d = multiply<Inverse>(d, r.w[2]);
    if constexpr (Inverse) butterfly<true>(a, b, c, d);
}

template<bool Inverse, int Span>
inline void stage(Spectrum& s, const Twiddles<Span>& roots) {
    constexpr int Stride = Span / (4 * Lanes);
    static_assert(Stride > 0);
    for (int base = 0; base < Size / Lanes; base += 4 * Stride) {
        for (int i = 0; i < Stride; ++i) {
            Complex* z = s.v + base + i;
            radix4<Inverse>(z[0], z[Stride], z[2 * Stride], z[3 * Stride], roots.column[i]);
        }
    }
}

// DIF forward and DIT inverse share the same permuted spectrum. The two
// transposes here are self-inverse. Filter packing supplies the 1/N factor.
template<bool Inverse>
void transform(const Plan& plan, Spectrum& s) {
    if constexpr (!Inverse) {
        stage<false>(s, plan.full);
        stage<false>(s, plan.quarter);
#if !defined(__AVX512F__)
        stage<false>(s, plan.small);
#endif
    }
    for (int i = 0; i < Size / Lanes; i += 4) {
        Complex* z = s.v + i;
        if constexpr (!Inverse) {
#if defined(__AVX512F__)
            transpose<4>(z);
            radix4<false>(z[0], z[1], z[2], z[3], plan.small.column[0]);
#endif
            transpose<1>(z);
        }
        butterfly<Inverse>(z[0], z[1], z[2], z[3]);
        if constexpr (Inverse) {
            transpose<1>(z);
#if defined(__AVX512F__)
            radix4<true>(z[0], z[1], z[2], z[3], plan.small.column[0]);
            transpose<4>(z);
#endif
        }
    }
    if constexpr (Inverse) {
#if !defined(__AVX512F__)
        stage<true>(s, plan.small);
#endif
        stage<true>(s, plan.quarter);
        stage<true>(s, plan.full);
    }
}

// A real source convolved with hL + i*hR gives both ears in one inverse.
struct Filter {
    Spectrum part[2];

    void prepare(const Plan& plan, const float* left, const float* right) {
        for (int p = 0; p < 2; ++p) {
            for (int i = 0; i < Block; i += Lanes) {
                const int j = p * Block + i;
                part[p].v[i / Lanes] = {load(left + j) * (1.f / Size),
                                        load(right + j) * (1.f / Size)};
                part[p].v[(Block + i) / Lanes] = {};
            }
            transform<false>(plan, part[p]);
        }
    }
};

struct OverlapSave {
    Spectrum x[2];
    float previous[Block];
    int current;

    void advance(const Plan& plan, const float* input) {
        current ^= 1;
        Spectrum& frame = x[current];
        for (int i = 0; i < Block; i += Lanes) {
            frame.v[i / Lanes] = {load(previous + i), {}};
            frame.v[(Block + i) / Lanes] = {load(input + i), {}};
        }
        std::memcpy(previous, input, sizeof(previous));
        transform<false>(plan, frame);
    }

    // Y[b] = X[b] H[0] + X[b-1] H[1]. Only the second half is valid.
    void apply(const Plan& plan, const Filter& filter, Spectrum& out) const {
        for (int i = 0; i < Size / Lanes; ++i) {
            const Complex a = multiply<false>(x[current].v[i], filter.part[0].v[i]);
            const Complex b = multiply<false>(x[current ^ 1].v[i], filter.part[1].v[i]);
            out.v[i] = {a.re + b.re, a.im + b.im};
        }
        transform<true>(plan, out);
    }
};

void interpolate(const Plan& plan, const Tables& table, PaVec head, Filter& filter) {
    const float horizontal = std::sqrt(head.x * head.x + head.z * head.z);
    const float az = horizontal == 0 ? 0.f : std::atan2(head.x, -head.z) * float(Az / (2 * Pi));
    const float el = std::clamp(std::atan2(head.y, horizontal) * float((El - 1) / Pi)
                                + (El - 1) * .5f, 0.f, float(El - 1));
    const int cell = int(std::floor(az));
    const int a0 = (cell + Az) % Az;
    const int a1 = (a0 + 1) % Az;
    const int e0 = int(el);
    const int e1 = std::min(e0 + 1, El - 1);
    const float u = az - cell;
    const float v = el - e0;
    alignas(64) float h[2][Taps];
    for (int ear = 0; ear < 2; ++ear) {
        const float* a = table.hrir[e0][a0][ear];
        const float* b = table.hrir[e0][a1][ear];
        const float* c = table.hrir[e1][a0][ear];
        const float* d = table.hrir[e1][a1][ear];
        for (int i = 0; i < Taps; ++i) {
            const float low = a[i] + u * (b[i] - a[i]);
            const float high = c[i] + u * (d[i] - c[i]);
            h[ear][i] = low + v * (high - low);
        }
    }
    filter.prepare(plan, h[0], h[1]);
}

float woodworth(PaVec head) {
    const float side = std::clamp(head.x, -1.f, 1.f);
    return HeadSamples * (std::asin(side) + side);
}

constexpr int History = 48;
static_assert(History > HeadSamples * (Pi / 2 + 1) + Latency + 1);

struct Delay {
    float samples[History + Block];
    float y1, y2, y3;

    void mix(float start, float target, float gain, float gainTarget, float* bus) {
        const float* x = samples + History;
        const float gainStep = (gainTarget - gain) / Block;
        if (start <= 0 && target <= 0) {
            for (int i = 0; i < Block; ++i)
                bus[i] += (gain + (i + 1) * gainStep) * x[i - Latency];
            y1 = x[Block - Latency - 1];
            y2 = x[Block - Latency - 2];
            y3 = x[Block - Latency - 3];
        } else {
            const float step = (target - start) / Block;
            for (int i = 0; i < Block; ++i) {
                const float extra = std::max(0.f, start + (i + 1) * step);
                // Use D = 3 - f in (2,3]. Both limits are pure delays.
                // At integers choose D=3, avoiding the cancelled pole at -1.
                const float delay = Latency + extra;
                const float whole = std::ceil(delay);
                const float f = whole - delay;
                const float scale = f / ((4 - f) * (5 - f) * (6 - f));
                const float a1 = 3 * scale * (5 - f) * (6 - f);
                const float a2 = -3 * scale * (1 - f) * (6 - f);
                const float a3 = scale * (1 - f) * (2 - f);
                // Direct form I retains actual output history across tap changes.
                const float* tap = x + i - int(whole);
                const float y = tap[0] + a1 * (tap[1] - y1)
                              + (a2 * (tap[2] - y2) + a3 * (tap[3] - y3));
                bus[i] += (gain + (i + 1) * gainStep) * y;
                y3 = y2;
                y2 = y1;
                // Prevent a subnormal feedback tail on hosts with FTZ disabled.
                y1 = std::abs(y) < 1e-24f ? 0.f : y;
            }
        }
        std::memcpy(samples, samples + Block, History * sizeof(float));
    }
};

struct Voice {
    OverlapSave fir;
    Filter filter;
    Delay ear[2];
    PaVec direction;
    float itd, gain;

    void render(const Plan& plan, const Tables& table, const Ray& ray, bool first,
                const float* input, float bus[2][Block]) {
        const PaVec h = ray.head;
        const bool moved = h.x != direction.x || h.y != direction.y || h.z != direction.z;
        fir.advance(plan, input);
        Spectrum old, next;
        // Evaluate both minimum-phase endpoints on identical input history,
        // then apply a single moving delay to the ramped signal in each ear.
        if (moved && !first) fir.apply(plan, filter, old);
        if (moved || first) interpolate(plan, table, h, filter);
        fir.apply(plan, filter, next);
        for (int i = 0; i < Block; i += Lanes) {
            const int k = (Block + i) / Lanes;
            Complex wet = next.v[k];
            if (moved && !first) {
                Vec t;
                for (int j = 0; j < Lanes; ++j) t[j] = float(i + j + 1) / Block;
                wet.re = old.v[k].re + t * (wet.re - old.v[k].re);
                wet.im = old.v[k].im + t * (wet.im - old.v[k].im);
            }
            std::memcpy(ear[0].samples + History + i, &wet.re, sizeof(Vec));
            std::memcpy(ear[1].samples + History + i, &wet.im, sizeof(Vec));
        }
        const float target = woodworth(h);
        if (first) {
            itd = target;
            gain = ray.gain;
        }
        ear[0].mix(itd, target, gain, ray.gain, bus[0]);
        ear[1].mix(-itd, -target, gain, ray.gain, bus[1]);
        direction = h;
        itd = target;
        gain = ray.gain;
    }
};
} // namespace

struct State {
    const Tables& table;
    int count;
    Plan plan;
    bool first;
    Voice voices[PA_MAX_SOURCES];
};

State* create(const Tables& table, int count) {
    if (count < 1 || count > PA_MAX_SOURCES) return nullptr;
    return new (std::nothrow) State{table, count, {}, true, {}};
}

void reset(State* state) {
    std::memset(state->voices, 0, sizeof(state->voices));
    state->first = true;
}

void destroy(State* state) {
    delete state;
}

void render(State* state, const Ray* rays, const float* planar, float* stereo) {
    alignas(64) float bus[2][Block]{};
    for (int i = 0; i < state->count; ++i)
        state->voices[i].render(state->plan, state->table, rays[i], state->first,
                                planar + i * Block, bus);
    for (int i = 0; i < Block; ++i) {
        stereo[2 * i] = bus[0][i];
        stereo[2 * i + 1] = bus[1][i];
    }
    state->first = false;
}

void convolve(const float* h, const float* input, float* output, int n) {
    if (n <= 0 || n % Block || !h || !input || !output) return;
    const Plan plan;
    const float zero[Taps]{};
    Filter filter;
    filter.prepare(plan, h, zero);
    OverlapSave fir{};
    for (int b = 0; b < n; b += Block) {
        fir.advance(plan, input + b);
        Spectrum y;
        fir.apply(plan, filter, y);
        for (int i = 0; i < Block; i += Lanes)
            std::memcpy(output + b + i, &y.v[(Block + i) / Lanes].re, sizeof(Vec));
    }
}
} // namespace pico::a
