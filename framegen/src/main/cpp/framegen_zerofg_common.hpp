#pragma once

#include <volk.h>
#include <vulkan/vulkan_core.h>
#include <zerofg/zerofg.h>

#include "framegen_pipeline.hpp"

#include <array>
#include <chrono>
#include <cstdint>
#include <memory>

namespace FramegenPipeline {

constexpr uint32_t kZeroFgFrameContextCount = 8;
static_assert(kZeroFgFrameContextCount <= 8, "ZeroFG requires frame_context_count <= 8");

constexpr int32_t kSwapchainModeMailbox = 0;
constexpr int32_t kSwapchainModeFifo = 1;

struct ZeroFgDeviceCaps {
    uint32_t effectiveApiVersion{VK_API_VERSION_1_1};
    bool synchronization2Enabled{false};
    bool shaderStorageImageExtendedFormatsEnabled{false};
    bool shaderFloat16Supported{false};
    bool shaderFloat16Enabled{false};
    VkPhysicalDeviceSubgroupProperties subgroupProps{};
    VkPhysicalDeviceSubgroupSizeControlProperties subgroupSizeControlProps{};
    bool subgroupSizeControlSupported{false};
    bool subgroupSizeControlEnabled{false};
    bool computeFullSubgroupsSupported{false};
    bool computeFullSubgroupsEnabled{false};
    bool maintenance4Supported{false};
    bool maintenance4Enabled{false};
};

struct SharedZeroFgConfig {
    int32_t backend{static_cast<int32_t>(Backend::kZeroFg)};
    int32_t multiplierMode{static_cast<int32_t>(MultiplierMode::k2x)};
    int32_t activeMultiplier{2};
    bool zeroPacerEnabled{true};
    int32_t sdrSwapchainMode{kSwapchainModeMailbox};
    int32_t hdrSwapchainMode{kSwapchainModeMailbox};
    int32_t outputFrameRate{0};
};

zerofg::Capabilities buildZeroFgCapabilities(const ZeroFgDeviceCaps& caps);
const char* zeroFgStatusName(zerofg::Status status);

std::unique_ptr<zerofg::Interpolator> createZeroFgInterpolator(
    VkInstance instance,
    VkPhysicalDevice physicalDevice,
    VkDevice device,
    const ZeroFgDeviceCaps& caps,
    uint32_t width,
    uint32_t height,
    VkFormat format,
    uint32_t frameContextCount,
    zerofg::Backend* outBackend,
    zerofg::Status* outStatus,
    PFN_vkGetInstanceProcAddr getInstanceProcAddr = nullptr);

int32_t activeMultiplierForMode(int32_t multiplierMode);
int32_t resolveZeroFgGenCount(int32_t multiplierMode, int32_t targetFps, double inputFpsEma);
std::array<float, 3> computeZeroFgPhases(int32_t genCount);

int64_t monotonicNowNs();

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

    void reset() noexcept;
    bool update(double dtNs) noexcept;
};

std::chrono::nanoseconds computeZeroPacerSlotInterval(
    bool pacerEnabled,
    int32_t totalFramesInBatch,
    int32_t targetFps,
    int32_t activeMult,
    double realIntervalEmaNs,
    double inputFpsEma);
int64_t pacePresenterFrame(std::chrono::steady_clock::time_point& nextPresentAt,
                           std::chrono::nanoseconds interval);

// Shared live configuration atomics consumed by both FramegenPipeline and PyrowaveVulkanDecoder.
int32_t getSharedBackend();
void setSharedBackend(int32_t backend);

int32_t getSharedMultiplierMode();
int32_t getSharedActiveMultiplier();
void setSharedMultiplierMode(int32_t mode);

bool isSharedZeroPacerEnabled();
void setSharedZeroPacerEnabled(bool enabled);

int32_t getSharedSdrSwapchainMode();
int32_t getSharedHdrSwapchainMode();
void setSharedSwapchainPresentModes(int32_t sdrMode, int32_t hdrMode);

int32_t getSharedOutputFrameRate();
void setSharedOutputFrameRate(int32_t fps);

uint64_t getSharedConfigEpoch();
void bumpSharedConfigEpoch();
SharedZeroFgConfig readSharedZeroFgConfig();

// Shared statistics bridge when PyroWave's in-device ZeroFG path is active.
void setPyrowaveZeroFgStatsActive(bool active);
bool isPyrowaveZeroFgStatsActive();
void updatePyrowaveZeroFgStats(const StatsSnapshot& snapshot);
bool tryReadPyrowaveZeroFgStats(StatsSnapshot& out);

} // namespace FramegenPipeline
