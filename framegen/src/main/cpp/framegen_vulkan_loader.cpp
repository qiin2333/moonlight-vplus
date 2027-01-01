#include "framegen_vulkan_loader.hpp"

#include <adrenotools/driver.h>
#include <android/log.h>
#include <dlfcn.h>
#include <sys/stat.h>

#include <atomic>
#include <cstring>
#include <mutex>
#include <vector>

#define LOG_TAG "Framegen"
#define LOGI(...) ((void)__android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__))
#define LOGW(...) ((void)__android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__))
#define LOGE(...) ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))

namespace FramegenPipeline {
namespace {

std::recursive_mutex g_loaderMutex;
VulkanDriverConfigSnapshot g_config{};
std::atomic<uint64_t> g_configEpoch{1};
std::atomic<bool> g_restartRequired{false};

// Permanently cached loader handles: NEVER dlclose() a loaded Turnip driver in-process
// to avoid Mesa/Turnip teardown crashes.
void* g_systemLib = nullptr;
PFN_vkGetInstanceProcAddr g_systemGipa = nullptr;

bool g_turnipAttempted = false;
void* g_turnipLib = nullptr;
PFN_vkGetInstanceProcAddr g_turnipGipa = nullptr;
std::string g_loadedTurnipFullPath;
std::string g_loadedTurnipLabel;
std::string g_turnipLastError;

PFN_vkGetInstanceProcAddr g_activeVolkGipa = nullptr;

bool fileExists(const std::string& path) {
    if (path.empty()) {
        return false;
    }
    struct stat st{};
    return stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode) && st.st_size > 0;
}

bool dirExists(const std::string& path) {
    if (path.empty()) {
        return false;
    }
    std::string trimmed = path;
    while (trimmed.size() > 1 && trimmed.back() == '/') {
        trimmed.pop_back();
    }
    struct stat st{};
    return stat(trimmed.c_str(), &st) == 0 && S_ISDIR(st.st_mode);
}

bool ensureSystemLoaderLocked() {
    if (g_systemGipa != nullptr) {
        return true;
    }
    g_systemLib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (g_systemLib == nullptr) {
        LOGE("vk-loader: dlopen(libvulkan.so) failed: %s", dlerror());
        return false;
    }
    g_systemGipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(
        dlsym(g_systemLib, "vkGetInstanceProcAddr"));
    if (g_systemGipa == nullptr) {
        LOGE("vk-loader: dlsym(vkGetInstanceProcAddr) failed on system libvulkan.so");
        return false;
    }
    LOGI("vk-loader: system libvulkan.so ready gipa=%p", reinterpret_cast<void*>(g_systemGipa));
    return true;
}

std::string buildTurnipLabel(const VulkanDriverConfigSnapshot& cfg) {
    std::string label = cfg.customDriverLabel.empty() ? cfg.customDriverName : cfg.customDriverLabel;
    if (!cfg.customDriverVersion.empty()) {
        label += " ";
        label += cfg.customDriverVersion;
    }
    return label.empty() ? "Turnip" : label;
}

bool shouldUseTurnipForRole(const VulkanDriverConfigSnapshot& cfg, VulkanDriverRole role) {
    if (cfg.mode != VulkanDriverMode::kTurnip) {
        return false;
    }
    switch (role) {
        case VulkanDriverRole::kPyroWave:
        case VulkanDriverRole::kSelfTest:
            return true;
        case VulkanDriverRole::kMediaCodec:
            return cfg.scope == VulkanDriverScope::kPyroWaveAndMediaCodec;
    }
    return false;
}

} // namespace

std::string ensureTrailingSlash(std::string path) {
    if (!path.empty() && path.back() != '/') {
        path.push_back('/');
    }
    return path;
}

std::recursive_mutex& vulkanLoaderMutex() {
    return g_loaderMutex;
}

void configureVulkanDriver(int32_t mode,
                           int32_t scope,
                           const std::string& nativeLibDir,
                           const std::string& tmpLibDir,
                           const std::string& customDriverDir,
                           const std::string& customDriverName,
                           const std::string& customDriverLabel,
                           const std::string& customDriverVersion) {
    std::lock_guard<std::recursive_mutex> lock(g_loaderMutex);
    const VulkanDriverMode nextMode =
        mode == static_cast<int32_t>(VulkanDriverMode::kTurnip)
            ? VulkanDriverMode::kTurnip
            : VulkanDriverMode::kSystem;
    const VulkanDriverScope nextScope =
        scope == static_cast<int32_t>(VulkanDriverScope::kPyroWaveAndMediaCodec)
            ? VulkanDriverScope::kPyroWaveAndMediaCodec
            : VulkanDriverScope::kPyroWaveOnly;

    const std::string normNativeDir = ensureTrailingSlash(nativeLibDir);
    const std::string normTmpDir = ensureTrailingSlash(tmpLibDir);
    const std::string normDriverDir = ensureTrailingSlash(customDriverDir);

    const bool changed =
        g_config.mode != nextMode ||
        g_config.scope != nextScope ||
        g_config.nativeLibDir != normNativeDir ||
        g_config.tmpLibDir != normTmpDir ||
        g_config.customDriverDir != normDriverDir ||
        g_config.customDriverName != customDriverName ||
        g_config.customDriverLabel != customDriverLabel ||
        g_config.customDriverVersion != customDriverVersion;

    const std::string nextFullPath =
        (!normDriverDir.empty() && !customDriverName.empty())
            ? (normDriverDir + customDriverName)
            : std::string();

    if (g_turnipLib != nullptr && nextMode == VulkanDriverMode::kTurnip &&
        !nextFullPath.empty() && nextFullPath != g_loadedTurnipFullPath) {
        g_restartRequired.store(true, std::memory_order_release);
        LOGW("vk-loader: Turnip driver changed in-process (%s -> %s); restart required to load new .so",
             g_loadedTurnipFullPath.c_str(), nextFullPath.c_str());
    } else if (g_turnipLib == nullptr && !changed) {
        return;
    } else if (nextMode == VulkanDriverMode::kSystem) {
        g_restartRequired.store(false, std::memory_order_release);
    }

    if (!changed) {
        return;
    }

    g_config.mode = nextMode;
    g_config.scope = nextScope;
    g_config.nativeLibDir = normNativeDir;
    g_config.tmpLibDir = normTmpDir;
    g_config.customDriverDir = normDriverDir;
    g_config.customDriverName = customDriverName;
    g_config.customDriverLabel = customDriverLabel;
    g_config.customDriverVersion = customDriverVersion;

    // Allow retrying Turnip if no handle has been loaded yet and the user changed path/mode.
    if (g_turnipLib == nullptr) {
        g_turnipAttempted = false;
        g_turnipLastError.clear();
    }

    const uint64_t epoch = g_configEpoch.fetch_add(1, std::memory_order_acq_rel) + 1;
    g_config.configEpoch = epoch;

    LOGI("vk-loader: configured epoch=%llu mode=%s scope=%s hookDir=%s tmpDir=%s driver=%s%s label=\"%s\" ver=\"%s\"",
         static_cast<unsigned long long>(epoch),
         vulkanDriverModeName(g_config.mode),
         vulkanDriverScopeName(g_config.scope),
         g_config.nativeLibDir.c_str(),
         g_config.tmpLibDir.c_str(),
         g_config.customDriverDir.c_str(),
         g_config.customDriverName.c_str(),
         g_config.customDriverLabel.c_str(),
         g_config.customDriverVersion.c_str());
}

VulkanDriverConfigSnapshot getVulkanDriverConfigSnapshot() {
    std::lock_guard<std::recursive_mutex> lock(g_loaderMutex);
    return g_config;
}

uint64_t getVulkanDriverConfigEpoch() {
    return g_configEpoch.load(std::memory_order_acquire);
}

bool isTurnipRestartRequired() {
    return g_restartRequired.load(std::memory_order_acquire);
}

const char* vulkanDriverModeName(VulkanDriverMode mode) {
    return mode == VulkanDriverMode::kTurnip ? "turnip" : "system";
}

const char* vulkanDriverScopeName(VulkanDriverScope scope) {
    return scope == VulkanDriverScope::kPyroWaveAndMediaCodec
        ? "pyrowave_and_mediacodec"
        : "pyrowave_only";
}

const char* vulkanDriverSourceName(VulkanDriverSource source) {
    return source == VulkanDriverSource::kTurnip ? "Turnip" : "System";
}

const char* vulkanDriverRoleName(VulkanDriverRole role) {
    switch (role) {
        case VulkanDriverRole::kPyroWave: return "pyrowave";
        case VulkanDriverRole::kMediaCodec: return "mediacodec";
        case VulkanDriverRole::kSelfTest: return "selftest";
    }
    return "unknown";
}

VulkanLoaderResult acquireVulkanLoader(VulkanDriverRole role) {
    std::lock_guard<std::recursive_mutex> lock(g_loaderMutex);
    VulkanLoaderResult out{};
    out.configEpoch = g_config.configEpoch;
    out.restartRequired = g_restartRequired.load(std::memory_order_acquire);

    const bool wantTurnip = shouldUseTurnipForRole(g_config, role);
    if (!wantTurnip) {
        ensureSystemLoaderLocked();
        out.gipa = g_systemGipa;
        out.source = VulkanDriverSource::kSystem;
        out.sourceLabel = "System";
        return out;
    }

    // Reuse cached Turnip handle if already loaded (never dlclose Mesa/Turnip in-process).
    if (g_turnipLib != nullptr && g_turnipGipa != nullptr) {
        out.gipa = g_turnipGipa;
        out.source = VulkanDriverSource::kTurnip;
        out.sourceLabel = g_loadedTurnipLabel;
        if (out.restartRequired) {
            out.fallbackReason = "restart-required-for-new-driver";
        }
        return out;
    }

    std::string failReason;
    const std::string fullDriverPath = g_config.customDriverDir + g_config.customDriverName;
    if (g_config.customDriverDir.empty() || g_config.customDriverName.empty()) {
        failReason = "no-turnip-driver-imported";
    } else if (!fileExists(fullDriverPath)) {
        failReason = "driver-file-missing:" + g_config.customDriverName;
    } else if (g_config.nativeLibDir.empty() || !dirExists(g_config.nativeLibDir)) {
        failReason = "hook-dir-missing";
    } else if (!fileExists(g_config.nativeLibDir + "libhook_impl.so") ||
               !fileExists(g_config.nativeLibDir + "libmain_hook.so")) {
        failReason = "hook-so-missing-in-nativeLibDir";
    } else if (g_config.tmpLibDir.empty() || !dirExists(g_config.tmpLibDir)) {
        failReason = "tmp-dir-missing";
    } else if (g_turnipAttempted && !g_turnipLastError.empty()) {
        failReason = g_turnipLastError;
    } else {
        g_turnipAttempted = true;
        // Strip trailing slash for hookLibDir? Check hook_impl.cpp: android_create_namespace accepts both,
        // while driver.cpp explicitly does customDriverDir + customDriverName (requires trailing '/').
        // Pass normalized trailing-'/' paths consistently.
        LOGI("vk-loader: adrenotools_open_libvulkan role=%s tmp=%s hook=%s dir=%s name=%s",
             vulkanDriverRoleName(role),
             g_config.tmpLibDir.c_str(),
             g_config.nativeLibDir.c_str(),
             g_config.customDriverDir.c_str(),
             g_config.customDriverName.c_str());

        void* lib = adrenotools_open_libvulkan(
            RTLD_NOW | RTLD_LOCAL,
            ADRENOTOOLS_DRIVER_CUSTOM,
            g_config.tmpLibDir.c_str(),
            g_config.nativeLibDir.c_str(),
            g_config.customDriverDir.c_str(),
            g_config.customDriverName.c_str(),
            nullptr,
            nullptr);
        if (lib == nullptr) {
            const char* err = dlerror();
            failReason = std::string("adrenotools-open-failed") +
                (err != nullptr ? std::string(":") + err : std::string());
            g_turnipLastError = failReason;
            LOGE("vk-loader: %s", failReason.c_str());
        } else {
            auto gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(
                dlsym(lib, "vkGetInstanceProcAddr"));
            if (gipa == nullptr) {
                // Keep lib cached/leaked rather than dlclose() to avoid unsafe driver unload.
                g_turnipLib = nullptr;
                failReason = "turnip-gipa-null";
                g_turnipLastError = failReason;
                LOGE("vk-loader: dlsym(vkGetInstanceProcAddr) failed on Turnip handle");
            } else {
                g_turnipLib = lib;
                g_turnipGipa = gipa;
                g_loadedTurnipFullPath = fullDriverPath;
                g_loadedTurnipLabel = buildTurnipLabel(g_config);
                g_turnipLastError.clear();
                LOGI("vk-loader: Turnip loaded label=\"%s\" gipa=%p path=%s",
                     g_loadedTurnipLabel.c_str(),
                     reinterpret_cast<void*>(g_turnipGipa),
                     g_loadedTurnipFullPath.c_str());
                out.gipa = g_turnipGipa;
                out.source = VulkanDriverSource::kTurnip;
                out.sourceLabel = g_loadedTurnipLabel;
                return out;
            }
        }
    }

    LOGW("vk-loader: role=%s Turnip unavailable (%s); falling back to System libvulkan.so",
         vulkanDriverRoleName(role), failReason.c_str());
    ensureSystemLoaderLocked();
    out.gipa = g_systemGipa;
    out.source = VulkanDriverSource::kSystem;
    out.sourceLabel = "System";
    out.fallbackReason = failReason;
    return out;
}

PFN_vkGetInstanceProcAddr acquireSystemVulkanGipa() {
    std::lock_guard<std::recursive_mutex> lock(g_loaderMutex);
    if (!ensureSystemLoaderLocked()) {
        return nullptr;
    }
    return g_systemGipa;
}

bool activateGlobalVolk(const VulkanLoaderResult& loader) {
    if (loader.gipa == nullptr) {
        return false;
    }
    std::lock_guard<std::recursive_mutex> lock(g_loaderMutex);
    if (g_activeVolkGipa != nullptr && g_activeVolkGipa != loader.gipa) {
        LOGI("vk-loader: switching global volk gipa %p -> %p (source=%s)",
             reinterpret_cast<void*>(g_activeVolkGipa),
             reinterpret_cast<void*>(loader.gipa),
             vulkanDriverSourceName(loader.source));
        volkFinalize();
    }
    volkInitializeCustom(loader.gipa);
    g_activeVolkGipa = loader.gipa;
    return true;
}

VulkanDriverPropsInfo queryVulkanDriverProps(VkPhysicalDevice physicalDevice,
                                             uint32_t effectiveApiVersion,
                                             PFN_vkGetInstanceProcAddr gipa,
                                             VkInstance instance) {
    VulkanDriverPropsInfo info{};
    if (physicalDevice == VK_NULL_HANDLE || gipa == nullptr || instance == VK_NULL_HANDLE) {
        return info;
    }
    auto getProps2 = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties2>(
        gipa(instance, "vkGetPhysicalDeviceProperties2"));
    if (getProps2 == nullptr) {
        getProps2 = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties2>(
            gipa(instance, "vkGetPhysicalDeviceProperties2KHR"));
    }
    if (getProps2 == nullptr) {
        return info;
    }

    bool canQueryDriverProps = effectiveApiVersion >= VK_API_VERSION_1_2;
    if (!canQueryDriverProps) {
        auto enumExt = reinterpret_cast<PFN_vkEnumerateDeviceExtensionProperties>(
            gipa(instance, "vkEnumerateDeviceExtensionProperties"));
        if (enumExt != nullptr) {
            uint32_t count = 0;
            if (enumExt(physicalDevice, nullptr, &count, nullptr) == VK_SUCCESS && count > 0) {
                std::vector<VkExtensionProperties> exts(count);
                if (enumExt(physicalDevice, nullptr, &count, exts.data()) == VK_SUCCESS) {
                    for (const auto& ext : exts) {
                        if (std::strcmp(ext.extensionName, VK_KHR_DRIVER_PROPERTIES_EXTENSION_NAME) == 0) {
                            canQueryDriverProps = true;
                            break;
                        }
                    }
                }
            }
        }
    }
    if (!canQueryDriverProps) {
        return info;
    }

    VkPhysicalDeviceDriverProperties driverProps{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES,
        .pNext = nullptr,
    };
    VkPhysicalDeviceProperties2 props2{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2,
        .pNext = &driverProps,
    };
    getProps2(physicalDevice, &props2);
    info.driverName = driverProps.driverName;
    info.driverInfo = driverProps.driverInfo;
    return info;
}

} // namespace FramegenPipeline
