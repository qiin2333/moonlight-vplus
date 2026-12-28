#pragma once
#include <cmath>
#include <openxr/openxr.h>

namespace vplus {
// Make a narrow ribbon from the tracked controller to the hit point. Local
// +Y runs along the beam. Twist around that axis until +Z faces the viewer.
inline bool beam(XrVector3f start, XrVector3f end, XrVector3f eye, XrPosef &pose, XrExtent2Df &size) {
    float dx = end.x - start.x, dy = end.y - start.y, dz = end.z - start.z;
    float length = std::sqrt(dx * dx + dy * dy + dz * dz);
    if (!(length > .12f && length < 8.f))
        return false;
    float n = std::sqrt(2 * length * (length + dy));
    if (!(n > .0001f))
        return false;
    // Shortest arc quaternion from +Y to the beam.
    float x = dz / n, z = -dx / n, w = (length + dy) / n;
    float vx = eye.x - start.x, vy = eye.y - start.y, vz = eye.z - start.z;
    float viewX = (1 - 2 * z * z) * vx + 2 * w * z * vy + 2 * x * z * vz;
    float viewZ = 2 * x * z * vx - 2 * w * x * vy + (1 - 2 * x * x) * vz;
    float angle = .5f * std::atan2(viewX, viewZ);
    float c = std::cos(angle), s = std::sin(angle);
    pose.orientation = {x * c - z * s, w * s, z * c + x * s, w * c};
    pose.position = {start.x + .5f * dx, start.y + .5f * dy, start.z + .5f * dz};
    size = {.006f, length - .06f};
    return true;
}
} // namespace vplus
