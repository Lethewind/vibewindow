#pragma once
#include "pico.h"

namespace pico {
// Offline blob layout little-endian IEEE float. az=5*i degrees, el=-90+5*j.
// Unit ray (sin az cos el, sin el, -cos az cos el), ear 0 left, 1 right.
// HOA ACN/SN3D no Condon-Shortley, Ambisonic xyz = (-ray.z,-ray.x,ray.y).
inline constexpr int Az=72, El=37, Taps=256, Decoder=128, Center=48;
struct Tables {
    float hrir[El][Az][2][Taps];  // minimum phase, no propagation delay
    float mag[2][16][Decoder];    // common delay Center, +/- half Woodworth ITD
    float ls[2][16][Decoder];
};
const Tables& tables(); // leader embeds builder output

struct Ray {
    PaVec world;   // unit vector, listener translation already applied
    PaVec head;    // inverse orientation applied
    float gain;    // includes inverse distance
};

// Worker implementations allocate once in create and free only in destroy.
// render writes (overwrites) interleaved dry stereo. Leader mixes shared FDN after.
namespace a {
struct State;
State* create(const Tables&, int count);
void destroy(State*);
void reset(State*);
void render(State*, const Ray*, const float* planar, float* stereo);
inline constexpr int Latency=3; // near ear, far ear adds signed Woodworth magnitude
// Test the actual same partitioned kernel with arbitrary filters, zero ITD.
// n is multiple of 128, h has Taps coefficients. Single input, single output.
PA_API void convolve(const float* h, const float* input, float* output, int n);
}
namespace b {
struct State;
State* create(const Tables&, int count, bool use_ls);
void destroy(State*);
void reset(State*);
void render(State*, PaQuat head_to_world, const Ray*, const float* planar, float* stereo);
PA_API void harmonics(PaVec unit, float out[16]);
PA_API void wigner(PaQuat head_to_world, float matrix[16][16]); // matrix * world_SH = head_SH
}
namespace tracking {
struct Queue;
Queue* create();
void destroy(Queue*);
void reset(Queue*);
bool push(Queue*, PaPose);
PaPose sample(Queue*, int64_t time_ns); // default identity at origin
}
} // namespace pico
