package dev.lethewind.vibewindow.audio;

import static dev.lethewind.vibewindow.audio.SoundscapeMixerKt.BLOCK_FRAMES;
import static dev.lethewind.vibewindow.audio.SoundscapeMixerKt.RAMP_FRAMES;
import static dev.lethewind.vibewindow.audio.SoundscapeMixerKt.SAMPLE_RATE;
import static dev.lethewind.vibewindow.audio.SoundscapeMixerKt.limiterGain;
import static dev.lethewind.vibewindow.audio.SoundscapeMixerKt.sceneMix;
import static dev.lethewind.vibewindow.audio.SoundscapeMixerKt.soundField;
import static java.lang.Math.abs;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import dev.lethewind.vibewindow.Scene;
import dev.lethewind.vibewindow.Track;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.Test;

public class SoundscapeDspTest {
    private static final int RAMP = RAMP_FRAMES / BLOCK_FRAMES;

    @Test
    public void sceneDefaultsCoverAllTracksAndRender() {
        // Rain, thunder, fire, rail, wind, Lo-Fi in WindowModel order.
        var expected = Map.of(
                Scene.TOKYO, List.of(0.78f, 0.24f, 0f, 0.10f, 0.22f, 0.34f),
                Scene.ALPS, List.of(0f, 0f, 0f, 0.74f, 0.44f, 0.18f),
                Scene.CABIN, List.of(0.24f, 0.08f, 0.82f, 0f, 0.18f, 0.16f),
                Scene.AURORA, List.of(0f, 0f, 0f, 0f, 0.56f, 0.49f),
                Scene.VIDEO, List.of(0f, 0f, 0f, 0f, 0.12f, 0f),
                Scene.PHOTO, List.of(0.28f, 0f, 0f, 0f, 0.32f, 0.16f));
        for (Scene scene : Scene.values()) {
            var levels = sceneMix(scene);
            assertEquals(EnumSet.allOf(Track.class), levels.keySet());
            assertEquals(expected.get(scene), Arrays.stream(Track.values()).map(levels::get).toList());
            float[] pcm = render(new Mix(levels, 1f), 20);
            assertTrue(rms(pcm, 0) > 0.001 && rms(pcm, 1) > 0.001);
        }
    }

    @Test
    public void externalPadUsesTheSameFocusWithoutDoublingSynthesizedAudio() {
        var solo = new Mix(Map.of(Track.LOFI, 1f), 1f, true);
        assertTrue(solo.getAudible());
        assertEquals(0, rms(render(solo, 10), 0), 0);
        var rain = new Mix(Map.of(Track.RAIN, 0.5f), 1f);
        var radio = new Mix(Map.of(Track.RAIN, 0.5f, Track.LOFI, 1f), 1f, true);
        assertArrayEquals(render(rain, 10), render(radio, 10), 0f);
    }

    @Test
    public void duckingRampsBothChannelsAndRestoresTheLiveMixWithoutRestarting() {
        var mix = new Mix(sceneMix(Scene.CABIN), 0.32f);
        var reference = new SoundscapeMixer();
        var playback = new SoundscapeMixer();
        float[] expected = new float[BLOCK_FRAMES * 2];
        float[] actual = new float[expected.length];
        for (float gain : new float[] {1f, 0.2f, 1f}) {
            for (int block = 0; block <= RAMP; block++) {
                reference.render(expected, mix);
                playback.render(actual, mix, gain);
                if (block == 0 && gain < 1f) {
                    double ratio = rms(actual, 0) / rms(expected, 0);
                    assertTrue(ratio > gain && ratio < 1);
                }
            }
            for (int ear = 0; ear < 2; ear++) {
                assertEquals(gain, rms(actual, ear) / rms(expected, ear), 0.00001);
            }
        }
    }

    @Test
    public void solosAreAudibleAndAddIndependentlyBelowTheLimiter() {
        float[] sum = new float[2 * SAMPLE_RATE];
        for (Track track : Track.values()) {
            float[] solo = render(new Mix(Map.of(track, 1f), 1f), 100);
            double left = rms(solo, 0);
            double right = rms(solo, 1);
            int lag = lag(solo);
            System.out.printf("%s RMS L/R %.5f %.5f, lag %d frames%n", track, left, right, lag);
            assertTrue(left > 0.01 && right > 0.01);
            for (float value : solo) assertTrue(abs(value) <= 0.96f);
            if (track == Track.THUNDER) {
                assertTrue(right > 1.2 * left && lag >= 19 && lag <= 26);
            } else if (track == Track.FIRE) {
                assertTrue(left > 1.2 * right && lag >= -26 && lag <= -19);
            } else if (track == Track.WIND) {
                assertTrue(abs(correlation(solo, 0) / (left * right)) < 0.7);
            }

            float[] quiet = render(new Mix(Map.of(track, 0.15f), 1f), 100);
            for (int i = 0; i < sum.length; i++) sum[i] += quiet[i];
        }
        assertArrayEquals(sum, render(allTracks(0.15f), 100), 0.000001f);
    }

    @Test
    public void identicalImpulsesExposeHeightRearShadowAndEarlyReflections() {
        var field = soundField();
        float[] above = impulse(position(field, Track.RAIN));
        float[] below = impulse(position(field, Track.RAIL));
        assertTrue(response(above, 4400) > 1.5 * response(below, 4400));
        assertTrue(response(below, 9500) > 1.5 * response(above, 9500));

        // Match azimuth projection and elevation so only front/back changes.
        float[] rear = impulse(position(field, Track.THUNDER));
        float[] front = impulse(new Binaural(45, 10, 0));
        System.out.printf("Above/below 4.4 kHz %.3f, 9.5 kHz %.3f, rear/front 9 kHz %.3f%n",
                response(above, 4400) / response(below, 4400),
                response(above, 9500) / response(below, 9500),
                response(rear, 9000) / response(front, 9000));
        assertEquals(lag(front), lag(rear));
        assertTrue(response(rear, 9000) < 0.7 * response(front, 9000));
        assertTrue(response(rear, 300) > 0.9 * response(front, 300));

        for (int ear = 0; ear < 2; ear++) {
            assertTrue(peak(above, ear, 240, 420) > 0.08f);
            assertTrue(peak(above, ear, 600, 760) > 0.05f);
        }
        assertTrue(peak(above, 0, 280, 300) > peak(above, 1, 280, 300));
        var sides = Arrays.stream(field).filter(v -> v.getTrack() == Track.WIND)
                .map(v -> lag(impulse(v.getPosition()))).collect(Collectors.toSet());
        assertEquals(Set.of(-31, 31), sides);
    }

    @Test
    public void padMovesAcrossBothEarsWhileSustainingTheChord() {
        float[] pad = render(new Mix(Map.of(Track.LOFI, 1f), 1f), 2450);
        for (int i = 2; i < pad.length; i += 2) {
            assertTrue(abs(pad[i] - pad[i - 2]) < 0.04f);
        }
        // Integrate a second around each side, spanning many cycles of each pitch.
        float[] right = Arrays.copyOfRange(pad, 15 * SAMPLE_RATE, 17 * SAMPLE_RATE);
        float[] left = Arrays.copyOfRange(pad, 47 * SAMPLE_RATE, 49 * SAMPLE_RATE);
        System.out.printf("Pad near/far at 8 s %.3f, 24 s %.3f%n",
                rms(right, 1) / rms(right, 0), rms(left, 0) / rms(left, 1));
        assertTrue(rms(right, 1) > 1.25 * rms(right, 0));
        assertTrue(rms(left, 0) > 1.25 * rms(left, 1));
    }

    @Test
    public void fadingOneTrackLeavesTheOtherPlayingAndMasterReachesExactSilence() {
        var reference = new SoundscapeMixer();
        var mixer = new SoundscapeMixer();
        var fire = new Mix(Map.of(Track.FIRE, 1f), 1f);
        var both = new Mix(Map.of(Track.FIRE, 1f, Track.RAIN, 1f), 1f);
        var muted = new Mix(Map.of(Track.FIRE, 1f), 0f);
        float[] block = new float[BLOCK_FRAMES * 2];
        float[] expected = new float[block.length];
        for (int n = 0; n <= 2 * RAMP; n++) {
            reference.render(expected, fire);
            mixer.render(block, n < RAMP ? both : fire);
        }
        assertArrayEquals(expected, block, 0f);
        for (int n = 0; n <= RAMP; n++) {
            reference.render(expected, fire);
            mixer.render(block, muted);
            for (int i = 0; i < block.length; i++) {
                int frame = n * BLOCK_FRAMES + i / 2 + 1;
                float fade = Math.max(0f, 1f - frame / (float) RAMP_FRAMES);
                assertEquals(expected[i] * fade, block[i], 0.00002f);
            }
        }
        assertArrayEquals(new float[block.length], block, 0f);
    }

    @Test
    public void changingScenesDuringMuteCannotBringBackAnOldTrack() {
        var mixer = new SoundscapeMixer();
        var fire = Map.of(Track.FIRE, 1f);
        float[] block = new float[BLOCK_FRAMES * 2];
        for (int n = 0; n < RAMP; n++) mixer.render(block, new Mix(fire, 1f));
        for (int n = 0; n < RAMP; n++) mixer.render(block, new Mix(fire, 0f));

        var wind = new Mix(Map.of(Track.WIND, 1f), 1f);
        mixer.render(block, wind);
        assertArrayEquals(render(wind, 1), block, 0f);
    }

    @Test
    public void chimeDecaysToSilenceAndCannotLeakThroughMute() {
        var mixer = new SoundscapeMixer();
        float[] block = new float[BLOCK_FRAMES * 2];
        var quiet = new Mix(Map.of(), 1f);
        mixer.chime();
        double attack = 0;
        for (int i = 0; i < 40; i++) {
            mixer.render(block, quiet);
            attack = Math.max(attack, rms(block, 0));
        }
        System.out.printf("Chime attack RMS %.5f%n", attack);
        assertTrue(attack > 0.03 && attack < 0.12);
        for (int i = 40; i < 130; i++) mixer.render(block, quiet);
        assertTrue(rms(block, 0) < 0.05 * attack);
        for (int i = 130; i < 200; i++) mixer.render(block, quiet);
        assertFalse(mixer.render(block, quiet));
        assertArrayEquals(new float[block.length], block, 0f);

        var muted = new Mix(Map.of(), 0f);
        for (int i = 0; i < RAMP; i++) mixer.render(block, muted);
        mixer.chime();
        assertFalse(mixer.render(block, muted));
        assertFalse(mixer.render(block, quiet));
        assertArrayEquals(new float[block.length], block, 0f);
    }

    @Test
    public void everySwitchCrossesOverWithinTheRampAndNeverJumps() {
        assertTrue(RAMP_FRAMES >= SAMPLE_RATE * 15 / 100 && RAMP_FRAMES <= SAMPLE_RATE * 30 / 100);
        // The pad is the smoothest voice, so any step in its gain would stand out.
        var pad = new Mix(Map.of(Track.LOFI, 1f), 1f);
        var off = new Mix(Map.of(Track.LOFI, 0f), 1f);
        var muted = new Mix(Map.of(Track.LOFI, 1f), 0f);
        float steady = largestStep(renderAll(pad, pad, pad));
        for (Mix next : new Mix[] {off, muted}) {
            float[] pcm = renderAll(pad, next, pad);
            assertTrue(largestStep(pcm) <= 1.3f * steady);
            int start = 2 * RAMP * BLOCK_FRAMES * 2;
            // Still sounding half way through, and exactly silent at the end.
            assertTrue(rms(Arrays.copyOfRange(pcm, start + RAMP_FRAMES - 960, start + RAMP_FRAMES), 0) > 0.001);
            for (int i = start + 2 * RAMP_FRAMES; i < 2 * start; i++) assertEquals(0f, pcm[i], 0f);
        }
        // A scene change half way through a mute keeps the level where it was.
        var mixer = new SoundscapeMixer();
        float[] block = new float[BLOCK_FRAMES * 2];
        for (int i = 0; i < 2 * RAMP; i++) mixer.render(block, pad);
        for (int i = 0; i < RAMP / 2; i++) mixer.render(block, muted);
        float last = block[block.length - 2];
        mixer.render(block, pad);
        assertTrue(abs(block[0] - last) <= 1.3f * steady);
    }

    @Test
    public void chimesSwellSoftlyInSpaceAndTellTheTwoTurnsApart() {
        float[] rest = bell(true);
        float[] work = bell(false);
        assertFalse(Arrays.equals(rest, work));
        assertTrue(largestStep(rest) < 0.05f && largestStep(work) < 0.05f);
        // The first tube hangs on the left, and its last echo belongs to the centre.
        float[] first = Arrays.copyOfRange(rest, 2 * SAMPLE_RATE / 20, 2 * SAMPLE_RATE / 8);
        assertTrue(rms(first, 0) > 1.1 * rms(first, 1));
        for (float value : rest) assertTrue(abs(value) < 0.5f);
        // Striking again while it rings must not cut the sounding tubes.
        var mixer = new SoundscapeMixer();
        float[] pcm = new float[BLOCK_FRAMES * 2 * 60];
        float[] block = new float[BLOCK_FRAMES * 2];
        var quiet = new Mix(Map.of(), 1f);
        for (int i = 0; i < 60; i++) {
            if (i == 0 || i == 30) mixer.chime(i == 0);
            mixer.render(block, quiet);
            System.arraycopy(block, 0, pcm, i * block.length, block.length);
        }
        assertTrue(largestStep(pcm) < 0.05f);
    }

    private static float[] bell(boolean resting) {
        var mixer = new SoundscapeMixer();
        mixer.chime(resting);
        float[] block = new float[BLOCK_FRAMES * 2];
        float[] pcm = new float[block.length * 200];
        for (int i = 0; i < 200; i++) {
            mixer.render(block, new Mix(Map.of(), 1f));
            System.arraycopy(block, 0, pcm, i * block.length, block.length);
        }
        return pcm;
    }

    // Two ramps' worth of blocks for each mix in turn, through one engine.
    private static float[] renderAll(Mix... mixes) {
        var mixer = new SoundscapeMixer();
        float[] block = new float[BLOCK_FRAMES * 2];
        float[] pcm = new float[block.length * 2 * RAMP * mixes.length];
        int at = 0;
        for (Mix mix : mixes) {
            for (int i = 0; i < 2 * RAMP; i++) {
                mixer.render(block, mix);
                System.arraycopy(block, 0, pcm, at, block.length);
                at += block.length;
            }
        }
        return pcm;
    }

    private static float largestStep(float[] pcm) {
        float step = 0;
        for (int i = 2; i < pcm.length; i++) step = Math.max(step, abs(pcm[i] - pcm[i - 2]));
        return step;
    }

    @Test
    public void snapshotsSanitizeInputsAndLinkedLimiterBoundsFullMix() {
        var levels = new EnumMap<Track, Float>(Track.class);
        levels.put(Track.FIRE, 2f);
        levels.put(Track.WIND, Float.NaN);
        levels.put(Track.RAIL, -0.2f);
        var mix = new Mix(levels, 1.1f);
        levels.clear();
        assertEquals(1f, mix.getMaster(), 0f);
        for (Track track : Track.values()) {
            assertEquals(track == Track.FIRE ? 1f : 0f, mix.get(track), 0f);
        }
        assertFalse(new Mix(sceneMix(Scene.TOKYO), Float.NaN).getAudible());
        assertEquals(1f, limiterGain(0.1f, -0.7f), 0f);
        assertEquals(limiterGain(1f, -2f), limiterGain(-2f, 1f), 0f);
        assertTrue(2f * limiterGain(1f, -2f) <= 0.96f);
        float maximum = 0;
        for (float value : render(allTracks(1f), 400)) maximum = Math.max(maximum, abs(value));
        System.out.printf("Full mix peak %.5f%n", maximum);
        assertTrue(maximum > 0.72f && maximum <= 0.96f);
    }

    private static Mix allTracks(float level) {
        var levels = new EnumMap<Track, Float>(Track.class);
        for (Track track : Track.values()) levels.put(track, level);
        return new Mix(levels, 1f);
    }

    private static float[] render(Mix mix, int blocks) {
        var mixer = new SoundscapeMixer();
        float[] block = new float[BLOCK_FRAMES * 2];
        float[] result = new float[block.length * blocks];
        for (int i = 0; i < blocks; i++) {
            mixer.render(block, mix);
            System.arraycopy(block, 0, result, i * block.length, block.length);
        }
        return result;
    }

    private static Binaural position(Voice[] field, Track track) {
        return Arrays.stream(field).filter(v -> v.getTrack() == track)
                .findFirst().orElseThrow().getPosition();
    }

    private static float[] impulse(Binaural position) {
        float[] pcm = new float[2 * 1024];
        position.beginBlock(1024);
        for (int i = 0; i < 1024; i++) position.add(i == 0 ? 1f : 0f, 1f, pcm, i * 2);
        return pcm;
    }

    private static float peak(float[] pcm, int ear, int start, int end) {
        float peak = 0;
        for (int i = start; i < end; i++) peak = Math.max(peak, abs(pcm[2 * i + ear]));
        return peak;
    }

    private static double rms(float[] pcm, int ear) {
        double energy = 0;
        for (int i = ear; i < pcm.length; i += 2) energy += pcm[i] * pcm[i];
        return Math.sqrt(energy / (pcm.length / 2));
    }

    // Positive lag means the left ear hears the signal later.
    private static int lag(float[] pcm) {
        int best = 0;
        double maximum = 0;
        for (int shift = -36; shift <= 36; shift++) {
            double value = correlation(pcm, shift);
            if (value > maximum) {
                maximum = value;
                best = shift;
            }
        }
        return best;
    }

    private static double correlation(float[] pcm, int lag) {
        double sum = 0;
        int frames = pcm.length / 2;
        for (int i = Math.max(0, -lag); i < Math.min(frames, frames - lag); i++) {
            sum += pcm[2 * (i + lag)] * pcm[2 * i + 1];
        }
        return sum / frames;
    }

    // Direct right-ear frequency response, before room reflections.
    private static double response(float[] pcm, int hz) {
        double real = 0;
        double imaginary = 0;
        for (int i = 0; i < 128; i++) {
            double angle = 2 * Math.PI * hz * i / SAMPLE_RATE;
            real += pcm[2 * i + 1] * Math.cos(angle);
            imaginary += pcm[2 * i + 1] * Math.sin(angle);
        }
        return Math.hypot(real, imaginary);
    }
}
