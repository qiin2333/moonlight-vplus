#include "../main/cpp/Controls.h"
#include "../main/cpp/Beam.h"
#include <cassert>
#include <iostream>

using namespace vplus;

struct Rig {
    Controls ui;
    Hand hands[2]{};
    XrTime now = 0;
    Rig() {
        hands[1].valid = true;
        hands[1].aim.orientation.w = 1;
        step();
    }
    void step() {
        now += 11000000;
        XrPosef plane{{0, 0, 0, 1}, {0, 0, -ui.depth()}};
        ui.update(hands, now, plane, true);
    }
    void aim(float u, float v) {
        hands[1].aim.position = {ui.x + (u - 600) * ui.depth() / 1200,
                                 ui.uiY() + (360 - v) * ui.depth() / 1200, 0};
        step();
    }
    void aimAt(int id) {
        ui.layout();
        for (auto b : ui.buttons)
            if (b.id == id) {
                aim(b.x + b.w / 2.f, b.y + b.h / 2.f);
                assert(ui.hover == id);
                return;
            }
        assert(false);
    }
    void trigger(bool down) {
        hands[1].trigger = down;
        step();
    }
    void click(int id) {
        aimAt(id);
        trigger(true);
        assert(ui.remote == 0 && ui.mx < 0);
        trigger(false);
        assert(ui.remote == 0);
    }
};

int main() {
    Point p;
    XrPosef plane{{0, 0, 0, 1}, {0, 0, -2}};
    assert(intersect({{0, 0, 0, 1}, {.4f, -.6f, 0}}, plane, p));
    assert(std::abs(p.x - .4f) < .0001f && std::abs(p.y + .6f) < .0001f);
    assert(!intersect({{0, 1, 0, 0}, {0, 0, 0}}, plane, p));
    constexpr float h = .70710678f;
    XrPosef side{{0, h, 0, h}, {-2, 0, 0}};
    assert(intersect({side.orientation, {0, .2f, .7f}}, side, p));
    assert(std::abs(p.x + .7f) < .0001f && std::abs(p.y - .2f) < .0001f);
    assert(!intersect({side.orientation, {0, 0, 0}}, plane, p));

    XrPosef ribbon{};
    XrExtent2Df extent{};
    assert(!beam({}, {}, {}, ribbon, extent));
    for (int i = -15; i <= 15; ++i) {
        float x = .1f * i;
        assert(beam({0, -.3f, 0}, {x, .1f, -2}, {}, ribbon, extent));
        auto q = ribbon.orientation;
        float len = std::sqrt(x * x + .16f + 4);
        assert(std::abs(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w - 1) < 1e-5f);
        assert(std::abs(2 * (q.x * q.y - q.w * q.z) * len - x) < 1e-5f);
        assert(std::abs((1 - 2 * (q.x * q.x + q.z * q.z)) * len - .4f) < 1e-5f);
        assert(std::abs(2 * (q.y * q.z + q.w * q.x) * len + 2) < 1e-5f);
    }
    // Every visible control has exclusive hit bounds, even in dense panels.
    for (int tab : {ScreenTab, Environment, DesktopTab, StereoTab, Input, Exit}) {
        Controls panel;
        panel.tab = tab;
        panel.desktop.cols = 3;
        panel.aim = true;
        panel.layout();
        for (auto a : panel.buttons) {
            assert(a.x >= 0 && a.y >= 0 && a.x + a.w <= 1200 && a.y + a.h <= 720);
            for (auto b : panel.buttons)
                if (a.id != b.id)
                    assert(a.x + a.w <= b.x || b.x + b.w <= a.x || a.y + a.h <= b.y || b.y + b.h <= a.y);
        }
    }
    Rig focus;
    focus.trigger(true);
    assert(focus.ui.remote == 1);
    focus.ui.suspend();
    focus.step();
    assert(!focus.ui.remote);
    focus.trigger(false);
    focus.trigger(true);
    assert(focus.ui.remote == 1);
    focus.hands[1].menu = true;
    focus.step();
    assert(!focus.ui.remote);
    focus.hands[1].menu = false;
    focus.step();
    focus.step();
    assert(!focus.ui.remote);

    Rig r;
    auto &u = r.ui;
    auto &right = r.hands[1];
    assert(u.mx == 960 && u.my == 540);
    r.trigger(true);
    assert(u.remote == 1);
    r.aimAt(ScreenTab);
    assert(u.remote == 1 && !u.capture);
    r.trigger(false);
    assert(!u.tab && !u.remote);
    r.click(Monitor);
    assert(u.monitor && !u.tab);
    right.aim.position = {u.hudX(), u.hudY(), 0};
    r.step();
    assert(u.mx < 0);
    r.trigger(true);
    assert(!u.remote);
    r.trigger(false);
    r.click(Hide);
    assert(u.monitor && !u.visible);
    right.menu = true;
    r.step();
    right.menu = false;
    r.step();
    r.click(Monitor);
    assert(!u.monitor);
    r.click(ScreenTab);
    assert(u.tab == ScreenTab);
    r.aimAt(Width);
    r.trigger(true);
    r.aim(1300, 500);
    assert(u.width == 135 && !u.remote);
    r.aim(300, 500);
    assert(u.width == 65);
    r.trigger(false);
    r.aimAt(Distance);
    r.trigger(true);
    r.aim(1020, 265);
    assert(u.distance == 30);
    r.trigger(false);
    r.click(Defaults);
    assert(u.width == 100 && u.distance == 20 && u.reset);
    u.reset = false;
    r.click(Environment);
    r.click(Black);
    assert(!u.scene && !u.lit());
    r.click(Blossom);
    assert(u.scene == 2 && u.lit());
    r.click(Sunset);
    assert(u.scene == 3);
    r.click(Lake);
    assert(u.scene == 4);
    u.canRoom = true;
    r.click(Room);
    assert(u.room && !u.lit());
    r.click(Stars);
    r.aim(375, 310);
    r.trigger(true);
    r.trigger(false);
    assert(u.glow == 0);
    r.click(Stars);
    assert(u.scene == 1 && !u.lit());
    r.click(Input);
    r.click(Local);
    r.click(Close);
    right.aim.position = {};
    r.step();
    r.trigger(true);
    assert(!u.mouse && !u.remote && u.mx < 0);
    r.trigger(false);
    r.click(Input);
    r.click(Mouse);
    r.click(Close);
    r.aimAt(Handle);
    r.trigger(true);
    right.aim.position.x += .3f;
    right.aim.position.y += .2f;
    r.step();
    assert(std::abs(u.x - .3f) < .0001f && std::abs(u.y - .2f) < .0001f);
    r.trigger(false);
    r.click(Hide);
    assert(!u.visible);
    right.menu = true;
    r.step();
    right.menu = false;
    r.step();
    assert(u.visible);
    right.menu = true;
    r.step();
    r.now += 900000000;
    r.step();
    right.menu = false;
    r.step();
    assert(u.reset && u.x == 0 && u.y == 0 && u.visible);
    right.aim.position = {};
    r.step();
    right.grip = true;
    r.step();
    assert(u.remote == 2);
    right.valid = false;
    r.step();
    assert(!u.remote && !u.cursor);
    right.valid = true;
    r.step();
    assert(!u.remote);
    right.grip = false;
    r.step();
    r.trigger(true);
    auto &left = r.hands[0];
    left.valid = true;
    left.aim.orientation.w = 1;
    r.step();
    left.trigger = true;
    r.step();
    assert(u.hand == 1 && u.remote == 1);
    r.trigger(false);
    r.step();
    assert(!u.remote);
    left.trigger = false;
    r.step();
    left.trigger = true;
    r.step();
    assert(u.hand == 0 && u.remote == 1);
    left.valid = false;
    r.step();
    assert(!u.remote);
    assert(!u.stereo);
    r.click(StereoTab);
    r.click(Convert);
    assert(u.stereo && u.strength == 35 && !u.remote);
    r.aimAt(Strength);
    r.trigger(true);
    r.aim(1050, 265);
    assert(u.strength == 100 && !u.remote);
    r.aim(350, 265);
    assert(u.strength == 5);
    r.trigger(false);
    r.click(Flat);
    assert(!u.stereo);
    r.click(Close);
    r.click(Exit);
    assert(!u.quit);
    r.aimAt(Confirm);
    r.trigger(true);
    r.aimAt(Cancel);
    r.trigger(false);
    assert(!u.quit && u.tab == Exit);
    r.click(Cancel);
    assert(!u.tab);
    r.click(Exit);
    r.click(Confirm);
    assert(u.quit);
    std::cout << "Ray, controls, menu and input ownership tests passed\n";
}
