package dev.lethewind.vibewindow.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * One producer calls pushPose, one renderer calls render and samplePose. Create,
 * clear and close off the audio callback with both threads quiescent.
 * All buffers are direct, native order, addressed at their current position.
 * The bridge preserves positions and limits and retains no buffer references.
 * Coordinates are right-handed metres, +X right, +Y up, -Z forward.
 */
public final class PicoBridge implements AutoCloseable {
    public static final int ROUTE_A = 0;
    public static final int ROUTE_B = 1;
    public static final int ROUTE_LS = 2;
    public static final int RATE = 48000;
    public static final int BLOCK = 128;
    public static final int POSE_BYTES = Long.BYTES + 7 * Float.BYTES;
    public static final int SOURCE_BYTES = 4 * Float.BYTES;
    public static final int MONO_BYTES = BLOCK * Float.BYTES;
    public static final int STEREO_BYTES = MONO_BYTES * 2;

    static {
        System.loadLibrary("pico");
    }

    private final int count;
    private long handle;

    public PicoBridge(int route, int sourceCount, float wet) {
        if (route < ROUTE_A || route > ROUTE_LS || sourceCount < 1 || sourceCount > 32
                || !(wet >= 0f && wet <= 1f)) {
            throw new IllegalArgumentException("Invalid route, source count or wet level");
        }
        count = sourceCount;
        handle = nativeCreate(route, count, wet);
        if (handle == 0) throw new OutOfMemoryError("pa_create failed");
    }

    /** int64 monotonic ns, then float32 position xyz and head-to-world quaternion xyzw. */
    public boolean pushPose(ByteBuffer pose) {
        return nativePushPose(engine(), pose, offset(pose, POSE_BYTES, false));
    }

    /** Consumes tracking data through timeNs and writes the same layout as pushPose. */
    public boolean samplePose(long timeNs, ByteBuffer result) {
        return nativeSamplePose(engine(), timeNs, result, offset(result, POSE_BYTES, true));
    }

    /**
     * Block end uses the pose clock. Supply one float32 (x,y,z,gain) per source,
     * planar float32 [source][128] and a separate interleaved float32 LR output.
     * PCM addresses must be float-aligned. Invalid or overlapping data returns false.
     */
    public boolean render(long blockEndNs, ByteBuffer sources, ByteBuffer planar, ByteBuffer stereo) {
        return nativeRender(engine(), blockEndNs, sources, offset(sources, count * SOURCE_BYTES, false),
                planar, offset(planar, count * MONO_BYTES, false),
                stereo, offset(stereo, STEREO_BYTES, true));
    }

    public int latencyFrames() {
        return nativeLatencyFrames(engine());
    }

    /** Any thread while the bridge is open; ramps in over the next block. */
    public boolean setWet(float wet) {
        return nativeSetWet(engine(), wet);
    }

    /** Off by default. Keeps both ears below full scale with one shared gain. */
    public void setLimiter(boolean enabled) {
        nativeSetLimiter(engine(), enabled);
    }

    public void clear() {
        nativeClear(engine());
    }

    @Override
    public void close() {
        if (handle != 0) {
            nativeDestroy(handle);
            handle = 0;
        }
    }

    private long engine() {
        if (handle == 0) throw new IllegalStateException("Closed PicoBridge");
        return handle;
    }

    private static int offset(ByteBuffer buffer, int bytes, boolean output) {
        if (!buffer.isDirect() || buffer.order() != ByteOrder.nativeOrder()
                || buffer.remaining() < bytes || (output && buffer.isReadOnly())) {
            throw new IllegalArgumentException("Expected a direct native-order buffer with sufficient space");
        }
        return buffer.position();
    }

    private static native long nativeCreate(int route, int count, float wet);
    private static native void nativeDestroy(long handle);
    private static native void nativeClear(long handle);
    private static native void nativeSetLimiter(long handle, boolean enabled);
    private static native boolean nativeSetWet(long handle, float wet);
    private static native int nativeLatencyFrames(long handle);
    private static native boolean nativePushPose(long handle, ByteBuffer pose, int offset);
    private static native boolean nativeSamplePose(long handle, long timeNs, ByteBuffer result, int offset);
    private static native boolean nativeRender(long handle, long blockEndNs,
            ByteBuffer sources, int sourceOffset, ByteBuffer planar, int inputOffset,
            ByteBuffer stereo, int outputOffset);
}
