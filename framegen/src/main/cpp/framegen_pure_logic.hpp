#pragma once

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>

namespace FramegenPipeline {

struct PureExtent2D {
    uint32_t width{0};
    uint32_t height{0};
};

inline uint32_t alignDownPure(uint32_t value, uint32_t alignment) noexcept {
    if (alignment == 0) {
        return value;
    }
    return value - (value % alignment);
}

inline PureExtent2D computeInternalExtentPure(uint32_t streamWidth,
                                              uint32_t streamHeight,
                                              int32_t configuredWidth) noexcept {
    PureExtent2D extent{streamWidth, streamHeight};
    if (streamWidth == 0 || streamHeight == 0 || configuredWidth <= 0) {
        return extent;
    }

    constexpr uint32_t kExtentAlignment = 2;
    const uint32_t clampedWidth = static_cast<uint32_t>(std::clamp(configuredWidth, 320, 3840));
    if (clampedWidth >= streamWidth) {
        return extent;
    }

    const uint32_t internalWidth = alignDownPure(clampedWidth, kExtentAlignment);
    if (internalWidth >= kExtentAlignment && streamWidth > internalWidth) {
        const uint32_t scaledHeight = static_cast<uint32_t>(
            (static_cast<uint64_t>(streamHeight) * internalWidth +
             (static_cast<uint64_t>(streamWidth) / 2U)) /
            streamWidth);
        extent.width = internalWidth;
        extent.height = std::max(kExtentAlignment, alignDownPure(scaledHeight, kExtentAlignment));
    }
    return extent;
}

inline constexpr int32_t kPureUpscaleModeFsr1 = 0;
inline constexpr int32_t kPureUpscaleModeBilinear = 1;

// Decide whether PyroWave ZeroFG should apply FSR1 (EASU+RCAS) when upscaling
// interpolated frames from fgWidth to swapchainWidth.
// When ZeroFG already runs at >= native stream width (1x clarity on a higher-res
// display), real frames are linearly sampled to swapchain without RCAS sharpening;
// matching them with linear blit prevents alternating sharp/unsharpened frames.
inline bool shouldUsePyrowaveFsrUpscalePure(uint32_t streamWidth,
                                            uint32_t fgWidth,
                                            uint32_t swapchainWidth,
                                            int32_t upscaleMode) noexcept {
    if (fgWidth == 0 || swapchainWidth == 0 || fgWidth >= swapchainWidth) {
        return false;
    }
    if (upscaleMode == kPureUpscaleModeBilinear) {
        return false;
    }
    if (streamWidth > 0 && fgWidth >= streamWidth) {
        return false;
    }
    return true;
}

struct ArrivalIntervalFilter {
    static constexpr double kMinDtNs = 4'000'000.0;
    static constexpr double kMaxDtNs = 150'000'000.0;
    static constexpr double kInBandLowFactor = 0.70;
    static constexpr double kInBandHighFactor = 1.35;
    static constexpr double kSteadyKeepWeight = 0.85;
    static constexpr double kSteadyNewWeight = 0.15;
    static constexpr uint32_t kOutlierConfirmCount = 3;

    double emaNs{0.0};
    double inputFpsEma{0.0};
    int8_t outlierDir{0};
    uint32_t outlierStreak{0};
    uint64_t skippedCount{0};

    void reset() noexcept {
        *this = ArrivalIntervalFilter{};
    }

    bool update(double dtNs) noexcept {
        if (!(dtNs >= kMinDtNs && dtNs <= kMaxDtNs)) {
            outlierDir = 0;
            outlierStreak = 0;
            skippedCount += 1;
            return false;
        }
        if (emaNs <= 0.0) {
            emaNs = dtNs;
            inputFpsEma = 1'000'000'000.0 / emaNs;
            outlierDir = 0;
            outlierStreak = 0;
            return true;
        }
        const double low = emaNs * kInBandLowFactor;
        const double high = emaNs * kInBandHighFactor;
        if (dtNs >= low && dtNs <= high) {
            outlierDir = 0;
            outlierStreak = 0;
            emaNs = emaNs * kSteadyKeepWeight + dtNs * kSteadyNewWeight;
            inputFpsEma = 1'000'000'000.0 / emaNs;
            return true;
        }
        const int8_t dir = (dtNs < low) ? -1 : 1;
        if (dir == outlierDir) {
            outlierStreak += 1;
        } else {
            outlierDir = dir;
            outlierStreak = 1;
        }
        if (outlierStreak < kOutlierConfirmCount) {
            skippedCount += 1;
            return false;
        }
        emaNs = dtNs;
        inputFpsEma = 1'000'000'000.0 / emaNs;
        outlierDir = 0;
        outlierStreak = 0;
        return true;
    }
};

inline std::chrono::nanoseconds computeZeroPacerSlotIntervalPure(
    bool pacerEnabled,
    int32_t totalFramesInBatch,
    int32_t targetFps,
    int32_t activeMult,
    double realIntervalEmaNs,
    double inputFpsEma) noexcept {
    if (!pacerEnabled) {
        return std::chrono::nanoseconds::zero();
    }
    const int32_t safeN = std::max(1, totalFramesInBatch);
    double dtRealNs = realIntervalEmaNs;
    if (dtRealNs <= 0.0) {
        if (inputFpsEma > 1.0) {
            dtRealNs = 1'000'000'000.0 / inputFpsEma;
        } else if (targetFps > 0) {
            const int32_t safeMult = std::max(1, activeMult);
            dtRealNs = (1'000'000'000.0 * static_cast<double>(safeMult)) /
                       static_cast<double>(std::clamp(targetFps, 1, 240));
        } else {
            return std::chrono::nanoseconds::zero();
        }
    }
    const int64_t rawSlotNs = static_cast<int64_t>(dtRealNs / static_cast<double>(safeN));
    const int64_t minSlotNs = 1'000'000'000LL / 240; // ~4.17ms floor
    const int64_t maxSlotNs = 50'000'000LL;          // 50ms ceiling
    return std::chrono::nanoseconds(std::clamp(rawSlotNs, minSlotNs, maxSlotNs));
}

struct PaceStepResult {
    int64_t sleepNs{0};
    int64_t nextDeadlineNs{0};
    bool wasReset{false};
};

inline PaceStepResult computePaceStepPure(int64_t nowNs,
                                          int64_t prevDeadlineNs,
                                          int64_t intervalNs) noexcept {
    PaceStepResult out{};
    if (intervalNs <= 0) {
        out.nextDeadlineNs = 0;
        return out;
    }
    const int64_t lateResetThresholdNs = std::max<int64_t>(1'500'000LL, intervalNs / 4);
    int64_t targetNs = prevDeadlineNs;
    if (targetNs <= 0 || (nowNs > targetNs && (nowNs - targetNs) > lateResetThresholdNs)) {
        targetNs = nowNs;
        out.wasReset = true;
    }
    if (nowNs < targetNs) {
        out.sleepNs = targetNs - nowNs;
    }
    out.nextDeadlineNs = targetNs + intervalNs;
    return out;
}

} // namespace FramegenPipeline
