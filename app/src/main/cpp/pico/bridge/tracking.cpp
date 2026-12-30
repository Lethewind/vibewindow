#include "kernel.hpp"
#include <algorithm>
#include <atomic>
#include <cmath>
#include <new>

namespace pico::tracking {
namespace {
constexpr uint32_t Capacity = 64;
static_assert(std::atomic<uint32_t>::is_always_lock_free);
constexpr double MaxSpeed = 10.0; // metres/s
constexpr double MaxHalfAngleRate = 3.0 * 3.141592653589793; // 1080 degrees/s

double dot(PaQuat a, PaQuat b) {
    return double(a.x)*b.x + double(a.y)*b.y + double(a.z)*b.z + double(a.w)*b.w;
}

PaQuat scaled(PaQuat q, double scale) {
    return {float(q.x*scale), float(q.y*scale), float(q.z*scale), float(q.w*scale)};
}

double elapsed(int64_t later, int64_t earlier) {
    // Subtract before converting to double, including clocks spanning signed zero.
    return double(uint64_t(later) - uint64_t(earlier)) * 1e-9;
}

double predictionSeconds(double age) {
    if (age <= 0.022) return age;
    // Integrate exponentially decaying velocity. At 50 ms freeze the displacement.
    return 0.022 - 0.004 * std::expm1(-(std::min(age, 0.050) - 0.022) / 0.004);
}

// Neighbouring quaternions are hemisphere-aligned on push. For prediction start
// at the latest pose and travel a negative fraction towards the preceding pose.
PaPose blend(PaPose a, PaPose b, int64_t time, double fraction, double prediction = 0) {
    double dx = double(b.position.x) - a.position.x;
    double dy = double(b.position.y) - a.position.y;
    double dz = double(b.position.z) - a.position.z;
    double move = fraction;
    if (prediction > 0) {
        const double distance = std::sqrt(dx*dx + dy*dy + dz*dz);
        if (-move * distance > MaxSpeed * prediction)
            move = -MaxSpeed * prediction / distance;
    }
    PaPose result{time, {float(a.position.x + move*dx), float(a.position.y + move*dy),
                         float(a.position.z + move*dz)}, a.orientation};

    // Resolve the great circle into a and its unit tangent. atan2 preserves
    // the small-angle velocity even when a float dot product rounds to one.
    const PaQuat p = a.orientation, q = b.orientation;
    const double length2 = dot(p, p);
    const double proj = dot(p, q) / length2;
    const double x = q.x - proj*p.x, y = q.y - proj*p.y;
    const double z = q.z - proj*p.z, w = q.w - proj*p.w;
    const double tangent = std::sqrt(x*x + y*y + z*z + w*w);
    if (tangent < 1e-14) return result;
    const double length = std::sqrt(length2);
    double angle = fraction * std::atan2(tangent, proj * length);
    if (prediction > 0) angle = std::max(angle, -MaxHalfAngleRate * prediction);
    const double c = std::cos(angle) / length, s = std::sin(angle) / tangent;
    result.orientation = {float(c*p.x + s*x), float(c*p.y + s*y),
                          float(c*p.z + s*z), float(c*p.w + s*w)};
    return result;
}
} // namespace

struct Queue {
    alignas(64) std::atomic<uint32_t> write{0};
    PaPose lastPush{};
    bool havePush{};
    alignas(64) std::atomic<uint32_t> read{0};
    PaPose previous{}, latest{};
    unsigned history{};
    alignas(64) PaPose slots[Capacity];
};

Queue* create() { return new(std::nothrow) Queue; }
void destroy(Queue* q) { delete q; }

void reset(Queue* q) {
    q->write.store(0, std::memory_order_relaxed);
    q->read.store(0, std::memory_order_relaxed);
    q->havePush = false;
    q->history = 0;
}

bool push(Queue* q, PaPose pose) {
    const uint32_t w = q->write.load(std::memory_order_relaxed);
    if (w - q->read.load(std::memory_order_acquire) == Capacity) return false;
    if (q->havePush && pose.time_ns <= q->lastPush.time_ns) return false;
    const PaVec p = pose.position;
    const double length2 = dot(pose.orientation, pose.orientation);
    if (!std::isfinite(p.x) || !std::isfinite(p.y) || !std::isfinite(p.z) ||
        !std::isfinite(length2) || length2 <= 1e-12) return false;
    double scale = 1.0 / std::sqrt(length2);
    if (q->havePush && dot(q->lastPush.orientation, pose.orientation) < 0) scale = -scale;
    pose.orientation = scaled(pose.orientation, scale);
    q->lastPush = pose;
    q->havePush = true;
    q->slots[w % Capacity] = pose;
    q->write.store(w + 1, std::memory_order_release);
    return true;
}

PaPose sample(Queue* q, int64_t time) {
    uint32_t r = q->read.load(std::memory_order_relaxed);
    const uint32_t end = q->write.load(std::memory_order_acquire);
    // One publication snapshot bounds work to 64 slots even under a busy producer.
    // Keep the first future pose in the ring for the next interpolation.
    while (r != end && q->slots[r % Capacity].time_ns <= time) {
        q->previous = q->latest;
        q->latest = q->slots[r % Capacity];
        q->history = std::min(2u, q->history + 1);
        ++r;
    }
    q->read.store(r, std::memory_order_release);
    if (q->history == 0) {
        if (r == end) return {time, {}, {0, 0, 0, 1}};
        const auto& first = q->slots[r % Capacity];
        return {time, first.position, first.orientation};
    }
    const PaPose& a = q->latest;
    if (time <= a.time_ns) return {time, a.position, a.orientation};
    const double age = elapsed(time, a.time_ns);
    if (r != end) {
        const PaPose& next = q->slots[r % Capacity];
        return blend(a, next, time, age / elapsed(next.time_ns, a.time_ns));
    }
    if (q->history == 1) return {time, a.position, a.orientation};
    const double prediction = predictionSeconds(age);
    return blend(a, q->previous, time,
                 -prediction / elapsed(a.time_ns, q->previous.time_ns), prediction);
}
} // namespace pico::tracking
