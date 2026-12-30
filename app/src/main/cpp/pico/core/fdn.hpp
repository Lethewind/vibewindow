#pragma once
#include "pico.h"
#include <algorithm>
#include <cmath>
#include <cstring>

namespace pico {

// All taps exceed one block. Read before writing so the Hadamard butterflies
// and the FIR wall filter run on contiguous samples, even across a ring wrap.
class Room {
    static constexpr int length[8] = {733, 877, 1013, 1151, 1327, 1489, 1663, 1871};
    static constexpr float norm = 0.3535533905932738f;
    static constexpr float wall = 0.28f;
    struct Line {
        alignas(64) float data[length[7]]{};
        int cursor{};
        float last{};
        float feedback{};
    } lines[8];
    alignas(64) float block[8][PA_BLOCK];

public:
    Room() {
        for (int i = 0; i < 8; ++i)
            lines[i].feedback = std::pow(10.0f, -3.0f * length[i] / (float(PA_RATE) * 0.8f));
    }

    float send_level = 1.0f;

    // Reopening mid-stream: an empty line fed at full level would step at every
    // tap, so the send fades in over sixteen blocks (about 43 ms).
    void reopen() {
        reset();
        send_level = 0.0f;
    }

    void reset() {
        send_level = 1.0f;
        for (auto& line : lines) {
            std::memset(line.data, 0, sizeof(line.data));
            line.cursor = 0;
            line.last = 0;
        }
    }

    // Wet ramps linearly from `from` to `to` across the block.
    void add(float* stereo, float from, float to) {
        const float step = (to - from) / float(PA_BLOCK);
        for (int i = 0; i < 8; ++i) {
            auto& line = lines[i];
            int first = std::min(int(PA_BLOCK), length[i] - line.cursor);
            std::copy_n(line.data + line.cursor, first, block[i]);
            std::copy_n(line.data, PA_BLOCK - first, block[i] + first);
            // Iterate backwards to keep the previous, unfiltered tap available.
            const float end = block[i][PA_BLOCK - 1];
            for (int f = PA_BLOCK - 1; f > 0; --f)
                block[i][f] = (1 - wall) * block[i][f] + wall * block[i][f - 1];
            block[i][0] = (1 - wall) * block[i][0] + wall * line.last;
            line.last = end;
        }
        alignas(64) float mid[PA_BLOCK], side[PA_BLOCK];
        for (int f = 0; f < PA_BLOCK; ++f) {
            float l = stereo[2*f], r = stereo[2*f + 1];
            mid[f] = (l + r) * norm;
            side[f] = (l - r) * norm;
            float a = block[0][f] + block[1][f] - block[2][f] - block[3][f];
            float b = block[4][f] + block[5][f] - block[6][f] - block[7][f];
            const float wet = from + step * float(f + 1);
            stereo[2*f]     += wet * norm * (a + b);
            stereo[2*f + 1] += wet * norm * (a - b);
        }
        for (int i = 0; i < 8; ++i)
            for (float& x : block[i]) x *= lines[i].feedback * norm;
        for (int width = 1; width < 8; width *= 2) {
            for (int group = 0; group < 8; group += width * 2) {
                for (int j = group; j < group + width; ++j) {
                    for (int f = 0; f < PA_BLOCK; ++f) {
                        float x = block[j][f], y = block[j + width][f];
                        block[j][f] = x + y;
                        block[j + width][f] = x - y;
                    }
                }
            }
        }
        if (send_level < 1.0f) {
            constexpr float step = 1.0f / float(16 * PA_BLOCK);
            for (int f = 0; f < PA_BLOCK; ++f) {
                send_level = std::min(1.0f, send_level + step);
                mid[f] *= send_level;
                side[f] *= send_level;
            }
        }
        for (int i = 0; i < 8; ++i) {
            auto& line = lines[i];
            const float* send = (i & 1) ? side : mid;
            for (int f = 0; f < PA_BLOCK; ++f) {
                const float x = block[i][f] + send[f];
                block[i][f] = std::abs(x) < 1e-25f ? 0.0f : x;
            }
            int first = std::min(int(PA_BLOCK), length[i] - line.cursor);
            std::copy_n(block[i], first, line.data + line.cursor);
            std::copy_n(block[i] + first, PA_BLOCK - first, line.data);
            line.cursor += PA_BLOCK;
            if (line.cursor >= length[i]) line.cursor -= length[i];
        }
    }
};
} // namespace pico
