#pragma once
#include <algorithm>
#include <cstdint>

namespace vplus {
// Monotonic nanoseconds. A downgrade is sticky until the player explicitly
// requests stereo again. Never change the network stream or the headset mode.
struct DepthPolicy {
    static constexpr int64_t ms = 1000000;
    int tier = 0;
    int frames = 0, missed = 0;
    int64_t window = 0, lastFrame = 0;
    int hz() const { return tier == 0 ? 20 : tier == 1 ? 10 : tier == 2 ? 8 : 0; }
    int width() const { return tier < 2 ? 1600 : 1280; }
    int height() const { return width() * 9 / 16; }
    static float confidence(int64_t now, int64_t stamp) {
        if (!stamp || stamp > now)
            return 0;
        return std::clamp(float(200 * ms - (now - stamp)) / (110 * ms), 0.f, 1.f);
    }
    bool observe(int64_t now, int64_t period, bool gpuLate, bool depthLate) {
        if (tier == 3)
            return false;
        if (!window)
            window = now;
        const bool skipped = lastFrame && period > 0 && now - lastFrame > period * 3 / 2;
        lastFrame = now;
        ++frames;
        if (gpuLate || skipped || depthLate)
            ++missed;
        if (now - window < 1000 * ms)
            return false;
        bool overloaded = missed * 8 > frames;
        if (overloaded)
            ++tier;
        window = now;
        missed = frames = 0;
        return overloaded;
    }
};
} // namespace vplus
