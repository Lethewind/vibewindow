#include "kernel.hpp"
#include "fdn.hpp"
#include <atomic>
#include <new>

namespace pico {
extern "C" const Tables pico_tables;
const Tables& tables() { return pico_tables; }
} // namespace pico

struct PaEngine {
    pico::tracking::Queue* queue{};
    pico::a::State* objects{};
    pico::b::State* field{};
    int count{};
    std::atomic<float> target{0};
    float wet{};               // audio thread only
    std::atomic<bool> limiting{false};
    PaVec placed[PA_MAX_SOURCES]{};  // smoothed source positions, world space
    float level[PA_MAX_SOURCES]{};   // smoothed source gains
    bool primed{};
    float clean[PA_MAX_SOURCES * PA_BLOCK];
    pico::Room room;
};

extern "C" PaEngine* pa_create(int route, int count, float wet) {
    if (route < PA_ROUTE_A || route > PA_ROUTE_LS || count < 1 ||
        count > PA_MAX_SOURCES || !(wet >= 0 && wet <= 1)) return nullptr;
    auto* e = new(std::nothrow) PaEngine;
    if (!e) return nullptr;
    e->count = count;
    e->wet = wet;
    e->target.store(wet, std::memory_order_relaxed);
    e->queue = pico::tracking::create();
    if (route == PA_ROUTE_A) e->objects = pico::a::create(pico::tables(), count);
    else e->field = pico::b::create(pico::tables(), count, route == PA_ROUTE_LS);
    if (!e->queue || (!e->objects && !e->field)) {
        pa_destroy(e);
        return nullptr;
    }
    return e;
}

extern "C" void pa_destroy(PaEngine* e) {
    if (!e) return;
    if (e->queue) pico::tracking::destroy(e->queue);
    if (e->objects) pico::a::destroy(e->objects);
    if (e->field) pico::b::destroy(e->field);
    delete e;
}

extern "C" void pa_reset(PaEngine* e) {
    if (!e) return;
    pico::tracking::reset(e->queue);
    if (e->objects) pico::a::reset(e->objects);
    else pico::b::reset(e->field);
    e->room.reset();
    e->primed = false;
    e->wet = e->target.load(std::memory_order_relaxed);
}

extern "C" int pa_set_wet(PaEngine* e, float wet) {
    if (!e || !(wet >= 0 && wet <= 1)) return 0;
    e->target.store(wet, std::memory_order_relaxed);
    return 1;
}

extern "C" void pa_set_limiter(PaEngine* e, int enabled) {
    if (e) e->limiting.store(enabled != 0, std::memory_order_relaxed);
}

extern "C" int pa_latency_frames(const PaEngine* e) {
    if (!e) return -1;
    return e->objects ? pico::a::Latency : pico::Center;
}

extern "C" int pa_push_pose(PaEngine* e, PaPose pose) {
    return e && pico::tracking::push(e->queue, pose);
}

extern "C" PaPose pa_sample_pose(PaEngine* e, int64_t time_ns) {
    if (!e) return {time_ns, {}, {0,0,0,1}};
    return pico::tracking::sample(e->queue, time_ns);
}

namespace {
float norm2(PaVec v) { return v.x*v.x + v.y*v.y + v.z*v.z; }

PaVec world_to_head(PaQuat q, PaVec v) {
    // Rotate by conjugate(q), expand the two cross products.
    float tx = 2 * (q.z*v.y - q.y*v.z);
    float ty = 2 * (q.x*v.z - q.z*v.x);
    float tz = 2 * (q.y*v.x - q.x*v.y);
    return {v.x + q.w*tx + q.z*ty - q.y*tz,
            v.y + q.w*ty + q.x*tz - q.z*tx,
            v.z + q.w*tz + q.y*tx - q.x*ty};
}
// About 30 ms at 128 frames / 48 kHz.
constexpr float Slew = 0.0850f;

// Moves a source around the world origin rather than through it, so a jump
// across the listener turns instead of collapsing. A source at rest is untouched.
PaVec glide(PaVec from, PaVec to) {
    if (from.x == to.x && from.y == to.y && from.z == to.z) return to;
    const float a = std::sqrt(norm2(from)), b = std::sqrt(norm2(to));
    if (!(a > 1e-6f) || !(b > 1e-6f))
        return {from.x + Slew*(to.x-from.x), from.y + Slew*(to.y-from.y), from.z + Slew*(to.z-from.z)};
    const PaVec u{from.x/a, from.y/a, from.z/a};
    PaVec w{to.x/b, to.y/b, to.z/b};
    if (u.x*w.x + u.y*w.y + u.z*w.z < -0.999f)  // no unique arc: go sideways
        w = std::abs(u.y) < 0.9f ? PaVec{-u.z, 0, u.x} : PaVec{1, 0, 0};
    PaVec v{u.x + Slew*(w.x-u.x), u.y + Slew*(w.y-u.y), u.z + Slew*(w.z-u.z)};
    const float n = std::sqrt(norm2(v));
    const float radius = a + Slew * (b - a);
    const float scale = n > 1e-6f ? radius / n : 0.0f;
    PaVec next{v.x*scale, v.y*scale, v.z*scale};
    const PaVec left{to.x-next.x, to.y-next.y, to.z-next.z};
    return norm2(left) < 1e-8f ? to : next;
}

// Bit-exact up to the knee. Above it both ears share one gain, which keeps the
// interaural level difference, and the louder ear stays below full scale.
void limit(float* stereo) {
    for (int f = 0; f < PA_BLOCK; ++f) {
        float &l = stereo[2*f], &r = stereo[2*f + 1];
        if (!std::isfinite(l)) l = 0;
        if (!std::isfinite(r)) r = 0;
        const float peak = std::max(std::abs(l), std::abs(r));
        if (peak <= 0.9f) continue;
        const float d = peak - 0.9f;
        const float gain = std::min(0.9f + 0.1f * (d / (d + 0.1f)), 0.999999f) / peak;
        l *= gain;
        r *= gain;
    }
}
} // namespace

extern "C" int pa_render_pose(PaEngine* e, PaPose pose, const PaSource* sources,
                              const float* input, float* output) {
    if (!e || !sources || !input || !output) return 0;
    auto q = pose.orientation;
    float square = q.x*q.x + q.y*q.y + q.z*q.z + q.w*q.w;
    if (!(square > 1e-12f) || !std::isfinite(square)) return 0;
    float s = 1.0f / std::sqrt(square);
    q = {q.x*s, q.y*s, q.z*s, q.w*s};
    pico::Ray rays[PA_MAX_SOURCES];
    for (int i = 0; i < e->count; ++i) {
        const PaVec target = sources[i].position;
        if (!std::isfinite(norm2(target)) || !std::isfinite(sources[i].gain)) return 0;
        // Only the source's own motion is smoothed. The listener pose applies at once.
        e->placed[i] = e->primed ? glide(e->placed[i], target) : target;
        e->level[i] = e->primed && e->level[i] != sources[i].gain
            ? e->level[i] + Slew * (sources[i].gain - e->level[i]) : sources[i].gain;
        const PaVec p = e->placed[i];
        PaVec d{p.x-pose.position.x, p.y-pose.position.y, p.z-pose.position.z};
        // Clamp distance loss at one metre. At coincidence use a frontal ray.
        float distance = std::sqrt(norm2(d));
        float inv = distance > 1e-6f ? 1.0f / distance : 0.0f;
        PaVec unit = inv ? PaVec{d.x*inv, d.y*inv, d.z*inv} : PaVec{0,0,-1};
        rays[i].world = unit;
        if (e->objects) rays[i].head = world_to_head(q, unit);
        rays[i].gain = e->level[i] / std::max(1.0f, distance);
    }
    e->primed = true;
    const int samples = e->count * PA_BLOCK;
    int bad = 0;
    for (int i = 0; i < samples; ++i) bad |= !std::isfinite(input[i]);
    if (bad) {
        for (int i = 0; i < samples; ++i) e->clean[i] = std::isfinite(input[i]) ? input[i] : 0.0f;
        input = e->clean;
    }
    if (e->objects) pico::a::render(e->objects, rays, input, output);
    else pico::b::render(e->field, q, rays, input, output);
    const float target = e->target.load(std::memory_order_relaxed);
    if (e->wet > 0 || target > 0) {
        if (e->wet == 0) e->room.reopen();  // drop a stale tail, then fade the send in
        e->room.add(output, e->wet, target);
        e->wet = target;
    }
    if (e->limiting.load(std::memory_order_relaxed)) limit(output);
    return 1;
}

extern "C" int pa_render(PaEngine* e, int64_t time_ns, const PaSource* sources,
                         const float* input, float* output) {
    if (!e || !sources || !input || !output) return 0;
    return pa_render_pose(e, pa_sample_pose(e, time_ns), sources, input, output);
}
