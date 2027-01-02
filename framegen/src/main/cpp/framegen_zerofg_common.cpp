#include "framegen_zerofg_common.hpp"

#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <ctime>
#include <mutex>
#include <thread>

#define LOG_TAG "Framegen"
#define LOGW(...) ((void)__android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__))

namespace FramegenPipeline {
namespace {

std::atomic<int32_t> g_sharedBackend{static_cast<int32_t>(Backend::kZeroFg)};
std::atomic<int32_t> g_sharedMultiplierMode{static_cast<int32_t>(MultiplierMode::k2x)};
std::atomic<int32_t> g_sharedActiveMultiplier{2};
std::atomic<bool> g_sharedZeroPacerEnabled{true};
std::atomic<int32_t> g_sharedSdrSwapchainMode{kSwapchainModeMailbox};
std::atomic<int32_t> g_sharedHdrSwapchainMode{kSwapchainModeMailbox};
std::atomic<int32_t> g_sharedOutputFrameRate{0};
std::atomic<int32_t> g_sharedInternalWidth{864};
std::atomic<int32_t> g_sharedUpscaleMode{kUpscaleModeFsr1};
std::atomic<bool> g_sharedGlobalUpscaleEnabled{false};
std::atomic<uint64_t> g_sharedConfigEpoch{1};

std::atomic<bool> g_pyrowaveStatsActive{false};
std::mutex g_pyrowaveStatsMutex;
StatsSnapshot g_pyrowaveStatsSnapshot{};

bool isUnsetTimePoint(std::chrono::steady_clock::time_point value) {
    return value.time_since_epoch().count() == 0;
}

} // namespace

zerofg::Capabilities buildZeroFgCapabilities(const ZeroFgDeviceCaps& caps) {
    zerofg::Capabilities out{};
    out.effective_api_version = caps.effectiveApiVersion;
    out.synchronization2_enabled = caps.synchronization2Enabled;
    out.shader_storage_image_extended_formats_enabled =
        caps.shaderStorageImageExtendedFormatsEnabled;
    out.shader_float16_supported = caps.shaderFloat16Supported;
    out.shader_float16_enabled = caps.shaderFloat16Enabled;
    out.subgroup_size = caps.subgroupProps.subgroupSize;
    out.subgroup_supported_stages = caps.subgroupProps.supportedStages;
    out.subgroup_supported_operations = caps.subgroupProps.supportedOperations;
    out.subgroup_size_control_supported = caps.subgroupSizeControlSupported;
    out.subgroup_size_control_enabled = caps.subgroupSizeControlEnabled;
    out.compute_full_subgroups_supported = caps.computeFullSubgroupsSupported;
    out.compute_full_subgroups_enabled = caps.computeFullSubgroupsEnabled;
    out.subgroup_min_size = caps.subgroupSizeControlProps.minSubgroupSize;
    out.subgroup_max_size = caps.subgroupSizeControlProps.maxSubgroupSize;
    out.max_compute_workgroup_subgroups =
        caps.subgroupSizeControlProps.maxComputeWorkgroupSubgroups;
    out.required_subgroup_size_stages =
        caps.subgroupSizeControlProps.requiredSubgroupSizeStages;
    out.maintenance4_supported = caps.maintenance4Supported;
    out.maintenance4_enabled = caps.maintenance4Enabled;
    return out;
}

const char* zeroFgStatusName(zerofg::Status status) {
    switch (status) {
        case zerofg::Status::kSuccess: return "kSuccess";
        case zerofg::Status::kInvalidArgument: return "kInvalidArgument";
        case zerofg::Status::kUnsupported: return "kUnsupported";
        case zerofg::Status::kOutOfMemory: return "kOutOfMemory";
        case zerofg::Status::kVulkanError: return "kVulkanError";
    }
    return "kUnknown";
}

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
    PFN_vkGetInstanceProcAddr getInstanceProcAddr) {
    const PFN_vkGetInstanceProcAddr resolvedGipa =
        getInstanceProcAddr != nullptr ? getInstanceProcAddr : vkGetInstanceProcAddr;
    const zerofg::Backend candidates[] = {
        zerofg::Backend::kAuto,
        zerofg::Backend::kCompat,
    };
    zerofg::Status lastStatus = zerofg::Status::kUnsupported;
    for (zerofg::Backend candidate : candidates) {
        zerofg::CreateInfo info{};
        info.vulkan.instance = instance;
        info.vulkan.physical_device = physicalDevice;
        info.vulkan.device = device;
        info.vulkan.get_instance_proc_addr = resolvedGipa;
        info.mode = zerofg::Mode::kReallyZero;
        info.backend = candidate;
        info.frame_context_count = frameContextCount;
        info.capabilities = buildZeroFgCapabilities(caps);

        zerofg::Status createStatus = zerofg::Status::kSuccess;
        auto interp = zerofg::Interpolator::Create(info, &createStatus);
        if (!interp) {
            lastStatus = createStatus;
            LOGW("zerofg: Create(backend=%d) failed: %s",
                 static_cast<int>(candidate), zeroFgStatusName(createStatus));
            continue;
        }

        const zerofg::Status resizeStatus = interp->Resize(width, height, format, format);
        if (resizeStatus != zerofg::Status::kSuccess) {
            lastStatus = resizeStatus;
            LOGW("zerofg: Resize(%ux%u, fmt=%d, backend=%d) failed: %s",
                 width, height, static_cast<int>(format),
                 static_cast<int>(candidate), zeroFgStatusName(resizeStatus));
            continue;
        }

        if (outBackend != nullptr) {
            *outBackend = candidate;
        }
        if (outStatus != nullptr) {
            *outStatus = zerofg::Status::kSuccess;
        }
        return interp;
    }
    if (outStatus != nullptr) {
        *outStatus = lastStatus;
    }
    return nullptr;
}

int32_t activeMultiplierForMode(int32_t multiplierMode) {
    if (multiplierMode == static_cast<int32_t>(MultiplierMode::k3x)) {
        return 3;
    }
    if (multiplierMode == static_cast<int32_t>(MultiplierMode::k4x) ||
        multiplierMode == static_cast<int32_t>(MultiplierMode::kAdaptive)) {
        return 4;
    }
    return 2;
}

int32_t resolveZeroFgGenCount(int32_t multiplierMode, int32_t targetFps, double inputFpsEma) {
    switch (multiplierMode) {
        case static_cast<int32_t>(MultiplierMode::k3x):
            return 2;
        case static_cast<int32_t>(MultiplierMode::k4x):
            return 3;
        case static_cast<int32_t>(MultiplierMode::kAdaptive): {
            if (targetFps <= 0 || inputFpsEma <= 1.0) {
                return 1;
            }
            const double ratio = static_cast<double>(targetFps) / inputFpsEma;
            if (ratio < 1.25) {
                return 0;
            }
            return std::clamp(static_cast<int32_t>(std::lround(ratio)) - 1, 1, 3);
        }
        case static_cast<int32_t>(MultiplierMode::k2x):
        default:
            return 1;
    }
}

std::array<float, 3> computeZeroFgPhases(int32_t genCount) {
    if (genCount == 2) {
        return {1.0F / 3.0F, 2.0F / 3.0F, 0.0F};
    }
    if (genCount >= 3) {
        return {0.25F, 0.5F, 0.75F};
    }
    return {0.5F, 0.0F, 0.0F};
}

int64_t monotonicNowNs() {
    struct timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1'000'000'000LL + static_cast<int64_t>(ts.tv_nsec);
}

std::chrono::nanoseconds computeZeroPacerSlotInterval(
    bool pacerEnabled,
    int32_t totalFramesInBatch,
    int32_t targetFps,
    int32_t activeMult,
    double realIntervalEmaNs,
    double inputFpsEma) {
    return computeZeroPacerSlotIntervalPure(
        pacerEnabled, totalFramesInBatch, targetFps, activeMult, realIntervalEmaNs, inputFpsEma);
}

int64_t pacePresenterFrame(std::chrono::steady_clock::time_point& nextPresentAt,
                           std::chrono::nanoseconds interval) {
    if (interval <= std::chrono::nanoseconds::zero()) {
        nextPresentAt = {};
        return 0;
    }

    const auto lateResetThreshold = std::max(
        std::chrono::nanoseconds(1'500'000),
        interval / 4);
    const auto now = std::chrono::steady_clock::now();
    if (isUnsetTimePoint(nextPresentAt) ||
        (now > nextPresentAt && (now - nextPresentAt) > lateResetThreshold)) {
        nextPresentAt = now;
    }
    if (now < nextPresentAt) {
        std::this_thread::sleep_until(nextPresentAt);
    }

    const auto afterSleep = std::chrono::steady_clock::now();
    const int64_t monoNow = monotonicNowNs();
    const int64_t remainingNs = std::max<int64_t>(
        0,
        std::chrono::duration_cast<std::chrono::nanoseconds>(nextPresentAt - afterSleep).count());
    const int64_t targetTimestampNs = monoNow + remainingNs;
    if (afterSleep > nextPresentAt && (afterSleep - nextPresentAt) > lateResetThreshold) {
        nextPresentAt = afterSleep + interval;
    } else {
        nextPresentAt += interval;
    }
    return targetTimestampNs;
}

int32_t getSharedBackend() {
    return g_sharedBackend.load(std::memory_order_acquire);
}

void setSharedBackend(int32_t backend) {
    g_sharedBackend.store(backend, std::memory_order_release);
    bumpSharedConfigEpoch();
}

int32_t getSharedMultiplierMode() {
    return g_sharedMultiplierMode.load(std::memory_order_acquire);
}

int32_t getSharedActiveMultiplier() {
    return g_sharedActiveMultiplier.load(std::memory_order_acquire);
}

void setSharedMultiplierMode(int32_t mode) {
    g_sharedMultiplierMode.store(mode, std::memory_order_release);
    g_sharedActiveMultiplier.store(activeMultiplierForMode(mode), std::memory_order_release);
    bumpSharedConfigEpoch();
}

bool isSharedZeroPacerEnabled() {
    return g_sharedZeroPacerEnabled.load(std::memory_order_acquire);
}

void setSharedZeroPacerEnabled(bool enabled) {
    g_sharedZeroPacerEnabled.store(enabled, std::memory_order_release);
    bumpSharedConfigEpoch();
}

int32_t getSharedSdrSwapchainMode() {
    return g_sharedSdrSwapchainMode.load(std::memory_order_acquire);
}

int32_t getSharedHdrSwapchainMode() {
    return g_sharedHdrSwapchainMode.load(std::memory_order_acquire);
}

void setSharedSwapchainPresentModes(int32_t sdrMode, int32_t hdrMode) {
    g_sharedSdrSwapchainMode.store(
        sdrMode == kSwapchainModeFifo ? kSwapchainModeFifo : kSwapchainModeMailbox,
        std::memory_order_release);
    g_sharedHdrSwapchainMode.store(
        hdrMode == kSwapchainModeFifo ? kSwapchainModeFifo : kSwapchainModeMailbox,
        std::memory_order_release);
    bumpSharedConfigEpoch();
}

int32_t getSharedOutputFrameRate() {
    return g_sharedOutputFrameRate.load(std::memory_order_acquire);
}

void setSharedOutputFrameRate(int32_t fps) {
    g_sharedOutputFrameRate.store(std::max(0, fps), std::memory_order_release);
    bumpSharedConfigEpoch();
}

int32_t getSharedInternalWidth() {
    return g_sharedInternalWidth.load(std::memory_order_acquire);
}

void setSharedInternalWidth(int32_t internalWidth) {
    const int32_t clamped = std::clamp(internalWidth, 0, 3840);
    const int32_t prev = g_sharedInternalWidth.exchange(clamped, std::memory_order_acq_rel);
    if (prev != clamped) {
        bumpSharedConfigEpoch();
    }
}

int32_t getSharedUpscaleMode() {
    return g_sharedUpscaleMode.load(std::memory_order_acquire);
}

void setSharedUpscaleMode(int32_t upscaleMode) {
    const int32_t clamped =
        upscaleMode == kUpscaleModeBilinear ? kUpscaleModeBilinear :
        upscaleMode == kUpscaleModeSgsr1 ? kUpscaleModeSgsr1 :
        kUpscaleModeFsr1;
    const int32_t prev = g_sharedUpscaleMode.exchange(clamped, std::memory_order_acq_rel);
    if (prev != clamped) {
        bumpSharedConfigEpoch();
    }
}

bool isSharedGlobalUpscaleEnabled() {
    return g_sharedGlobalUpscaleEnabled.load(std::memory_order_acquire);
}

void setSharedGlobalUpscaleEnabled(bool enabled) {
    const bool prev = g_sharedGlobalUpscaleEnabled.exchange(enabled, std::memory_order_acq_rel);
    if (prev != enabled) {
        bumpSharedConfigEpoch();
    }
}

uint64_t getSharedConfigEpoch() {
    return g_sharedConfigEpoch.load(std::memory_order_acquire);
}

void bumpSharedConfigEpoch() {
    g_sharedConfigEpoch.fetch_add(1, std::memory_order_acq_rel);
}

SharedZeroFgConfig readSharedZeroFgConfig() {
    SharedZeroFgConfig cfg{};
    cfg.backend = g_sharedBackend.load(std::memory_order_acquire);
    cfg.multiplierMode = g_sharedMultiplierMode.load(std::memory_order_acquire);
    cfg.activeMultiplier = g_sharedActiveMultiplier.load(std::memory_order_acquire);
    cfg.zeroPacerEnabled = g_sharedZeroPacerEnabled.load(std::memory_order_acquire);
    cfg.sdrSwapchainMode = g_sharedSdrSwapchainMode.load(std::memory_order_acquire);
    cfg.hdrSwapchainMode = g_sharedHdrSwapchainMode.load(std::memory_order_acquire);
    cfg.outputFrameRate = g_sharedOutputFrameRate.load(std::memory_order_acquire);
    cfg.internalWidth = g_sharedInternalWidth.load(std::memory_order_acquire);
    cfg.upscaleMode = g_sharedUpscaleMode.load(std::memory_order_acquire);
    cfg.globalUpscaleEnabled = g_sharedGlobalUpscaleEnabled.load(std::memory_order_acquire);
    return cfg;
}

void setPyrowaveZeroFgStatsActive(bool active) {
    g_pyrowaveStatsActive.store(active, std::memory_order_release);
    if (!active) {
        std::lock_guard<std::mutex> lock(g_pyrowaveStatsMutex);
        g_pyrowaveStatsSnapshot = StatsSnapshot{};
    }
}

bool isPyrowaveZeroFgStatsActive() {
    return g_pyrowaveStatsActive.load(std::memory_order_acquire);
}

void updatePyrowaveZeroFgStats(const StatsSnapshot& snapshot) {
    std::lock_guard<std::mutex> lock(g_pyrowaveStatsMutex);
    g_pyrowaveStatsSnapshot = snapshot;
}

bool tryReadPyrowaveZeroFgStats(StatsSnapshot& out) {
    if (!g_pyrowaveStatsActive.load(std::memory_order_acquire)) {
        return false;
    }
    std::lock_guard<std::mutex> lock(g_pyrowaveStatsMutex);
    out = g_pyrowaveStatsSnapshot;
    return true;
}

} // namespace FramegenPipeline
