#pragma once
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define PA_API __attribute__((visibility("default")))
enum { PA_RATE=48000, PA_BLOCK=128, PA_MAX_SOURCES=32 };
enum { PA_ROUTE_A=0, PA_ROUTE_B=1, PA_ROUTE_LS=2 };

// Right-handed metres, +X right, +Y up, -Z forward. Orientation maps head to world.
// Quaternion Hamilton xyzw. Monotonic nanoseconds, same clock as audio playback.
typedef struct { float x, y, z; } PaVec;
typedef struct { float x, y, z, w; } PaQuat;
typedef struct { int64_t time_ns; PaVec position; PaQuat orientation; } PaPose;
typedef struct { PaVec position; float gain; } PaSource;
typedef struct PaEngine PaEngine;

// Creation, destruction and reset occur off the callback with producer quiescent.
// The renderer owns all other operations except pa_push_pose (one producer).
PA_API PaEngine* pa_create(int route, int count, float wet);
PA_API void pa_destroy(PaEngine*);
PA_API void pa_reset(PaEngine*);
// Any thread. Takes effect on the next block with a per-sample ramp. 0 on bad value.
PA_API int pa_set_wet(PaEngine*, float wet);
// Any thread. Off by default: the accepted kernel output stays linear. When on,
// stereo frames peaking above 0.9 get one shared gain so both ears stay below 1.
PA_API void pa_set_limiter(PaEngine*, int enabled);
PA_API int pa_latency_frames(const PaEngine*);
PA_API int pa_push_pose(PaEngine*, PaPose);  // 0 if invalid, full, or out of order
PA_API PaPose pa_sample_pose(PaEngine*, int64_t time_ns);  // consumes available poses

// Contiguous planar mono inputs [count][128], stable slot identities. Stereo LRLR out.
// Nonaliasing buffers. Target at block end. Returns 1 on success, 0 on bad arguments.
PA_API int pa_render(PaEngine*, int64_t time_ns, const PaSource*, const float*, float*);
PA_API int pa_render_pose(PaEngine*, PaPose, const PaSource*, const float*, float*);

#ifdef __cplusplus
}
#endif
