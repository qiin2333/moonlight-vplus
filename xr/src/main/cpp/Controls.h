#pragma once
#include <algorithm>
#include <cmath>
#include <vector>
#include "Anchor.h"
#include "Spatial.h"

namespace vplus {
struct Point {
    float x{}, y{};
};

// All layers are parallel to the yaw-only video plane. Coordinates are metres
// relative to the original anchor, so changing distance never accumulates drift.
inline XrPosef offset(const XrPosef &origin, float x, float y, float z) {
    auto p = origin;
    const auto &q = p.orientation;
    float c = 1 - 2 * q.y * q.y, s = 2 * q.w * q.y;
    p.position.x += c * x + s * z;
    p.position.y += y;
    p.position.z += c * z - s * x;
    return p;
}

inline bool intersect(const XrPosef &ray, const XrPosef &plane, Point &hit) {
    const auto &q = ray.orientation;
    const auto &r = plane.orientation;
    float c = 1 - 2 * r.y * r.y, s = 2 * r.w * r.y;
    float x = ray.position.x - plane.position.x, z = ray.position.z - plane.position.z;
    float dx = -2 * (q.x * q.z + q.w * q.y), dy = 2 * (q.w * q.x - q.y * q.z);
    float dz = 2 * (q.x * q.x + q.y * q.y) - 1;
    float normal = dx * s + dz * c;
    if (normal >= -0.001f)
        return false;
    float t = -(x * s + z * c) / normal;
    if (!(t > 0 && t < 20))
        return false;
    hit = {c * (x + t * dx) - s * (z + t * dz), ray.position.y - plane.position.y + t * dy};
    return true;
}

struct Hand {
    bool valid{}, trigger{}, grip{}, menu{};
    XrPosef aim{};
};
enum Button {
    None,
    ScreenTab,
    Environment,
    Input,
    Center,
    Hide,
    Exit,
    Handle,
    Close,
    Width,
    Distance,
    Defaults,
    Stars,
    Black,
    Glow,
    Mouse,
    Local,
    Cancel,
    Confirm,
    StereoTab,
    Flat,
    Convert,
    Strength,
    DesktopTab,
    One,
    Two,
    Three,
    Focus1,
    Focus2,
    Focus3,
    Room,
    Hands,
    Aim,
    Gain,
    Blossom,
    Sunset,
    Lake,
    Monitor,
    Independent,
    Swap
};
struct Rect {
    int id, x, y, w, h;
    bool contains(float u, float v) const { return u >= x && u < x + w && v >= y && v < y + h; }
};

struct Controls {
    Desktop desktop;
    bool monitor{}, monitorFailed{}, pair{}, preview{};
    float barWidth() const { return depth() * (preview ? 1.52f : 1.f); }
    float barX() const { return preview ? 0.f : x; }
    bool mapVideo(float u, float v, int &px, int &py) const {
        if (pair && desktop.cols == 1) {
            u = 2 * u + (u < 0 ? .5f : -.5f) * videoWidth();
            v *= 2;
        }
        return desktop.map(u, v, videoWidth(), px, py);
    }
    bool room{}, canRoom{}, preferHands{}, canHands{}, tracking{}, aim{};
    int gain = 8;
    bool locked() const { return aim && !visible; }

    int width = 100, distance = 20, glow = 35;
    bool stereo = false;
    int strength = 35;
    // Preserve P3's saved black (0) and star (1) choices.
    int scene = 2;
    bool mouse = true, lightAvailable = true;
    bool lit() const { return lightAvailable && glow && scene && !room && !locked(); }
    float x{}, y{};
    int tab{}, hover{}, capture{}, hand = -1;
    bool visible = true, cursor{}, reset{}, quit{}, armed{}, menuHeld{}, longPress{};
    XrTime menuStart{};
    Point pointer{}, grab{};
    int remote{}, mx = -1, my = -1;
    bool previousDown{};
    std::vector<Rect> buttons;

    float depth() const { return distance * .1f; }
    float videoWidth() const { return width * .026f; }
    float videoHeight() const { return std::max(desktop.panel(0, videoWidth()).height, desktop.panel(desktop.count()-1, videoWidth()).height); }
    float hudWidth() const {
        return depth() * (preview ? (visible ? 1.f : .62f) : (visible ? .60f : .40f));
    }
    float hudHeight() const { return hudWidth() * 456 / 864; }
    float hudX() const { return visible ? 0.f : .32f * depth(); }
    float hudY() const {
        return depth() * (preview ? (visible ? .092f : .184f) : (visible ? .225f : .246f));
    }
    bool hitsMonitor(Point p) const {
        return monitor && !tab && std::abs(p.x - barX() - hudX()) <= hudWidth() / 2 &&
               std::abs(p.y - (preview ? 0.f : y) - hudY()) <= hudHeight() / 2;
    }
    float uiY() const {
        if (preview)
            return -.093f * depth();
        return y - std::min(videoHeight() * .5f + .145f * depth(), .42f * depth()) + .20f * depth();
    }
    void layout() {
        buttons.clear();
        constexpr int dock[] = {ScreenTab, DesktopTab, Environment, StereoTab, Input,
                                Monitor,   Center,     Hide,        Exit};
        for (int i = 0; i < 9; ++i)
            buttons.push_back({dock[i], 7 + i * 132, 540, 128, 120});
        buttons.push_back({Handle, 425, 448, 350, 80});
        if (!tab)
            return;
        buttons.push_back({Close, 1004, 16, 92, 80});
        if (tab == ScreenTab) {
            buttons.push_back({Width, 356, 114, 690, 90});
            buttons.push_back({Distance, 356, 211, 690, 90});
            buttons.push_back({Defaults, 396, 318, 408, 90});
        } else if (tab == Environment) {
            constexpr int scenes[] = {Blossom, Stars, Sunset, Lake, Black, Room};
            for (int i = 0; i < 6; ++i)
                buttons.push_back({scenes[i], 116 + i * 162, 103, 158, 166});
            if (!room && scene && lightAvailable)
                buttons.push_back({Glow, 356, 294, 690, 96});
        } else if (tab == StereoTab) {
            buttons.push_back({Flat, 158, 109, 428, 95});
            buttons.push_back({Convert, 614, 109, 428, 95});
            buttons.push_back({Strength, 356, 224, 690, 90});
        } else if (tab == DesktopTab) {
            buttons.push_back({Independent, 839, 108, 233, 92});
            if (desktop.side == 2)
                buttons.push_back({Swap, 764, 218, 307, 92});
            for (int i = 0; i < 3; ++i) {
                buttons.push_back({One + i, 128 + i * 237, 108, 230, 92});
                if (desktop.cols > 1 && i < desktop.cols)
                    buttons.push_back({Focus1 + i, 128 + i * 318, 218, 307, 92});
            }
        } else if (tab == Input) {
            for (int i = 0; i < 3; ++i)
                buttons.push_back({i == 2 ? Aim : Mouse + i, 128 + i * 318, 104, 307, 90});
            buttons.push_back({Hands, 128, 208, 307, 90});
            if (aim)
                buttons.push_back({Gain, 356, 314, 690, 90});
        } else if (tab == Exit) {
            buttons.push_back({Cancel, 158, 280, 428, 108});
            buttons.push_back({Confirm, 614, 280, 428, 108});
        }
    }

    void cancel() {
        capture = remote = hover = 0;
        mx = my = -1;
        cursor = armed = previousDown = false;
    }
    void suspend() {
        cancel();
        menuHeld = false;
        neutral[0] = neutral[1] = false;
        hand = -1;
    }
    void center() {
        x = y = 0;
        reset = true;
        tab = 0;
        visible = true;
        cancel();
    }
    void activate(int id) {
        switch (id) {
        case Monitor:
            monitor = !monitor;
            monitorFailed = false;
            tab = 0;
            break;
        case Independent:
            if (desktop.side > 0) {
                desktop.local();
            } else {
                desktop.local();
                desktop.side = 1;
                stereo = aim = false;
            }
            break;
        case Swap:
            desktop.swapped = !desktop.swapped;
            desktop.focus = 0;
            break;
        case One:
        case Two:
        case Three:
            desktop.local(id - One + 1);
            if (desktop.cols > 1)
                stereo = aim = false;
            break;
        case Focus1:
        case Focus2:
        case Focus3:
            if (desktop.side == 2) desktop.owner = id - Focus1;
            desktop.focus = desktop.focus == id - Focus1 + 1 ? 0 : id - Focus1 + 1;
            break;
        case Room:
            if (canRoom)
                room = true;
            break;
        case Hands:
            if (canHands)
                preferHands = !preferHands;
            break;
        case Aim:
            aim = true;
            desktop.local();
            break;
        case Convert:
            desktop.local();
            stereo = true;
            break;
        case Flat:
            stereo = false;
            break;
        case DesktopTab:
        case StereoTab:
        case ScreenTab:
        case Environment:
        case Input:
        case Exit:
            tab = tab == id ? 0 : id;
            break;
        case Hide:
            visible = false;
            tab = 0;
            break;
        case Close:
        case Cancel:
            tab = 0;
            break;
        case Center:
            center();
            break;
        case Defaults:
            width = 100;
            distance = 20;
            center();
            break;
        case Blossom:
        case Sunset:
        case Lake:
        case Stars:
        case Black:
            room = false;
            scene = id == Black ? 0 : id == Stars ? 1 : 2 + id - Blossom;
            break;
        case Mouse:
        case Local:
            aim = false;
            mouse = id == Mouse;
            break;
        case Confirm:
            quit = true;
            break;
        }
    }

    void update(const Hand (&hands)[2], XrTime now, const XrPosef &plane, bool video) {
        const bool menu = hands[0].menu || hands[1].menu;
        if (menu && !menuHeld) {
            menuStart = now;
            longPress = false;
        }
        if (menu && !longPress && now - menuStart >= 800000000) {
            center();
            longPress = true;
        }
        if (!menu && menuHeld && !longPress) {
            if (tab)
                tab = 0;
            else
                visible = !visible;
        }
        const bool menuGesture = menu || menuHeld;
        menuHeld = menu;
        if (menuGesture) {
            cancel();
            neutral[0] = neutral[1] = false;
            return;
        }

        // Never transfer a held gesture between hands. A new hand must first
        // report a neutral sample, including after focus or tracking loss.
        if (hand < 0 || !hands[hand].valid) {
            suspend();
            hand = hands[1].valid ? 1 : hands[0].valid ? 0 : -1;
        }
        if (hand < 0)
            return;
        const int other = 1 - hand;
        // Prefer a hand pointing at a control over a parked controller.
        auto priority = [&](int i) {
            Point p;
            if (!intersect(hands[i].aim, plane, p))
                return 0;
            float u = (p.x - barX()) / barWidth() * 1200 + 600, v = (uiY() - p.y) / barWidth() * 1200 + 360;
            if (visible && u >= 0 && u < 1200 && v >= 0 && v < 720 && (tab || v >= 448))
                return 2;
            int px, py;
            return mapVideo(p.x - x, p.y - y, px, py) ? 1 : 0;
        };
        if (!previousDown && hands[other].valid && !hands[hand].trigger && !hands[hand].grip &&
            (hands[other].trigger || hands[other].grip || priority(other) > priority(hand))) {
            hand = other;
            armed = neutral[hand];
        }
        const auto &h = hands[hand];
        const bool down = h.trigger || h.grip;
        for (int i = 0; i < 2; ++i)
            neutral[i] = hands[i].valid && !hands[i].trigger && !hands[i].grip;
        if (!down)
            armed = true;
        if (locked()) {
            cursor = false;
            mx = my = -1;
            remote = armed && video ? (h.trigger ? 1 : h.grip ? 2 : 0) : 0;
            previousDown = down;
            return;
        }
        cursor = intersect(h.aim, plane, pointer);
        if (!cursor || !armed) {
            cancel();
            return;
        }

        layout();
        float u = (pointer.x - barX()) / barWidth() * 1200 + 600;
        float v = (uiY() - pointer.y) / barWidth() * 1200 + 360;
        hover = None;
        if (visible)
            for (const auto &b : buttons)
                if (b.contains(u, v))
                    hover = b.id;
        const bool ui = hitsMonitor(pointer) ||
                        (visible && ((u >= 0 && u < 1200 && v >= 530 && v < 720) || hover || tab));
        int px, py;
        bool onVideo = mapVideo(pointer.x - x, pointer.y - y, px, py) && video;
        bool pointerMode = mouse && !aim;
        const bool select = h.trigger || (preview && h.grip && (ui || capture));
        if (!previousDown && down) {
            if (ui && select) {
                capture = hover;
                grab = {pointer.x - x, pointer.y - y};
            } else if (!ui && onVideo && pointerMode) {
                if (desktop.side == 2) desktop.owner = px >= Desktop::sideTag;
                remote = h.trigger ? 1 : 2;
            } else if (!visible && h.trigger)
                visible = true;
        }
        if (capture && select) {
            if (capture == Handle) {
                x = std::clamp(pointer.x - grab.x, -.9f, .9f);
                y = std::clamp(pointer.y - grab.y, -.6f, .6f);
            }
            float p = std::clamp((u - 386) / 630, 0.f, 1.f);
            if (capture == Gain)
                gain = 2 + std::lround(p * 18);
            if (capture == Strength)
                strength = 5 + 5 * std::lround(p * 19);
            if (capture == Width)
                width = 65 + 5 * std::lround(p * 14);
            if (capture == Distance)
                distance = 15 + std::lround(p * 15);
            if (capture == Glow)
                glow = 5 * std::lround(p * 20);
        }
        if (capture && !select) {
            int id = capture;
            capture = 0;
            if (hover == id)
                activate(id);
        }
        if ((remote == 1 && !h.trigger) || (remote == 2 && !h.grip))
            remote = 0;
        mx = my = -1;
        // Never move or press on a different host surface during a drag.
        bool owns = desktop.side != 2 || (onVideo && desktop.owner == int(px >= Desktop::sideTag));
        if (remote && !owns) remote = 0;
        if (remote || (owns && pointerMode && onVideo && !ui && !previousDown && !down)) {
            mx = px;
            my = py;
        }
        previousDown = down;
        cursor = cursor &&
                 ((ui && std::abs(u - 600) < 1100 && std::abs(v - 360) < 950) || (onVideo && pointerMode) ||
                  capture || remote || (visible && std::abs(u - 600) < 900 && v > -300 && v < 950));
    }
    bool neutral[2]{};
};
} // namespace vplus
