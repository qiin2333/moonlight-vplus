#pragma once
#include "Controls.h"
namespace vplus {
// Vertical field of view is shared by projection and inverse touch projection.
struct PhoneView {
    float halfY = .62f, halfX{};
    XrVector3f right{}, up{}, forward{};
    XrQuaternionf orientation{};
    void set(float yaw, float pitch, float aspect) {
        halfX = halfY * aspect;
        float s = std::sin(yaw), c = std::cos(yaw), t = std::sin(pitch), u = std::cos(pitch);
        right = {c, 0, -s};
        up = {s * t, u, c * t};
        forward = {-s * u, t, -c * u};
        float a = std::sin(yaw / 2), b = std::cos(yaw / 2), i = std::sin(pitch / 2),
              j = std::cos(pitch / 2);
        orientation = {b * i, a * j, -a * i, b * j};
    }
    XrPosef ray(float x, float y) const {
        float dx = (2 * x - 1) * halfX, dy = (1 - 2 * y) * halfY;
        XrVector3f v{forward.x + dx * right.x + dy * up.x, forward.y + dy * up.y,
                     forward.z + dx * right.z + dy * up.z};
        XrPosef p{};
        jointRay({}, v, p);
        p.position = {};
        return p;
    }
};
} // namespace vplus
