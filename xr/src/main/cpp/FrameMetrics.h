#pragma once
#include <algorithm>
#include <array>
#include <cstdint>

namespace vplus {
struct RenderBudget {
    int pressure{}, stable{}, late{}, count{};
    int64_t start{};
    bool reduced{};
    void observe(int64_t now, bool busy) {
        if (!start)
            start = now;
        ++count;
        if (busy)
            ++late;
        if (now - start < 1000000000LL)
            return;
        // Isolated spikes and low-rate still desktops should not change resolution.
        pressure = count >= 20 && late * 8 > count ? pressure + 1 : 0;
        stable = count >= 20 && late * 32 < count ? stable + 1 : 0;
        if (pressure >= 2)
            reduced = true;
        if (stable >= 8)
            reduced = false;
        start = now;
        late = count = 0;
    }
    int size(int pixels) const { return reduced ? (pixels * 4 / 5) & ~1 : pixels; }
    static int boundary(int x, int source, int target) { return int(int64_t(x) * target / source); }
};

struct Samples {
    std::array<int, 256> values{};
    int count{};
    void add(int64_t ns) {
        if (ns >= 0 && count < int(values.size()))
            values[count++] = int(ns / 1000);
    }
    int p95() {
        if (!count)
            return -1;
        int i = (count * 95 - 1) / 100;
        std::nth_element(values.begin(), values.begin() + i, values.begin() + count);
        return values[i];
    }
};

// All durations use CLOCK_MONOTONIC, never subtract an XrTime from a host clock.
struct FrameMetrics {
    int64_t start{}, previous{};
    int sideFrames{}, video{}, frames{}, slow{}, lights{}, serial{};
    Samples work, gpu;
    std::array<int, 25> key{};
    void reset() {
        start = previous = 0;
        frames = sideFrames = video = slow = lights = work.count = gpu.count = 0;
        key.fill(-1);
    }
    void record(int64_t now, int64_t period, bool fresh, bool light, int tier, int scale, int age) {
        if (!start) {
            previous = start = now;
            return;
        }
        if (previous && period > 0 && now - previous > period * 3 / 2)
            ++slow;
        previous = now;
        ++frames;
        video += fresh;
        lights += light;
        if (now - start < 1000000000LL)
            return;
        auto rate = [&](int n) { return int((n * 1000000000LL + (now - start) / 2) / (now - start)); };
        key = {5,
               ++serial,
               rate(video),
               rate(frames),
               period > 0 ? int((1000000000LL + period / 2) / period) : -1,
               work.p95(),
               gpu.p95(),
               slow,
               tier,
               scale,
               rate(lights),
               age};
        key[22] = rate(sideFrames);
        start = now;
        frames = sideFrames = video = slow = lights = work.count = gpu.count = 0;
    }
};
} // namespace vplus
