#include "../main/cpp/Anchor.h"
#include <cassert>
#include <iostream>

static void near(float a, float b) {
    assert(std::abs(a - b) < 1e-4f);
}

int main() {
    constexpr float h = 0.70710678f;
    XrPosef panel{};
    XrPosef head{{0, 0, 0, 1}, {1, 1.6f, -3}};
    assert(vplus::anchor(head, panel));
    near(panel.position.x, 1);
    near(panel.position.y, 1.6f);
    near(panel.position.z, -5);
    // Roll must not tilt the horizon.
    head.orientation = {0, 0, h, h};
    assert(vplus::anchor(head, panel));
    near(panel.orientation.z, 0);
    near(panel.orientation.w, 1);
    head.orientation = {0, h, 0, h};
    assert(vplus::anchor(head, panel));
    near(panel.position.x, -1);
    near(panel.position.z, -3);
    near(panel.orientation.y, h);
    // A vertical gaze must not replace the last stable placement.
    head.orientation = {h, 0, 0, h};
    assert(!vplus::anchor(head, panel));
    near(panel.position.x, -1);
    near(panel.orientation.y, h);
    // Full yaw sweep, including the discontinuity at +/- pi.
    for (int i = -180; i <= 180; ++i) {
        float a = i * 3.14159265f / 180.f;
        head.orientation = {0, std::sin(a / 2), 0, std::cos(a / 2)};
        assert(vplus::anchor(head, panel));
        near(panel.position.x, 1 - 2 * std::sin(a));
        near(panel.position.z, -3 - 2 * std::cos(a));
        near(panel.position.y, head.position.y);
    }
    std::cout << "Anchor tests passed\n";
}
