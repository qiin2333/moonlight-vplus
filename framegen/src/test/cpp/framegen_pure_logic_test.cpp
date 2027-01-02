#include "framegen_pure_logic.hpp"

#include <cmath>
#include <cstdlib>
#include <iostream>

namespace {

int g_failures = 0;

void check(bool condition, const char* msg) {
    if (!condition) {
        std::cerr << "FAIL: " << msg << "\n";
        g_failures++;
    }
}

void testInternalExtent() {
    using FramegenPipeline::computeInternalExtentPure;

    // 3408x2272 tablet at 50% (1704) -> 1704x1136
    auto e1 = computeInternalExtentPure(3408, 2272, 1704);
    check(e1.width == 1704 && e1.height == 1136, "3408x2272 @ 1704");

    // 3840x2160 @ 1920 -> 1920x1080
    auto e2 = computeInternalExtentPure(3840, 2160, 1920);
    check(e2.width == 1920 && e2.height == 1080, "4K @ 1920");

    // Native (configured >= streamWidth) -> unchanged
    auto e3 = computeInternalExtentPure(2560, 1440, 2560);
    check(e3.width == 2560 && e3.height == 1440, "native 1440p");

    // Unconfigured (<= 0) -> unchanged
    auto e4 = computeInternalExtentPure(1920, 1080, 0);
    check(e4.width == 1920 && e4.height == 1080, "unconfigured width");

    // Odd width aligns down to 2, floor clamp at 320
    auto e5 = computeInternalExtentPure(1920, 1080, 200);
    check(e5.width == 320 && e5.height == 180, "clamp min 320");
    auto e6 = computeInternalExtentPure(1920, 1080, 1281);
    check(e6.width == 1280 && (e6.height % 2) == 0, "even alignment");
}

void testPyrowaveFsrUpscaleDecision() {
    using FramegenPipeline::kPureUpscaleModeBilinear;
    using FramegenPipeline::kPureUpscaleModeFsr1;
    using FramegenPipeline::kPureUpscaleModeSgsr1;
    using FramegenPipeline::shouldUsePyrowaveDirectUpscalePure;
    using FramegenPipeline::shouldUsePyrowaveFsrUpscalePure;

    // 2K stream (2560) on 3408 tablet at 1x clarity (fg=2560): real frames also upscale now -> allow spatial upscale
    check(shouldUsePyrowaveFsrUpscalePure(2560, 2560, 3408, kPureUpscaleModeFsr1),
          "1x native clarity on high-res screen uses FSR1 with real-frame parity");
    check(shouldUsePyrowaveFsrUpscalePure(2560, 2560, 3408, kPureUpscaleModeSgsr1),
          "1x native clarity on high-res screen uses SGSR1 with real-frame parity");

    // 1080p stream (1920) on 3408 tablet at 1x clarity (fg=1920) -> allow spatial upscale
    check(shouldUsePyrowaveFsrUpscalePure(1920, 1920, 3408, kPureUpscaleModeFsr1),
          "1080p 1x on high-res screen uses FSR1");

    // 2K stream (2560) on 3408 tablet at 0.75x clarity (fg=1920) -> use FSR1 when enabled
    check(shouldUsePyrowaveFsrUpscalePure(2560, 1920, 3408, kPureUpscaleModeFsr1),
          "downscaled fg < streamWidth uses FSR1 when selected");

    // Explicit bilinear switch always disables FSR1/SGSR1
    check(!shouldUsePyrowaveFsrUpscalePure(2560, 1920, 3408, kPureUpscaleModeBilinear),
          "explicit bilinear disables FSR1");

    // Native 1:1 swapchain (fg == swapchain) -> no upscaling needed
    check(!shouldUsePyrowaveFsrUpscalePure(3408, 3408, 3408, kPureUpscaleModeFsr1),
          "native 1:1 swapchain skips FSR1");

    // PyroWave 1x direct upscale predicate
    check(shouldUsePyrowaveDirectUpscalePure(2560, 1440, 3408, 1917, true, kPureUpscaleModeSgsr1, false),
          "pyrowave 1x SGSR1 1440p->3408x1917 enabled");
    check(shouldUsePyrowaveDirectUpscalePure(1280, 720, 1920, 1080, true, kPureUpscaleModeFsr1, false),
          "pyrowave 1x FSR1 720p->1080p enabled");
    check(!shouldUsePyrowaveDirectUpscalePure(2560, 1440, 3408, 1917, false, kPureUpscaleModeSgsr1, false),
          "pyrowave 1x disabled when globalUpscaleEnabled=false");
    check(!shouldUsePyrowaveDirectUpscalePure(2560, 1440, 3408, 1917, true, kPureUpscaleModeBilinear, false),
          "pyrowave 1x disabled when mode=bilinear");
    check(!shouldUsePyrowaveDirectUpscalePure(2560, 1440, 3408, 1917, true, kPureUpscaleModeSgsr1, true),
          "pyrowave 1x skipped for native HDR Vivid");
    check(!shouldUsePyrowaveDirectUpscalePure(3408, 1917, 3408, 1917, true, kPureUpscaleModeSgsr1, false),
          "pyrowave 1x skipped at native 1:1 resolution");
    check(!shouldUsePyrowaveDirectUpscalePure(3840, 2160, 3408, 1917, true, kPureUpscaleModeSgsr1, false),
          "pyrowave 1x skipped when downsampling");
    check(!shouldUsePyrowaveDirectUpscalePure(2560, 1440, 2568, 1448, true, kPureUpscaleModeSgsr1, false),
          "pyrowave 1x skipped within <16px alignment delta");
}

void testArrivalIntervalFilter() {
    using FramegenPipeline::ArrivalIntervalFilter;

    ArrivalIntervalFilter f{};
    // Reject out-of-range dt (<4ms or >150ms)
    check(!f.update(1'000'000.0), "reject <4ms");
    check(!f.update(200'000'000.0), "reject >150ms");
    check(f.skippedCount == 2, "skippedCount increments");

    // Seed at 60fps (16.666ms)
    check(f.update(16'666'667.0), "seed 60fps");
    check(std::fabs(f.inputFpsEma - 60.0) < 0.1, "initial fps ~60");

    // Single frame drop spike (33.3ms) rejected without polluting EMA
    check(!f.update(33'333'333.0), "reject single 33ms outlier");
    check(std::fabs(f.inputFpsEma - 60.0) < 0.1, "EMA preserved after single outlier");

    // Sustained switch to 30fps (3 consecutive outliers) re-locks EMA
    check(!f.update(33'333'333.0), "outlier 2 of 3");
    check(f.update(33'333'333.0), "outlier 3 confirms 30fps");
    check(std::fabs(f.inputFpsEma - 30.0) < 0.2, "EMA re-locked to 30fps");
}

void testZeroPacerAndPaceStep() {
    using FramegenPipeline::computePaceStepPure;
    using FramegenPipeline::computeZeroPacerSlotIntervalPure;

    // Pacer disabled -> 0
    check(computeZeroPacerSlotIntervalPure(false, 2, 120, 2, 16'666'667.0, 60.0).count() == 0,
          "disabled pacer returns 0");

    // 60fps 2x -> ~8.33ms slot
    const auto slot = computeZeroPacerSlotIntervalPure(true, 2, 120, 2, 16'666'667.0, 60.0);
    check(slot.count() >= 8'300'000 && slot.count() <= 8'350'000, "60fps 2x slot ~8.33ms");

    // Pace step: initial call resets deadline to now + interval with 0 sleep
    auto s1 = computePaceStepPure(100'000'000, 0, 8'333'333);
    check(s1.wasReset && s1.sleepNs == 0 && s1.nextDeadlineNs == 108'333'333, "initial pace step");

    // Early arrival -> sleeps remaining time
    auto s2 = computePaceStepPure(103'333'333, s1.nextDeadlineNs, 8'333'333);
    check(!s2.wasReset && s2.sleepNs == 5'000'000 && s2.nextDeadlineNs == 116'666'666, "early pace step");

    // Very late arrival (> interval/4) -> resets deadline to now + interval
    auto s3 = computePaceStepPure(130'000'000, s2.nextDeadlineNs, 8'333'333);
    check(s3.wasReset && s3.sleepNs == 0 && s3.nextDeadlineNs == 138'333'333, "late pace reset");
}

void testSgsrConstantsAndDispatch() {
    using FramegenPipeline::buildSgsrPushConstantsPure;
    using FramegenPipeline::computeSgsrDispatchGroupCountPure;
    using FramegenPipeline::kPureUpscaleModeSgsr1;
    using FramegenPipeline::shouldUsePyrowaveFsrUpscalePure;

    // 1440p -> 3408x1917 tablet
    const auto pc = buildSgsrPushConstantsPure(2560, 1440, 3408, 1917);
    check(std::fabs(pc.viewportInfo[0] - (1.0F / 2560.0F)) < 1e-7F, "sgsr invSrcW");
    check(std::fabs(pc.viewportInfo[1] - (1.0F / 1440.0F)) < 1e-7F, "sgsr invSrcH");
    check(std::fabs(pc.viewportInfo[2] - 2560.0F) < 1e-3F, "sgsr srcW");
    check(std::fabs(pc.viewportInfo[3] - 1440.0F) < 1e-3F, "sgsr srcH");
    check(pc.dstSize[0] == 3408 && pc.dstSize[1] == 1917, "sgsr dstSize");
    check(std::fabs(pc.edgeThreshold - (8.0F / 255.0F)) < 1e-6F, "sgsr default edgeThreshold 8/255");
    check(std::fabs(pc.edgeSharpness - 2.0F) < 1e-6F, "sgsr default edgeSharpness 2.0");
    check(computeSgsrDispatchGroupCountPure(3408) == 426, "sgsr dispatch X (3408/8)");
    check(computeSgsrDispatchGroupCountPure(1917) == 240, "sgsr dispatch Y (ceil(1917/8))");
    check(shouldUsePyrowaveFsrUpscalePure(2560, 1920, 3408, kPureUpscaleModeSgsr1),
          "pyrowave downscaled fg uses SGSR1 when selected");
}

} // namespace

int main() {
    testInternalExtent();
    testPyrowaveFsrUpscaleDecision();
    testArrivalIntervalFilter();
    testZeroPacerAndPaceStep();
    testSgsrConstantsAndDispatch();
    if (g_failures > 0) {
        std::cerr << g_failures << " test(s) failed\n";
        return EXIT_FAILURE;
    }
    std::cout << "framegen_pure_logic_tests: ALL PASSED\n";
    return EXIT_SUCCESS;
}
