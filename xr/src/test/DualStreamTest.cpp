#include "../main/cpp/PhoneView.h"
#include <cassert>
#include <iostream>
using namespace vplus;
int main() {
    Controls ui;
    ui.preview = ui.mouse = true;
    ui.visible = false;
    ui.stereo = true;
    ui.activate(Independent);
    auto &d = ui.desktop;
    assert(!ui.stereo && d.side == 1 && d.count() == 1);
    d.side = d.cols = 2;
    d.pixels = 3840;
    int x, y;
    auto main = d.panel(0, ui.videoWidth()), side = d.panel(1, ui.videoWidth());
    assert(main.width > side.width);
    assert(d.map(main.center, 0, ui.videoWidth(), x, y) && x == 1920 && y == 540);
    assert(d.map(side.center, 0, ui.videoWidth(), x, y) && x == Desktop::sideTag + 640 && y == 360);
    assert(!d.map(main.center + main.width / 2 + .02f, 0, ui.videoWidth(), x, y));
    assert(d.sideRate(false) == 12);
    PhoneView view;
    view.set(0, 0, 2);
    XrPosef plane{{0, 0, 0, 1}, {0, 0, -2}};
    Hand hands[2]{};
    XrTime now = 1;
    auto sample = [&](float pos, bool trigger) {
        hands[1].valid = true;
        hands[1].aim = view.ray(.5f + pos / (4 * view.halfX), .5f);
        hands[1].trigger = trigger;
        ui.update(hands, now += 16000000, plane, true);
    };
    sample(side.center, false);
    sample(side.center, false);
    assert(ui.mx == -1);
    sample(side.center, true);
    assert(ui.mx >= Desktop::sideTag && ui.remote && d.owner == 1);
    assert(d.sideRate(false) == 24 && d.sideRate(true) == 6);
    sample(main.center, true);
    assert(!ui.remote && ui.mx == -1 && d.owner == 1);
    sample(main.center, false);
    sample(main.center, true);
    assert(ui.remote && ui.mx < Desktop::sideTag && d.owner == 0);
    sample(main.center, false);
    ui.activate(Swap);
    assert(d.panel(0, 1).start == Desktop::sideTag);
    ui.activate(Focus1);
    assert(d.count() == 1 && d.panel(0, 1).start == 0 && d.sideRate(false) == 6);
    ui.activate(Focus2);
    assert(d.count() == 1 && d.owner == 1 && d.panel(0, 1).start == Desktop::sideTag);
    ui.activate(Focus2);
    assert(d.count() == 2);
    ui.activate(Convert);
    assert(!d.side && !d.swapped && !d.owner && d.cols == 1 && ui.stereo);
    std::cout << "Dual feeds, focus, drag cancellation, pacing and layout passed\n";
}
