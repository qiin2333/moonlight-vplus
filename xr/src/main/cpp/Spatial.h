#pragma once
#include <algorithm>
#include <cmath>
#include <openxr/openxr.h>

namespace vplus {
struct Panel {
    int start, pixels;
    float center, width, height;
};
struct Desktop {
    int cols = 1, focus = 0, pixels = 1920, rows = 1080;
    // 0 local, 1 connecting, 2 independent, negative on failure.
    int side{}, owner{};
    bool swapped{};
    static constexpr int sideTag = 65536;
    int source(int i) const { return focus ? focus - 1 : (swapped ? 1 - i : i); }
    void local(int n = 1) {
        cols = n;
        owner = focus = side = 0;
        swapped = false;
    }
    int sideRate(bool reduced) const {
        if (focus == 1 || reduced) return 6;
        return owner == 1 ? 24 : 12;
    }
    int count() const { return focus ? 1 : cols; }
    Panel panel(int i, float span) const {
        constexpr float gap = .045f;
        if (side == 2) {
            const bool aux = source(i) == 1;
            const int w = aux ? 1280 : pixels, h = aux ? 720 : rows;
            // Keep the primary larger, but keep both targets inside the preview frustum.
            const float a = .79f * span, b = .54f * span;
            float width = focus ? span : (aux ? b : a);
            float center = focus ? 0.f : (i ? .5f : -.5f) * ((aux ? a : b) + gap);
            return {aux ? sideTag : 0, w, center, width, width * h / w};
        }
        int index = focus ? focus - 1 : i;
        int left = pixels * index / cols, n = pixels * (index + 1) / cols - left;
        float scale = span * (count() > 1 ? 1.45f : 1.f) / (focus ? n : pixels);
        // Limit height on portrait crops. Use the same scale on every tile.
        scale = std::min(scale, span * (focus ? .84f : .61f) / rows);
        float center = focus ? 0.f : (left + .5f * (n - pixels)) * scale + (i - .5f * (cols - 1)) * gap;
        return {left, n, center, n * scale, rows * scale};
    }
    bool map(float x, float y, float span, int &px, int &py) const {
        for (int i = 0; i < count(); ++i) {
            auto p = panel(i, span);
            float u = (x - p.center) / p.width + .5f, v = .5f - y / p.height;
            if (count() > 1 && (u < 0 || u > 1))
                continue;
            px = p.start + std::clamp(int(u * p.pixels), 0, p.pixels - 1);
            const int height = p.start == sideTag ? 720 : rows;
            py = std::clamp(int(v * height), 0, height - 1);
            return u >= 0 && u <= 1 && v >= 0 && v <= 1;
        }
        px = py = -1;
        return false;
    }
};

struct HeadMotion {
    XrTime last{};
    float yaw{}, pitch{}, rx{}, ry{};
    bool sample(XrQuaternionf q, XrTime time, int gain, int &dx, int &dy) {
        constexpr float deg = 57.29578f;
        float x = -2 * (q.x * q.z + q.w * q.y), z = 1 - 2 * (q.x * q.x + q.y * q.y);
        float h = std::hypot(x, z);
        dx = dy = 0;
        if (h < .12f) {
            *this = {};
            return false;
        }
        float a = std::atan2(x, z) * deg, b = std::atan2(2 * (q.y * q.z - q.w * q.x), h) * deg;
        float da = std::remainder(a - yaw, 360.f), db = b - pitch;
        XrTime dt = time - last;
        bool fresh = last && dt > 0 && dt <= 100000000 && std::hypot(da, db) < 25.f;
        yaw = a;
        pitch = b;
        last = time;
        if (!fresh) {
            rx = ry = 0;
            return false;
        }
        auto delta = [&](float d, float &residual) {
            if (std::abs(d) < 2e-9f * dt)
                return 0;
            residual += gain * d;
            int n = std::lround(residual);
            residual -= n;
            return n;
        };
        dx = delta(da, rx);
        dy = delta(db, ry);
        return dx || dy;
    }
};

inline bool pinch(float distance, bool down) { return distance < (down ? .034f : .022f); }
inline bool jointRay(XrVector3f wrist, XrVector3f knuckle, XrPosef &pose) {
    float x = knuckle.x - wrist.x, y = knuckle.y - wrist.y, z = knuckle.z - wrist.z;
    float w = std::sqrt(x * x + y * y + z * z) - z;
    float n = std::sqrt(x * x + y * y + w * w);
    if (n < .01f)
        return false;
    pose = {{y / n, -x / n, 0, w / n}, knuckle};
    return true;
}
} // namespace vplus
