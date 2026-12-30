#include "decoder.hpp"

#include <cmath>
#include <cstring>
#include <new>

namespace pico::b {
using detail::Bus;
using detail::Channels;

namespace {

// Real SN3D, ACN index l*(l+1)+m. The inputs here use Ambisonic axes.
template<class T>
constexpr void basis(T x, T y, T z, T* out) {
    constexpr T root3 = T(1.7320508075688773);
    constexpr T root15 = T(3.872983346207417);
    constexpr T root3over8 = T(0.6123724356957945);
    constexpr T root5over8 = T(0.7905694150420948);
    const T xx = x * x, yy = y * y, zz = z * z;
    out[0] = 1;
    out[1] = y;
    out[2] = z;
    out[3] = x;
    out[4] = root3 * x * y;
    out[5] = root3 * y * z;
    out[6] = T(0.5) * (3 * zz - 1);
    out[7] = root3 * x * z;
    out[8] = (root3 / 2) * (xx - yy);
    out[9] = root5over8 * y * (3 * xx - yy);
    out[10] = root15 * x * y * z;
    out[11] = root3over8 * y * (5 * zz - 1);
    out[12] = T(0.5) * z * (5 * zz - 3);
    out[13] = root3over8 * x * (5 * zz - 1);
    out[14] = (root15 / 2) * z * (xx - yy);
    out[15] = root5over8 * x * (xx - 3 * yy);
}

struct Quaternion {
    double x, y, z, w;

    Quaternion inverse() const { return {-x, -y, -z, w}; }

    Quaternion operator*(Quaternion b) const {
        return {w*b.x + x*b.w + y*b.z - z*b.y,
                w*b.y + y*b.w + z*b.x - x*b.z,
                w*b.z + z*b.w + x*b.y - y*b.x,
                w*b.w - x*b.x - y*b.y - z*b.z};
    }
};

Quaternion normalized(PaQuat q) {
    double x = q.x, y = q.y, z = q.z, w = q.w;
    double norm = std::sqrt(x*x + y*y + z*z + w*w);
    if (norm == 0)
        return {0, 0, 0, 1};
    // Give q and -q the same representative, including the half-turn tie
    // where both interpolation arcs have equal length.
    double pivot = w;
    if (pivot == 0) pivot = x;
    if (pivot == 0) pivot = y;
    if (pivot == 0) pivot = z;
    const double scale = std::copysign(1 / norm, pivot);
    return {x * scale, y * scale, z * scale, w * scale};
}

// For a fixed degree l, the 2l+1 real harmonics restricted to a latitude
// are scaled Fourier modes. Seven equispaced azimuths integrate their
// products exactly through l=3. z=7/25 avoids zeros of every mode.
constexpr int Points = 7;
struct Ring {
    double rays[Points][3];
    double dual[Points][Channels];

    constexpr Ring() : rays{}, dual{} {
        constexpr double c = 0.62348980185873353053; // cos(2 pi / 7)
        constexpr double s = 0.78183148246802980871;
        double x = 0.96, y = 0, z = 0.28;
        for (int p = 0; p < Points; ++p) {
            rays[p][0] = -y;
            rays[p][1] = z;
            rays[p][2] = -x;
            basis(x, y, z, dual[p]);
            double next = c * x - s * y;
            y = s * x + c * y;
            x = next;
        }
        for (int m = 0; m < Channels; ++m) {
            double norm2 = 0;
            for (int p = 0; p < Points; ++p)
                norm2 += dual[p][m] * dual[p][m];
            for (int p = 0; p < Points; ++p)
                dual[p][m] /= norm2;
        }
    }
};
constexpr Ring ring;

template<int Degree>
void project(const double (&rotated)[Points][Channels], float matrix[][Channels]) {
    constexpr int first = Degree * Degree;
    constexpr int end = (Degree + 1) * (Degree + 1);
    for (int i = first; i < end; ++i) {
        for (int j = first; j < end; ++j) {
            double coefficient = 0;
            for (int p = 0; p < Points; ++p)
                coefficient += rotated[p][i] * ring.dual[p][j];
            matrix[i][j] = float(coefficient);
        }
    }
}

void rotation(Quaternion q, float matrix[][Channels]) {
    std::memset(matrix, 0, Channels * sizeof *matrix);
    if (q.x == 0 && q.y == 0 && q.z == 0) {
        for (int i = 0; i < Channels; ++i)
            matrix[i][i] = 1;
        return;
    }
    matrix[0][0] = 1;
    double rotated[Points][Channels];
    for (int p = 0; p < Points; ++p) {
        // Apply q^-1 in the engine's right/up/back coordinates.
        const auto& v = ring.rays[p];
        double tx = 2 * (q.y * v[2] - q.z * v[1]);
        double ty = 2 * (q.z * v[0] - q.x * v[2]);
        double tz = 2 * (q.x * v[1] - q.y * v[0]);
        double x = v[0] - q.w * tx + q.y * tz - q.z * ty;
        double y = v[1] - q.w * ty + q.z * tx - q.x * tz;
        double z = v[2] - q.w * tz + q.x * ty - q.y * tx;
        basis(-z, -x, y, rotated[p]);
    }
    project<1>(rotated, matrix);
    project<2>(rotated, matrix);
    project<3>(rotated, matrix);
}

template<int Degree>
void rotateDegree(const float matrix[][Channels], const Bus& __restrict input,
                  Bus& __restrict output) {
    constexpr int first = Degree * Degree;
    constexpr int end = (Degree + 1) * (Degree + 1);
    for (int row = first; row < end; ++row) {
        for (int i = 0; i < PA_BLOCK; ++i) {
            float mix = 0;
            for (int col = first; col < end; ++col)
                mix += matrix[row][col] * input.samples[col][i];
            output.samples[row][i] = mix;
        }
    }
}

void changeFrame(Quaternion q, const Bus& input, Bus& output) {
    float matrix[Channels][Channels];
    rotation(q, matrix);
    std::memcpy(output.samples[0], input.samples[0], sizeof input.samples[0]);
    rotateDegree<1>(matrix, input, output);
    rotateDegree<2>(matrix, input, output);
    rotateDegree<3>(matrix, input, output);
}

inline void spinPair(float& negative, float& positive, float s, float c) {
    const float next = negative * c + positive * s;
    positive = positive * c - negative * s;
    negative = next;
}

void spin(Bus& bus, double angle) {
    const double step = angle / double(PA_BLOCK);
    alignas(64) double sine[PA_BLOCK], cosine[PA_BLOCK];
    sine[0] = std::sin(step);
    cosine[0] = std::cos(step);
    // Double the populated interval by rotating a copy. The inner loop
    // generates independent phases instead of a 128-step dependency chain.
#pragma unroll
    for (int span = 1; span < PA_BLOCK; span *= 2) {
        const double s = sine[span - 1], c = cosine[span - 1];
        for (int i = 0; i < span; ++i) {
            sine[i + span] = sine[i] * c + cosine[i] * s;
            cosine[i + span] = cosine[i] * c - sine[i] * s;
        }
    }
    auto& y = bus.samples;
    for (int i = 0; i < PA_BLOCK; ++i) {
        const float s1 = float(sine[i]), c1 = float(cosine[i]);
        const float s2 = 2 * s1 * c1, c2 = c1 * c1 - s1 * s1;
        const float s3 = s1 * c2 + c1 * s2, c3 = c1 * c2 - s1 * s2;
        spinPair(y[1][i], y[3][i], s1, c1);
        spinPair(y[5][i], y[7][i], s1, c1);
        spinPair(y[4][i], y[8][i], s2, c2);
        spinPair(y[11][i], y[13][i], s1, c1);
        spinPair(y[10][i], y[14][i], s2, c2);
        spinPair(y[9][i], y[15][i], s3, c3);
    }
}

const Bus& toHead(Quaternion start, Quaternion end, Bus& world, Bus& scratch) {
    // end^-1 * start takes the initial head frame to the target frame.
    // Align its axis with Ambisonic +Z (engine +Y), where a rotation is
    // six independent real (sin m*phi, cos m*phi) pairs. This evaluates
    // the shortest-arc Wigner transform at every sample without a matrix ramp.
    Quaternion d = end.inverse() * start;
    if (d.w < 0)
        d = {-d.x, -d.y, -d.z, -d.w};
    const double length = std::sqrt(d.x*d.x + d.y*d.y + d.z*d.z);
    if (length < 1e-12) {
        if (end.x == 0 && end.y == 0 && end.z == 0)
            return world;
        changeFrame(end, world, scratch);
        return scratch;
    }
    // Choose the equivalent axis with nonnegative Y to avoid the antipode.
    const double sign = d.y < 0 ? -1 : 1;
    const double w = 1 + std::abs(d.y) / length;
    const double scale = 1 / std::sqrt(2 * w);
    const double factor = sign * scale / length;
    const Quaternion axis{d.z * factor, 0, -d.x * factor, w * scale};
    changeFrame(start * axis, world, scratch);
    spin(scratch, sign * 2 * std::atan2(length, d.w));
    if (axis.x == 0 && axis.z == 0)
        return scratch;
    changeFrame(axis.inverse(), scratch, world);
    return world;
}

using Gains = float[Channels][PA_MAX_SOURCES];

template<bool Moving>
void encode(int count, const float* __restrict planar, const Gains& previous,
            const Gains& target, Bus& __restrict world) {
    // Reuse each input vector for two accumulators. Moving sources need
    // both ramp endpoints, fixed sources can mix two channels together.
    constexpr int stride = Moving ? 1 : 2;
    for (int ch = 0; ch < Channels; ch += stride) {
        alignas(64) float final[PA_BLOCK]{}, other[PA_BLOCK]{};
        for (int source = 0; source < count; ++source) {
            const float* mono = planar + source * PA_BLOCK;
            const float second = Moving ? previous[ch][source] : target[ch + 1][source];
            for (int i = 0; i < PA_BLOCK; ++i) {
                final[i] += target[ch][source] * mono[i];
                other[i] += second * mono[i];
            }
        }
        for (int i = 0; i < PA_BLOCK; ++i) {
            if constexpr (Moving) {
                const float t = float(i + 1) / float(PA_BLOCK);
                world.samples[ch][i] = other[i] + (final[i] - other[i]) * t;
            } else {
                world.samples[ch][i] = final[i];
                world.samples[ch + 1][i] = other[i];
            }
        }
    }
}

} // namespace

void harmonics(PaVec unit, float out[Channels]) {
    basis(-unit.z, -unit.x, unit.y, out);
}

void wigner(PaQuat head_to_world, float matrix[Channels][Channels]) {
    rotation(normalized(head_to_world), matrix);
}

struct State {
    detail::BinauralDecoder decoder;
    Bus world, scratch;
    Gains previous;
    Quaternion pose;
    int count;
    bool started;
};

State* create(const Tables& tables, int count, bool use_ls) {
    if (count < 1 || count > PA_MAX_SOURCES)
        return nullptr;
    State* state = new (std::nothrow) State;
    if (state) {
        state->count = count;
        state->decoder.prepare(use_ls ? tables.ls : tables.mag);
        reset(state);
    }
    return state;
}

void destroy(State* state) {
    delete state;
}

void reset(State* state) {
    state->decoder.clear();
    state->started = false;
}

void render(State* state, PaQuat head_to_world, const Ray* rays,
            const float* planar, float* stereo) {
    alignas(64) Gains target{};
    for (int s = 0; s < state->count; ++s) {
        float values[Channels];
        harmonics(rays[s].world, values);
        for (int ch = 0; ch < Channels; ++ch)
            target[ch][s] = values[ch] * rays[s].gain;
    }
    constexpr auto bytes = sizeof target;
    if (state->started && std::memcmp(state->previous, target, bytes) != 0)
        encode<true>(state->count, planar, state->previous, target, state->world);
    else
        encode<false>(state->count, planar, state->previous, target, state->world);

    const Quaternion end = normalized(head_to_world);
    const Quaternion start = state->started ? state->pose : end;
    const Bus& head = toHead(start, end, state->world, state->scratch);
    state->decoder.process(head, stereo);
    std::memcpy(state->previous, target, bytes);
    state->pose = end;
    state->started = true;
}

} // namespace pico::b
