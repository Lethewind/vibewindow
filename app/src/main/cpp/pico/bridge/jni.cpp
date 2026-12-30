#include "pico.h"
#include <jni.h>
#include <cstddef>
#include <cstring>
#include <new>

namespace {
// Java transports only fields, never trailing C struct padding.
constexpr size_t PoseBytes = sizeof(int64_t) + 7 * sizeof(float);
static_assert(offsetof(PaPose, position) == 8 && offsetof(PaPose, orientation) == 20);
static_assert(sizeof(PaSource) == 4 * sizeof(float));

struct Instance {
    PaEngine* engine;
    int count;
};

Instance* instance(jlong handle) {
    return reinterpret_cast<Instance*>(handle);
}

unsigned char* bytes(JNIEnv* env, jobject buffer, jint offset, size_t length) {
    if (!buffer || offset < 0 ||
        env->GetDirectBufferCapacity(buffer) < offset + static_cast<jlong>(length))
        return nullptr;
    auto* base = static_cast<unsigned char*>(env->GetDirectBufferAddress(buffer));
    return base ? base + offset : nullptr;
}

bool overlap(const void* a, size_t aSize, const void* b, size_t bSize) {
    const auto x = reinterpret_cast<uintptr_t>(a), y = reinterpret_cast<uintptr_t>(b);
    return x < y + bSize && y < x + aSize;
}
} // namespace

extern "C" {
JNIEXPORT jlong JNICALL Java_dev_lethewind_vibewindow_audio_PicoBridge_nativeCreate(
        JNIEnv*, jclass, jint route, jint count, jfloat wet) {
    PaEngine* engine = pa_create(route, count, wet);
    if (!engine) return 0;
    auto* owner = new(std::nothrow) Instance{engine, count};
    if (!owner) pa_destroy(engine);
    return reinterpret_cast<jlong>(owner);
}

JNIEXPORT void JNICALL Java_dev_lethewind_vibewindow_audio_PicoBridge_nativeDestroy(
        JNIEnv*, jclass, jlong handle) {
    auto* owner = instance(handle);
    pa_destroy(owner->engine);
    delete owner;
}

JNIEXPORT void JNICALL Java_dev_lethewind_vibewindow_audio_PicoBridge_nativeClear(
        JNIEnv*, jclass, jlong handle) {
    pa_reset(instance(handle)->engine);
}

JNIEXPORT jboolean JNICALL Java_dev_lethewind_vibewindow_audio_PicoBridge_nativeSetWet(
        JNIEnv*, jclass, jlong handle, jfloat wet) {
    return pa_set_wet(instance(handle)->engine, wet);
}

JNIEXPORT void JNICALL Java_dev_lethewind_vibewindow_audio_PicoBridge_nativeSetLimiter(
        JNIEnv*, jclass, jlong handle, jboolean enabled) {
    pa_set_limiter(instance(handle)->engine, enabled);
}

JNIEXPORT jint JNICALL Java_dev_lethewind_vibewindow_audio_PicoBridge_nativeLatencyFrames(
        JNIEnv*, jclass, jlong handle) {
    return pa_latency_frames(instance(handle)->engine);
}

JNIEXPORT jboolean JNICALL Java_dev_lethewind_vibewindow_audio_PicoBridge_nativePushPose(
        JNIEnv* env, jclass, jlong handle, jobject buffer, jint offset) {
    auto* data = bytes(env, buffer, offset, PoseBytes);
    if (!data) return JNI_FALSE;
    PaPose pose{};
    std::memcpy(&pose, data, PoseBytes);
    return pa_push_pose(instance(handle)->engine, pose);
}

JNIEXPORT jboolean JNICALL Java_dev_lethewind_vibewindow_audio_PicoBridge_nativeSamplePose(
        JNIEnv* env, jclass, jlong handle, jlong time, jobject buffer, jint offset) {
    auto* data = bytes(env, buffer, offset, PoseBytes);
    if (!data) return JNI_FALSE;
    const PaPose pose = pa_sample_pose(instance(handle)->engine, time);
    std::memcpy(data, &pose, PoseBytes);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_dev_lethewind_vibewindow_audio_PicoBridge_nativeRender(
        JNIEnv* env, jclass, jlong handle, jlong time, jobject sources, jint sourceOffset,
        jobject planar, jint inputOffset, jobject stereo, jint outputOffset) {
    const auto* owner = instance(handle);
    const size_t sourceSize = owner->count * sizeof(PaSource);
    const size_t inputSize = owner->count * PA_BLOCK * sizeof(float);
    constexpr size_t outputSize = 2 * PA_BLOCK * sizeof(float);
    auto* positions = bytes(env, sources, sourceOffset, sourceSize);
    auto* input = bytes(env, planar, inputOffset, inputSize);
    auto* output = bytes(env, stereo, outputOffset, outputSize);
    if (!positions || !input || !output ||
        reinterpret_cast<uintptr_t>(input) % alignof(float) ||
        reinterpret_cast<uintptr_t>(output) % alignof(float) ||
        overlap(input, inputSize, output, outputSize) ||
        overlap(positions, sourceSize, output, outputSize) ||
        overlap(positions, sourceSize, input, inputSize))
        return JNI_FALSE;
    PaSource local[PA_MAX_SOURCES];
    std::memcpy(local, positions, sourceSize);
    return pa_render(owner->engine, time, local, reinterpret_cast<const float*>(input),
                     reinterpret_cast<float*>(output));
}
} // extern "C"
