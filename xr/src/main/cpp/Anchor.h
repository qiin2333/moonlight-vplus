#pragma once
#include <cmath>
#include <openxr/openxr.h>

namespace vplus {
// Project the head's forward vector onto the floor. Looking straight up/down
// has no stable heading: keep the last anchor and retry on the next frame.
inline bool anchor(const XrPosef& head, XrPosef& panel) {
    const auto& q = head.orientation;
    float x = 2.f * (q.x * q.z + q.w * q.y);
    float z = 1.f - 2.f * (q.x * q.x + q.y * q.y);
    float norm = std::hypot(x, z);
    if (norm < 0.1f) return false;
    float half = std::atan2(x, z) * 0.5f;
    panel.orientation = {0, std::sin(half), 0, std::cos(half)};
    panel.position = {head.position.x - 2.f * x / norm, head.position.y,
                      head.position.z - 2.f * z / norm};
    return true;
}
}
