#include "../main/cpp/DepthPolicy.h"
#include <cassert>
#include <iostream>

int main() {
    using vplus::DepthPolicy;
    constexpr auto ms = DepthPolicy::ms;
    static_assert(ms == 1000000);
    DepthPolicy p;
    assert(p.hz() == 20 && p.width() == 1600 && p.height() == 900);
    int64_t time = 1000 * ms;
    auto step = [&](int gap, bool gpu = false, bool late = false) {
        time += gap * ms;
        return p.observe(time, 10 * ms, gpu, late);
    };
    for (int i = 0; i < 501; ++i)
        assert(!step(10, i % 10 == 0));
    assert(p.tier == 0);
    for (int i = 0; i < 100; ++i)
        step(10, true);
    assert(p.hz() == 10 && p.width() == 1600);
    for (int i = 0; i < 100; ++i)
        step(10, false, true);
    assert(p.hz() == 8 && p.width() == 1280 && p.height() == 720);
    for (int i = 0; i < 500; ++i)
        assert(!step(10));
    assert(p.tier == 2);
    for (int i = 0; i < 50; ++i)
        step(20);
    assert(!p.hz() && p.tier == 3);
    assert(!step(20, true, true));
    assert(DepthPolicy::confidence(time, 0) == 0);
    assert(DepthPolicy::confidence(time, time + 1) == 0);
    assert(DepthPolicy::confidence(time, time - 90 * ms) == 1);
    assert(DepthPolicy::confidence(time, time - 145 * ms) == .5f);
    assert(DepthPolicy::confidence(time, time - 200 * ms) == 0);
    std::cout << "Depth deadlines and adaptive tiers passed\n";
}
