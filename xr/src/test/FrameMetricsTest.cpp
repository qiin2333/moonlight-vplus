#include "../main/cpp/FrameMetrics.h"
#include <cassert>
#include <iostream>
using namespace vplus;

int main() {
    Samples samples;
    assert(samples.p95() == -1);
    for (int i = 100; i > 0; --i)
        samples.add(i * 1000);
    assert(samples.p95() == 95);
    RenderBudget budget;
    int64_t time = 1;
    auto window = [&](int rate, int missed) {
        for (int i = 0; i < rate; ++i) {
            time += 1000000000LL / rate;
            budget.observe(time, i < missed);
        }
    };
    budget.observe(time, false);
    window(50, 10);
    assert(!budget.reduced);
    window(50, 0);
    window(50, 10);
    assert(!budget.reduced);
    window(50, 10);
    assert(budget.reduced && budget.size(1920) == 1536 && budget.size(1080) == 864);
    for (int w : {1920, 3838, 3840}) {
        int sum = 0;
        for (int i = 0; i < 3; ++i) {
            int x = budget.boundary(w * i / 3, w, budget.size(w));
            int end = budget.boundary(w * (i + 1) / 3, w, budget.size(w));
            assert(x == sum && end > x);
            sum += end - x;
        }
        assert(sum == budget.size(w));
    }
    for (int i = 0; i < 7; ++i)
        window(50, 0);
    assert(budget.reduced);
    window(50, 0);
    assert(!budget.reduced);
    for (int i = 0; i < 5; ++i)
        window(10, 10);
    assert(!budget.reduced);
    FrameMetrics m;
    m.reset();
    for (int i = 0; i <= 100; ++i) {
        m.sideFrames += i > 0 && i % 5 == 0;
        m.record(1 + 10000000LL * i, 10000000, i % 2 == 0, i % 10 == 0, 0, 1080, -1);
        m.work.add(2034000);
    }
    auto k = m.key;
    assert(k[22] == 20 && m.sideFrames == 0);
    assert(k[1] == 1 && k[2] == 50 && k[3] == 100 && k[4] == 100);
    assert(k[5] == 2034 && k[6] == -1 && k[7] == 0 && k[9] == 1080 && k[10] == 10);
    m.record(1030000001LL, 10000000, false, false, 1, 1080, -1);
    assert(m.slow == 1);
    m.reset();
    assert(m.previous == 0 && !m.slow && !m.work.count);
    std::cout << "Frame cadence, percentiles and render scale passed\n";
}
