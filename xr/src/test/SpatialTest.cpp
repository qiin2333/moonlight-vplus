#include "../main/cpp/Controls.h"
#include <cassert>
#include <iostream>
using namespace vplus;
int main() {
    int x, y;
    constexpr float span = 2.6f;
    for (int pixels : {1920, 2560, 3840, 3838}) {
        for (int cols : {1, 2, 3}) {
            Desktop d{cols, 0, pixels, 1080};
            int covered = 0;
            for (int i = 0; i < cols; ++i) {
                auto p = d.panel(i, span);
                assert(p.start == covered);
                covered += p.pixels;
                assert(std::abs(p.width / p.height - p.pixels / 1080.f) < .0001f);
                assert(d.map(p.center, 0, span, x, y) && x == p.start + p.pixels / 2 && y == 540);
                if (i + 1 < cols)
                    assert(!d.map(p.center + p.width / 2 + .02f, 0, span, x, y) && x == -1);
                d.focus = i + 1;
                auto f = d.panel(0, span);
                if (cols > 1)
                    assert(f.width > 1.3f * p.width);
                assert(d.count() == 1 && f.center == 0 && f.start == p.start && f.pixels == p.pixels);
                assert(d.map(-.49999f * f.width, .49999f * f.height, span, x, y) && x == p.start && y == 0);
                assert(d.map(.49999f * f.width, -.49999f * f.height, span, x, y) && x == covered - 1 &&
                       y == 1079);
                d.focus = 0;
            }
            assert(covered == pixels);
        }
    }
    assert(pinch(.021f, false) && pinch(.03f, true) && !pinch(.03f, false) && !pinch(.035f, true));
    XrPosef ray{}, plane{{0, 0, 0, 1}, {0, 0, -2}};
    assert(!jointRay({}, {}, ray));
    assert(jointRay({}, {.02f, .01f, -.1f}, ray));
    Point hit{};
    assert(intersect(ray, plane, hit) && std::abs(hit.x - .4f) < .0001f && std::abs(hit.y - .2f) < .0001f);
    HeadMotion head;
    auto yaw = [](float angle) {
        float a = angle / 114.59156f;
        return XrQuaternionf{0, std::sin(a), 0, std::cos(a)};
    };
    assert(!head.sample(yaw(179), 10000000, 8, x, y));
    assert(head.sample(yaw(-179), 20000000, 8, x, y) && x == -16 && y == 0);
    assert(!head.sample(yaw(-179.01f), 30000000, 8, x, y));
    assert(!head.sample(yaw(0), 40000000, 8, x, y));
    assert(!head.sample(yaw(5), 200000000, 8, x, y));
    assert(head.sample(yaw(4), 210000000, 8, x, y) && x == 8);
    assert(!head.sample({.70710678f, 0, 0, .70710678f}, 220000000, 8, x, y));
    assert(!head.sample(yaw(0), 230000000, 8, x, y));
    assert(head.sample({.008726535f, 0, 0, .99996192f}, 240000000, 8, x, y) && y == -8);
    Controls u;
    u.activate(Room);
    u.activate(Hands);
    assert(!u.room && !u.preferHands);
    u.canRoom = u.canHands = true;
    u.activate(Room);
    u.activate(Hands);
    assert(u.room && u.preferHands);
    u.activate(Black);
    assert(!u.room && !u.scene);
    u.activate(Convert);
    u.activate(Two);
    assert(!u.stereo && u.desktop.cols == 2);
    u.activate(Focus2);
    assert(u.desktop.focus == 2);
    u.activate(Focus2);
    assert(!u.desktop.focus);
    Hand hands[2]{};
    auto &r = hands[1];
    r.valid = true;
    r.aim.orientation.w = 1;
    XrTime time = 0;
    auto step = [&]() { u.update(hands, time += 11000000, plane, true); };
    r.aim.position.x = u.desktop.panel(0, u.videoWidth()).center;
    step();
    r.trigger = true;
    step();
    assert(u.remote == 1 && u.mx == 480);
    r.aim.position.x = 0;
    step();
    assert(u.remote == 1 && u.mx == -1);
    r.aim.position.x = u.desktop.panel(1, u.videoWidth()).center;
    step();
    assert(u.remote == 1 && u.mx == 1440);
    r.valid = false;
    step();
    assert(!u.remote);
    r.valid = true;
    step();
    assert(!u.remote);
    r.trigger = false;
    step();
    u.activate(Aim);
    assert(u.desktop.cols == 1 && !u.locked());
    u.activate(Hide);
    step();
    assert(u.locked() && u.mx < 0);
    r.trigger = true;
    step();
    assert(u.remote == 1 && u.mx < 0);
    r.menu = true;
    step();
    assert(!u.remote);
    r.menu = false;
    step();
    assert(!u.locked() && u.visible);
    u.activate(Three);
    assert(!u.aim);
    u.activate(Focus3);
    u.activate(Convert);
    assert(u.stereo && !u.desktop.focus && u.desktop.cols == 1);
    std::cout << "Spatial input and desktop tests passed\n";
}
