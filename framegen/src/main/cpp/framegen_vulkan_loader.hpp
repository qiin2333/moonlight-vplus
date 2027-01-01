#pragma once

#include <volk.h>
#include <vulkan/vulkan_core.h>

#include <cstdint>
#include <mutex>
#include <string>

namespace FramegenPipeline {

enum class VulkanDriverMode : int32_t {
    kSystem = 0,
    kTurnip = 1,
};

enum class VulkanDriverScope : int32_t {
    kPyroWaveOnly = 0,
    kPyroWaveAndMediaCodec = 1,
};

enum class VulkanDriverRole : int32_t {
    kPyroWave = 0,
    kMediaCodec = 1,
    kSelfTest = 2,
};

enum class VulkanDriverSource : int32_t {
    kSystem = 0,
    kTurnip = 1,
};

struct VulkanDriverConfigSnapshot {
    VulkanDriverMode mode{VulkanDriverMode::kSystem};
    VulkanDriverScope scope{VulkanDriverScope::kPyroWaveOnly};
    std::string nativeLibDir;
    std::string tmpLibDir;
    std::string customDriverDir;
    std::string customDriverName;
    std::string customDriverLabel;
    std::string customDriverVersion;
    uint64_t configEpoch{1};
};

struct VulkanLoaderResult {
    PFN_vkGetInstanceProcAddr gipa{nullptr};
    VulkanDriverSource source{VulkanDriverSource::kSystem};
    std::string sourceLabel{"System"};
    std::string fallbackReason;
    uint64_t configEpoch{1};
    bool restartRequired{false};
};

struct VulkanDriverPropsInfo {
    std::string driverName;
    std::string driverInfo;
};

// Ensures a directory path ends with '/' when non-empty (required by libadrenotools
// because driver.cpp concatenates customDriverDir + customDriverName directly).
std::string ensureTrailingSlash(std::string path);

// Thread-safe mutex guarding process-wide volk global table reinitialization.
// Hold this across volkInitializeCustom/volkLoadInstance/vkCreateDevice/volkLoadDevice
// initialization bursts when multiple Vulkan contexts may initialize in sequence.
std::recursive_mutex& vulkanLoaderMutex();

void configureVulkanDriver(int32_t mode,
                           int32_t scope,
                           const std::string& nativeLibDir,
                           const std::string& tmpLibDir,
                           const std::string& customDriverDir,
                           const std::string& customDriverName,
                           const std::string& customDriverLabel,
                           const std::string& customDriverVersion);

VulkanDriverConfigSnapshot getVulkanDriverConfigSnapshot();
uint64_t getVulkanDriverConfigEpoch();
bool isTurnipRestartRequired();

const char* vulkanDriverModeName(VulkanDriverMode mode);
const char* vulkanDriverScopeName(VulkanDriverScope scope);
const char* vulkanDriverSourceName(VulkanDriverSource source);
const char* vulkanDriverRoleName(VulkanDriverRole role);

// Acquires (and caches permanently; never dlcloses Turnip) the Vulkan loader handle
// appropriate for the requested role under current config.
VulkanLoaderResult acquireVulkanLoader(VulkanDriverRole role);

// Returns system libvulkan.so's vkGetInstanceProcAddr without touching global volk.
// Used by the isolated System Vulkan 1.1 AHB Producer in dual-driver bridge mode.
PFN_vkGetInstanceProcAddr acquireSystemVulkanGipa();

// Activates global volk pointers for the supplied loader. Caller should hold
// vulkanLoaderMutex() if creating instances/devices immediately afterward.
bool activateGlobalVolk(const VulkanLoaderResult& loader);

// Queries VkPhysicalDeviceDriverProperties when supported (Vulkan 1.2+ or
// VK_KHR_driver_properties). Safe to call on Vulkan 1.1 drivers.
VulkanDriverPropsInfo queryVulkanDriverProps(VkPhysicalDevice physicalDevice,
                                             uint32_t effectiveApiVersion,
                                             PFN_vkGetInstanceProcAddr gipa,
                                             VkInstance instance);

} // namespace FramegenPipeline
