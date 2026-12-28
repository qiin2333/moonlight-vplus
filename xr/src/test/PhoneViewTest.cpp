#include "../main/cpp/PhoneView.h"
#include <cassert>
#include <iostream>

using namespace vplus;
static float dot(XrVector3f a, XrVector3f b) { return a.x * b.x + a.y * b.y + a.z * b.z; }
int main() {
    PhoneView view;
    XrPosef plane{{0, 0, 0, 1}, {0, 0, -2}};
    for (float ratio : {1.33f, 1.778f, 2.222f}) {
        for (float y : {-.4f, 0.f, .4f})
            for (float p : {-.21f, 0.f, .21f}) {
                view.set(y, p, ratio);
                for (float sx : {.25f, .5f, .75f})
                    for (float sy : {.25f, .5f, .75f}) {
                        Point point;
                        assert(intersect(view.ray(sx, sy), plane, point));
                        XrVector3f world{point.x, point.y, -2};
                        float z = dot(world, view.forward);
                        float x = .5f + .5f * dot(world, view.right) / (z * view.halfX);
                        float ty = .5f - .5f * dot(world, view.up) / (z * view.halfY);
                        assert(std::abs(x - sx) < .0001f && std::abs(ty - sy) < .0001f);
                    }
            }
    }
    Controls ui;
    ui.preview = true;
    view.set(0, 0, 2.222f);
    int px, py;
    assert(ui.mapVideo(0, 0, px, py) && px == 960 && py == 540);
    ui.pair = true;
    for (float side : {-.25f, .25f}) {
        assert(ui.mapVideo(side * ui.videoWidth(), 0, px, py) && px == 960 && py == 540);
        assert(!ui.mapVideo(side * ui.videoWidth(), .3f * ui.videoHeight(), px, py));
    }
    ui.pair = false;
    ui.activate(Three);
    ui.activate(Focus3);
    assert(ui.mapVideo(0, 0, px, py) && px == 1600 && py == 540);

    // Moving the screen must never strand the mobile toolbar or change its hit area.
    ui.x = .75f;
    ui.y = .55f;
    Hand hands[2]{};
    XrTime now = 0;
    for (int tab : {ScreenTab, Environment, Input, StereoTab, DesktopTab, Exit}) {
        ui.tab = tab;
        ui.layout();
        auto buttons = ui.buttons;
        for (auto b : buttons) {
            float x = (b.x + .5f * b.w - 600) / 1200 * ui.barWidth() + ui.barX();
            float y = ui.uiY() - (b.y + .5f * b.h - 360) / 1200 * ui.barWidth();
            float u = .5f + x / (4 * view.halfX), v = .5f - y / (4 * view.halfY);
            assert(u > 0 && u < 1 && v > 0 && v < 1);
            hands[1].valid = true;
            hands[1].aim = view.ray(u, v);
            ui.update(hands, now += 16000000, plane, true);
            assert(ui.hover == b.id && ui.mx < 0);
        }
    }
    ui.tab = 0;
    ui.x = ui.y = 0;
    hands[1].aim = view.ray(.5f, .5f);
    ui.update(hands, now += 16000000, plane, true);
    hands[1].grip = true;
    ui.update(hands, now += 16000000, plane, true);
    assert(ui.remote == 2 && ui.mx == 1600);
    ui.suspend();
    assert(!ui.remote && ui.mx < 0);
    std::cout << "Phone projection, eye selection, toolbar and host mapping passed\n";
}
