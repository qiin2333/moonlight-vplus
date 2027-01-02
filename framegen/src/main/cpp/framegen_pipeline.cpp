#include "framegen_pipeline.hpp"
#include "framegen_ahb_producer.hpp"
#include "framegen_vulkan_loader.hpp"
#include "framegen_zerofg_common.hpp"

#include <android/data_space.h>
#include <android/log.h>
#include <sys/system_properties.h>
#include <volk.h>
#include <vulkan/vulkan_core.h>

#include <lsfg_3_1.hpp>
#include <zerofg/zerofg.h>

#include "extract/extract.hpp"
#include "extract/trans.hpp"
#include "fsr_upscaler.hpp"
#include "sgsr_upscaler.hpp"
#include "pyrowave_hdr_metadata.h"
#include "pyrowave_hdr_presentation.hpp"

#include "yuv_to_rgba.comp.spv.h"
#include "yuv_to_rgba16f.comp.spv.h"
#include "yuv_to_rgb10a2.comp.spv.h"
#include "pyrowave_yuv_to_rgba.comp.spv.h"
#include "pyrowave_yuv_to_rgba16f.comp.spv.h"

#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <condition_variable>
#include <cstdlib>
#include <deque>
#include <dlfcn.h>
#include <cstring>
#include <ctime>
#include <cmath>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

#define LOG_TAG "Framegen"
#define LOGI(...) ((void)__android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__))
#define LOGW(...) ((void)__android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__))
#define LOGE(...) ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))

#ifndef WINDOW_FORMAT_RGBA_FP16
#define WINDOW_FORMAT_RGBA_FP16 0x16
#endif

namespace FramegenPipeline {
namespace {

constexpr int32_t kHdrModeSdr = 0;
constexpr int32_t kHdrModeHdr10 = 1;
constexpr int32_t kHdrModeHlg = 2;

constexpr int32_t kDataspaceSrgbFull = static_cast<int32_t>(ADATASPACE_SRGB);
constexpr int32_t kDataspaceBt2020HlgFull = static_cast<int32_t>(ADATASPACE_BT2020_HLG);
constexpr int32_t kDataspaceBt2020HlgLimited = static_cast<int32_t>(ADATASPACE_BT2020_ITU_HLG);
constexpr int32_t kDataspaceBt2020PqFull = static_cast<int32_t>(ADATASPACE_BT2020_PQ);
constexpr int32_t kDataspaceBt2020PqLimited = static_cast<int32_t>(ADATASPACE_BT2020_ITU_PQ);

enum class ProbeState : uint8_t {
    kUninitialized = 0,
    kReady,
    kUnsupported,
};

enum class ContextBootState : uint8_t {
    kUninitialized = 0,
    kReady,
    kFailed,
};

int32_t hdrDataspaceForMode(int32_t hdrMode, bool /*fullRange*/) {
    // GPU YUV->RGB shaders (yuv_to_rgb10a2 / yuv_to_rgba16f) already expand limited-range
    // YUV into full-range [0, 1] RGB via VK_SAMPLER_YCBCR_RANGE_ITU_NARROW. Always declare
    // full-range PQ/HLG dataspace on RGB10A2/FP16 outputs (ITU_PQ triggers EINVAL on Android 13).
    if (hdrMode == kHdrModeHlg) {
        return kDataspaceBt2020HlgFull;
    }
    if (hdrMode == kHdrModeHdr10) {
        return kDataspaceBt2020PqFull;
    }
    return kDataspaceSrgbFull;
}

struct AhbDeleter {
    void operator()(AHardwareBuffer* buffer) const {
        if (buffer != nullptr) {
            AHardwareBuffer_release(buffer);
        }
    }
};

using AhbPtr = std::unique_ptr<AHardwareBuffer, AhbDeleter>;

struct DecoderAhbImport {
    AhbPtr ahb;
    AHardwareBuffer* key{nullptr};
    VkImage image{VK_NULL_HANDLE};
    VkDeviceMemory memory{VK_NULL_HANDLE};
    VkImageView view{VK_NULL_HANDLE};
    uint32_t width{0};
    uint32_t height{0};
    uint32_t stride{0};
    uint64_t externalFormat{0};
    uint64_t allocationSize{0};
    uint32_t memoryTypeBits{0};
    uint64_t lastUse{0};
    bool layoutInitialized{false};
};

struct VulkanContext {
    VkInstance instance{VK_NULL_HANDLE};
    VkPhysicalDevice physicalDevice{VK_NULL_HANDLE};
    VkDevice device{VK_NULL_HANDLE};
    VkQueue queue{VK_NULL_HANDLE};
    uint32_t queueFamilyIndex{UINT32_MAX};
    VkCommandPool cmdPool{VK_NULL_HANDLE};
    VkPhysicalDeviceMemoryProperties memProps{};

    // Driver loader provenance & isolated dispatch table (reserves Phase 2 dual-driver boundary).
    PFN_vkGetInstanceProcAddr gipa{nullptr};
    VolkDeviceTable deviceTable{};
    VulkanDriverSource driverSource{VulkanDriverSource::kSystem};
    std::string driverSourceLabel{"System"};
    std::string driverFallbackReason;
    bool driverRestartRequired{false};
    uint64_t driverConfigEpoch{1};
    std::string gpuName;
    std::string driverName;
    std::string driverInfo;
    bool coreVulkan13Ok{false};
    bool hasAhbExt{false};
    bool hasYcbcrExt{false};
    bool hasForeignExt{false};
    std::vector<std::string> missingMediaCodecExts;

    // Negotiated Vulkan 1.3 + ZeroFG capability facts (reflecting what is actually enabled).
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
    bool surfaceExtensionsEnabled{false};
    bool swapchainExtensionEnabled{false};
    bool colorSpaceExtensionEnabled{false};
    bool hdrMetadataExtensionEnabled{false};
    PFN_vkSetHdrMetadataEXT setHdrMetadataExt{nullptr};
    bool displayTimingEnabled{false};
    bool timestampQueriesSupported{false};
    float timestampPeriodNs{0.0F};

    ~VulkanContext() {
        if (device != VK_NULL_HANDLE) {
            if (cmdPool != VK_NULL_HANDLE) {
                vkDestroyCommandPool(device, cmdPool, nullptr);
            }
            vkDestroyDevice(device, nullptr);
        }
        if (instance != VK_NULL_HANDLE) {
            vkDestroyInstance(instance, nullptr);
        }
    }
};

struct ContextResources {
    AhbPtr input0;
    AhbPtr input1;
    AhbPtr realOutput;
    AhbPtr interpOutput;
    std::vector<AhbPtr> outputs;
    int32_t contextId{-1};
    uint32_t width{0};
    uint32_t height{0};
    uint32_t presentWidth{0};
    uint32_t presentHeight{0};
    float srcUvScaleX{1.0F};
    float srcUvScaleY{1.0F};
    bool hdrPassthrough{false};
    bool hdrFullRange{false};
    uint32_t ahbFormat{AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM};
    VkFormat vkFormat{VK_FORMAT_R8G8B8A8_UNORM};
    uint32_t presentAhbFormat{AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM};
    VkFormat presentVkFormat{VK_FORMAT_R8G8B8A8_UNORM};
    int32_t windowFormat{WINDOW_FORMAT_RGBA_8888};
    int32_t windowDataspace{kDataspaceSrgbFull};
    uint32_t bytesPerPixel{4};
    int32_t hdrMode{kHdrModeSdr};

    // 阶段 3.3a-iii.a：owned input AHB import 后的 VkImage / memory / view。
    // 这些资源跟 AHB 绑定，整个 framegen 生命周期内不变。
    VkDevice ownerDevice{VK_NULL_HANDLE};
    VkCommandPool ownerCmdPool{VK_NULL_HANDLE};
    VkImage input0Image{VK_NULL_HANDLE};
    VkDeviceMemory input0Memory{VK_NULL_HANDLE};
    VkImageView input0View{VK_NULL_HANDLE};
    VkImage input1Image{VK_NULL_HANDLE};
    VkDeviceMemory input1Memory{VK_NULL_HANDLE};
    VkImageView input1View{VK_NULL_HANDLE};
    VkImage realOutputImage{VK_NULL_HANDLE};
    VkDeviceMemory realOutputMemory{VK_NULL_HANDLE};
    VkImageView realOutputView{VK_NULL_HANDLE};
    VkImage interpOutputImage{VK_NULL_HANDLE};
    VkDeviceMemory interpOutputMemory{VK_NULL_HANDLE};
    VkImageView interpOutputView{VK_NULL_HANDLE};
    VkImage lsfgOutputImage{VK_NULL_HANDLE};
    VkDeviceMemory lsfgOutputMemory{VK_NULL_HANDLE};
    VkImageView lsfgOutputView{VK_NULL_HANDLE};
    VkImage fsrIntermediateImage{VK_NULL_HANDLE};
    VkDeviceMemory fsrIntermediateMemory{VK_NULL_HANDLE};
    VkImageView fsrIntermediateView{VK_NULL_HANDLE};

    // 阶段 3.3a-iii.a：YUV→RGBA compute pipeline（不含 ycbcr conversion；
    // conversion 与 decoder external format 绑定，要等首帧到达后才在 3.3a-iii.b 创建）。
    VkShaderModule shaderModule{VK_NULL_HANDLE};
    VkShaderModule presentShaderModule{VK_NULL_HANDLE};
    VkShaderModule upscaleShaderModule{VK_NULL_HANDLE};
    VkShaderModule upscaleRcasShaderModule{VK_NULL_HANDLE};

    // 阶段 3.3a-iii.b.1：首帧到达后才创建的 ycbcr conversion + descriptor 套件 + compute pipeline。
    // conversion 绑 decoder externalFormat，所以必须延后到第一帧才能建。
    uint64_t boundExternalFormat{0};
    VkSamplerYcbcrConversion ycbcrConversion{VK_NULL_HANDLE};
    VkSampler ycbcrSampler{VK_NULL_HANDLE};
    VkDescriptorSetLayout dsLayout{VK_NULL_HANDLE};
    VkPipelineLayout pipelineLayout{VK_NULL_HANDLE};
    VkPipeline pipeline{VK_NULL_HANDLE};
    VkPipeline presentPipeline{VK_NULL_HANDLE};

    // 阶段 3.3a-iii.b.2：descriptor pool + 2 个 ping-pong descriptor sets。
    // binding 1 (storage image dst) 在 pipeline 创建时一次性 pre-write 到 input0/input1View；
    // binding 0 (combined sampler src) 每次 dispatch 用本帧 decoder image view 覆盖。
    VkDescriptorPool dsPool{VK_NULL_HANDLE};
    VkDescriptorSet dsSets[3]{VK_NULL_HANDLE, VK_NULL_HANDLE, VK_NULL_HANDLE};
    VkSampler rgbaSampler{VK_NULL_HANDLE};
    VkDescriptorSetLayout upscaleDsLayout{VK_NULL_HANDLE};
    VkPipelineLayout upscalePipelineLayout{VK_NULL_HANDLE};
    VkPipeline upscalePipeline{VK_NULL_HANDLE};
    VkPipeline upscaleRcasPipeline{VK_NULL_HANDLE};
    VkDescriptorPool upscaleDsPool{VK_NULL_HANDLE};
    VkDescriptorSet upscaleDsSet{VK_NULL_HANDLE};
    VkDescriptorSet upscaleRcasDsSet{VK_NULL_HANDLE};
    VkCommandBuffer upscaleCmd{VK_NULL_HANDLE};
    VkFence upscaleFence{VK_NULL_HANDLE};
    uint32_t pingPongIndex{0};
    uint64_t dispatchCount{0};
    uint64_t lsfgPresentCount{0};
    bool inputInitialized[2]{false, false};
    uint64_t inputSequence[2]{0, 0};
    bool usingDualDriverBridge{false};
    bool bridgeLinearEnabled{true};
    uint64_t ownedAhbUsage{0};
    bool inputNeedsForeignAcquire[2]{false, false};
    bool realOutputNeedsForeignAcquire{false};
    int64_t lastBridgeMs{-1};
    bool usingZeroFg{false};
    bool pureUpscaleOnly{false};
    std::unique_ptr<zerofg::Interpolator> zerofgInterpolator;
    zerofg::Backend zerofgBackend{zerofg::Backend::kAuto};
    VkCommandBuffer zerofgCmd{VK_NULL_HANDLE};
    VkFence zerofgFence{VK_NULL_HANDLE};
    bool zerofgOutputInitialized{false};
    uint32_t zerofgFrameContextIndex{0};
    // ZeroFG hard-caps create_info.frame_context_count at 8 (zerofg.cc:25);
    // 8 slots still satisfies >= maxInFlight(6) + 2 for MAILBOX minImageCount+6.
    static constexpr uint32_t kZeroFgFrameContextCount = 8;
    static_assert(kZeroFgFrameContextCount <= 8, "ZeroFG requires frame_context_count <= 8");
    struct GpuSubmitSlot {
        VkCommandBuffer cmd{VK_NULL_HANDLE};
        VkFence inFlightFence{VK_NULL_HANDLE};
        VkSemaphore acquireSem{VK_NULL_HANDLE};
        bool submitted{false};
        bool queryPending{false};
        bool isInterp{false};
        uint8_t readInputMask{0};
        bool readRealOutput{false};
    };
    GpuSubmitSlot submitSlots[kZeroFgFrameContextCount]{};
    uint32_t submitSlotIndex{0};
    VkQueryPool gpuQueryPool{VK_NULL_HANDLE};
    double lastGpuInterpMs{-1.0};
    VkCommandBuffer dispatchCmd{VK_NULL_HANDLE};
    VkFence dispatchFence{VK_NULL_HANDLE};
    std::vector<DecoderAhbImport> decoderImports;

    ~ContextResources() {
        if (ownerDevice == VK_NULL_HANDLE) {
            return;
        }
        for (auto& import : decoderImports) {
            if (import.view != VK_NULL_HANDLE) {
                vkDestroyImageView(ownerDevice, import.view, nullptr);
            }
            if (import.image != VK_NULL_HANDLE) {
                vkDestroyImage(ownerDevice, import.image, nullptr);
            }
            if (import.memory != VK_NULL_HANDLE) {
                vkFreeMemory(ownerDevice, import.memory, nullptr);
            }
        }
        decoderImports.clear();
        if (dispatchFence != VK_NULL_HANDLE) {
            vkDestroyFence(ownerDevice, dispatchFence, nullptr);
        }
        if (upscaleFence != VK_NULL_HANDLE) {
            vkDestroyFence(ownerDevice, upscaleFence, nullptr);
        }
        if (zerofgFence != VK_NULL_HANDLE) {
            vkDestroyFence(ownerDevice, zerofgFence, nullptr);
        }
        if (gpuQueryPool != VK_NULL_HANDLE) {
            vkDestroyQueryPool(ownerDevice, gpuQueryPool, nullptr);
        }
        for (auto& slot : submitSlots) {
            if (slot.inFlightFence != VK_NULL_HANDLE) {
                vkDestroyFence(ownerDevice, slot.inFlightFence, nullptr);
                slot.inFlightFence = VK_NULL_HANDLE;
            }
            if (slot.acquireSem != VK_NULL_HANDLE) {
                vkDestroySemaphore(ownerDevice, slot.acquireSem, nullptr);
                slot.acquireSem = VK_NULL_HANDLE;
            }
            if (slot.cmd != VK_NULL_HANDLE && ownerCmdPool != VK_NULL_HANDLE) {
                vkFreeCommandBuffers(ownerDevice, ownerCmdPool, 1, &slot.cmd);
                slot.cmd = VK_NULL_HANDLE;
            }
        }
        if (zerofgCmd != VK_NULL_HANDLE && ownerCmdPool != VK_NULL_HANDLE) {
            vkFreeCommandBuffers(ownerDevice, ownerCmdPool, 1, &zerofgCmd);
        }
        zerofgInterpolator.reset();
        if (dispatchCmd != VK_NULL_HANDLE && ownerCmdPool != VK_NULL_HANDLE) {
            vkFreeCommandBuffers(ownerDevice, ownerCmdPool, 1, &dispatchCmd);
        }
        if (upscaleCmd != VK_NULL_HANDLE && ownerCmdPool != VK_NULL_HANDLE) {
            vkFreeCommandBuffers(ownerDevice, ownerCmdPool, 1, &upscaleCmd);
        }
        if (dsPool != VK_NULL_HANDLE) {
            // descriptor sets 自动随 pool 销毁。
            vkDestroyDescriptorPool(ownerDevice, dsPool, nullptr);
        }
        if (upscaleDsPool != VK_NULL_HANDLE) {
            vkDestroyDescriptorPool(ownerDevice, upscaleDsPool, nullptr);
        }
        if (pipeline != VK_NULL_HANDLE) {
            vkDestroyPipeline(ownerDevice, pipeline, nullptr);
        }
        if (presentPipeline != VK_NULL_HANDLE) {
            vkDestroyPipeline(ownerDevice, presentPipeline, nullptr);
        }
        if (upscalePipeline != VK_NULL_HANDLE) {
            vkDestroyPipeline(ownerDevice, upscalePipeline, nullptr);
        }
        if (upscaleRcasPipeline != VK_NULL_HANDLE) {
            vkDestroyPipeline(ownerDevice, upscaleRcasPipeline, nullptr);
        }
        if (pipelineLayout != VK_NULL_HANDLE) {
            vkDestroyPipelineLayout(ownerDevice, pipelineLayout, nullptr);
        }
        if (upscalePipelineLayout != VK_NULL_HANDLE) {
            vkDestroyPipelineLayout(ownerDevice, upscalePipelineLayout, nullptr);
        }
        if (dsLayout != VK_NULL_HANDLE) {
            vkDestroyDescriptorSetLayout(ownerDevice, dsLayout, nullptr);
        }
        if (upscaleDsLayout != VK_NULL_HANDLE) {
            vkDestroyDescriptorSetLayout(ownerDevice, upscaleDsLayout, nullptr);
        }
        if (ycbcrSampler != VK_NULL_HANDLE) {
            vkDestroySampler(ownerDevice, ycbcrSampler, nullptr);
        }
        if (rgbaSampler != VK_NULL_HANDLE) {
            vkDestroySampler(ownerDevice, rgbaSampler, nullptr);
        }
        if (ycbcrConversion != VK_NULL_HANDLE) {
            vkDestroySamplerYcbcrConversion(ownerDevice, ycbcrConversion, nullptr);
        }
        if (shaderModule != VK_NULL_HANDLE) {
            vkDestroyShaderModule(ownerDevice, shaderModule, nullptr);
        }
        if (presentShaderModule != VK_NULL_HANDLE) {
            vkDestroyShaderModule(ownerDevice, presentShaderModule, nullptr);
        }
        if (upscaleShaderModule != VK_NULL_HANDLE) {
            vkDestroyShaderModule(ownerDevice, upscaleShaderModule, nullptr);
        }
        if (upscaleRcasShaderModule != VK_NULL_HANDLE) {
            vkDestroyShaderModule(ownerDevice, upscaleRcasShaderModule, nullptr);
        }
        if (input0View != VK_NULL_HANDLE) {
            vkDestroyImageView(ownerDevice, input0View, nullptr);
        }
        if (input1View != VK_NULL_HANDLE) {
            vkDestroyImageView(ownerDevice, input1View, nullptr);
        }
        if (realOutputView != VK_NULL_HANDLE) {
            vkDestroyImageView(ownerDevice, realOutputView, nullptr);
        }
        if (interpOutputView != VK_NULL_HANDLE) {
            vkDestroyImageView(ownerDevice, interpOutputView, nullptr);
        }
        if (lsfgOutputView != VK_NULL_HANDLE) {
            vkDestroyImageView(ownerDevice, lsfgOutputView, nullptr);
        }
        if (fsrIntermediateView != VK_NULL_HANDLE) {
            vkDestroyImageView(ownerDevice, fsrIntermediateView, nullptr);
        }
        if (input0Image != VK_NULL_HANDLE) {
            vkDestroyImage(ownerDevice, input0Image, nullptr);
        }
        if (input1Image != VK_NULL_HANDLE) {
            vkDestroyImage(ownerDevice, input1Image, nullptr);
        }
        if (realOutputImage != VK_NULL_HANDLE) {
            vkDestroyImage(ownerDevice, realOutputImage, nullptr);
        }
        if (interpOutputImage != VK_NULL_HANDLE) {
            vkDestroyImage(ownerDevice, interpOutputImage, nullptr);
        }
        if (lsfgOutputImage != VK_NULL_HANDLE) {
            vkDestroyImage(ownerDevice, lsfgOutputImage, nullptr);
        }
        if (fsrIntermediateImage != VK_NULL_HANDLE) {
            vkDestroyImage(ownerDevice, fsrIntermediateImage, nullptr);
        }
        if (input0Memory != VK_NULL_HANDLE) {
            vkFreeMemory(ownerDevice, input0Memory, nullptr);
        }
        if (input1Memory != VK_NULL_HANDLE) {
            vkFreeMemory(ownerDevice, input1Memory, nullptr);
        }
        if (realOutputMemory != VK_NULL_HANDLE) {
            vkFreeMemory(ownerDevice, realOutputMemory, nullptr);
        }
        if (interpOutputMemory != VK_NULL_HANDLE) {
            vkFreeMemory(ownerDevice, interpOutputMemory, nullptr);
        }
        if (lsfgOutputMemory != VK_NULL_HANDLE) {
            vkFreeMemory(ownerDevice, lsfgOutputMemory, nullptr);
        }
        if (fsrIntermediateMemory != VK_NULL_HANDLE) {
            vkFreeMemory(ownerDevice, fsrIntermediateMemory, nullptr);
        }
    }
};

std::atomic<ProbeState> g_probeState{ProbeState::kUninitialized};
std::atomic<ContextBootState> g_contextBootState{ContextBootState::kUninitialized};
std::atomic<bool> g_ycbcrImportUnavailable{false};
std::atomic<int32_t> g_activePyrowaveDecoders{0};
std::atomic<int32_t> g_backend{static_cast<int32_t>(Backend::kZeroFg)};
std::atomic<bool> g_hdrEnabled{false};
std::atomic<int32_t> g_hdrMode{kHdrModeSdr};
std::atomic<bool> g_hdrFullRange{false};
std::atomic<int32_t> g_sdrSwapchainMode{kSwapchainModeMailbox};
std::atomic<int32_t> g_hdrSwapchainMode{kSwapchainModeMailbox};
std::mutex g_contextMutex;
moonlight::pyrowave::hdr_static_snapshot g_hdrMetadataSnapshot{};
std::mutex g_vkQueueMutex; // Leaf lock: serializes vkQueueSubmit and vkQueuePresentKHR on g_vk->queue.
std::unique_ptr<VulkanContext> g_vk;
std::unique_ptr<ContextResources> g_context;
std::unique_ptr<AhbProducer> g_ahbProducer;

// 阶段 3.3c：output AHB → SurfaceView 回贴目标窗口。
// 受 g_contextMutex 保护（与 dispatch 路径互斥）。本侧通过 ANativeWindow_release 归还。
ANativeWindow* g_outputWindow = nullptr;
int32_t g_outputWindowConfiguredW = 0;
int32_t g_outputWindowConfiguredH = 0;
int32_t g_outputWindowConfiguredFormat = 0;
int32_t g_outputWindowConfiguredDataspace = 0;
int32_t g_outputWindowHintedFps = 0;
bool g_outputWindowBuffersRequested = false;
std::atomic<uint64_t> g_presentCount{0};

struct SwapchainState {
    uint64_t epoch{0};
    ANativeWindow* window{nullptr};
    VkSurfaceKHR surface{VK_NULL_HANDLE};
    VkSwapchainKHR swapchain{VK_NULL_HANDLE};
    VkFormat format{VK_FORMAT_UNDEFINED};
    VkColorSpaceKHR colorSpace{VK_COLOR_SPACE_SRGB_NONLINEAR_KHR};
    VkExtent2D extent{};
    uint32_t windowWidth{0};
    uint32_t windowHeight{0};
    VkSurfaceTransformFlagBitsKHR preTransform{VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR};
    VkSurfaceTransformFlagBitsKHR currentTransform{VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR};
    bool suboptimalFromPreTransform{false};
    VkCompositeAlphaFlagBitsKHR compositeAlpha{VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR};
    VkPresentModeKHR presentMode{VK_PRESENT_MODE_FIFO_KHR};
    bool supportsStorage{false};
    bool supportsTransferDst{false};
    bool hdrMetaApplied{false};
    bool needsRecreate{false};
    bool failedForWindow{false};
    ANativeWindow* failedWindow{nullptr};
    uint32_t minImageCount{0};
    std::vector<VkImage> images;
    std::vector<VkImageView> views;
    std::vector<VkSemaphore> renderDoneSems;
    VkDescriptorPool rcasDsPool{VK_NULL_HANDLE};
    std::vector<VkDescriptorSet> rcasDsSets;
    VkImage fsrMidImage{VK_NULL_HANDLE};
    VkDeviceMemory fsrMidMemory{VK_NULL_HANDLE};
    VkImageView fsrMidView{VK_NULL_HANDLE};
    VkImage fallbackOutImage{VK_NULL_HANDLE};
    VkDeviceMemory fallbackOutMemory{VK_NULL_HANDLE};
    VkImageView fallbackOutView{VK_NULL_HANDLE};
    VkShaderModule rcasShaderModule{VK_NULL_HANDLE};
    VkPipeline rcasPipeline{VK_NULL_HANDLE};
    VkShaderModule sgsrShaderModule{VK_NULL_HANDLE};
    VkPipeline sgsrPipeline{VK_NULL_HANDLE};
    VkDescriptorSet easuInterpDs{VK_NULL_HANDLE};
    VkDescriptorSet easuInputDs[2]{VK_NULL_HANDLE, VK_NULL_HANDLE};
    VkDescriptorSet easuRealDs{VK_NULL_HANDLE};
    std::vector<VkDescriptorSet> sgsrInterpDsSets;
    std::vector<VkDescriptorSet> sgsrInputDsSets[2];
    std::vector<VkDescriptorSet> sgsrRealDsSets;
    std::chrono::steady_clock::time_point lastRecreateAttempt{};
};

SwapchainState g_swapchain;
std::atomic<uint64_t> g_activeSwapchainEpoch{0};
std::atomic<bool> g_swapchainNeedsRecreate{false};
std::atomic<bool> g_swapchainIgnoreSuboptimal{false};
std::atomic<uint64_t> g_swapchainAcquireTimeouts{0};
std::atomic<uint64_t> g_tuningEpoch{0};
std::atomic<uint64_t> g_appliedTuningEpoch{0};
std::atomic<uint32_t> g_swapchainMaxInFlight{2};
std::atomic<int64_t> g_lastDispatchAcqWaitMs{0};
std::atomic<int64_t> g_lastAcquireUs{0};
std::atomic<int64_t> g_lastSubmitUs{0};
std::atomic<int64_t> g_lastPresentUs{0};

struct VkPresentToken {
    VkQueue queue{VK_NULL_HANDLE};
    VkSwapchainKHR swapchain{VK_NULL_HANDLE};
    uint64_t epoch{0};
    uint32_t imageIndex{0};
    VkSemaphore waitSem{VK_NULL_HANDLE};
    VkPresentModeKHR presentMode{VK_PRESENT_MODE_FIFO_KHR};
    uint64_t sourceFrame{0};
    uint32_t sourceOrder{0};
    std::chrono::nanoseconds pacedInterval{0};
    std::string tag;
    std::chrono::steady_clock::time_point enqueuedAt{};
};

struct PresentFrame {
    ANativeWindow* window{nullptr};
    std::vector<uint8_t> rgba;
    int32_t width{0};
    int32_t height{0};
    int32_t displayWidth{0};
    int32_t displayHeight{0};
    uint32_t bytesPerPixel{4};
    uint64_t sourceFrame{0};
    uint32_t sourceOrder{0};
    std::chrono::nanoseconds pacedInterval{0};
    std::string tag;
};

struct LastPresentedFrame {
    ANativeWindow* window{nullptr};
    std::vector<uint8_t> rgba;
    int32_t width{0};
    int32_t height{0};
    int32_t displayWidth{0};
    int32_t displayHeight{0};
    uint32_t bytesPerPixel{4};
    uint64_t sourceFrame{0};
    uint32_t fallbackCount{0};
    std::chrono::steady_clock::time_point presentedAt{};
};

std::mutex g_presentMutex;
std::condition_variable g_presentCv;
std::condition_variable g_presentSlotCv;
std::deque<PresentFrame> g_presentQueue;
std::deque<VkPresentToken> g_vkPresentQueue;
uint32_t g_inFlightAcquired{0};
std::thread g_presentThread;
bool g_presentStop = false;
uint64_t g_presentEnqueued = 0;
uint64_t g_presentDropped = 0;
std::atomic<int32_t> g_presentQueueMax{2};
LastPresentedFrame g_lastPresentedFrame;

struct AdaptiveFramegenState {
    int64_t lastTimestampNs{0};
    std::chrono::steady_clock::time_point lastArrivalSteady{};
    double realIntervalEmaNs{0.0};
    double inputFpsEma{0.0};
    bool highInputBypass{false};
    uint32_t highInputFrames{0};
    uint32_t lowInputFrames{0};
    uint32_t slowLsfgFrames{0};
    uint32_t slowCooldownFrames{0};
    uint32_t cadenceBreakFrames{0};
    uint32_t interpSuppressFrames{0};
};

struct YuvToRgbaPushConstants {
    float srcUvScaleX{1.0F};
    float srcUvScaleY{1.0F};
};

std::atomic<int32_t> g_outputFrameRate{0};
std::atomic<int32_t> g_multiplierMode{static_cast<int32_t>(MultiplierMode::k2x)};
std::atomic<bool> g_zeroPacerEnabled{true};
std::atomic<int32_t> g_activeMultiplier{2};
std::atomic<int32_t> g_internalFramegenWidth{864};
std::atomic<int32_t> g_upscaleMode{kUpscaleModeFsr1};
std::atomic<bool> g_pureUpscaleOnly{false};

const char* upscaleModeName(int32_t mode) {
    switch (mode) {
        case kUpscaleModeBilinear: return "bilinear";
        case kUpscaleModeSgsr1: return "sgsr1";
        default: return "fsr1";
    }
}
std::atomic<int32_t> g_presentMode{0};
std::atomic<int32_t> g_slowLsfgThresholdMs{18};
std::atomic<bool> g_allowHighInputBypass{false};
AdaptiveFramegenState g_adaptive;

enum FramegenRuntimeMode : int32_t {
    kModeNormal = 0,
    kModeHighInputBypass = 1,
    kModeSlowCooldown = 2,
    kModeCadenceRecover = 3,
};

std::atomic<uint64_t> g_statsRealFrames{0};
std::atomic<uint64_t> g_statsInterpolatedFrames{0};
std::atomic<uint64_t> g_statsBypassFrames{0};
std::atomic<uint64_t> g_statsRealOnlyFrames{0};
std::atomic<uint64_t> g_statsPresenterDrops{0};
std::atomic<uint64_t> g_statsFallbackFrames{0};
std::atomic<int32_t> g_statsQueueDepth{0};
std::atomic<int32_t> g_statsInputFpsTenths{0};
std::atomic<int32_t> g_statsMode{kModeNormal};
std::atomic<int32_t> g_statsLastLsfgWaitMs{0};
std::atomic<int32_t> g_statsLastBlitMs{0};

std::mutex g_presentBufferPoolMutex;
std::vector<std::vector<uint8_t>> g_presentBufferPool;

constexpr uint64_t kFirstAvailableDeviceUuid = 0x1463ABACULL;
constexpr uint32_t kGenerationCount = 1; // 2x 插帧：每两帧之间生成 1 帧。
constexpr int64_t kSlowFrameMs = 16;
constexpr int64_t kSlowPresentMs = 8;
constexpr uint32_t kCadenceRecoverySuppressFrames = 1;
constexpr size_t kPresentBufferPoolMax = 3;
constexpr size_t kPresentBufferPoolMaxBytes = 96ULL * 1024ULL * 1024ULL;
constexpr bool kPreferHdrRgb10Present = true;

int64_t elapsedMs(std::chrono::steady_clock::time_point start,
                  std::chrono::steady_clock::time_point end) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(end - start).count();
}

std::chrono::nanoseconds presenterIntervalForTarget(int32_t targetFps) {
    if (!g_zeroPacerEnabled.load(std::memory_order_acquire)) {
        return std::chrono::nanoseconds::zero();
    }
    const bool useZeroFg =
        g_backend.load(std::memory_order_acquire) == static_cast<int32_t>(Backend::kZeroFg);
    if (!useZeroFg && targetFps < 90) {
        return std::chrono::nanoseconds::zero();
    }
    if (targetFps <= 0) {
        return std::chrono::nanoseconds::zero();
    }
    const int32_t clampedFps = std::clamp(targetFps, 1, 240);
    return std::chrono::nanoseconds(1'000'000'000LL / clampedFps);
}

bool isUnsetTimePoint(std::chrono::steady_clock::time_point value) {
    return value.time_since_epoch().count() == 0;
}

int32_t resolveZeroFgGenCountLocked(int32_t targetFps, double inputFpsEma) {
    return resolveZeroFgGenCount(
        g_multiplierMode.load(std::memory_order_acquire),
        targetFps,
        inputFpsEma);
}

std::chrono::nanoseconds computeZeroPacerSlotInterval(int32_t totalFramesInBatch,
                                                      int32_t targetFps) {
    return FramegenPipeline::computeZeroPacerSlotInterval(
        g_zeroPacerEnabled.load(std::memory_order_acquire),
        totalFramesInBatch,
        targetFps,
        g_activeMultiplier.load(std::memory_order_acquire),
        g_adaptive.realIntervalEmaNs,
        g_adaptive.inputFpsEma);
}

void recordPresentedStats(const std::string& tag, int64_t totalMs) {
    g_statsLastBlitMs.store(static_cast<int32_t>(std::clamp<int64_t>(totalMs, 0, 60'000)),
                            std::memory_order_release);
    if (tag.rfind("interp", 0) == 0) {
        g_statsInterpolatedFrames.fetch_add(1, std::memory_order_relaxed);
    } else if (tag == "real-bypass") {
        g_statsBypassFrames.fetch_add(1, std::memory_order_relaxed);
    } else if (tag == "real-fallback") {
        g_statsFallbackFrames.fetch_add(1, std::memory_order_relaxed);
    } else if (tag == "real") {
        g_statsRealOnlyFrames.fetch_add(1, std::memory_order_relaxed);
        g_statsRealFrames.fetch_add(1, std::memory_order_relaxed);
    } else if (tag == "real-pair") {
        g_statsRealFrames.fetch_add(1, std::memory_order_relaxed);
    } else {
        g_statsRealFrames.fetch_add(1, std::memory_order_relaxed);
    }
}

void recordPresentedFrame(const PresentFrame& frame, int64_t totalMs) {
    recordPresentedStats(frame.tag, totalMs);
}

const char* presentModeName(VkPresentModeKHR mode) {
    switch (mode) {
        case VK_PRESENT_MODE_IMMEDIATE_KHR: return "IMMEDIATE";
        case VK_PRESENT_MODE_MAILBOX_KHR: return "MAILBOX";
        case VK_PRESENT_MODE_FIFO_KHR: return "FIFO";
        case VK_PRESENT_MODE_FIFO_RELAXED_KHR: return "FIFO_RELAXED";
        case VK_PRESENT_MODE_SHARED_DEMAND_REFRESH_KHR: return "SHARED_DEMAND";
        case VK_PRESENT_MODE_SHARED_CONTINUOUS_REFRESH_KHR: return "SHARED_CONTINUOUS";
        default: return "UNKNOWN";
    }
}

bool hasInstanceExtension(const char* extName) {
    uint32_t extCount = 0;
    if (vkEnumerateInstanceExtensionProperties(nullptr, &extCount, nullptr) != VK_SUCCESS) {
        return false;
    }
    std::vector<VkExtensionProperties> exts(extCount);
    if (extCount > 0 &&
        vkEnumerateInstanceExtensionProperties(nullptr, &extCount, exts.data()) != VK_SUCCESS) {
        return false;
    }
    for (const auto& ext : exts) {
        if (std::strcmp(ext.extensionName, extName) == 0) {
            return true;
        }
    }
    return false;
}

void resetStats() {
    g_statsRealFrames.store(0, std::memory_order_release);
    g_statsInterpolatedFrames.store(0, std::memory_order_release);
    g_statsBypassFrames.store(0, std::memory_order_release);
    g_statsRealOnlyFrames.store(0, std::memory_order_release);
    g_statsPresenterDrops.store(0, std::memory_order_release);
    g_statsFallbackFrames.store(0, std::memory_order_release);
    g_statsQueueDepth.store(0, std::memory_order_release);
    g_statsInputFpsTenths.store(0, std::memory_order_release);
    g_statsMode.store(kModeNormal, std::memory_order_release);
    g_statsLastLsfgWaitMs.store(0, std::memory_order_release);
    g_statsLastBlitMs.store(0, std::memory_order_release);
}

void applyOutputWindowHintsLocked(bool requestBuffers) {
    if (g_outputWindow == nullptr) {
        return;
    }

    using SetFrameRateWithChangeStrategyFn =
        int32_t (*)(ANativeWindow*, float, int8_t, int8_t);
    static auto setFrameRateWithChangeStrategy =
        reinterpret_cast<SetFrameRateWithChangeStrategyFn>(
            dlsym(RTLD_DEFAULT, "ANativeWindow_setFrameRateWithChangeStrategy"));

    const int32_t targetFps = g_outputFrameRate.load(std::memory_order_acquire);
    if (targetFps > 0 && targetFps != g_outputWindowHintedFps &&
        setFrameRateWithChangeStrategy != nullptr) {
        constexpr int8_t kFrameRateCompatibilityFixedSource = 1;
        constexpr int8_t kChangeFrameRateAlways = 1;
        const int32_t rc = setFrameRateWithChangeStrategy(
            g_outputWindow,
            static_cast<float>(targetFps),
            kFrameRateCompatibilityFixedSource,
            kChangeFrameRateAlways);
        LOGI("stage3.3c: native window frame-rate hint fps=%d compat=FIXED_SOURCE rc=%d",
             targetFps, rc);
        if (rc == 0) {
            g_outputWindowHintedFps = targetFps;
        }
    }

    if (!requestBuffers || g_outputWindowBuffersRequested || g_swapchain.swapchain != VK_NULL_HANDLE) {
        return;
    }
    using TryAllocateBuffersFn = void (*)(ANativeWindow*);
    static auto tryAllocateBuffers =
        reinterpret_cast<TryAllocateBuffersFn>(
            dlsym(RTLD_DEFAULT, "ANativeWindow_tryAllocateBuffers"));
    if (tryAllocateBuffers != nullptr) {
        tryAllocateBuffers(g_outputWindow);
        LOGI("stage3.3c: native window tryAllocateBuffers requested");
    }
    g_outputWindowBuffersRequested = true;
}

std::vector<uint8_t> acquirePresentBuffer(size_t bytes) {
    std::vector<uint8_t> buffer;
    {
        std::lock_guard<std::mutex> lock(g_presentBufferPoolMutex);
        auto found = std::find_if(
            g_presentBufferPool.begin(),
            g_presentBufferPool.end(),
            [bytes](const std::vector<uint8_t>& candidate) {
                return candidate.capacity() >= bytes;
            });
        if (found != g_presentBufferPool.end()) {
            buffer = std::move(*found);
            g_presentBufferPool.erase(found);
        }
    }
    buffer.resize(bytes);
    return buffer;
}

void releasePresentBuffer(std::vector<uint8_t>& buffer) {
    if (buffer.empty() && buffer.capacity() == 0) {
        return;
    }

    buffer.clear();
    if (buffer.capacity() > kPresentBufferPoolMaxBytes) {
        std::vector<uint8_t>().swap(buffer);
        return;
    }

    std::lock_guard<std::mutex> lock(g_presentBufferPoolMutex);
    if (g_presentBufferPool.size() < kPresentBufferPoolMax) {
        g_presentBufferPool.emplace_back(std::move(buffer));
    } else {
        std::vector<uint8_t>().swap(buffer);
    }
}

void clearPresentBufferPool() {
    std::lock_guard<std::mutex> lock(g_presentBufferPoolMutex);
    g_presentBufferPool.clear();
}

void releasePresentFrame(PresentFrame& frame) {
    releasePresentBuffer(frame.rgba);
    if (frame.window != nullptr) {
        ANativeWindow_release(frame.window);
        frame.window = nullptr;
    }
}

void releaseLastPresentedFrameLocked() {
    if (g_lastPresentedFrame.window != nullptr) {
        ANativeWindow_release(g_lastPresentedFrame.window);
    }
    releasePresentBuffer(g_lastPresentedFrame.rgba);
    g_lastPresentedFrame = LastPresentedFrame{};
}

void rememberFrameForFallbackLocked(PresentFrame& frame,
                                    std::chrono::steady_clock::time_point presentedAt) {
    if (frame.window == nullptr || frame.rgba.empty() || frame.tag == "real-fallback") {
        return;
    }

    if (g_lastPresentedFrame.window != nullptr) {
        ANativeWindow_release(g_lastPresentedFrame.window);
    }
    releasePresentBuffer(g_lastPresentedFrame.rgba);
    ANativeWindow_acquire(frame.window);
    g_lastPresentedFrame.window = frame.window;
    g_lastPresentedFrame.rgba = std::move(frame.rgba);
    g_lastPresentedFrame.width = frame.width;
    g_lastPresentedFrame.height = frame.height;
    g_lastPresentedFrame.displayWidth = frame.displayWidth;
    g_lastPresentedFrame.displayHeight = frame.displayHeight;
    g_lastPresentedFrame.bytesPerPixel = frame.bytesPerPixel;
    g_lastPresentedFrame.sourceFrame = frame.sourceFrame;
    g_lastPresentedFrame.fallbackCount = 0;
    g_lastPresentedFrame.presentedAt = presentedAt;
}

bool makeFallbackFrameLocked(PresentFrame& out) {
    // ZeroFG uses real multi-frame interpolation (2x/3x/4x/adaptive). Never inject
    // duplicated real-fallback frames that would inflate HUD FG FPS.
    if (g_backend.load(std::memory_order_acquire) == static_cast<int32_t>(Backend::kZeroFg)) {
        return false;
    }
    constexpr uint32_t kMaxFallbackRepeats = 2;
    const int32_t targetFps = g_outputFrameRate.load(std::memory_order_acquire);
    if (targetFps < 90 ||
        g_lastPresentedFrame.window == nullptr ||
        g_lastPresentedFrame.rgba.empty() ||
        g_lastPresentedFrame.fallbackCount >= kMaxFallbackRepeats) {
        return false;
    }

    // The caller only asks for fallback when a display slot is due. Leave room for
    // the ANativeWindow copy/post cost, otherwise 120 Hz misses the next slot.
    const double slotMs = 1000.0 / static_cast<double>(targetFps);
    const double minMissingMs = slotMs * 0.65;
    const auto now = std::chrono::steady_clock::now();
    const double sinceLastMs =
        static_cast<double>(
            std::chrono::duration_cast<std::chrono::microseconds>(
                now - g_lastPresentedFrame.presentedAt).count()) / 1000.0;
    if (sinceLastMs < minMissingMs) {
        return false;
    }

    ANativeWindow_acquire(g_lastPresentedFrame.window);
    out.window = g_lastPresentedFrame.window;
    try {
        out.rgba = acquirePresentBuffer(g_lastPresentedFrame.rgba.size());
        std::memcpy(out.rgba.data(), g_lastPresentedFrame.rgba.data(), out.rgba.size());
    } catch (const std::exception& e) {
        ANativeWindow_release(out.window);
        out.window = nullptr;
        LOGW("stage3.3c: fallback buffer unavailable: %s", e.what());
        return false;
    }
    out.width = g_lastPresentedFrame.width;
    out.height = g_lastPresentedFrame.height;
    out.displayWidth = g_lastPresentedFrame.displayWidth;
    out.displayHeight = g_lastPresentedFrame.displayHeight;
    out.bytesPerPixel = g_lastPresentedFrame.bytesPerPixel;
    out.sourceFrame = g_lastPresentedFrame.sourceFrame;
    out.sourceOrder = 99;
    out.tag = "real-fallback";
    g_lastPresentedFrame.fallbackCount += 1;
    g_lastPresentedFrame.presentedAt = now;
    return true;
}

uint64_t clearPresenterQueue(const char* reason) {
    uint64_t cleared = 0;
    {
        std::lock_guard<std::mutex> lock(g_presentMutex);
        cleared = static_cast<uint64_t>(g_presentQueue.size() + g_vkPresentQueue.size());
        for (auto& frame : g_presentQueue) {
            releasePresentFrame(frame);
        }
        g_presentQueue.clear();
        // Do not drop already-acquired VkPresentTokens here on cadence breaks —
        // skipping vkQueuePresentKHR would leave their swapchain images leased.
        // Only stopPresenterThread() discards them during full swapchain teardown.
        const uint64_t cpuCleared = cleared - static_cast<uint64_t>(g_vkPresentQueue.size());
        cleared = cpuCleared;
        releaseLastPresentedFrameLocked();
        g_presentDropped += cleared;
        g_statsPresenterDrops.fetch_add(cleared, std::memory_order_relaxed);
        g_statsQueueDepth.store(static_cast<int32_t>(g_vkPresentQueue.size()),
                                std::memory_order_release);
    }
    if (cleared > 0) {
        LOGW("stage3.3c: presenter queue clear reason=%s cleared=%llu",
             reason != nullptr ? reason : "",
             static_cast<unsigned long long>(cleared));
    }
    return cleared;
}

void copyRgbaToWindowBuffer(const PresentFrame& frame, ANativeWindow_Buffer& dst) {
    const int32_t dstW = std::min(dst.width, frame.displayWidth > 0 ? frame.displayWidth : frame.width);
    const int32_t dstH = std::min(dst.height, frame.displayHeight > 0 ? frame.displayHeight : frame.height);
    if (dstW <= 0 || dstH <= 0 || frame.width <= 0 || frame.height <= 0) {
        return;
    }

    const uint8_t* src = frame.rgba.data();
    uint8_t* dstBase = static_cast<uint8_t*>(dst.bits);
    const size_t pixelBytes = std::max<uint32_t>(frame.bytesPerPixel, 4U);
    const size_t srcRowBytes = static_cast<size_t>(frame.width) * pixelBytes;
    const size_t dstRowBytes = static_cast<size_t>(dst.stride) * pixelBytes;

    if (frame.width == dstW && frame.height == dstH) {
        const size_t copyRowBytes = static_cast<size_t>(dstW) * pixelBytes;
        const uint8_t* srcRow = src;
        uint8_t* dstRow = dstBase;
        for (int32_t y = 0; y < dstH; ++y) {
            std::memcpy(dstRow, srcRow, copyRowBytes);
            srcRow += srcRowBytes;
            dstRow += dstRowBytes;
        }
        return;
    }

    if (pixelBytes != 4u) {
        const int64_t xStep = (static_cast<int64_t>(frame.width) << 32) / dstW;
        const int64_t yStep = (static_cast<int64_t>(frame.height) << 32) / dstH;
        for (int32_t y = 0; y < dstH; ++y) {
            const int32_t sy = std::min(static_cast<int32_t>((yStep * y) >> 32), frame.height - 1);
            const uint8_t* srcRow = src + static_cast<size_t>(sy) * srcRowBytes;
            uint8_t* dstRow = dstBase + static_cast<size_t>(y) * dstRowBytes;
            int64_t sxAcc = 0;
            for (int32_t x = 0; x < dstW; ++x) {
                const int32_t sx = std::min(static_cast<int32_t>(sxAcc >> 32), frame.width - 1);
                std::memcpy(dstRow + static_cast<size_t>(x) * pixelBytes,
                            srcRow + static_cast<size_t>(sx) * pixelBytes,
                            pixelBytes);
                sxAcc += xStep;
            }
        }
        return;
    }

    const auto* srcPixels = reinterpret_cast<const uint32_t*>(src);
    const int64_t xStep = (static_cast<int64_t>(frame.width) << 32) / dstW;
    const int64_t yStep = (static_cast<int64_t>(frame.height) << 32) / dstH;

    for (int32_t y = 0; y < dstH; ++y) {
        const int32_t sy = std::min(static_cast<int32_t>((yStep * y) >> 32), frame.height - 1);
        const uint32_t* srcRow = srcPixels + static_cast<size_t>(sy) * frame.width;
        auto* dstRow = reinterpret_cast<uint32_t*>(dstBase + static_cast<size_t>(y) * dstRowBytes);

        int64_t sxAcc = 0;
        for (int32_t x = 0; x < dstW; ++x) {
            const int32_t sx = std::min(static_cast<int32_t>(sxAcc >> 32), frame.width - 1);
            dstRow[x] = srcRow[sx];
            sxAcc += xStep;
        }
    }
}

void presentFrameToWindow(PresentFrame frame, int64_t desiredTimestampNs) {
    if (frame.window == nullptr || frame.rgba.empty() || frame.width <= 0 || frame.height <= 0) {
        releasePresentFrame(frame);
        return;
    }

    const auto totalStart = std::chrono::steady_clock::now();
    ANativeWindow_Buffer dst{};
    const auto windowLockStart = std::chrono::steady_clock::now();
    const int32_t rc = ANativeWindow_lock(frame.window, &dst, nullptr);
    const auto windowLockEnd = std::chrono::steady_clock::now();
    if (rc != 0) {
        LOGE("stage3.3c: presenter ANativeWindow_lock(%s) rc=%d",
             frame.tag.c_str(), rc);
        releasePresentFrame(frame);
        return;
    }

    const auto copyStart = std::chrono::steady_clock::now();
    copyRgbaToWindowBuffer(frame, dst);
    const auto copyEnd = std::chrono::steady_clock::now();

    const auto postStart = std::chrono::steady_clock::now();
    const int32_t postRc = ANativeWindow_unlockAndPost(frame.window);
    const auto postEnd = std::chrono::steady_clock::now();
    if (postRc != 0) {
        LOGE("stage3.3c: presenter ANativeWindow_unlockAndPost(%s) rc=%d",
             frame.tag.c_str(), postRc);
    }
    const auto totalEnd = std::chrono::steady_clock::now();
    const int64_t totalMs = elapsedMs(totalStart, totalEnd);
    if (postRc == 0) {
        recordPresentedFrame(frame, totalMs);
        std::lock_guard<std::mutex> lock(g_presentMutex);
        rememberFrameForFallbackLocked(frame, totalEnd);
    }
    releasePresentFrame(frame);

    const uint64_t presentCount = g_presentCount.fetch_add(1, std::memory_order_relaxed) + 1;
    const bool logSample = (presentCount == 1 || (presentCount % 120) == 0);
    if (logSample || totalMs >= kSlowPresentMs) {
        LOGI("stage3.3c: presenter timing tag=%s count=%llu src=%llu/%u tsNs=%lld total=%lldms "
             "winLock=%lldms copy=%lldms post=%lldms src=%dx%d display=%dx%d dst=%dx%d/stride=%d",
             frame.tag.c_str(),
             static_cast<unsigned long long>(presentCount),
             static_cast<unsigned long long>(frame.sourceFrame),
             frame.sourceOrder,
             static_cast<long long>(desiredTimestampNs),
             static_cast<long long>(totalMs),
             static_cast<long long>(elapsedMs(windowLockStart, windowLockEnd)),
             static_cast<long long>(elapsedMs(copyStart, copyEnd)),
             static_cast<long long>(elapsedMs(postStart, postEnd)),
             frame.width, frame.height,
             frame.displayWidth, frame.displayHeight,
             dst.width, dst.height, dst.stride);
    }
}

void presentVkToken(VkPresentToken token, int64_t desiredTimestampNs, size_t remainingQueue) {
    auto releaseInFlightSlot = []() {
        {
            std::lock_guard<std::mutex> lock(g_presentMutex);
            if (g_inFlightAcquired > 0) {
                g_inFlightAcquired -= 1;
            }
        }
        g_presentSlotCv.notify_one();
    };

    if (token.swapchain == VK_NULL_HANDLE || token.queue == VK_NULL_HANDLE) {
        releaseInFlightSlot();
        return;
    }
    if (token.epoch != g_activeSwapchainEpoch.load(std::memory_order_acquire)) {
        releaseInFlightSlot();
        return;
    }

    const auto presentStart = std::chrono::steady_clock::now();
    VkPresentInfoKHR presentInfo{
        .sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR,
        .pNext = nullptr,
        .waitSemaphoreCount = token.waitSem != VK_NULL_HANDLE ? 1U : 0U,
        .pWaitSemaphores = token.waitSem != VK_NULL_HANDLE ? &token.waitSem : nullptr,
        .swapchainCount = 1,
        .pSwapchains = &token.swapchain,
        .pImageIndices = &token.imageIndex,
        .pResults = nullptr,
    };

    VkResult res = VK_ERROR_SURFACE_LOST_KHR;
    {
        std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
        if (token.epoch != g_activeSwapchainEpoch.load(std::memory_order_acquire)) {
            releaseInFlightSlot();
            return;
        }
        res = vkQueuePresentKHR(token.queue, &presentInfo);
    }
    releaseInFlightSlot();
    const auto presentEnd = std::chrono::steady_clock::now();
    const int64_t presentUs = std::chrono::duration_cast<std::chrono::microseconds>(
        presentEnd - presentStart).count();
    const int64_t totalMs = elapsedMs(token.enqueuedAt, presentEnd);
    g_lastPresentUs.store(presentUs, std::memory_order_release);

    if (res == VK_ERROR_OUT_OF_DATE_KHR) {
        g_swapchainNeedsRecreate.store(true, std::memory_order_release);
        LOGW("stage3.3c: vkQueuePresentKHR OUT_OF_DATE epoch=%llu tag=%s",
             static_cast<unsigned long long>(token.epoch), token.tag.c_str());
    } else if (res == VK_SUBOPTIMAL_KHR) {
        if (!g_swapchainIgnoreSuboptimal.load(std::memory_order_acquire)) {
            g_swapchainNeedsRecreate.store(true, std::memory_order_release);
        }
    } else if (res != VK_SUCCESS) {
        LOGE("stage3.3c: vkQueuePresentKHR failed res=%d epoch=%llu tag=%s",
             static_cast<int>(res),
             static_cast<unsigned long long>(token.epoch),
             token.tag.c_str());
        g_swapchainNeedsRecreate.store(true, std::memory_order_release);
    }

    if (res == VK_SUCCESS || res == VK_SUBOPTIMAL_KHR) {
        recordPresentedStats(token.tag, totalMs);
    }

    const uint64_t presentCount = g_presentCount.fetch_add(1, std::memory_order_relaxed) + 1;
    const bool logSample = (presentCount == 1 || (presentCount % 120) == 0);
    const int64_t activeMult = std::max<int64_t>(
        1, static_cast<int64_t>(g_activeMultiplier.load(std::memory_order_acquire)));
    const int64_t expectedBatchSpanMs =
        (token.pacedInterval.count() * activeMult) / 1'000'000LL;
    const int64_t slowPresentThresholdMs = std::max<int64_t>(24, expectedBatchSpanMs + 12);
    if (logSample || totalMs >= slowPresentThresholdMs || presentUs >= 8000) {
        LOGI("stage3.3c: vk-present timing tag=%s count=%llu src=%llu/%u mode=%s "
             "tsNs=%lld total=%lldms present=%lldus q=%zu rc=%d",
             token.tag.c_str(),
             static_cast<unsigned long long>(presentCount),
             static_cast<unsigned long long>(token.sourceFrame),
             token.sourceOrder,
             presentModeName(token.presentMode),
             static_cast<long long>(desiredTimestampNs),
             static_cast<long long>(totalMs),
             static_cast<long long>(presentUs),
             remainingQueue,
             static_cast<int>(res));
    }
}

void presenterLoop() {
    std::chrono::steady_clock::time_point nextPresentAt{};
    for (;;) {
        PresentFrame frame;
        VkPresentToken vkToken{};
        bool hasVkToken = false;
        size_t remainingQueue = 0;
        {
            std::unique_lock<std::mutex> lock(g_presentMutex);
            while (g_presentQueue.empty() && g_vkPresentQueue.empty() &&
                   !g_presentStop && frame.window == nullptr) {
                const int32_t targetFps = g_outputFrameRate.load(std::memory_order_acquire);
                const auto interval = presenterIntervalForTarget(targetFps);
                const bool useZeroFg =
                    g_backend.load(std::memory_order_acquire) == static_cast<int32_t>(Backend::kZeroFg);
                const bool vkActive = g_activeSwapchainEpoch.load(std::memory_order_acquire) != 0;
                if (useZeroFg || vkActive || interval <= std::chrono::nanoseconds::zero()) {
                    if (interval <= std::chrono::nanoseconds::zero()) {
                        nextPresentAt = {};
                    }
                    g_presentCv.wait(lock, [] {
                        return g_presentStop || !g_presentQueue.empty() || !g_vkPresentQueue.empty();
                    });
                    continue;
                }

                const auto now = std::chrono::steady_clock::now();
                if (isUnsetTimePoint(nextPresentAt) || now - nextPresentAt > interval * 3) {
                    nextPresentAt = now + interval;
                }
                if (now >= nextPresentAt) {
                    if (makeFallbackFrameLocked(frame)) {
                        break;
                    }
                    g_presentCv.wait_for(lock, std::chrono::milliseconds(1), [] {
                        return g_presentStop || !g_presentQueue.empty() || !g_vkPresentQueue.empty();
                    });
                    continue;
                }
                g_presentCv.wait_until(lock, nextPresentAt, [] {
                    return g_presentStop || !g_presentQueue.empty() || !g_vkPresentQueue.empty();
                });
                if (!g_presentQueue.empty() || !g_vkPresentQueue.empty() || g_presentStop) {
                    break;
                }
                if (std::chrono::steady_clock::now() >= nextPresentAt &&
                    makeFallbackFrameLocked(frame)) {
                    break;
                }
                if (std::chrono::steady_clock::now() - nextPresentAt > interval * 3) {
                    nextPresentAt = std::chrono::steady_clock::now();
                }
            }
            if (g_presentStop && g_presentQueue.empty() && g_vkPresentQueue.empty() &&
                frame.window == nullptr) {
                break;
            }
            if (!g_vkPresentQueue.empty()) {
                vkToken = std::move(g_vkPresentQueue.front());
                g_vkPresentQueue.pop_front();
                hasVkToken = true;
                remainingQueue = g_vkPresentQueue.size() + g_presentQueue.size();
                g_statsQueueDepth.store(static_cast<int32_t>(remainingQueue),
                                        std::memory_order_release);
            } else if (frame.window == nullptr && !g_presentQueue.empty()) {
                frame = std::move(g_presentQueue.front());
                g_presentQueue.pop_front();
                remainingQueue = g_presentQueue.size();
                g_statsQueueDepth.store(static_cast<int32_t>(remainingQueue),
                                        std::memory_order_release);
            }
        }
        const int32_t targetFps = g_outputFrameRate.load(std::memory_order_acquire);
        const bool pacerOn = g_zeroPacerEnabled.load(std::memory_order_acquire);
        const auto tokenInterval = hasVkToken ? vkToken.pacedInterval : frame.pacedInterval;
        std::chrono::nanoseconds interval = std::chrono::nanoseconds::zero();
        if (pacerOn) {
            interval = tokenInterval > std::chrono::nanoseconds::zero()
                ? tokenInterval
                : presenterIntervalForTarget(targetFps);
            const size_t activeMult = static_cast<size_t>(
                std::max(1, g_activeMultiplier.load(std::memory_order_acquire)));
            const size_t maxInFlight = static_cast<size_t>(
                std::max<uint32_t>(2U, g_swapchainMaxInFlight.load(std::memory_order_acquire)));
            // Use queued count BEFORE pop_front() so 4x (where remainingQueue <= maxInFlight - 1)
            // never suffers from an off-by-1 unreachable threshold.
            const size_t queuedBeforePop = remainingQueue + 1U;
            if (interval > std::chrono::nanoseconds::zero()) {
                if (queuedBeforePop >= maxInFlight || queuedBeforePop >= activeMult + 2U) {
                    // Strong catch-up when queue approaches swapchain headroom so ZeroPacer
                    // converges back to q=0..1 instead of locking into acquire backpressure.
                    interval = std::chrono::nanoseconds((interval.count() * 75) / 100);
                } else if (queuedBeforePop >= activeMult + 1U) {
                    // Mild catch-up only when a next batch overlaps into the queue;
                    // a normal single batch (queuedBeforePop == activeMult) runs unperturbed.
                    interval = std::chrono::nanoseconds((interval.count() * 88) / 100);
                }
            }
        }
        const int64_t desiredTsNs = pacerOn
            ? pacePresenterFrame(nextPresentAt, interval)
            : (nextPresentAt = {}, 0);
        if (hasVkToken) {
            presentVkToken(std::move(vkToken), desiredTsNs, remainingQueue);
        } else {
            presentFrameToWindow(std::move(frame), desiredTsNs);
        }
    }
}

void ensurePresenterThreadLocked() {
    std::lock_guard<std::mutex> lock(g_presentMutex);
    if (!g_presentThread.joinable()) {
        g_presentStop = false;
        g_presentThread = std::thread(presenterLoop);
        LOGI("stage3.3c: presenter thread started");
    }
}

void stopPresenterThread() {
    std::thread presenter;
    {
        std::lock_guard<std::mutex> lock(g_presentMutex);
        g_presentStop = true;
        for (auto& frame : g_presentQueue) {
            releasePresentFrame(frame);
        }
        g_presentQueue.clear();
        g_vkPresentQueue.clear();
        g_inFlightAcquired = 0;
        releaseLastPresentedFrameLocked();
        g_statsQueueDepth.store(0, std::memory_order_release);
        presenter = std::move(g_presentThread);
    }
    g_presentCv.notify_all();
    g_presentSlotCv.notify_all();
    if (presenter.joinable()) {
        presenter.join();
        LOGI("stage3.3c: presenter thread stopped");
    }
    {
        std::lock_guard<std::mutex> lock(g_presentMutex);
        g_presentStop = false;
        g_presentEnqueued = 0;
        g_presentDropped = 0;
    }
    clearPresentBufferPool();
}

uint32_t alignDown(uint32_t value, uint32_t alignment) {
    if (alignment == 0) {
        return value;
    }
    return value - (value % alignment);
}

VkExtent2D chooseFramegenExtent(uint32_t streamWidth,
                                uint32_t streamHeight,
                                uint32_t decoderWidth,
                                uint32_t decoderHeight) {
    VkExtent2D extent{
        decoderWidth != 0 ? decoderWidth : streamWidth,
        decoderHeight != 0 ? decoderHeight : streamHeight,
    };

    if (streamWidth == 0 || streamHeight == 0) {
        return extent;
    }

    const int32_t configured = g_internalFramegenWidth.load(std::memory_order_acquire);
    const PureExtent2D pure = computeInternalExtentPure(streamWidth, streamHeight, configured);
    return VkExtent2D{pure.width, pure.height};
}

bool canBlitLinear(VkPhysicalDevice physicalDevice, VkFormat srcFmt, VkFormat dstFmt) {
    if (physicalDevice == VK_NULL_HANDLE || vkGetPhysicalDeviceFormatProperties == nullptr) {
        return false;
    }
    VkFormatProperties srcProps{};
    vkGetPhysicalDeviceFormatProperties(physicalDevice, srcFmt, &srcProps);
    const VkFormatFeatureFlags srcRequired =
        VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
    if ((srcProps.optimalTilingFeatures & srcRequired) != srcRequired) {
        return false;
    }
    VkFormatProperties dstProps{};
    vkGetPhysicalDeviceFormatProperties(physicalDevice, dstFmt, &dstProps);
    return (dstProps.optimalTilingFeatures & VK_FORMAT_FEATURE_BLIT_DST_BIT) != 0;
}

bool readBridgeLinearEnabled() {
    char val[PROP_VALUE_MAX]{};
    const int len = __system_property_get("debug.moonlight.fg_bridge_linear", val);
    if (len <= 0) {
        return true;
    }
    return !(val[0] == '0' && val[1] == '\0');
}

bool readHdrDataspaceOverrideEnabled() {
    char val[PROP_VALUE_MAX]{};
    const int len = __system_property_get("debug.moonlight.fg_hdr_ds_override", val);
    if (len <= 0) {
        return true;
    }
    return !(val[0] == '0' && val[1] == '\0');
}

uint64_t ownedColorAhbUsage(bool bridgeMode, bool bridgeLinear) {
    if (!bridgeMode) {
        return AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
               AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT |
               AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN; // 0x303
    }
    if (bridgeLinear) {
        return AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
               AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT |
               AHARDWAREBUFFER_USAGE_CPU_READ_RARELY; // 0x302
    }
    return AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
           AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT; // 0x300
}

AhbPtr allocateOwnedColorAhb(uint32_t width,
                             uint32_t height,
                             uint32_t ahbFormat,
                             bool bridgeMode = false,
                             bool bridgeLinear = true) {
    AHardwareBuffer_Desc desc{
        .width = width,
        .height = height,
        .layers = 1,
        .format = ahbFormat,
        .usage = ownedColorAhbUsage(bridgeMode, bridgeLinear),
        .stride = 0,
        .rfu0 = 0,
        .rfu1 = 0,
    };

    AHardwareBuffer* raw = nullptr;
    if (AHardwareBuffer_allocate(&desc, &raw) != 0 || raw == nullptr) {
        throw std::runtime_error("AHardwareBuffer_allocate failed");
    }
    return AhbPtr(raw);
}

// 把已经分配的 owned RGBA AHB 导入成 VkImage + VkDeviceMemory + VkImageView。
// 这跟 probeImportDecoderAhb 不同：因为 AHB 格式是已知的 R8G8B8A8_UNORM，所以
// VkImage.format = VK_FORMAT_R8G8B8A8_UNORM 且不需要 VkExternalFormatANDROID，
// 也不需要 ycbcr conversion，可以直接作为 storage image 被 compute shader 写。
struct ImportedImage {
    VkImage image{VK_NULL_HANDLE};
    VkDeviceMemory memory{VK_NULL_HANDLE};
    VkImageView view{VK_NULL_HANDLE};
};

ImportedImage importOwnedColorAhb(VkDevice device,
                                  const VkPhysicalDeviceMemoryProperties& memProps,
                                  AHardwareBuffer* ahb,
                                  uint32_t width, uint32_t height,
                                  VkFormat vkFormat,
                                  bool allowTransferDst = false) {
    VkAndroidHardwareBufferFormatPropertiesANDROID fmtProps{
        .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID,
        .pNext = nullptr,
    };
    VkAndroidHardwareBufferPropertiesANDROID ahbProps{
        .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID,
        .pNext = &fmtProps,
    };
    if (vkGetAndroidHardwareBufferPropertiesANDROID(device, ahb, &ahbProps) != VK_SUCCESS) {
        throw std::runtime_error("vkGetAHBPropsAndroid (owned RGBA) failed");
    }

    VkExternalMemoryImageCreateInfo extImg{
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,
        .pNext = nullptr,
        .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID,
    };
    VkImageCreateInfo imgCi{
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .pNext = &extImg,
        .flags = 0,
        .imageType = VK_IMAGE_TYPE_2D,
        .format = vkFormat,
        .extent = { width, height, 1 },
        .mipLevels = 1,
        .arrayLayers = 1,
        .samples = VK_SAMPLE_COUNT_1_BIT,
        .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_STORAGE_BIT |
                 VK_IMAGE_USAGE_SAMPLED_BIT |
                 VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                 (allowTransferDst ? VK_IMAGE_USAGE_TRANSFER_DST_BIT : 0U),
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
        .queueFamilyIndexCount = 0,
        .pQueueFamilyIndices = nullptr,
        .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
    };
    ImportedImage out{};
    if (vkCreateImage(device, &imgCi, nullptr, &out.image) != VK_SUCCESS) {
        throw std::runtime_error("vkCreateImage (owned RGBA AHB) failed");
    }

    uint32_t typeIndex = UINT32_MAX;
    for (uint32_t i = 0; i < memProps.memoryTypeCount; ++i) {
        if (ahbProps.memoryTypeBits & (1u << i)) {
            typeIndex = i;
            break;
        }
    }
    if (typeIndex == UINT32_MAX) {
        vkDestroyImage(device, out.image, nullptr);
        throw std::runtime_error("no compatible memory type for owned RGBA AHB");
    }

    VkMemoryDedicatedAllocateInfo dedicated{
        .sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO,
        .pNext = nullptr,
        .image = out.image,
        .buffer = VK_NULL_HANDLE,
    };
    VkImportAndroidHardwareBufferInfoANDROID importInfo{
        .sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID,
        .pNext = &dedicated,
        .buffer = ahb,
    };
    VkMemoryAllocateInfo alloc{
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .pNext = &importInfo,
        .allocationSize = ahbProps.allocationSize,
        .memoryTypeIndex = typeIndex,
    };
    if (vkAllocateMemory(device, &alloc, nullptr, &out.memory) != VK_SUCCESS) {
        vkDestroyImage(device, out.image, nullptr);
        throw std::runtime_error("vkAllocateMemory (owned RGBA AHB) failed");
    }
    if (vkBindImageMemory(device, out.image, out.memory, 0) != VK_SUCCESS) {
        vkFreeMemory(device, out.memory, nullptr);
        vkDestroyImage(device, out.image, nullptr);
        throw std::runtime_error("vkBindImageMemory (owned RGBA AHB) failed");
    }

    VkImageViewCreateInfo viewCi{
        .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .image = out.image,
        .viewType = VK_IMAGE_VIEW_TYPE_2D,
        .format = vkFormat,
        .components = {VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY,
                       VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY},
        .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
    };
    if (vkCreateImageView(device, &viewCi, nullptr, &out.view) != VK_SUCCESS) {
        vkFreeMemory(device, out.memory, nullptr);
        vkDestroyImage(device, out.image, nullptr);
        throw std::runtime_error("vkCreateImageView (owned RGBA AHB) failed");
    }
    return out;
}

uint32_t findMemoryTypeIndex(const VkPhysicalDeviceMemoryProperties& memProps,
                             uint32_t typeBits,
                             VkMemoryPropertyFlags preferredFlags) {
    uint32_t fallback = UINT32_MAX;
    for (uint32_t i = 0; i < memProps.memoryTypeCount; ++i) {
        if ((typeBits & (1u << i)) == 0) {
            continue;
        }
        if ((memProps.memoryTypes[i].propertyFlags & preferredFlags) == preferredFlags) {
            return i;
        }
        if (fallback == UINT32_MAX) {
            fallback = i;
        }
    }
    return fallback;
}

ImportedImage createDeviceColorImage(VkDevice device,
                                     const VkPhysicalDeviceMemoryProperties& memProps,
                                     uint32_t width, uint32_t height,
                                     VkFormat vkFormat) {
    VkImageCreateInfo imgCi{
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .imageType = VK_IMAGE_TYPE_2D,
        .format = vkFormat,
        .extent = { width, height, 1 },
        .mipLevels = 1,
        .arrayLayers = 1,
        .samples = VK_SAMPLE_COUNT_1_BIT,
        .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_STORAGE_BIT |
                 VK_IMAGE_USAGE_SAMPLED_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
        .queueFamilyIndexCount = 0,
        .pQueueFamilyIndices = nullptr,
        .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
    };

    ImportedImage out{};
    if (vkCreateImage(device, &imgCi, nullptr, &out.image) != VK_SUCCESS) {
        throw std::runtime_error("vkCreateImage (FSR intermediate) failed");
    }

    VkMemoryRequirements req{};
    vkGetImageMemoryRequirements(device, out.image, &req);
    const uint32_t typeIndex = findMemoryTypeIndex(
        memProps,
        req.memoryTypeBits,
        VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    if (typeIndex == UINT32_MAX) {
        vkDestroyImage(device, out.image, nullptr);
        throw std::runtime_error("no compatible memory type for FSR intermediate");
    }

    VkMemoryAllocateInfo alloc{
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .pNext = nullptr,
        .allocationSize = req.size,
        .memoryTypeIndex = typeIndex,
    };
    if (vkAllocateMemory(device, &alloc, nullptr, &out.memory) != VK_SUCCESS) {
        vkDestroyImage(device, out.image, nullptr);
        throw std::runtime_error("vkAllocateMemory (FSR intermediate) failed");
    }
    if (vkBindImageMemory(device, out.image, out.memory, 0) != VK_SUCCESS) {
        vkFreeMemory(device, out.memory, nullptr);
        vkDestroyImage(device, out.image, nullptr);
        throw std::runtime_error("vkBindImageMemory (FSR intermediate) failed");
    }

    VkImageViewCreateInfo viewCi{
        .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .image = out.image,
        .viewType = VK_IMAGE_VIEW_TYPE_2D,
        .format = vkFormat,
        .components = {VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY,
                       VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY},
        .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
    };
    if (vkCreateImageView(device, &viewCi, nullptr, &out.view) != VK_SUCCESS) {
        vkFreeMemory(device, out.memory, nullptr);
        vkDestroyImage(device, out.image, nullptr);
        throw std::runtime_error("vkCreateImageView (FSR intermediate) failed");
    }
    return out;
}

std::vector<uint8_t> loadTranslatedShader(const std::string& name) {
    return Extract::translateShader(Extract::getShader(name));
}

bool hasDeviceExtension(VkPhysicalDevice physicalDevice, const char* extName) {
    uint32_t extCount = 0;
    if (vkEnumerateDeviceExtensionProperties(physicalDevice, nullptr, &extCount, nullptr) != VK_SUCCESS) {
        return false;
    }

    std::vector<VkExtensionProperties> exts(extCount);
    if (extCount > 0 &&
        vkEnumerateDeviceExtensionProperties(physicalDevice, nullptr, &extCount, exts.data()) != VK_SUCCESS) {
        return false;
    }

    for (const auto& ext : exts) {
        if (std::strcmp(ext.extensionName, extName) == 0) {
            return true;
        }
    }
    return false;
}

bool probeVulkanAhbSupport() {
    std::lock_guard<std::recursive_mutex> loaderLock(vulkanLoaderMutex());
    const bool forceSystem = g_pureUpscaleOnly.load(std::memory_order_acquire);
    VulkanLoaderResult loader{};
    if (forceSystem) {
        loader.gipa = acquireSystemVulkanGipa();
        loader.source = VulkanDriverSource::kSystem;
        loader.sourceLabel = "System (pure-upscale-1x)";
        loader.fallbackReason = loader.gipa != nullptr ? "" : "system-libvulkan-missing";
    } else {
        loader = acquireVulkanLoader(VulkanDriverRole::kMediaCodec);
    }
    if (loader.gipa == nullptr || !activateGlobalVolk(loader)) {
        LOGE("stage3.2 probe: Vulkan loader init failed (%s)", loader.fallbackReason.c_str());
        return false;
    }

    const VkApplicationInfo appInfo{
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
        .pNext = nullptr,
        .pApplicationName = "moonlight-framegen-probe",
        .applicationVersion = 1,
        .pEngineName = "moonlight",
        .engineVersion = 1,
        .apiVersion = VK_API_VERSION_1_1,
    };

    const VkInstanceCreateInfo instanceCi{
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .pApplicationInfo = &appInfo,
        .enabledLayerCount = 0,
        .ppEnabledLayerNames = nullptr,
        .enabledExtensionCount = 0,
        .ppEnabledExtensionNames = nullptr,
    };

    VkInstance instance = VK_NULL_HANDLE;
    if (vkCreateInstance(&instanceCi, nullptr, &instance) != VK_SUCCESS || instance == VK_NULL_HANDLE) {
        LOGE("stage3.2 probe: vkCreateInstance failed");
        return false;
    }

    volkLoadInstance(instance);

    uint32_t gpuCount = 0;
    if (vkEnumeratePhysicalDevices(instance, &gpuCount, nullptr) != VK_SUCCESS || gpuCount == 0) {
        LOGE("stage3.2 probe: no physical devices");
        vkDestroyInstance(instance, nullptr);
        return false;
    }

    std::vector<VkPhysicalDevice> gpus(gpuCount);
    if (vkEnumeratePhysicalDevices(instance, &gpuCount, gpus.data()) != VK_SUCCESS) {
        LOGE("stage3.2 probe: enumerate physical devices failed");
        vkDestroyInstance(instance, nullptr);
        return false;
    }

    bool ok = false;
    for (auto gpu : gpus) {
        const bool hasExternalMemory = hasDeviceExtension(gpu, VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME);
        const bool hasDedicatedAlloc = hasDeviceExtension(gpu, VK_KHR_DEDICATED_ALLOCATION_EXTENSION_NAME);
        const bool hasGetMemReq2 = hasDeviceExtension(gpu, VK_KHR_GET_MEMORY_REQUIREMENTS_2_EXTENSION_NAME);
        const bool hasExternalMemoryAhb = hasDeviceExtension(gpu, VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME);

        if (hasExternalMemory && hasDedicatedAlloc && hasGetMemReq2 && hasExternalMemoryAhb) {
            ok = true;
            break;
        }
    }

    LOGI("stage3.2 probe: Vulkan AHB import %s (source=%s fallback=\"%s\")",
         ok ? "READY" : "UNSUPPORTED",
         vulkanDriverSourceName(loader.source),
         loader.fallbackReason.c_str());
    vkDestroyInstance(instance, nullptr);
    return ok;
}

// Build the long-lived VkInstance + VkDevice + queue + command pool that
// will own per-frame AHB-import work for stage 3.3. This is created lazily
// inside bootstrapContext() so we never pay for it if framegen is off.
std::unique_ptr<VulkanContext> buildVulkanContext(
        VulkanDriverRole role = VulkanDriverRole::kMediaCodec,
        bool requireMediaCodecExts = true,
        bool forceSystemDriver = false) {
    std::lock_guard<std::recursive_mutex> loaderLock(vulkanLoaderMutex());
    VulkanLoaderResult loader{};
    if (forceSystemDriver) {
        loader.gipa = acquireSystemVulkanGipa();
        loader.source = VulkanDriverSource::kSystem;
        loader.sourceLabel = "System (pure-upscale-1x)";
        loader.fallbackReason = loader.gipa != nullptr ? "" : "system-libvulkan-missing";
    } else {
        loader = acquireVulkanLoader(role);
    }
    if (loader.gipa == nullptr || !activateGlobalVolk(loader)) {
        throw std::runtime_error(
            std::string("Vulkan loader init failed: ") + loader.fallbackReason);
    }
    auto ctx = std::make_unique<VulkanContext>();
    ctx->gipa = loader.gipa;
    ctx->driverSource = loader.source;
    ctx->driverSourceLabel = loader.sourceLabel;
    ctx->driverFallbackReason = loader.fallbackReason;
    ctx->driverRestartRequired = loader.restartRequired;
    ctx->driverConfigEpoch = loader.configEpoch;

    uint32_t instanceVersion = VK_API_VERSION_1_1;
    if (vkEnumerateInstanceVersion != nullptr) {
        uint32_t queried = VK_API_VERSION_1_0;
        if (vkEnumerateInstanceVersion(&queried) == VK_SUCCESS && queried >= VK_API_VERSION_1_1) {
            instanceVersion = queried;
        }
    }
    const uint32_t requestedApiVersion =
        instanceVersion >= VK_API_VERSION_1_3 ? VK_API_VERSION_1_3 : VK_API_VERSION_1_1;

    const VkApplicationInfo appInfo{
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
        .pNext = nullptr,
        .pApplicationName = "moonlight-framegen",
        .applicationVersion = 1,
        .pEngineName = "moonlight",
        .engineVersion = 1,
        .apiVersion = requestedApiVersion,
    };
    std::vector<const char*> instanceExts;
    if (hasInstanceExtension(VK_KHR_SURFACE_EXTENSION_NAME) &&
        hasInstanceExtension(VK_KHR_ANDROID_SURFACE_EXTENSION_NAME)) {
        instanceExts.push_back(VK_KHR_SURFACE_EXTENSION_NAME);
        instanceExts.push_back(VK_KHR_ANDROID_SURFACE_EXTENSION_NAME);
        ctx->surfaceExtensionsEnabled = true;
        if (hasInstanceExtension(VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME)) {
            instanceExts.push_back(VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME);
            ctx->colorSpaceExtensionEnabled = true;
        }
    }

    const VkInstanceCreateInfo instanceCi{
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .pApplicationInfo = &appInfo,
        .enabledLayerCount = 0,
        .ppEnabledLayerNames = nullptr,
        .enabledExtensionCount = static_cast<uint32_t>(instanceExts.size()),
        .ppEnabledExtensionNames = instanceExts.empty() ? nullptr : instanceExts.data(),
    };
    if (vkCreateInstance(&instanceCi, nullptr, &ctx->instance) != VK_SUCCESS) {
        throw std::runtime_error("vkCreateInstance (long-lived) failed");
    }
    volkLoadInstance(ctx->instance);

    uint32_t gpuCount = 0;
    if (vkEnumeratePhysicalDevices(ctx->instance, &gpuCount, nullptr) != VK_SUCCESS || gpuCount == 0) {
        throw std::runtime_error("no Vulkan physical devices");
    }
    std::vector<VkPhysicalDevice> gpus(gpuCount);
    vkEnumeratePhysicalDevices(ctx->instance, &gpuCount, gpus.data());

    static const char* const kRequiredExts[] = {
        VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME,
        VK_KHR_DEDICATED_ALLOCATION_EXTENSION_NAME,
        VK_KHR_GET_MEMORY_REQUIREMENTS_2_EXTENSION_NAME,
        VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME,
        VK_KHR_SAMPLER_YCBCR_CONVERSION_EXTENSION_NAME,
        VK_KHR_MAINTENANCE1_EXTENSION_NAME,
        VK_KHR_BIND_MEMORY_2_EXTENSION_NAME,
        VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME,
    };

    VkPhysicalDevice fallbackGpu = gpus[0];
    std::vector<std::string> bestMissing;
    for (auto gpu : gpus) {
        std::vector<std::string> missing;
        for (auto* name : kRequiredExts) {
            if (!hasDeviceExtension(gpu, name)) {
                missing.emplace_back(name);
            }
        }
        if (missing.empty()) {
            ctx->physicalDevice = gpu;
            bestMissing.clear();
            break;
        }
        if (bestMissing.empty() || missing.size() < bestMissing.size()) {
            fallbackGpu = gpu;
            bestMissing = std::move(missing);
        }
    }
    if (ctx->physicalDevice == VK_NULL_HANDLE) {
        if (requireMediaCodecExts) {
            std::string joined;
            for (size_t i = 0; i < bestMissing.size(); ++i) {
                if (i > 0) joined += ",";
                joined += bestMissing[i];
            }
            throw std::runtime_error(
                std::string("no GPU exposes required AHB+YCbCr extensions on ") +
                vulkanDriverSourceName(ctx->driverSource) + " missing=[" + joined + "]");
        }
        ctx->physicalDevice = fallbackGpu;
        ctx->missingMediaCodecExts = bestMissing;
    }

    ctx->hasAhbExt = hasDeviceExtension(
        ctx->physicalDevice, VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME);
    ctx->hasYcbcrExt = hasDeviceExtension(
        ctx->physicalDevice, VK_KHR_SAMPLER_YCBCR_CONVERSION_EXTENSION_NAME);
    ctx->hasForeignExt = hasDeviceExtension(
        ctx->physicalDevice, VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME);

    uint32_t qfCount = 0;
    vkGetPhysicalDeviceQueueFamilyProperties(ctx->physicalDevice, &qfCount, nullptr);
    std::vector<VkQueueFamilyProperties> qfProps(qfCount);
    vkGetPhysicalDeviceQueueFamilyProperties(ctx->physicalDevice, &qfCount, qfProps.data());

    for (uint32_t i = 0; i < qfCount; ++i) {
        if (qfProps[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) {
            ctx->queueFamilyIndex = i;
            break;
        }
    }
    if (ctx->queueFamilyIndex == UINT32_MAX) {
        throw std::runtime_error("no graphics queue family on chosen GPU");
    }

    const float queuePriority = 1.0F;
    const VkDeviceQueueCreateInfo queueCi{
        .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .queueFamilyIndex = ctx->queueFamilyIndex,
        .queueCount = 1,
        .pQueuePriorities = &queuePriority,
    };

    VkPhysicalDeviceProperties physProps{};
    vkGetPhysicalDeviceProperties(ctx->physicalDevice, &physProps);
    ctx->gpuName = physProps.deviceName;
    const uint32_t deviceEffectiveApi = std::min(requestedApiVersion, physProps.apiVersion);
    const bool useVulkan13 = deviceEffectiveApi >= VK_API_VERSION_1_3;
    ctx->coreVulkan13Ok = useVulkan13;
    const VulkanDriverPropsInfo driverProps = queryVulkanDriverProps(
        ctx->physicalDevice, deviceEffectiveApi, ctx->gipa, ctx->instance);
    ctx->driverName = driverProps.driverName;
    ctx->driverInfo = driverProps.driverInfo;

    VkPhysicalDeviceSubgroupSizeControlProperties subgroupSizeCtrlProps{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_SIZE_CONTROL_PROPERTIES,
        .pNext = nullptr,
    };
    VkPhysicalDeviceSubgroupProperties subgroupProps{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES,
        .pNext = useVulkan13 ? static_cast<void*>(&subgroupSizeCtrlProps) : nullptr,
    };
    VkPhysicalDeviceProperties2 props2{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2,
        .pNext = &subgroupProps,
    };
    if (vkGetPhysicalDeviceProperties2 != nullptr) {
        vkGetPhysicalDeviceProperties2(ctx->physicalDevice, &props2);
    }

    VkPhysicalDeviceVulkan13Features supported13{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES,
        .pNext = nullptr,
    };
    VkPhysicalDeviceVulkan12Features supported12{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES,
        .pNext = useVulkan13 ? static_cast<void*>(&supported13) : nullptr,
    };
    VkPhysicalDeviceFeatures2 supportedFeatures2{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2,
        .pNext = (deviceEffectiveApi >= VK_API_VERSION_1_2) ? static_cast<void*>(&supported12) : nullptr,
    };
    if (vkGetPhysicalDeviceFeatures2 != nullptr) {
        vkGetPhysicalDeviceFeatures2(ctx->physicalDevice, &supportedFeatures2);
    } else {
        vkGetPhysicalDeviceFeatures(ctx->physicalDevice, &supportedFeatures2.features);
    }

    VkPhysicalDeviceFeatures enabledCoreFeatures{};
    if (supportedFeatures2.features.shaderStorageImageExtendedFormats == VK_TRUE) {
        enabledCoreFeatures.shaderStorageImageExtendedFormats = VK_TRUE;
        ctx->shaderStorageImageExtendedFormatsEnabled = true;
    }

    VkPhysicalDeviceVulkan13Features enabled13{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES,
        .pNext = nullptr,
    };
    VkPhysicalDeviceVulkan12Features enabled12{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES,
        .pNext = nullptr,
    };
    VkPhysicalDeviceSamplerYcbcrConversionFeatures ycbcrFeatures{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SAMPLER_YCBCR_CONVERSION_FEATURES,
        .pNext = nullptr,
        .samplerYcbcrConversion = VK_TRUE,
    };

    void* pNextTail = ctx->hasYcbcrExt ? static_cast<void*>(&ycbcrFeatures) : nullptr;
    if (deviceEffectiveApi >= VK_API_VERSION_1_2) {
        ctx->shaderFloat16Supported = (supported12.shaderFloat16 == VK_TRUE);
        if (ctx->shaderFloat16Supported) {
            enabled12.shaderFloat16 = VK_TRUE;
            ctx->shaderFloat16Enabled = true;
        }
        enabled12.pNext = pNextTail;
        pNextTail = &enabled12;
    }
    if (useVulkan13) {
        if (supported13.synchronization2 == VK_TRUE) {
            enabled13.synchronization2 = VK_TRUE;
            ctx->synchronization2Enabled = true;
        }
        ctx->maintenance4Supported = (supported13.maintenance4 == VK_TRUE);
        if (ctx->maintenance4Supported) {
            enabled13.maintenance4 = VK_TRUE;
            ctx->maintenance4Enabled = true;
        }
        ctx->subgroupSizeControlSupported = (supported13.subgroupSizeControl == VK_TRUE);
        if (ctx->subgroupSizeControlSupported) {
            enabled13.subgroupSizeControl = VK_TRUE;
            ctx->subgroupSizeControlEnabled = true;
        }
        ctx->computeFullSubgroupsSupported = (supported13.computeFullSubgroups == VK_TRUE);
        if (ctx->computeFullSubgroupsSupported) {
            enabled13.computeFullSubgroups = VK_TRUE;
            ctx->computeFullSubgroupsEnabled = true;
        }
        enabled13.pNext = pNextTail;
        pNextTail = &enabled13;
    }

    ctx->effectiveApiVersion = deviceEffectiveApi;
    ctx->subgroupProps = subgroupProps;
    ctx->subgroupSizeControlProps = subgroupSizeCtrlProps;

    std::vector<const char*> enabledDeviceExts;
    for (auto* name : kRequiredExts) {
        if (hasDeviceExtension(ctx->physicalDevice, name)) {
            enabledDeviceExts.push_back(name);
        }
    }
    if (ctx->surfaceExtensionsEnabled &&
        hasDeviceExtension(ctx->physicalDevice, VK_KHR_SWAPCHAIN_EXTENSION_NAME)) {
        enabledDeviceExts.push_back(VK_KHR_SWAPCHAIN_EXTENSION_NAME);
        ctx->swapchainExtensionEnabled = true;
    }
    if (hasDeviceExtension(ctx->physicalDevice, VK_GOOGLE_DISPLAY_TIMING_EXTENSION_NAME)) {
        enabledDeviceExts.push_back(VK_GOOGLE_DISPLAY_TIMING_EXTENSION_NAME);
        ctx->displayTimingEnabled = true;
    }
    if (hasDeviceExtension(ctx->physicalDevice, VK_EXT_HDR_METADATA_EXTENSION_NAME)) {
        enabledDeviceExts.push_back(VK_EXT_HDR_METADATA_EXTENSION_NAME);
        ctx->hdrMetadataExtensionEnabled = true;
    }

    const VkDeviceCreateInfo deviceCi{
        .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
        .pNext = pNextTail,
        .flags = 0,
        .queueCreateInfoCount = 1,
        .pQueueCreateInfos = &queueCi,
        .enabledLayerCount = 0,
        .ppEnabledLayerNames = nullptr,
        .enabledExtensionCount = static_cast<uint32_t>(enabledDeviceExts.size()),
        .ppEnabledExtensionNames = enabledDeviceExts.empty() ? nullptr : enabledDeviceExts.data(),
        .pEnabledFeatures = &enabledCoreFeatures,
    };
    if (vkCreateDevice(ctx->physicalDevice, &deviceCi, nullptr, &ctx->device) != VK_SUCCESS) {
        throw std::runtime_error("vkCreateDevice (long-lived) failed");
    }
    volkLoadDeviceTable(&ctx->deviceTable, ctx->device);
    volkLoadDevice(ctx->device);
    if (ctx->hdrMetadataExtensionEnabled) {
        ctx->setHdrMetadataExt = reinterpret_cast<PFN_vkSetHdrMetadataEXT>(
            vkGetDeviceProcAddr(ctx->device, "vkSetHdrMetadataEXT"));
    }

    vkGetDeviceQueue(ctx->device, ctx->queueFamilyIndex, 0, &ctx->queue);

    const VkCommandPoolCreateInfo poolCi{
        .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
        .pNext = nullptr,
        .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT,
        .queueFamilyIndex = ctx->queueFamilyIndex,
    };
    if (vkCreateCommandPool(ctx->device, &poolCi, nullptr, &ctx->cmdPool) != VK_SUCCESS) {
        throw std::runtime_error("vkCreateCommandPool failed");
    }

    vkGetPhysicalDeviceMemoryProperties(ctx->physicalDevice, &ctx->memProps);

    VkPhysicalDeviceProperties props{};
    vkGetPhysicalDeviceProperties(ctx->physicalDevice, &props);
    if (qfProps[ctx->queueFamilyIndex].timestampValidBits > 0 &&
        props.limits.timestampPeriod > 0.0F) {
        ctx->timestampQueriesSupported = true;
        ctx->timestampPeriodNs = props.limits.timestampPeriod;
    }
    LOGI("stage3.3a: long-lived VkDevice ready source=%s label=\"%s\" fallback=\"%s\" gpu=\"%s\" "
         "driverName=\"%s\" driverInfo=\"%s\" qf=%u driver=0x%x apiVer=%u.%u.%u effVer=%u.%u.%u "
         "sync2=%d extFmt=%d fp16=%d subgroup=%u(ops=0x%x) ahbExt=%d ycbcrExt=%d foreignExt=%d "
         "surfaceExt=%d swapchainExt=%d colorSpaceExt=%d hdrMetaExt=%d displayTiming=%d tsQuery=%d",
         vulkanDriverSourceName(ctx->driverSource),
         ctx->driverSourceLabel.c_str(),
         ctx->driverFallbackReason.c_str(),
         props.deviceName,
         ctx->driverName.c_str(),
         ctx->driverInfo.c_str(),
         ctx->queueFamilyIndex, props.driverVersion,
         VK_VERSION_MAJOR(props.apiVersion),
         VK_VERSION_MINOR(props.apiVersion),
         VK_VERSION_PATCH(props.apiVersion),
         VK_VERSION_MAJOR(ctx->effectiveApiVersion),
         VK_VERSION_MINOR(ctx->effectiveApiVersion),
         VK_VERSION_PATCH(ctx->effectiveApiVersion),
         static_cast<int>(ctx->synchronization2Enabled),
         static_cast<int>(ctx->shaderStorageImageExtendedFormatsEnabled),
         static_cast<int>(ctx->shaderFloat16Enabled),
         ctx->subgroupProps.subgroupSize,
         ctx->subgroupProps.supportedOperations,
         static_cast<int>(ctx->hasAhbExt),
         static_cast<int>(ctx->hasYcbcrExt),
         static_cast<int>(ctx->hasForeignExt),
         static_cast<int>(ctx->surfaceExtensionsEnabled),
         static_cast<int>(ctx->swapchainExtensionEnabled),
         static_cast<int>(ctx->colorSpaceExtensionEnabled),
         static_cast<int>(ctx->setHdrMetadataExt != nullptr),
         static_cast<int>(ctx->displayTimingEnabled),
         static_cast<int>(ctx->timestampQueriesSupported));

    return ctx;
}

ZeroFgDeviceCaps toZeroFgDeviceCaps(const VulkanContext& vk) {
    ZeroFgDeviceCaps caps{};
    caps.effectiveApiVersion = vk.effectiveApiVersion;
    caps.synchronization2Enabled = vk.synchronization2Enabled;
    caps.shaderStorageImageExtendedFormatsEnabled = vk.shaderStorageImageExtendedFormatsEnabled;
    caps.shaderFloat16Supported = vk.shaderFloat16Supported;
    caps.shaderFloat16Enabled = vk.shaderFloat16Enabled;
    caps.subgroupProps = vk.subgroupProps;
    caps.subgroupSizeControlProps = vk.subgroupSizeControlProps;
    caps.subgroupSizeControlSupported = vk.subgroupSizeControlSupported;
    caps.subgroupSizeControlEnabled = vk.subgroupSizeControlEnabled;
    caps.computeFullSubgroupsSupported = vk.computeFullSubgroupsSupported;
    caps.computeFullSubgroupsEnabled = vk.computeFullSubgroupsEnabled;
    caps.maintenance4Supported = vk.maintenance4Supported;
    caps.maintenance4Enabled = vk.maintenance4Enabled;
    return caps;
}

std::unique_ptr<zerofg::Interpolator> createZeroFgInterpolator(
        const VulkanContext& vk,
        uint32_t width,
        uint32_t height,
        VkFormat format,
        uint32_t frameContextCount,
        zerofg::Backend* outBackend,
        zerofg::Status* outStatus) {
    return FramegenPipeline::createZeroFgInterpolator(
        vk.instance,
        vk.physicalDevice,
        vk.device,
        toZeroFgDeviceCaps(vk),
        width,
        height,
        format,
        frameContextCount,
        outBackend,
        outStatus,
        vk.gipa);
}

} // namespace

void destroySwapchainResourcesLocked(VkDevice device);
bool ensureUpscalePipelineLocked();

bool ensureVulkanAhbReady(AHardwareBuffer* ahb, int width, int height, int format) {
    if (ahb == nullptr) {
        return false;
    }

    const ProbeState state = g_probeState.load(std::memory_order_acquire);
    if (state == ProbeState::kReady) {
        return true;
    }
    if (state == ProbeState::kUnsupported) {
        return false;
    }

    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(ahb, &desc);
    LOGI("stage3.2 probe start: reader=%dx%d/fmt=%d ahb=%ux%u/fmt=0x%x/usage=0x%llx",
         width, height, format,
         desc.width, desc.height, desc.format,
         static_cast<unsigned long long>(desc.usage));

    const bool ready = probeVulkanAhbSupport();
    g_probeState.store(ready ? ProbeState::kReady : ProbeState::kUnsupported, std::memory_order_release);
    return ready;
}

bool ensureContextBootstrapped(AHardwareBuffer* decoderAhb, int width, int height, int format) {
    if (!ensureVulkanAhbReady(decoderAhb, width, height, format)) {
        return false;
    }

    const ContextBootState state = g_contextBootState.load(std::memory_order_acquire);
    const uint64_t currentTuningEpoch = g_tuningEpoch.load(std::memory_order_acquire);
    if (state == ContextBootState::kReady &&
        currentTuningEpoch == g_appliedTuningEpoch.load(std::memory_order_acquire)) {
        return true;
    }
    if (state == ContextBootState::kFailed) {
        return false;
    }

    std::lock_guard<std::mutex> lock(g_contextMutex);
    const ContextBootState stateAfterLock = g_contextBootState.load(std::memory_order_acquire);
    const uint64_t tuningEpochLocked = g_tuningEpoch.load(std::memory_order_acquire);
    if (stateAfterLock == ContextBootState::kFailed) {
        return false;
    }

    AHardwareBuffer_Desc decoderDesc{};
    AHardwareBuffer_describe(decoderAhb, &decoderDesc);
    const uint32_t streamWidth = width > 0
        ? static_cast<uint32_t>(width)
        : decoderDesc.width;
    const uint32_t streamHeight = height > 0
        ? static_cast<uint32_t>(height)
        : decoderDesc.height;
    const bool desiredPureUpscaleOnly = g_pureUpscaleOnly.load(std::memory_order_acquire);
    const VkExtent2D desiredFgExtent = desiredPureUpscaleOnly
        ? VkExtent2D{streamWidth, streamHeight}
        : chooseFramegenExtent(
              streamWidth,
              streamHeight,
              decoderDesc.width,
              decoderDesc.height);

    const int32_t desiredHdrMode = g_hdrMode.load(std::memory_order_acquire);
    const bool desiredHdrFullRange = g_hdrFullRange.load(std::memory_order_acquire);
    const bool desiredHdrPassthrough =
        g_hdrEnabled.load(std::memory_order_acquire) && desiredHdrMode != kHdrModeSdr;

    if (stateAfterLock == ContextBootState::kReady) {
        if (g_context != nullptr &&
            g_context->pureUpscaleOnly == desiredPureUpscaleOnly &&
            g_context->width == desiredFgExtent.width &&
            g_context->height == desiredFgExtent.height &&
            g_context->presentWidth == streamWidth &&
            g_context->presentHeight == streamHeight &&
            g_context->hdrPassthrough == desiredHdrPassthrough &&
            g_context->hdrMode == desiredHdrMode &&
            g_context->hdrFullRange == desiredHdrFullRange) {
            g_appliedTuningEpoch.store(tuningEpochLocked, std::memory_order_release);
            return true;
        }
        LOGI("stage3.2 hot-rebuild: pureUpscale=%d->%d fgExtent %ux%u -> %ux%u present=%ux%u -> %ux%u "
             "hdr=%d/%d/%d -> %d/%d/%d internalWidth=%d targetFps=%d",
             g_context != nullptr ? static_cast<int>(g_context->pureUpscaleOnly) : 0,
             static_cast<int>(desiredPureUpscaleOnly),
             g_context != nullptr ? g_context->width : 0U,
             g_context != nullptr ? g_context->height : 0U,
             desiredFgExtent.width, desiredFgExtent.height,
             g_context != nullptr ? g_context->presentWidth : 0U,
             g_context != nullptr ? g_context->presentHeight : 0U,
             streamWidth, streamHeight,
             g_context != nullptr ? static_cast<int>(g_context->hdrPassthrough) : 0,
             g_context != nullptr ? g_context->hdrMode : 0,
             g_context != nullptr ? static_cast<int>(g_context->hdrFullRange) : 0,
             static_cast<int>(desiredHdrPassthrough),
             desiredHdrMode,
             static_cast<int>(desiredHdrFullRange),
             g_internalFramegenWidth.load(std::memory_order_acquire),
             g_outputFrameRate.load(std::memory_order_acquire));

        g_activeSwapchainEpoch.store(0, std::memory_order_release);
        stopPresenterThread();
        const bool hadLsfg = g_context != nullptr && !g_context->usingZeroFg && !g_context->pureUpscaleOnly;
        if (g_vk != nullptr && g_vk->device != VK_NULL_HANDLE) {
            std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
            vkDeviceWaitIdle(g_vk->device);
            destroySwapchainResourcesLocked(g_vk->device);
        } else {
            destroySwapchainResourcesLocked(VK_NULL_HANDLE);
        }
        if (hadLsfg) {
            LSFG_3_1::finalize();
        }
        if (g_ahbProducer != nullptr) {
            g_ahbProducer->clearTargets();
        }
        g_context.reset();
        g_adaptive.realIntervalEmaNs = 0.0;
        g_adaptive.lastArrivalSteady = {};
        g_contextBootState.store(ContextBootState::kUninitialized, std::memory_order_release);
    }

    try {
        const VkExtent2D fgExtent = desiredFgExtent;
        const uint32_t ctxWidth = fgExtent.width;
        const uint32_t ctxHeight = fgExtent.height;
        const auto bootStart = std::chrono::steady_clock::now();

        LOGI("stage3.2 bootstrap start: owned RGBA AHB context %ux%u stream=%ux%u decoder=%ux%u fmt=0x%x usage=0x%llx target=%d internalWidth=%d",
             ctxWidth, ctxHeight,
             streamWidth, streamHeight,
             decoderDesc.width, decoderDesc.height,
             decoderDesc.format,
             static_cast<unsigned long long>(decoderDesc.usage),
             g_outputFrameRate.load(std::memory_order_acquire),
             g_internalFramegenWidth.load(std::memory_order_acquire));

        if (desiredPureUpscaleOnly && g_vk != nullptr && g_vk->driverSource != VulkanDriverSource::kSystem) {
            if (g_vk->device != VK_NULL_HANDLE) {
                std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
                vkDeviceWaitIdle(g_vk->device);
            }
            g_vk.reset();
        }
        if (g_vk == nullptr) {
            const auto cfg = getVulkanDriverConfigSnapshot();
            const bool wantBridgeForContext =
                !desiredPureUpscaleOnly &&
                cfg.mode == VulkanDriverMode::kTurnip &&
                cfg.scope == VulkanDriverScope::kPyroWaveAndMediaCodec &&
                g_backend.load(std::memory_order_acquire) == static_cast<int32_t>(Backend::kZeroFg);
            const auto t0 = std::chrono::steady_clock::now();
            g_vk = buildVulkanContext(
                VulkanDriverRole::kMediaCodec,
                !wantBridgeForContext,
                desiredPureUpscaleOnly);
            const auto t1 = std::chrono::steady_clock::now();
            LOGI("stage3.2 bootstrap timing: buildVulkan=%lldms total=%lldms wantBridge=%d pureUpscale=%d",
                 static_cast<long long>(elapsedMs(t0, t1)),
                 static_cast<long long>(elapsedMs(bootStart, t1)),
                 static_cast<int>(wantBridgeForContext),
                 static_cast<int>(desiredPureUpscaleOnly));
        } else {
            LOGI("stage3.2 bootstrap timing: buildVulkan=reuse total=%lldms pureUpscale=%d",
                 static_cast<long long>(elapsedMs(bootStart, std::chrono::steady_clock::now())),
                 static_cast<int>(desiredPureUpscaleOnly));
        }

        const bool useZeroFg =
            !desiredPureUpscaleOnly &&
            g_backend.load(std::memory_order_acquire) == static_cast<int32_t>(Backend::kZeroFg);
        const bool useDualDriverBridge =
            !desiredPureUpscaleOnly &&
            useZeroFg &&
            g_vk != nullptr &&
            g_vk->driverSource == VulkanDriverSource::kTurnip;
        const bool bridgeLinear = useDualDriverBridge ? readBridgeLinearEnabled() : true;
        const uint64_t ahbUsage = ownedColorAhbUsage(useDualDriverBridge, bridgeLinear);

        if (!useZeroFg && !desiredPureUpscaleOnly) {
            const auto extractStart = std::chrono::steady_clock::now();
            Extract::extractShaders();
            const auto extractEnd = std::chrono::steady_clock::now();
            LOGI("stage3.2 bootstrap timing: extractShaders=%lldms total=%lldms",
                 static_cast<long long>(elapsedMs(extractStart, extractEnd)),
                 static_cast<long long>(elapsedMs(bootStart, extractEnd)));
        } else if (desiredPureUpscaleOnly) {
            LOGI("stage3.2 bootstrap: pureUpscale=1 (1x Vulkan 1.1); skipping ZeroFG/LSFG");
        } else {
            LOGI("stage3.2 bootstrap: ZeroFG backend selected; skipping Lossless.dll extractShaders");
        }

        // 先创建本侧 owned AHB 共享上下文。
        auto resources = std::make_unique<ContextResources>();
        resources->usingZeroFg = useZeroFg;
        resources->pureUpscaleOnly = desiredPureUpscaleOnly;
        resources->usingDualDriverBridge = useDualDriverBridge;
        resources->bridgeLinearEnabled = bridgeLinear;
        resources->ownedAhbUsage = ahbUsage;
        resources->width = ctxWidth;
        resources->height = ctxHeight;
        resources->presentWidth = streamWidth;
        resources->presentHeight = streamHeight;
        const int32_t hdrMode = g_hdrMode.load(std::memory_order_acquire);
        const bool hdrFullRange = g_hdrFullRange.load(std::memory_order_acquire);
        resources->hdrMode = hdrMode;
        resources->hdrFullRange = hdrFullRange;
        resources->hdrPassthrough =
            g_hdrEnabled.load(std::memory_order_acquire) &&
            hdrMode != kHdrModeSdr;
        resources->presentAhbFormat = resources->ahbFormat;
        resources->presentVkFormat = resources->vkFormat;
        if (resources->hdrPassthrough) {
            resources->windowDataspace = hdrDataspaceForMode(hdrMode, hdrFullRange);
            if (useZeroFg || desiredPureUpscaleOnly) {
                resources->ahbFormat = AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM;
                resources->vkFormat = VK_FORMAT_A2B10G10R10_UNORM_PACK32;
                resources->presentAhbFormat = AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM;
                resources->presentVkFormat = VK_FORMAT_A2B10G10R10_UNORM_PACK32;
                resources->windowFormat =
                    static_cast<int32_t>(AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM);
                resources->bytesPerPixel = 4;
            } else {
                resources->ahbFormat = AHARDWAREBUFFER_FORMAT_R16G16B16A16_FLOAT;
                resources->vkFormat = VK_FORMAT_R16G16B16A16_SFLOAT;
                if (kPreferHdrRgb10Present) {
                    resources->presentAhbFormat = AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM;
                    resources->presentVkFormat = VK_FORMAT_A2B10G10R10_UNORM_PACK32;
                    resources->windowFormat =
                        static_cast<int32_t>(AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM);
                    resources->bytesPerPixel = 4;
                } else {
                    resources->presentAhbFormat = resources->ahbFormat;
                    resources->presentVkFormat = resources->vkFormat;
                    resources->windowFormat = WINDOW_FORMAT_RGBA_FP16;
                    resources->bytesPerPixel = 8;
                }
            }
        }
        const VkFormat fsrMidFormat = resources->hdrPassthrough
            ? VK_FORMAT_R16G16B16A16_SFLOAT
            : VK_FORMAT_R8G8B8A8_UNORM;
        if (decoderDesc.width > 0 && streamWidth > 0) {
            resources->srcUvScaleX = std::min(
                1.0F,
                static_cast<float>(streamWidth) / static_cast<float>(decoderDesc.width));
        }
        if (decoderDesc.height > 0 && streamHeight > 0) {
            resources->srcUvScaleY = std::min(
                1.0F,
                static_cast<float>(streamHeight) / static_cast<float>(decoderDesc.height));
        }
        const auto allocateStart = std::chrono::steady_clock::now();
        resources->input0 = allocateOwnedColorAhb(ctxWidth, ctxHeight, resources->ahbFormat,
                                                  useDualDriverBridge, bridgeLinear);
        resources->input1 = allocateOwnedColorAhb(ctxWidth, ctxHeight, resources->ahbFormat,
                                                  useDualDriverBridge, bridgeLinear);
        resources->realOutput = allocateOwnedColorAhb(
            resources->presentWidth, resources->presentHeight, resources->presentAhbFormat,
            useDualDriverBridge, bridgeLinear);
        resources->interpOutput = allocateOwnedColorAhb(
            resources->presentWidth, resources->presentHeight, resources->presentAhbFormat,
            useDualDriverBridge, bridgeLinear);
        resources->outputs.emplace_back(
            allocateOwnedColorAhb(ctxWidth, ctxHeight, resources->ahbFormat,
                                  useDualDriverBridge, bridgeLinear));
        const auto allocateEnd = std::chrono::steady_clock::now();
        LOGI("stage3.2 bootstrap timing: allocateOwnedAhb=%lldms total=%lldms fg=%ux%u present=%ux%u hdrPass=%d hdrMode=%d fullRange=%d dataspace=0x%x vkFmt=%d ahbFmt=0x%x ahbUsage=0x%llx bridge=%d bridgeLinear=%d presentVkFmt=%d presentAhbFmt=0x%x fsrMidFmt=%d bpp=%u",
             static_cast<long long>(elapsedMs(allocateStart, allocateEnd)),
             static_cast<long long>(elapsedMs(bootStart, allocateEnd)),
             ctxWidth, ctxHeight,
             resources->presentWidth, resources->presentHeight,
             static_cast<int>(resources->hdrPassthrough),
             hdrMode,
             static_cast<int>(hdrFullRange),
             resources->windowDataspace,
             static_cast<int>(resources->vkFormat),
             resources->ahbFormat,
             static_cast<unsigned long long>(ahbUsage),
             static_cast<int>(useDualDriverBridge),
             static_cast<int>(bridgeLinear),
             static_cast<int>(resources->presentVkFormat),
             resources->presentAhbFormat,
             static_cast<int>(fsrMidFormat),
             resources->bytesPerPixel);

        if (useDualDriverBridge) {
            if (g_ahbProducer == nullptr) {
                g_ahbProducer = std::make_unique<AhbProducer>();
            }
            std::string producerErr;
            if (!g_ahbProducer->configureTargets(
                    resources->input0.get(),
                    resources->input1.get(),
                    resources->realOutput.get(),
                    ctxWidth,
                    ctxHeight,
                    resources->presentWidth,
                    resources->presentHeight,
                    resources->vkFormat,
                    resources->hdrPassthrough,
                    resources->hdrFullRange,
                    resources->srcUvScaleX,
                    resources->srcUvScaleY,
                    &producerErr)) {
                throw std::runtime_error(
                    std::string("dual-driver AHB producer init failed: ") + producerErr);
            }
        }

        if (desiredPureUpscaleOnly) {
            LOGI("stage3.2 bootstrap: pureUpscale=1 skipping ZeroFG/LSFG interpolator init");
        } else if (useZeroFg) {
            const auto zfgStart = std::chrono::steady_clock::now();
            zerofg::Backend chosenBackend = zerofg::Backend::kAuto;
            zerofg::Status zfgStatus = zerofg::Status::kSuccess;
            resources->zerofgInterpolator = createZeroFgInterpolator(
                *g_vk,
                ctxWidth,
                ctxHeight,
                resources->vkFormat,
                ContextResources::kZeroFgFrameContextCount,
                &chosenBackend,
                &zfgStatus);
            const auto zfgEnd = std::chrono::steady_clock::now();
            if (!resources->zerofgInterpolator) {
                throw std::runtime_error(
                    std::string("ZeroFG Create/Resize failed: ") + zeroFgStatusName(zfgStatus));
            }
            resources->zerofgBackend = chosenBackend;
            LOGI("stage3.2 bootstrap timing: zerofgInit=%lldms total=%lldms backend=%s fg=%ux%u fmt=%d",
                 static_cast<long long>(elapsedMs(zfgStart, zfgEnd)),
                 static_cast<long long>(elapsedMs(bootStart, zfgEnd)),
                 chosenBackend == zerofg::Backend::kCompat ? "kCompat" : "kAuto",
                 ctxWidth, ctxHeight, static_cast<int>(resources->vkFormat));
        } else {
            std::vector<AHardwareBuffer*> outputAhbs;
            outputAhbs.reserve(resources->outputs.size());
            for (const auto& output : resources->outputs) {
                outputAhbs.push_back(output.get());
            }

            setenv("DISABLE_LSFG", "1", 1); // NOLINT(concurrency-mt-unsafe)
            const bool hdrEnabled = g_hdrEnabled.load(std::memory_order_acquire);
            constexpr float kFlowScale = 1.0F; // 实测：Adreno 上 <1.0 反而显著变慢（0.5 → waitIdle 65ms→245ms）
            const auto lsfgInitStart = std::chrono::steady_clock::now();
            LSFG_3_1::initialize(
                kFirstAvailableDeviceUuid,
                hdrEnabled,
                kFlowScale,
                kGenerationCount,
                loadTranslatedShader);
            const auto lsfgInitEnd = std::chrono::steady_clock::now();
            LOGI("stage3.2 bootstrap: LSFG_3_1::initialize isHdr=%d flowScale=%.2f generationCount=%u",
                 static_cast<int>(hdrEnabled), kFlowScale, kGenerationCount);
            LOGI("stage3.2 bootstrap timing: lsfgInitialize=%lldms total=%lldms",
                 static_cast<long long>(elapsedMs(lsfgInitStart, lsfgInitEnd)),
                 static_cast<long long>(elapsedMs(bootStart, lsfgInitEnd)));

            const auto createContextStart = std::chrono::steady_clock::now();
            resources->contextId = LSFG_3_1::createContextFromAHB(
                resources->input0.get(),
                resources->input1.get(),
                outputAhbs,
                VkExtent2D{ctxWidth, ctxHeight},
                resources->vkFormat);
            const auto createContextEnd = std::chrono::steady_clock::now();
            LOGI("stage3.2 bootstrap timing: createContextFromAHB=%lldms total=%lldms context=%d",
                 static_cast<long long>(elapsedMs(createContextStart, createContextEnd)),
                 static_cast<long long>(elapsedMs(bootStart, createContextEnd)),
                 resources->contextId);
            unsetenv("DISABLE_LSFG"); // NOLINT(concurrency-mt-unsafe)
        }

        // 阶段 3.3a-iii.a：把 owned input0/input1 RGBA AHB 同步 import 到我们自己的 VkDevice，
        // 这样后面 compute shader 可以把 YUV decoder 帧解码写到这些 VkImage 上，LSFG 通过 AHB
        // 共享自动看到内容。output AHB 暂不在我们这边 import，由 LSFG 内部 device 持有。
        resources->ownerDevice = g_vk->device;
        resources->ownerCmdPool = g_vk->cmdPool;
        const auto ownedImportStart = std::chrono::steady_clock::now();
        {
            auto in0 = importOwnedColorAhb(g_vk->device, g_vk->memProps,
                                           resources->input0.get(), ctxWidth, ctxHeight,
                                           resources->vkFormat);
            resources->input0Image = in0.image;
            resources->input0Memory = in0.memory;
            resources->input0View = in0.view;
            auto in1 = importOwnedColorAhb(g_vk->device, g_vk->memProps,
                                           resources->input1.get(), ctxWidth, ctxHeight,
                                           resources->vkFormat);
            resources->input1Image = in1.image;
            resources->input1Memory = in1.memory;
            resources->input1View = in1.view;
            auto real = importOwnedColorAhb(g_vk->device, g_vk->memProps,
                                            resources->realOutput.get(),
                                            resources->presentWidth,
                                            resources->presentHeight,
                                            resources->presentVkFormat);
            resources->realOutputImage = real.image;
            resources->realOutputMemory = real.memory;
            resources->realOutputView = real.view;
            auto interp = importOwnedColorAhb(g_vk->device, g_vk->memProps,
                                              resources->interpOutput.get(),
                                              resources->presentWidth,
                                              resources->presentHeight,
                                              resources->presentVkFormat);
            resources->interpOutputImage = interp.image;
            resources->interpOutputMemory = interp.memory;
            resources->interpOutputView = interp.view;
            auto lsfgOut = importOwnedColorAhb(g_vk->device, g_vk->memProps,
                                               resources->outputs[0].get(), ctxWidth, ctxHeight,
                                               resources->vkFormat, useZeroFg);
            resources->lsfgOutputImage = lsfgOut.image;
            resources->lsfgOutputMemory = lsfgOut.memory;
            resources->lsfgOutputView = lsfgOut.view;
            auto fsrIntermediate = createDeviceColorImage(
                g_vk->device,
                g_vk->memProps,
                resources->presentWidth,
                resources->presentHeight,
                fsrMidFormat);
            resources->fsrIntermediateImage = fsrIntermediate.image;
            resources->fsrIntermediateMemory = fsrIntermediate.memory;
            resources->fsrIntermediateView = fsrIntermediate.view;
        }
        const auto ownedImportEnd = std::chrono::steady_clock::now();
        LOGI("stage3.2 bootstrap timing: importOwnedRgbaAhb=%lldms total=%lldms",
             static_cast<long long>(elapsedMs(ownedImportStart, ownedImportEnd)),
             static_cast<long long>(elapsedMs(bootStart, ownedImportEnd)));

        // 编译内嵌的 YUV→RGBA compute shader（descriptor 套件需要 ycbcr conversion，
        // 留到 iii.b 接到首帧时再建）。
        const auto shaderModuleStart = std::chrono::steady_clock::now();
        {
            size_t shaderSize = k_yuv_to_rgba_spv_size;
            const uint32_t* shaderCode = k_yuv_to_rgba_spv;
            if (resources->vkFormat == VK_FORMAT_R16G16B16A16_SFLOAT) {
                shaderSize = k_yuv_to_rgba16f_spv_size;
                shaderCode = k_yuv_to_rgba16f_spv;
            } else if (resources->vkFormat == VK_FORMAT_A2B10G10R10_UNORM_PACK32) {
                shaderSize = k_yuv_to_rgb10a2_spv_size;
                shaderCode = k_yuv_to_rgb10a2_spv;
            }
            VkShaderModuleCreateInfo smCi{
                .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
                .pNext = nullptr,
                .flags = 0,
                .codeSize = shaderSize,
                .pCode = shaderCode,
            };
            if (vkCreateShaderModule(g_vk->device, &smCi, nullptr, &resources->shaderModule) != VK_SUCCESS) {
                throw std::runtime_error("vkCreateShaderModule (yuv_to_rgba) failed");
            }
        }
        {
            if (resources->presentVkFormat != resources->vkFormat) {
                VkShaderModuleCreateInfo smCi{
                    .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
                    .pNext = nullptr,
                    .flags = 0,
                    .codeSize = k_yuv_to_rgb10a2_spv_size,
                    .pCode = k_yuv_to_rgb10a2_spv,
                };
                if (vkCreateShaderModule(g_vk->device, &smCi, nullptr,
                                         &resources->presentShaderModule) != VK_SUCCESS) {
                    throw std::runtime_error("vkCreateShaderModule (yuv_to_rgb10a2) failed");
                }
            }
        }
        {
            const auto shader = FsrUpscaler::easuShaderForIntermediateFormat(fsrMidFormat);
            VkShaderModuleCreateInfo smCi{
                .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
                .pNext = nullptr,
                .flags = 0,
                .codeSize = shader.size,
                .pCode = shader.code,
            };
            if (vkCreateShaderModule(g_vk->device, &smCi, nullptr, &resources->upscaleShaderModule) != VK_SUCCESS) {
                throw std::runtime_error(std::string("vkCreateShaderModule (") + shader.name + ") failed");
            }
        }
        {
            const auto shader = FsrUpscaler::rcasShaderForOutputFormat(resources->presentVkFormat);
            VkShaderModuleCreateInfo smCi{
                .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
                .pNext = nullptr,
                .flags = 0,
                .codeSize = shader.size,
                .pCode = shader.code,
            };
            if (vkCreateShaderModule(g_vk->device, &smCi, nullptr,
                                     &resources->upscaleRcasShaderModule) != VK_SUCCESS) {
                throw std::runtime_error(std::string("vkCreateShaderModule (") + shader.name + ") failed");
            }
        }
        const auto shaderModuleEnd = std::chrono::steady_clock::now();
        LOGI("stage3.2 bootstrap timing: shaderModules=%lldms total=%lldms",
             static_cast<long long>(elapsedMs(shaderModuleStart, shaderModuleEnd)),
             static_cast<long long>(elapsedMs(bootStart, shaderModuleEnd)));
        LOGI("stage3.3a-iii.a: owned RGBA AHB imported ok fg=%ux%u present=%ux%u srcUvScale=%.4fx%.4f",
             resources->width, resources->height,
             resources->presentWidth, resources->presentHeight,
             resources->srcUvScaleX, resources->srcUvScaleY);

        g_context = std::move(resources);

        // Build upscale pipelines eagerly so swapchain-extent SGSR1/FSR1 descriptors
        // can reuse upscaleDsLayout/upscalePipelineLayout/upscalePipeline immediately.
        if (!ensureUpscalePipelineLocked()) {
            LOGW("stage3.3u: eager ensureUpscalePipelineLocked failed during bootstrap (bridge=%d pureUpscale=%d)",
                 static_cast<int>(g_context->usingDualDriverBridge),
                 static_cast<int>(g_context->pureUpscaleOnly));
        }

        // 之前这里调一次 LSFG presentContext 做 smoke，但会让 LSFG 内部 frameIdx 起点变成 1，
        // 与本侧 pingPongIndex 起点 0 错位（slot mismatch，3.3b 的插帧会读到错误 slot）。
        // 删掉 smoke：3.3b 的真实 dispatch+presentContext 已经覆盖了 LSFG 调用路径。

        LOGI("stage3.2 bootstrap ok: backend=%s pureUpscale=%d context=%d outputs=%zu",
             g_context->pureUpscaleOnly ? "upscale-1x" : (g_context->usingZeroFg ? "zerofg" : "lsfg"),
             static_cast<int>(g_context->pureUpscaleOnly),
             g_context->contextId,
             g_context->outputs.size());

        g_appliedTuningEpoch.store(tuningEpochLocked, std::memory_order_release);
        g_contextBootState.store(ContextBootState::kReady, std::memory_order_release);
        return true;
    } catch (const std::exception& e) {
        unsetenv("DISABLE_LSFG"); // NOLINT(concurrency-mt-unsafe)
        LOGE("stage3.2 bootstrap failed: %s", e.what());
        const bool wasLsfg =
            g_context != nullptr ? (!g_context->usingZeroFg && !g_context->pureUpscaleOnly)
                                 : (!desiredPureUpscaleOnly &&
                                    g_backend.load(std::memory_order_acquire) != static_cast<int32_t>(Backend::kZeroFg));
        if (wasLsfg) {
            LSFG_3_1::finalize();
        }
        if (g_vk != nullptr && g_vk->device != VK_NULL_HANDLE) {
            vkDeviceWaitIdle(g_vk->device);
        }
        if (g_ahbProducer != nullptr) {
            g_ahbProducer->clearTargets();
        }
        const bool wasTurnip = (g_vk != nullptr && g_vk->driverSource == VulkanDriverSource::kTurnip);
        g_context.reset();
        g_vk.reset();
        if (wasTurnip) {
            g_ycbcrImportUnavailable.store(true, std::memory_order_release);
        }
        g_contextBootState.store(ContextBootState::kFailed, std::memory_order_release);
        return false;
    }
}

void adjustActivePyrowaveDecoders(int delta) {
    if (delta > 0) {
        g_activePyrowaveDecoders.fetch_add(delta, std::memory_order_acq_rel);
    } else if (delta < 0) {
        const int32_t prev = g_activePyrowaveDecoders.fetch_add(delta, std::memory_order_acq_rel);
        if (prev + delta < 0) {
            g_activePyrowaveDecoders.store(0, std::memory_order_release);
        }
    }
}

bool hasActivePyrowaveDecoders() {
    return g_activePyrowaveDecoders.load(std::memory_order_acquire) > 0;
}

bool isYcbcrImportUnavailable() {
    return g_ycbcrImportUnavailable.load(std::memory_order_acquire);
}

bool prewarmContext(int width, int height) {
    if (hasActivePyrowaveDecoders()) {
        LOGI("stage3.2 prewarm skipped: active PyroWave session owns Vulkan loader");
        return false;
    }
    if (width <= 0 || height <= 0) {
        LOGW("stage3.2 prewarm skipped: invalid stream size %dx%d", width, height);
        return false;
    }

    const ContextBootState state = g_contextBootState.load(std::memory_order_acquire);
    if (state == ContextBootState::kReady) {
        LOGI("stage3.2 prewarm skipped: context already ready stream=%dx%d", width, height);
        return true;
    }
    if (state == ContextBootState::kFailed) {
        LOGW("stage3.2 prewarm skipped: context already failed stream=%dx%d", width, height);
        return false;
    }

    AHardwareBuffer_Desc desc{
        .width = static_cast<uint32_t>(width),
        .height = static_cast<uint32_t>(height),
        .layers = 1,
        .format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
        .usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                 AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT,
        .stride = 0,
        .rfu0 = 0,
        .rfu1 = 0,
    };

    AHardwareBuffer* raw = nullptr;
    if (AHardwareBuffer_allocate(&desc, &raw) != 0 || raw == nullptr) {
        LOGW("stage3.2 prewarm failed: probe AHB allocate %dx%d", width, height);
        return false;
    }

    AhbPtr probeAhb(raw);
    LOGI("stage3.2 prewarm start: backend=%s stream=%dx%d target=%d internalWidth=%d",
         g_backend.load(std::memory_order_acquire) == static_cast<int32_t>(Backend::kZeroFg)
             ? "zerofg" : "lsfg",
         width, height,
         g_outputFrameRate.load(std::memory_order_acquire),
         g_internalFramegenWidth.load(std::memory_order_acquire));
    return ensureContextBootstrapped(
        probeAhb.get(),
        width,
        height,
        AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM);
}

StatsSnapshot getStatsSnapshot() {
    StatsSnapshot pyrowaveSnapshot{};
    if (tryReadPyrowaveZeroFgStats(pyrowaveSnapshot)) {
        return pyrowaveSnapshot;
    }
    StatsSnapshot snapshot{};
    snapshot.realFrames = g_statsRealFrames.load(std::memory_order_acquire);
    snapshot.interpolatedFrames = g_statsInterpolatedFrames.load(std::memory_order_acquire);
    snapshot.bypassFrames = g_statsBypassFrames.load(std::memory_order_acquire);
    snapshot.realOnlyFrames = g_statsRealOnlyFrames.load(std::memory_order_acquire);
    snapshot.presenterDrops = g_statsPresenterDrops.load(std::memory_order_acquire);
    snapshot.fallbackFrames = g_statsFallbackFrames.load(std::memory_order_acquire);
    snapshot.queueDepth = g_statsQueueDepth.load(std::memory_order_acquire);
    snapshot.outputFrameRate = g_outputFrameRate.load(std::memory_order_acquire);
    snapshot.inputFpsTenths = g_statsInputFpsTenths.load(std::memory_order_acquire);
    snapshot.mode = g_statsMode.load(std::memory_order_acquire);
    snapshot.lastLsfgWaitMs = g_statsLastLsfgWaitMs.load(std::memory_order_acquire);
    snapshot.lastBlitMs = g_statsLastBlitMs.load(std::memory_order_acquire);
    return snapshot;
}

void destroySwapchainResourcesLocked(VkDevice device) {
    if (device != VK_NULL_HANDLE) {
        if (g_swapchain.rcasDsPool != VK_NULL_HANDLE) {
            vkDestroyDescriptorPool(device, g_swapchain.rcasDsPool, nullptr);
            g_swapchain.rcasDsPool = VK_NULL_HANDLE;
        }
        g_swapchain.rcasDsSets.clear();
        g_swapchain.easuInterpDs = VK_NULL_HANDLE;
        g_swapchain.easuInputDs[0] = VK_NULL_HANDLE;
        g_swapchain.easuInputDs[1] = VK_NULL_HANDLE;
        g_swapchain.easuRealDs = VK_NULL_HANDLE;
        g_swapchain.sgsrInterpDsSets.clear();
        g_swapchain.sgsrInputDsSets[0].clear();
        g_swapchain.sgsrInputDsSets[1].clear();
        g_swapchain.sgsrRealDsSets.clear();
        if (g_swapchain.sgsrPipeline != VK_NULL_HANDLE) {
            vkDestroyPipeline(device, g_swapchain.sgsrPipeline, nullptr);
            g_swapchain.sgsrPipeline = VK_NULL_HANDLE;
        }
        if (g_swapchain.sgsrShaderModule != VK_NULL_HANDLE) {
            vkDestroyShaderModule(device, g_swapchain.sgsrShaderModule, nullptr);
            g_swapchain.sgsrShaderModule = VK_NULL_HANDLE;
        }
        if (g_swapchain.rcasPipeline != VK_NULL_HANDLE) {
            vkDestroyPipeline(device, g_swapchain.rcasPipeline, nullptr);
            g_swapchain.rcasPipeline = VK_NULL_HANDLE;
        }
        if (g_swapchain.rcasShaderModule != VK_NULL_HANDLE) {
            vkDestroyShaderModule(device, g_swapchain.rcasShaderModule, nullptr);
            g_swapchain.rcasShaderModule = VK_NULL_HANDLE;
        }
        if (g_swapchain.fsrMidView != VK_NULL_HANDLE) {
            vkDestroyImageView(device, g_swapchain.fsrMidView, nullptr);
            g_swapchain.fsrMidView = VK_NULL_HANDLE;
        }
        if (g_swapchain.fsrMidImage != VK_NULL_HANDLE) {
            vkDestroyImage(device, g_swapchain.fsrMidImage, nullptr);
            g_swapchain.fsrMidImage = VK_NULL_HANDLE;
        }
        if (g_swapchain.fsrMidMemory != VK_NULL_HANDLE) {
            vkFreeMemory(device, g_swapchain.fsrMidMemory, nullptr);
            g_swapchain.fsrMidMemory = VK_NULL_HANDLE;
        }
        if (g_swapchain.fallbackOutView != VK_NULL_HANDLE) {
            vkDestroyImageView(device, g_swapchain.fallbackOutView, nullptr);
            g_swapchain.fallbackOutView = VK_NULL_HANDLE;
        }
        if (g_swapchain.fallbackOutImage != VK_NULL_HANDLE) {
            vkDestroyImage(device, g_swapchain.fallbackOutImage, nullptr);
            g_swapchain.fallbackOutImage = VK_NULL_HANDLE;
        }
        if (g_swapchain.fallbackOutMemory != VK_NULL_HANDLE) {
            vkFreeMemory(device, g_swapchain.fallbackOutMemory, nullptr);
            g_swapchain.fallbackOutMemory = VK_NULL_HANDLE;
        }
        for (auto sem : g_swapchain.renderDoneSems) {
            if (sem != VK_NULL_HANDLE) {
                vkDestroySemaphore(device, sem, nullptr);
            }
        }
        g_swapchain.renderDoneSems.clear();
        for (auto view : g_swapchain.views) {
            if (view != VK_NULL_HANDLE) {
                vkDestroyImageView(device, view, nullptr);
            }
        }
        g_swapchain.views.clear();
        if (g_swapchain.swapchain != VK_NULL_HANDLE) {
            vkDestroySwapchainKHR(device, g_swapchain.swapchain, nullptr);
            g_swapchain.swapchain = VK_NULL_HANDLE;
        }
    }
    g_swapchain.images.clear();
    g_swapchain.format = VK_FORMAT_UNDEFINED;
    g_swapchain.extent = {};
    g_swapchain.windowWidth = 0;
    g_swapchain.windowHeight = 0;
    g_swapchain.supportsStorage = false;
    g_swapchain.supportsTransferDst = false;
    g_swapchain.hdrMetaApplied = false;
    g_swapchain.needsRecreate = false;
}

void applySwapchainHdrMetadataLocked(const char* reason) {
    if (g_vk == nullptr || g_context == nullptr || g_swapchain.swapchain == VK_NULL_HANDLE) {
        return;
    }
    if (!g_context->hdrPassthrough || g_context->hdrMode != kHdrModeHdr10) {
        g_swapchain.hdrMetaApplied = false;
        return;
    }
    if (g_vk->setHdrMetadataExt == nullptr) {
        g_swapchain.hdrMetaApplied = false;
        LOGW("stage3.3c: HDR10 metadata skipped (%s): VK_EXT_hdr_metadata unavailable", reason);
        return;
    }
    if (!g_hdrMetadataSnapshot.enabled || !g_hdrMetadataSnapshot.valid) {
        g_swapchain.hdrMetaApplied = false;
        LOGI("stage3.3c: HDR10 metadata skipped (%s): enabled=%d valid=%d",
             reason,
             static_cast<int>(g_hdrMetadataSnapshot.enabled),
             static_cast<int>(g_hdrMetadataSnapshot.valid));
        return;
    }
    const bool applied = moonlight::pyrowave::apply_swapchain_hdr_metadata(
        g_vk->device,
        g_swapchain.swapchain,
        g_vk->setHdrMetadataExt,
        g_hdrMetadataSnapshot.metadata);
    g_swapchain.hdrMetaApplied = applied;
    LOGI("stage3.3c: HDR10 metadata applied=%d reason=%s "
         "maxLum=%.1f minLum=%.4f maxCLL=%.1f maxFALL=%.1f",
         static_cast<int>(applied),
         reason,
         g_hdrMetadataSnapshot.metadata.max_display_luminance,
         g_hdrMetadataSnapshot.metadata.min_display_luminance,
         g_hdrMetadataSnapshot.metadata.max_content_light_level,
         g_hdrMetadataSnapshot.metadata.max_frame_average_light_level);
}

void destroySwapchainLocked(bool clearFailedFlag) {
    g_activeSwapchainEpoch.store(0, std::memory_order_release);
    g_swapchainNeedsRecreate.store(false, std::memory_order_release);
    {
        std::lock_guard<std::mutex> pLock(g_presentMutex);
        g_inFlightAcquired = 0;
    }
    g_presentSlotCv.notify_all();
    if (g_vk != nullptr && g_vk->device != VK_NULL_HANDLE) {
        std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
        vkDeviceWaitIdle(g_vk->device);
        if (g_context != nullptr) {
            for (auto& slot : g_context->submitSlots) {
                slot.submitted = false;
                slot.queryPending = false;
            }
        }
        destroySwapchainResourcesLocked(g_vk->device);
    } else {
        destroySwapchainResourcesLocked(VK_NULL_HANDLE);
    }
    if (g_vk != nullptr && g_vk->instance != VK_NULL_HANDLE &&
        g_swapchain.surface != VK_NULL_HANDLE) {
        vkDestroySurfaceKHR(g_vk->instance, g_swapchain.surface, nullptr);
    }
    g_swapchain.surface = VK_NULL_HANDLE;
    g_swapchain.window = nullptr;
    if (clearFailedFlag) {
        g_swapchain.failedForWindow = false;
        g_swapchain.failedWindow = nullptr;
    }
}

void ensureSwapchainRcasDescriptorsLocked() {
    if (g_vk == nullptr || g_context == nullptr ||
        g_swapchain.swapchain == VK_NULL_HANDLE ||
        g_swapchain.extent.width == 0 ||
        g_swapchain.extent.height == 0 ||
        g_swapchain.views.empty() ||
        !g_swapchain.rcasDsSets.empty()) {
        return;
    }
    if (!ensureUpscalePipelineLocked()) {
        return;
    }
    if (g_context->upscaleDsLayout == VK_NULL_HANDLE ||
        g_context->upscalePipelineLayout == VK_NULL_HANDLE ||
        g_context->rgbaSampler == VK_NULL_HANDLE) {
        return;
    }

    VkDevice device = g_vk->device;
    const uint32_t count = static_cast<uint32_t>(g_swapchain.views.size());
    const VkFormat midFmt = g_context->hdrPassthrough
        ? VK_FORMAT_R16G16B16A16_SFLOAT
        : VK_FORMAT_R8G8B8A8_UNORM;

    try {
        if (g_swapchain.fsrMidImage == VK_NULL_HANDLE) {
            auto mid = createDeviceColorImage(
                device, g_vk->memProps,
                g_swapchain.extent.width, g_swapchain.extent.height,
                midFmt);
            g_swapchain.fsrMidImage = mid.image;
            g_swapchain.fsrMidMemory = mid.memory;
            g_swapchain.fsrMidView = mid.view;
        }
        if (!g_swapchain.supportsStorage && g_swapchain.fallbackOutImage == VK_NULL_HANDLE) {
            auto fb = createDeviceColorImage(
                device, g_vk->memProps,
                g_swapchain.extent.width, g_swapchain.extent.height,
                g_swapchain.format);
            g_swapchain.fallbackOutImage = fb.image;
            g_swapchain.fallbackOutMemory = fb.memory;
            g_swapchain.fallbackOutView = fb.view;
        }
    } catch (const std::exception& e) {
        LOGW("stage3.3c: swapchain upscale image alloc failed: %s", e.what());
        return;
    }

    auto createSwapchainComputePipe = [&](const uint32_t* code, size_t size,
                                          VkShaderModule* outMod, VkPipeline* outPipe,
                                          const char* name) {
        if (*outPipe != VK_NULL_HANDLE) return;
        VkShaderModuleCreateInfo smCi{
            .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .codeSize = size,
            .pCode = code,
        };
        if (vkCreateShaderModule(device, &smCi, nullptr, outMod) != VK_SUCCESS) {
            LOGW("stage3.3c: vkCreateShaderModule(%s) failed", name);
            return;
        }
        VkComputePipelineCreateInfo pipeCi{
            .sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .stage = {
                .sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,
                .pNext = nullptr,
                .flags = 0,
                .stage = VK_SHADER_STAGE_COMPUTE_BIT,
                .module = *outMod,
                .pName = "main",
                .pSpecializationInfo = nullptr,
            },
            .layout = g_context->upscalePipelineLayout,
            .basePipelineHandle = VK_NULL_HANDLE,
            .basePipelineIndex = -1,
        };
        if (vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &pipeCi, nullptr, outPipe) != VK_SUCCESS) {
            LOGW("stage3.3c: vkCreateComputePipelines(%s) failed", name);
            vkDestroyShaderModule(device, *outMod, nullptr);
            *outMod = VK_NULL_HANDLE;
            *outPipe = VK_NULL_HANDLE;
        }
    };

    const auto rcasBlob = FsrUpscaler::rcasShaderForOutputFormat(g_swapchain.format);
    createSwapchainComputePipe(rcasBlob.code, rcasBlob.size,
                               &g_swapchain.rcasShaderModule, &g_swapchain.rcasPipeline,
                               rcasBlob.name);
    const auto sgsrBlob = SgsrUpscaler::shaderForOutputFormat(g_swapchain.format);
    createSwapchainComputePipe(sgsrBlob.code, sgsrBlob.size,
                               &g_swapchain.sgsrShaderModule, &g_swapchain.sgsrPipeline,
                               sgsrBlob.name);

    // Total descriptor sets: count (RCAS) + 4 (EASU sources) + 4*count (SGSR1 sources).
    const uint32_t totalSets = count + 4U + (count * 4U);
    VkDescriptorPoolSize poolSizes[2]{
        {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, totalSets},
        {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, totalSets},
    };
    VkDescriptorPoolCreateInfo dpCi{
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .maxSets = totalSets,
        .poolSizeCount = 2,
        .pPoolSizes = poolSizes,
    };
    if (vkCreateDescriptorPool(device, &dpCi, nullptr, &g_swapchain.rcasDsPool) != VK_SUCCESS) {
        LOGW("stage3.3c: swapchain upscale descriptor pool failed; falling back to blit");
        return;
    }
    std::vector<VkDescriptorSetLayout> layouts(totalSets, g_context->upscaleDsLayout);
    std::vector<VkDescriptorSet> allSets(totalSets, VK_NULL_HANDLE);
    VkDescriptorSetAllocateInfo dsAi{
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
        .pNext = nullptr,
        .descriptorPool = g_swapchain.rcasDsPool,
        .descriptorSetCount = totalSets,
        .pSetLayouts = layouts.data(),
    };
    if (vkAllocateDescriptorSets(device, &dsAi, allSets.data()) != VK_SUCCESS) {
        LOGW("stage3.3c: swapchain upscale descriptor alloc failed; falling back to blit");
        vkDestroyDescriptorPool(device, g_swapchain.rcasDsPool, nullptr);
        g_swapchain.rcasDsPool = VK_NULL_HANDLE;
        return;
    }

    auto bindPair = [&](VkDescriptorSet set, VkImageView srcView, VkImageView dstView) {
        if (set == VK_NULL_HANDLE || srcView == VK_NULL_HANDLE || dstView == VK_NULL_HANDLE) {
            return;
        }
        const VkDescriptorImageInfo srcInfo{
            g_context->rgbaSampler,
            srcView,
            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
        };
        const VkDescriptorImageInfo dstInfo{
            VK_NULL_HANDLE,
            dstView,
            VK_IMAGE_LAYOUT_GENERAL,
        };
        VkWriteDescriptorSet writes[2]{};
        writes[0].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        writes[0].dstSet = set;
        writes[0].dstBinding = 0;
        writes[0].descriptorCount = 1;
        writes[0].descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        writes[0].pImageInfo = &srcInfo;
        writes[1].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        writes[1].dstSet = set;
        writes[1].dstBinding = 1;
        writes[1].descriptorCount = 1;
        writes[1].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
        writes[1].pImageInfo = &dstInfo;
        vkUpdateDescriptorSets(device, 2, writes, 0, nullptr);
    };

    size_t cursor = 0;
    g_swapchain.rcasDsSets.assign(allSets.begin() + cursor, allSets.begin() + cursor + count);
    cursor += count;
    g_swapchain.easuInterpDs = allSets[cursor++];
    g_swapchain.easuInputDs[0] = allSets[cursor++];
    g_swapchain.easuInputDs[1] = allSets[cursor++];
    g_swapchain.easuRealDs = allSets[cursor++];
    g_swapchain.sgsrInterpDsSets.assign(allSets.begin() + cursor, allSets.begin() + cursor + count);
    cursor += count;
    g_swapchain.sgsrInputDsSets[0].assign(allSets.begin() + cursor, allSets.begin() + cursor + count);
    cursor += count;
    g_swapchain.sgsrInputDsSets[1].assign(allSets.begin() + cursor, allSets.begin() + cursor + count);
    cursor += count;
    g_swapchain.sgsrRealDsSets.assign(allSets.begin() + cursor, allSets.begin() + cursor + count);

    bindPair(g_swapchain.easuInterpDs, g_context->lsfgOutputView, g_swapchain.fsrMidView);
    bindPair(g_swapchain.easuInputDs[0], g_context->input0View, g_swapchain.fsrMidView);
    bindPair(g_swapchain.easuInputDs[1], g_context->input1View, g_swapchain.fsrMidView);
    bindPair(g_swapchain.easuRealDs, g_context->realOutputView, g_swapchain.fsrMidView);

    for (uint32_t i = 0; i < count; ++i) {
        VkImageView outView = g_swapchain.supportsStorage
            ? g_swapchain.views[i]
            : g_swapchain.fallbackOutView;
        bindPair(g_swapchain.rcasDsSets[i], g_swapchain.fsrMidView, outView);
        bindPair(g_swapchain.sgsrInterpDsSets[i], g_context->lsfgOutputView, outView);
        bindPair(g_swapchain.sgsrInputDsSets[0][i], g_context->input0View, outView);
        bindPair(g_swapchain.sgsrInputDsSets[1][i], g_context->input1View, outView);
        bindPair(g_swapchain.sgsrRealDsSets[i], g_context->realOutputView, outView);
    }
    LOGI("stage3.3c: swapchain upscale ready extent=%ux%u fmt=%d storage=%d sgsr=%d rcas=%d",
         g_swapchain.extent.width, g_swapchain.extent.height,
         static_cast<int>(g_swapchain.format),
         static_cast<int>(g_swapchain.supportsStorage),
         static_cast<int>(g_swapchain.sgsrPipeline != VK_NULL_HANDLE),
         static_cast<int>(g_swapchain.rcasPipeline != VK_NULL_HANDLE));
}

std::string readPresentModePreference() {
    char propValue[PROP_VALUE_MAX]{};
    const int len = __system_property_get("debug.moonlight.fg_present_mode", propValue);
    if (len > 0) {
        std::string v(propValue, static_cast<size_t>(len));
        std::transform(v.begin(), v.end(), v.begin(), [](unsigned char c) {
            return static_cast<char>(std::tolower(c));
        });
        return v;
    }
    return "auto";
}

bool ensureSwapchainLocked() {
    if (g_vk == nullptr || g_context == nullptr || g_outputWindow == nullptr) {
        return false;
    }
    if (!g_vk->surfaceExtensionsEnabled || !g_vk->swapchainExtensionEnabled) {
        return false;
    }
    // Check if swapchain needs teardown/recreate (window pointer change, size change, or OUT_OF_DATE/SUBOPTIMAL).
    const int32_t curWinW = ANativeWindow_getWidth(g_outputWindow);
    const int32_t curWinH = ANativeWindow_getHeight(g_outputWindow);
    const bool windowChanged = (g_swapchain.window != g_outputWindow);
    const bool sizeChanged = (g_swapchain.swapchain != VK_NULL_HANDLE &&
                              curWinW > 0 && curWinH > 0 &&
                              (static_cast<uint32_t>(curWinW) != g_swapchain.windowWidth ||
                               static_cast<uint32_t>(curWinH) != g_swapchain.windowHeight));
    const bool flagRecreate = g_swapchainNeedsRecreate.load(std::memory_order_acquire) ||
                              g_swapchain.needsRecreate;

    if (g_swapchain.swapchain != VK_NULL_HANDLE && !windowChanged && !sizeChanged && !flagRecreate) {
        ensureSwapchainRcasDescriptorsLocked();
        return true;
    }
    if (g_swapchain.failedForWindow && g_swapchain.failedWindow == g_outputWindow) {
        return false;
    }
    if (g_swapchain.failedForWindow && g_swapchain.failedWindow != g_outputWindow) {
        g_swapchain.failedForWindow = false;
        g_swapchain.failedWindow = nullptr;
    }
    if (curWinW <= 0 || curWinH <= 0) {
        return false;
    }
    const auto now = std::chrono::steady_clock::now();
    if (flagRecreate && !isUnsetTimePoint(g_swapchain.lastRecreateAttempt) &&
        now - g_swapchain.lastRecreateAttempt < std::chrono::milliseconds(150)) {
        return g_swapchain.swapchain != VK_NULL_HANDLE;
    }

    // Stop presenter thread FIRST so no in-flight vkQueuePresentKHR touches old swapchain/surface.
    if (g_swapchain.swapchain != VK_NULL_HANDLE || g_swapchain.surface != VK_NULL_HANDLE) {
        g_activeSwapchainEpoch.store(0, std::memory_order_release);
        stopPresenterThread();
        if (windowChanged) {
            destroySwapchainLocked(true);
        } else {
            g_swapchainNeedsRecreate.store(false, std::memory_order_release);
            std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
            vkDeviceWaitIdle(g_vk->device);
            for (auto& slot : g_context->submitSlots) {
                slot.submitted = false;
                slot.queryPending = false;
            }
            destroySwapchainResourcesLocked(g_vk->device);
        }
    }

    g_swapchain.lastRecreateAttempt = now;
    g_swapchain.window = g_outputWindow;

    if (g_swapchain.surface == VK_NULL_HANDLE) {
        VkAndroidSurfaceCreateInfoKHR surfaceCi{
            .sType = VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR,
            .pNext = nullptr,
            .flags = 0,
            .window = g_outputWindow,
        };
        const VkResult sRes = vkCreateAndroidSurfaceKHR(
            g_vk->instance, &surfaceCi, nullptr, &g_swapchain.surface);
        if (sRes != VK_SUCCESS) {
            LOGW("stage3.3c: vkCreateAndroidSurfaceKHR failed res=%d; falling back to ANativeWindow_lock",
                 static_cast<int>(sRes));
            g_swapchain.failedForWindow = true; g_swapchain.failedWindow = g_outputWindow;
            return false;
        }
    }

    VkBool32 presentSupported = VK_FALSE;
    if (vkGetPhysicalDeviceSurfaceSupportKHR(
            g_vk->physicalDevice, g_vk->queueFamilyIndex, g_swapchain.surface, &presentSupported) != VK_SUCCESS ||
        presentSupported != VK_TRUE) {
        LOGW("stage3.3c: queue family %u lacks surface present support; falling back",
             g_vk->queueFamilyIndex);
        destroySwapchainLocked(false);
        g_swapchain.failedForWindow = true; g_swapchain.failedWindow = g_outputWindow;
        return false;
    }

    // Enumerate formats.
    uint32_t fmtCount = 0;
    if (vkGetPhysicalDeviceSurfaceFormatsKHR(g_vk->physicalDevice, g_swapchain.surface, &fmtCount, nullptr) != VK_SUCCESS ||
        fmtCount == 0) {
        LOGW("stage3.3c: surface exposes no formats; falling back");
        destroySwapchainLocked(false);
        g_swapchain.failedForWindow = true; g_swapchain.failedWindow = g_outputWindow;
        return false;
    }
    std::vector<VkSurfaceFormatKHR> formats(fmtCount);
    vkGetPhysicalDeviceSurfaceFormatsKHR(g_vk->physicalDevice, g_swapchain.surface, &fmtCount, formats.data());

    auto formatListString = [&]() {
        std::string s;
        for (size_t i = 0; i < formats.size(); ++i) {
            if (i > 0) s += ", ";
            s += "fmt=" + std::to_string(static_cast<int>(formats[i].format)) +
                 "/cs=" + std::to_string(static_cast<int>(formats[i].colorSpace));
        }
        return s;
    };

    VkSurfaceFormatKHR selected{};
    bool foundFmt = false;
    bool needsWindowDataspaceOverride = false;
    if (g_context->hdrPassthrough) {
        const bool allowHdrDsOverride = readHdrDataspaceOverrideEnabled();
        if (!g_vk->colorSpaceExtensionEnabled && !allowHdrDsOverride) {
            LOGW("stage3.3c: HDR swapchain skipped (VK_EXT_swapchain_colorspace unavailable); falling back");
            destroySwapchainLocked(false);
            g_swapchain.failedForWindow = true; g_swapchain.failedWindow = g_outputWindow;
            return false;
        }
        const VkColorSpaceKHR targetSpace = g_context->hdrMode == kHdrModeHlg
            ? VK_COLOR_SPACE_HDR10_HLG_EXT
            : VK_COLOR_SPACE_HDR10_ST2084_EXT;
        LOGI("stage3.3c: HDR swapchain formats (targetCs=%d csExt=%d dsOverride=%d count=%u): [%s]",
             static_cast<int>(targetSpace),
             static_cast<int>(g_vk->colorSpaceExtensionEnabled),
             static_cast<int>(allowHdrDsOverride),
             fmtCount,
             formatListString().c_str());
        if (g_vk->colorSpaceExtensionEnabled) {
            for (const auto& f : formats) {
                if (f.format == VK_FORMAT_A2B10G10R10_UNORM_PACK32 && f.colorSpace == targetSpace) {
                    selected = f;
                    foundFmt = true;
                    break;
                }
            }
            if (!foundFmt) {
                for (const auto& f : formats) {
                    if (f.format == VK_FORMAT_R16G16B16A16_SFLOAT && f.colorSpace == targetSpace) {
                        selected = f;
                        foundFmt = true;
                        LOGI("stage3.3c: HDR swapchain selected FP16 fallback fmt=%d cs=%d",
                             static_cast<int>(f.format), static_cast<int>(f.colorSpace));
                        break;
                    }
                }
            }
        }
        if (!foundFmt && allowHdrDsOverride) {
            for (const auto& f : formats) {
                if (f.format == VK_FORMAT_A2B10G10R10_UNORM_PACK32 &&
                    f.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                    selected = f;
                    foundFmt = true;
                    needsWindowDataspaceOverride = true;
                    LOGI("stage3.3c: HDR swapchain selected fmt=%d/cs=%d with ANativeWindow dataspace override (targetDs=0x%x)",
                         static_cast<int>(f.format),
                         static_cast<int>(f.colorSpace),
                         static_cast<unsigned>(g_context->windowDataspace));
                    break;
                }
            }
        }
    } else {
        for (const auto& f : formats) {
            if (f.format == VK_FORMAT_R8G8B8A8_UNORM &&
                f.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                selected = f;
                foundFmt = true;
                break;
            }
        }
        if (!foundFmt) {
            for (const auto& f : formats) {
                if (f.format == VK_FORMAT_B8G8R8A8_UNORM &&
                    f.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                    selected = f;
                    foundFmt = true;
                    break;
                }
            }
        }
    }
    if (!foundFmt) {
        LOGW("stage3.3c: no compatible swapchain surface format (hdr=%d, count=%u): [%s]; falling back",
             static_cast<int>(g_context->hdrPassthrough), fmtCount, formatListString().c_str());
        destroySwapchainLocked(false);
        g_swapchain.failedForWindow = true; g_swapchain.failedWindow = g_outputWindow;
        return false;
    }

    VkFormatProperties fmtProps{};
    vkGetPhysicalDeviceFormatProperties(g_vk->physicalDevice, selected.format, &fmtProps);
    VkSurfaceCapabilitiesKHR caps{};
    if (vkGetPhysicalDeviceSurfaceCapabilitiesKHR(g_vk->physicalDevice, g_swapchain.surface, &caps) != VK_SUCCESS) {
        LOGW("stage3.3c: vkGetPhysicalDeviceSurfaceCapabilitiesKHR failed; falling back");
        destroySwapchainLocked(false);
        g_swapchain.failedForWindow = true; g_swapchain.failedWindow = g_outputWindow;
        return false;
    }

    const bool supportsStorage =
        (caps.supportedUsageFlags & VK_IMAGE_USAGE_STORAGE_BIT) != 0 &&
        (fmtProps.optimalTilingFeatures & VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT) != 0;
    const bool supportsTransferDst =
        (caps.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_DST_BIT) != 0 &&
        (fmtProps.optimalTilingFeatures & VK_FORMAT_FEATURE_BLIT_DST_BIT) != 0;
    if (!supportsTransferDst) {
        LOGW("stage3.3c: swapchain format %d lacks TRANSFER_DST/BLIT_DST; falling back",
             static_cast<int>(selected.format));
        destroySwapchainLocked(false);
        g_swapchain.failedForWindow = true; g_swapchain.failedWindow = g_outputWindow;
        return false;
    }
    VkImageUsageFlags imageUsage = 0;
    if (supportsStorage) imageUsage |= VK_IMAGE_USAGE_STORAGE_BIT;
    if (supportsTransferDst) imageUsage |= VK_IMAGE_USAGE_TRANSFER_DST_BIT;

    // Enumerate present modes.
    uint32_t pmCount = 0;
    std::vector<VkPresentModeKHR> presentModes;
    if (vkGetPhysicalDeviceSurfacePresentModesKHR(
            g_vk->physicalDevice, g_swapchain.surface, &pmCount, nullptr) == VK_SUCCESS && pmCount > 0) {
        presentModes.resize(pmCount);
        vkGetPhysicalDeviceSurfacePresentModesKHR(
            g_vk->physicalDevice, g_swapchain.surface, &pmCount, presentModes.data());
    }
    auto hasMode = [&](VkPresentModeKHR m) {
        return std::find(presentModes.begin(), presentModes.end(), m) != presentModes.end();
    };
    std::string availModesStr;
    for (size_t i = 0; i < presentModes.size(); ++i) {
        if (i > 0) availModesStr += ",";
        const char* pmName = presentModeName(presentModes[i]);
        if (std::strcmp(pmName, "UNKNOWN") == 0) {
            availModesStr += std::to_string(static_cast<int>(presentModes[i]));
        } else {
            availModesStr += pmName;
        }
    }

    const std::string modePrefRaw = readPresentModePreference();
    const bool propOverride = !modePrefRaw.empty() && modePrefRaw != "auto";
    std::string modePref = modePrefRaw;
    VkPresentModeKHR chosenPresentMode = VK_PRESENT_MODE_FIFO_KHR;
    if (propOverride) {
        if (modePrefRaw == "fifo") {
            chosenPresentMode = VK_PRESENT_MODE_FIFO_KHR;
        } else if (modePrefRaw == "immediate") {
            if (hasMode(VK_PRESENT_MODE_IMMEDIATE_KHR)) chosenPresentMode = VK_PRESENT_MODE_IMMEDIATE_KHR;
            else if (hasMode(VK_PRESENT_MODE_MAILBOX_KHR)) chosenPresentMode = VK_PRESENT_MODE_MAILBOX_KHR;
        } else if (modePrefRaw == "mailbox") {
            if (hasMode(VK_PRESENT_MODE_MAILBOX_KHR)) chosenPresentMode = VK_PRESENT_MODE_MAILBOX_KHR;
            else chosenPresentMode = VK_PRESENT_MODE_FIFO_KHR;
        } else {
            modePref = "prop-unknown-fallback-fifo";
            chosenPresentMode = VK_PRESENT_MODE_FIFO_KHR;
        }
    } else {
        const bool isHdr = g_context->hdrPassthrough;
        const int32_t configuredMode = isHdr
            ? g_hdrSwapchainMode.load(std::memory_order_acquire)
            : g_sdrSwapchainMode.load(std::memory_order_acquire);
        if (configuredMode == kSwapchainModeMailbox) {
            modePref = isHdr ? "hdr-pref:mailbox" : "sdr-pref:mailbox";
            if (hasMode(VK_PRESENT_MODE_MAILBOX_KHR)) chosenPresentMode = VK_PRESENT_MODE_MAILBOX_KHR;
            else chosenPresentMode = VK_PRESENT_MODE_FIFO_KHR;
        } else {
            modePref = isHdr ? "hdr-pref:fifo" : "sdr-pref:fifo";
            chosenPresentMode = VK_PRESENT_MODE_FIFO_KHR;
        }
    }

    VkExtent2D extent = caps.currentExtent;
    if (extent.width == UINT32_MAX || extent.height == UINT32_MAX) {
        extent.width = std::clamp<uint32_t>(
            static_cast<uint32_t>(curWinW), caps.minImageExtent.width, caps.maxImageExtent.width);
        extent.height = std::clamp<uint32_t>(
            static_cast<uint32_t>(curWinH), caps.minImageExtent.height, caps.maxImageExtent.height);
    }

    // For ZeroFG under both FIFO and MAILBOX, allocate minImageCount + 6 images
    // (e.g. 10 on phone, 11 on tablet, well below max=64) so 4x ZeroPacer batches
    // have ample headroom above activeMult without hitting VK_TIMEOUT or self-deadlocking
    // on deferred batch tokens. Extra images stay in g_vkPresentQueue paced by ZeroPacer
    // rather than piling up in SurfaceFlinger.
    const uint32_t desiredImages =
        (chosenPresentMode == VK_PRESENT_MODE_MAILBOX_KHR || g_context->usingZeroFg)
            ? (caps.minImageCount + 6U)
            : std::max<uint32_t>(2U, caps.minImageCount);
    uint32_t imageCount = desiredImages;
    if (caps.maxImageCount != 0) {
        imageCount = std::min(imageCount, caps.maxImageCount);
    }

    // Prefer IDENTITY so SurfaceFlinger rotates the overlay cleanly (matches pyrowave_vulkan_decoder.cpp).
    VkSurfaceTransformFlagBitsKHR preTransform = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
    if ((caps.supportedTransforms & VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR) == 0) {
        preTransform = caps.currentTransform;
        LOGW("stage3.3c: identity preTransform unavailable (cur=0x%x); presentation may rotate",
             static_cast<unsigned>(preTransform));
    }

    const VkCompositeAlphaFlagBitsKHR compositeAlpha =
        (caps.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
            ? VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR
            : (caps.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR)
                ? VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR
                : (caps.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR)
                    ? VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR
                    : VK_COMPOSITE_ALPHA_POST_MULTIPLIED_BIT_KHR;

    VkSwapchainCreateInfoKHR scCi{
        .sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR,
        .pNext = nullptr,
        .flags = 0,
        .surface = g_swapchain.surface,
        .minImageCount = imageCount,
        .imageFormat = selected.format,
        .imageColorSpace = selected.colorSpace,
        .imageExtent = extent,
        .imageArrayLayers = 1,
        .imageUsage = imageUsage,
        .imageSharingMode = VK_SHARING_MODE_EXCLUSIVE,
        .queueFamilyIndexCount = 0,
        .pQueueFamilyIndices = nullptr,
        .preTransform = preTransform,
        .compositeAlpha = compositeAlpha,
        .presentMode = chosenPresentMode,
        .clipped = VK_TRUE,
        .oldSwapchain = VK_NULL_HANDLE,
    };
    const VkResult scRes = vkCreateSwapchainKHR(
        g_vk->device, &scCi, nullptr, &g_swapchain.swapchain);
    if (scRes != VK_SUCCESS) {
        LOGW("stage3.3c: vkCreateSwapchainKHR failed res=%d; falling back", static_cast<int>(scRes));
        destroySwapchainLocked(false);
        g_swapchain.failedForWindow = true; g_swapchain.failedWindow = g_outputWindow;
        return false;
    }

    int32_t hdrDsRc = 0;
    if (needsWindowDataspaceOverride) {
        hdrDsRc = ANativeWindow_setBuffersDataSpace(g_outputWindow, g_context->windowDataspace);
        if (hdrDsRc != 0) {
            LOGW("stage3.3c: ANativeWindow_setBuffersDataSpace(0x%x) failed rc=%d; falling back",
                 static_cast<unsigned>(g_context->windowDataspace), hdrDsRc);
            destroySwapchainLocked(false);
            g_swapchain.failedForWindow = true;
            g_swapchain.failedWindow = g_outputWindow;
            return false;
        }
    }

    uint32_t actualCount = 0;
    vkGetSwapchainImagesKHR(g_vk->device, g_swapchain.swapchain, &actualCount, nullptr);
    if (actualCount == 0) {
        LOGW("stage3.3c: swapchain returned 0 images; falling back");
        destroySwapchainLocked(false);
        g_swapchain.failedForWindow = true; g_swapchain.failedWindow = g_outputWindow;
        return false;
    }
    g_swapchain.images.resize(actualCount);
    vkGetSwapchainImagesKHR(g_vk->device, g_swapchain.swapchain, &actualCount, g_swapchain.images.data());
    g_swapchain.views.resize(actualCount, VK_NULL_HANDLE);
    g_swapchain.renderDoneSems.resize(actualCount, VK_NULL_HANDLE);

    VkSemaphoreCreateInfo semCi{.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
    for (uint32_t i = 0; i < actualCount; ++i) {
        VkImageViewCreateInfo viewCi{
            .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .image = g_swapchain.images[i],
            .viewType = VK_IMAGE_VIEW_TYPE_2D,
            .format = selected.format,
            .components = {VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY,
                           VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY},
            .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
        };
        if (vkCreateImageView(g_vk->device, &viewCi, nullptr, &g_swapchain.views[i]) != VK_SUCCESS ||
            vkCreateSemaphore(g_vk->device, &semCi, nullptr, &g_swapchain.renderDoneSems[i]) != VK_SUCCESS) {
            LOGW("stage3.3c: swapchain view/sem creation failed at idx=%u; falling back", i);
            destroySwapchainLocked(false);
            g_swapchain.failedForWindow = true; g_swapchain.failedWindow = g_outputWindow;
            return false;
        }
    }

    g_swapchain.epoch += 1;
    g_swapchain.format = selected.format;
    g_swapchain.colorSpace = selected.colorSpace;
    g_swapchain.extent = extent;
    g_swapchain.windowWidth = static_cast<uint32_t>(curWinW);
    g_swapchain.windowHeight = static_cast<uint32_t>(curWinH);
    g_swapchain.preTransform = preTransform;
    g_swapchain.currentTransform = caps.currentTransform;
    // On Android, choosing IDENTITY preTransform while the compositor is rotated
    // causes every acquire/present to return VK_SUBOPTIMAL_KHR even though the
    // image presents cleanly via HWC rotation. Never churn-recreate for that.
    g_swapchain.suboptimalFromPreTransform =
        (preTransform == VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR &&
         caps.currentTransform != VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR);
    g_swapchainIgnoreSuboptimal.store(g_swapchain.suboptimalFromPreTransform,
                                      std::memory_order_release);
    g_swapchain.compositeAlpha = compositeAlpha;
    g_swapchain.presentMode = chosenPresentMode;
    g_swapchain.supportsStorage = supportsStorage;
    g_swapchain.supportsTransferDst = supportsTransferDst;
    g_swapchain.needsRecreate = false;
    g_swapchain.failedForWindow = false;
    g_swapchain.failedWindow = nullptr;
    g_swapchain.minImageCount = caps.minImageCount;
    g_activeSwapchainEpoch.store(g_swapchain.epoch, std::memory_order_release);
    g_swapchainNeedsRecreate.store(false, std::memory_order_release);
    g_outputWindowHintedFps = 0;
    applyOutputWindowHintsLocked(false);
    ensureSwapchainRcasDescriptorsLocked();
    applySwapchainHdrMetadataLocked("swapchain-ready");

    LOGI("stage3.3c: swapchain ready epoch=%llu fmt=%d cs=%d extent=%ux%u win=%ux%u "
         "imgs=%u(min=%u,max=%u) mode=%s(pref=%s,avail=[%s]) preTransform=0x%x(cur=0x%x) "
         "alpha=0x%x storage=%d transferDst=%d displayTiming=%d rcasDirect=%d "
         "hdrPass=%d hdrMode=%d fullRange=%d hdrMetaApplied=%d "
         "hdrDsOverride=%d hdrDs=0x%x hdrDsRc=%d",
         static_cast<unsigned long long>(g_swapchain.epoch),
         static_cast<int>(selected.format),
         static_cast<int>(selected.colorSpace),
         extent.width, extent.height,
         g_swapchain.windowWidth, g_swapchain.windowHeight,
         actualCount, caps.minImageCount, caps.maxImageCount,
         presentModeName(chosenPresentMode),
         modePref.c_str(),
         availModesStr.c_str(),
         static_cast<unsigned>(preTransform),
         static_cast<unsigned>(caps.currentTransform),
         static_cast<unsigned>(compositeAlpha),
         static_cast<int>(supportsStorage),
         static_cast<int>(supportsTransferDst),
         static_cast<int>(g_vk->displayTimingEnabled),
         static_cast<int>(!g_swapchain.rcasDsSets.empty()),
         static_cast<int>(g_context->hdrPassthrough),
         g_context->hdrMode,
         static_cast<int>(g_context->hdrFullRange),
         static_cast<int>(g_swapchain.hdrMetaApplied),
         static_cast<int>(needsWindowDataspaceOverride),
         static_cast<unsigned>(needsWindowDataspaceOverride ? g_context->windowDataspace : 0),
         hdrDsRc);
    return true;
}

bool ensureSubmitSlotsLocked() {
    if (g_context == nullptr || g_vk == nullptr || g_vk->device == VK_NULL_HANDLE) {
        return false;
    }
    VkDevice device = g_vk->device;
    if (g_context->ownerCmdPool == VK_NULL_HANDLE) {
        g_context->ownerCmdPool = g_vk->cmdPool;
    }
    for (uint32_t i = 0; i < ContextResources::kZeroFgFrameContextCount; ++i) {
        auto& slot = g_context->submitSlots[i];
        if (slot.cmd == VK_NULL_HANDLE) {
            VkCommandBufferAllocateInfo cmdAi{
                .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
                .pNext = nullptr,
                .commandPool = g_vk->cmdPool,
                .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
                .commandBufferCount = 1,
            };
            if (vkAllocateCommandBuffers(device, &cmdAi, &slot.cmd) != VK_SUCCESS) {
                LOGE("stage3.3c: submitSlot[%u] cmd alloc failed", i);
                return false;
            }
        }
        if (slot.inFlightFence == VK_NULL_HANDLE) {
            VkFenceCreateInfo fci{.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
            if (vkCreateFence(device, &fci, nullptr, &slot.inFlightFence) != VK_SUCCESS) {
                LOGE("stage3.3c: submitSlot[%u] fence alloc failed", i);
                return false;
            }
        }
        if (slot.acquireSem == VK_NULL_HANDLE) {
            VkSemaphoreCreateInfo sci{.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
            if (vkCreateSemaphore(device, &sci, nullptr, &slot.acquireSem) != VK_SUCCESS) {
                LOGE("stage3.3c: submitSlot[%u] sem alloc failed", i);
                return false;
            }
        }
    }
    if (g_vk->timestampQueriesSupported && g_context->gpuQueryPool == VK_NULL_HANDLE) {
        VkQueryPoolCreateInfo qpCi{
            .sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .queryType = VK_QUERY_TYPE_TIMESTAMP,
            .queryCount = ContextResources::kZeroFgFrameContextCount * 2U,
            .pipelineStatistics = 0,
        };
        if (vkCreateQueryPool(device, &qpCi, nullptr, &g_context->gpuQueryPool) != VK_SUCCESS) {
            g_context->gpuQueryPool = VK_NULL_HANDLE;
            g_vk->timestampQueriesSupported = false;
        }
    }
    return true;
}

void reset() {
    std::lock_guard<std::mutex> lock(g_contextMutex);
    g_activeSwapchainEpoch.store(0, std::memory_order_release);
    stopPresenterThread();
    destroySwapchainLocked(true);
    resetStats();
    const bool hadLsfg = g_context != nullptr && !g_context->usingZeroFg;
    if (g_context != nullptr) {
        LOGI("stage3.2 reset: destroying backend=%s contextId=%d",
             g_context->usingZeroFg ? "zerofg" : "lsfg",
             g_context->contextId);
    }
    if (g_vk != nullptr && g_vk->device != VK_NULL_HANDLE) {
        std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
        vkDeviceWaitIdle(g_vk->device);
    }
    if (hadLsfg) {
        LSFG_3_1::finalize();
    }
    if (g_ahbProducer != nullptr) {
        g_ahbProducer->shutdown();
        g_ahbProducer.reset();
    }
    g_context.reset();
    g_vk.reset();
    g_probeState.store(ProbeState::kUninitialized, std::memory_order_release);
    g_contextBootState.store(ContextBootState::kUninitialized, std::memory_order_release);
    g_ycbcrImportUnavailable.store(false, std::memory_order_release);
    g_swapchainAcquireTimeouts.store(0, std::memory_order_relaxed);
    g_adaptive = AdaptiveFramegenState{};
    if (g_outputWindow != nullptr) {
        ANativeWindow_release(g_outputWindow);
        g_outputWindow = nullptr;
        g_outputWindowConfiguredW = 0;
        g_outputWindowConfiguredH = 0;
        g_outputWindowConfiguredFormat = 0;
        g_outputWindowConfiguredDataspace = 0;
        g_outputWindowHintedFps = 0;
        g_outputWindowBuffersRequested = false;
        g_presentCount.store(0, std::memory_order_relaxed);
    }
}

void setBackend(int32_t backend) {
    const int32_t clamped =
        backend == static_cast<int32_t>(Backend::kLsfg)
            ? static_cast<int32_t>(Backend::kLsfg)
            : static_cast<int32_t>(Backend::kZeroFg);
    const int32_t prev = g_backend.exchange(clamped, std::memory_order_acq_rel);
    setSharedBackend(clamped);
    if (prev != clamped) {
        LOGI("setBackend: %s -> %s",
             prev == static_cast<int32_t>(Backend::kZeroFg) ? "zerofg" : "lsfg",
             clamped == static_cast<int32_t>(Backend::kZeroFg) ? "zerofg" : "lsfg");
        // Ensure next bootstrap builds the newly requested backend context.
        if (g_contextBootState.load(std::memory_order_acquire) != ContextBootState::kUninitialized) {
            reset();
        }
    }
}

int32_t getBackend() {
    return g_backend.load(std::memory_order_acquire);
}

void setMultiplierMode(int32_t mode) {
    const int32_t clamped = std::clamp(
        mode,
        static_cast<int32_t>(MultiplierMode::k2x),
        static_cast<int32_t>(MultiplierMode::kAdaptive));
    const int32_t prev = g_multiplierMode.exchange(clamped, std::memory_order_acq_rel);
    setSharedMultiplierMode(clamped);
    const int32_t activeMult =
        clamped == static_cast<int32_t>(MultiplierMode::k3x) ? 3 :
        (clamped == static_cast<int32_t>(MultiplierMode::k4x) ||
         clamped == static_cast<int32_t>(MultiplierMode::kAdaptive)) ? 4 : 2;
    g_activeMultiplier.store(activeMult, std::memory_order_release);
    if (prev != clamped) {
        LOGI("setMultiplierMode: %d -> %d (maxMult=%d)", prev, clamped, activeMult);
        clearPresenterQueue("multiplier-change");
        std::lock_guard<std::mutex> lock(g_contextMutex);
        g_adaptive.realIntervalEmaNs = 0.0;
        g_adaptive.lastArrivalSteady = {};
    }
}

void setZeroPacerEnabled(bool enabled) {
    const bool prev = g_zeroPacerEnabled.exchange(enabled, std::memory_order_acq_rel);
    setSharedZeroPacerEnabled(enabled);
    if (prev != enabled) {
        LOGI("setZeroPacerEnabled: %d -> %d",
             static_cast<int>(prev), static_cast<int>(enabled));
    }
}

void setSwapchainPresentModes(int32_t sdrMode, int32_t hdrMode) {
    const int32_t clampedSdr =
        sdrMode == kSwapchainModeFifo ? kSwapchainModeFifo : kSwapchainModeMailbox;
    const int32_t clampedHdr =
        hdrMode == kSwapchainModeFifo ? kSwapchainModeFifo : kSwapchainModeMailbox;
    std::lock_guard<std::mutex> lock(g_contextMutex);
    const int32_t prevSdr = g_sdrSwapchainMode.exchange(clampedSdr, std::memory_order_acq_rel);
    const int32_t prevHdr = g_hdrSwapchainMode.exchange(clampedHdr, std::memory_order_acq_rel);
    setSharedSwapchainPresentModes(clampedSdr, clampedHdr);
    if (prevSdr != clampedSdr || prevHdr != clampedHdr) {
        LOGI("setSwapchainPresentModes: sdr=%s->%s hdr=%s->%s",
             prevSdr == kSwapchainModeFifo ? "FIFO" : "MAILBOX",
             clampedSdr == kSwapchainModeFifo ? "FIFO" : "MAILBOX",
             prevHdr == kSwapchainModeFifo ? "FIFO" : "MAILBOX",
             clampedHdr == kSwapchainModeFifo ? "FIFO" : "MAILBOX");
        if (g_swapchain.swapchain != VK_NULL_HANDLE) {
            g_swapchainNeedsRecreate.store(true, std::memory_order_release);
        }
    }
}

void setUpscaleMode(int32_t mode) {
    const int32_t clamped =
        mode == kUpscaleModeBilinear ? kUpscaleModeBilinear :
        mode == kUpscaleModeSgsr1 ? kUpscaleModeSgsr1 :
        kUpscaleModeFsr1;
    std::lock_guard<std::mutex> lock(g_contextMutex);
    const int32_t prev = g_upscaleMode.exchange(clamped, std::memory_order_acq_rel);
    setSharedUpscaleMode(clamped);
    if (prev != clamped) {
        LOGI("setUpscaleMode: %s -> %s",
             upscaleModeName(prev),
             upscaleModeName(clamped));
    }
}

void setPureUpscaleOnly(bool enabled) {
    std::lock_guard<std::mutex> lock(g_contextMutex);
    const bool prev = g_pureUpscaleOnly.exchange(enabled, std::memory_order_acq_rel);
    if (prev != enabled) {
        g_tuningEpoch.fetch_add(1, std::memory_order_acq_rel);
        LOGI("setPureUpscaleOnly: %d -> %d", static_cast<int>(prev), static_cast<int>(enabled));
    }
}

void setGlobalUpscaleEnabled(bool enabled) {
    const bool prev = isSharedGlobalUpscaleEnabled();
    setSharedGlobalUpscaleEnabled(enabled);
    if (prev != enabled) {
        LOGI("setGlobalUpscaleEnabled: %d -> %d", static_cast<int>(prev), static_cast<int>(enabled));
    }
}

std::string probeZeroFgSelfTest() {
    try {
        const VulkanDriverConfigSnapshot cfg = getVulkanDriverConfigSnapshot();
        std::string out;
        out += "driverMode=" + std::string(vulkanDriverModeName(cfg.mode)) +
               " scope=" + std::string(vulkanDriverScopeName(cfg.scope));
        if (isTurnipRestartRequired()) {
            out += " restartRequired=1";
        }
        out += "\n";

        if (hasActivePyrowaveDecoders()) {
            out += "note=active PyroWave session detected; run self-test outside stream for isolated driver probe\n";
        }

        // Part 1: Core Vulkan 1.3 + ZeroFG (does NOT fail on missing MediaCodec AHB/YCbCr exts).
        std::lock_guard<std::recursive_mutex> loaderLock(vulkanLoaderMutex());
        auto vk = buildVulkanContext(VulkanDriverRole::kSelfTest, false);
        zerofg::Backend chosenBackend = zerofg::Backend::kAuto;
        zerofg::Status status = zerofg::Status::kSuccess;
        auto interp = createZeroFgInterpolator(
            *vk, 640, 360, VK_FORMAT_R8G8B8A8_UNORM, 2, &chosenBackend, &status);
        const bool zfgOk = interp != nullptr;
        vkDeviceWaitIdle(vk->device);
        interp.reset();

        const bool pyroReady =
            vk->coreVulkan13Ok && vk->synchronization2Enabled &&
            vk->shaderStorageImageExtendedFormatsEnabled &&
            vk->subgroupSizeControlEnabled && zfgOk;

        out += "[Core Vulkan 1.3 + ZeroFG]\n";
        out += "source=" + std::string(vulkanDriverSourceName(vk->driverSource)) +
               " (" + vk->driverSourceLabel + ")\n";
        if (!vk->driverFallbackReason.empty()) {
            out += "fallback=" + vk->driverFallbackReason + "\n";
        }
        out += "gpu=" + vk->gpuName + "\n";
        if (!vk->driverName.empty() || !vk->driverInfo.empty()) {
            out += "driver=" + vk->driverName +
                   (vk->driverInfo.empty() ? "" : (" | " + vk->driverInfo)) + "\n";
        }
        out += "vk=" +
               std::to_string(VK_VERSION_MAJOR(vk->effectiveApiVersion)) + "." +
               std::to_string(VK_VERSION_MINOR(vk->effectiveApiVersion)) + "." +
               std::to_string(VK_VERSION_PATCH(vk->effectiveApiVersion)) +
               " sync2=" + std::to_string(vk->synchronization2Enabled ? 1 : 0) +
               " extFmt=" + std::to_string(vk->shaderStorageImageExtendedFormatsEnabled ? 1 : 0) +
               " fp16=" + std::to_string(vk->shaderFloat16Enabled ? 1 : 0) +
               " sgCtrl=" + std::to_string(vk->subgroupSizeControlEnabled ? 1 : 0) +
               " sg=" + std::to_string(vk->subgroupProps.subgroupSize) + "\n";
        out += "zerofg=" + (zfgOk
                                ? (chosenBackend == zerofg::Backend::kCompat ? "ok(kCompat)" : "ok(kAuto)")
                                : std::string("fail(") + zeroFgStatusName(status) + ")") +
               " pyroWaveZeroFgReady=" + (pyroReady ? "yes" : "no") + "\n";

        // Part 2: MediaCodec AHB / YCbCr external import requirements.
        const bool mediaCodecReady = vk->missingMediaCodecExts.empty();
        out += "[MediaCodec AHB/YCbCr]\n";
        out += "mediaCodecDriver=" +
               std::string(cfg.mode == VulkanDriverMode::kTurnip &&
                           cfg.scope == VulkanDriverScope::kPyroWaveOnly
                               ? "System (scoped to PyroWave only)"
                               : vulkanDriverSourceName(vk->driverSource)) + "\n";
        out += "ahbExt=" + std::to_string(vk->hasAhbExt ? 1 : 0) +
               " ycbcrExt=" + std::to_string(vk->hasYcbcrExt ? 1 : 0) +
               " foreignExt=" + std::to_string(vk->hasForeignExt ? 1 : 0) +
               " ready=" + (mediaCodecReady ? "yes" : "no") + "\n";
        if (!vk->missingMediaCodecExts.empty()) {
            out += "missing=";
            for (size_t i = 0; i < vk->missingMediaCodecExts.size(); ++i) {
                if (i > 0) out += ", ";
                out += vk->missingMediaCodecExts[i];
            }
            out += "\n";
        }

        // Part 3: Dual-driver bridge probe (System Vulkan 1.1 YCbCr/AHB/Foreign -> Turnip RGBA8 AHB).
        const bool bridgeLinear = readBridgeLinearEnabled();
        std::string bridgeDetail;
        bool bridgeReady = false;
        try {
            AhbPtr testAhb = allocateOwnedColorAhb(64, 64, AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
                                                   true, bridgeLinear);
            std::string producerDetail;
            const bool producerOk = AhbProducer::probeStandardAhbImport(
                testAhb.get(), 64, 64, VK_FORMAT_R8G8B8A8_UNORM, &producerDetail);
            if (!producerOk) {
                bridgeDetail = "producer-fail:" + producerDetail;
            } else {
                auto consumerImg = importOwnedColorAhb(
                    vk->device, vk->memProps, testAhb.get(), 64, 64, VK_FORMAT_R8G8B8A8_UNORM);
                if (consumerImg.view != VK_NULL_HANDLE) vkDestroyImageView(vk->device, consumerImg.view, nullptr);
                if (consumerImg.image != VK_NULL_HANDLE) vkDestroyImage(vk->device, consumerImg.image, nullptr);
                if (consumerImg.memory != VK_NULL_HANDLE) vkFreeMemory(vk->device, consumerImg.memory, nullptr);
                bridgeReady = true;
                bridgeDetail = producerDetail;
            }
        } catch (const std::exception& be) {
            bridgeDetail = std::string("consumer-fail:") + be.what();
        }
        out += "bridgeReady=" + std::to_string(bridgeReady ? 1 : 0) +
               " bridgeLinear=" + std::to_string(bridgeLinear ? 1 : 0) +
               " bridgeDetail=" + bridgeDetail + "\n";
        return out;
    } catch (const std::exception& e) {
        return std::string("zerofg-probe-exception=") + e.what();
    }
}

void setHdrMode(int32_t mode, bool fullRange) {
    const int32_t clampedMode =
        mode == kHdrModeHlg ? kHdrModeHlg :
        mode == kHdrModeHdr10 ? kHdrModeHdr10 :
        kHdrModeSdr;
    std::lock_guard<std::mutex> lock(g_contextMutex);
    const int32_t prevMode = g_hdrMode.exchange(clampedMode, std::memory_order_acq_rel);
    const bool enabled = clampedMode != kHdrModeSdr;
    const bool prevEnabled = g_hdrEnabled.exchange(enabled, std::memory_order_acq_rel);
    const bool clampedFullRange = enabled && fullRange;
    const bool prevFullRange = g_hdrFullRange.exchange(clampedFullRange, std::memory_order_acq_rel);
    if (!enabled) {
        g_hdrMetadataSnapshot.update(false, nullptr, 0);
        g_swapchain.hdrMetaApplied = false;
    }
    if (prevMode != clampedMode ||
        prevEnabled != enabled ||
        prevFullRange != clampedFullRange) {
        g_tuningEpoch.fetch_add(1, std::memory_order_release);
        LOGI("setHdrMode: %d -> %d enabled=%d fullRange=%d (triggering hot-rebuild if active)",
             prevMode,
             clampedMode,
             static_cast<int>(enabled),
             static_cast<int>(clampedFullRange));
    }
}

void setHdrMetadata(const uint8_t* bytes, size_t size) {
    std::lock_guard<std::mutex> lock(g_contextMutex);
    const bool hdrEnabled = g_hdrEnabled.load(std::memory_order_acquire);
    if (bytes == nullptr || size == 0) {
        g_hdrMetadataSnapshot.update(false, nullptr, 0);
        g_swapchain.hdrMetaApplied = false;
        LOGI("setHdrMetadata: cleared bytes=%zu hdrEnabled=%d",
             size, static_cast<int>(hdrEnabled));
        return;
    }
    const auto update = g_hdrMetadataSnapshot.update(hdrEnabled, bytes, size);
    LOGI("setHdrMetadata: update=%d bytes=%zu hdrEnabled=%d valid=%d",
         static_cast<int>(update),
         size,
         static_cast<int>(hdrEnabled),
         static_cast<int>(g_hdrMetadataSnapshot.valid));
    if (update == moonlight::pyrowave::hdr_snapshot_update::accepted) {
        applySwapchainHdrMetadataLocked("metadata-update");
    }
}

void setOutputFrameRate(int32_t fps) {
    const int32_t clampedFps = std::max(0, fps);
    std::lock_guard<std::mutex> lock(g_contextMutex);
    const int32_t prev = g_outputFrameRate.exchange(clampedFps, std::memory_order_acq_rel);
    setSharedOutputFrameRate(clampedFps);
    g_adaptive = AdaptiveFramegenState{};
    if (prev != clampedFps) {
        g_tuningEpoch.fetch_add(1, std::memory_order_release);
        LOGI("stage3.3d: output target fps %d -> %d; adaptive state reset",
             prev, clampedFps);
        g_outputWindowHintedFps = 0;
        applyOutputWindowHintsLocked(false);
    }
}

void setTuningConfig(int32_t internalWidth,
                     int32_t presentMode,
                     int32_t slowLsfgThresholdMs,
                     int32_t presentQueueMax,
                     bool allowHighInputBypass) {
    const int32_t clampedWidth = std::clamp(internalWidth, 0, 3840);
    const int32_t clampedPresentMode = presentMode == 1 ? 1 : 0;
    const int32_t clampedSlowThreshold = std::clamp(slowLsfgThresholdMs, 0, 100);
    const int32_t clampedQueueMax = std::clamp(presentQueueMax, 1, 12);

    std::lock_guard<std::mutex> lock(g_contextMutex);
    const int32_t prevWidth = g_internalFramegenWidth.exchange(clampedWidth, std::memory_order_acq_rel);
    setSharedInternalWidth(clampedWidth);
    const int32_t prevMode = g_presentMode.exchange(clampedPresentMode, std::memory_order_acq_rel);
    const int32_t prevSlow = g_slowLsfgThresholdMs.exchange(clampedSlowThreshold, std::memory_order_acq_rel);
    const int32_t prevQueue = g_presentQueueMax.exchange(clampedQueueMax, std::memory_order_acq_rel);
    const bool prevAllowHighInputBypass =
        g_allowHighInputBypass.exchange(allowHighInputBypass, std::memory_order_acq_rel);
    if (prevWidth != clampedWidth) {
        g_tuningEpoch.fetch_add(1, std::memory_order_release);
    }
    if (prevWidth != clampedWidth ||
        prevMode != clampedPresentMode ||
        prevSlow != clampedSlowThreshold ||
        prevQueue != clampedQueueMax ||
        prevAllowHighInputBypass != allowHighInputBypass) {
        LOGI("stage3.3d: tuning width=%d mode=%d slowMs=%d queueMax=%d highBypass=%d "
             "(prev width=%d mode=%d slowMs=%d queueMax=%d highBypass=%d)",
             clampedWidth, clampedPresentMode, clampedSlowThreshold, clampedQueueMax,
             static_cast<int>(allowHighInputBypass),
             prevWidth, prevMode, prevSlow, prevQueue,
             static_cast<int>(prevAllowHighInputBypass));
    }
}

void setOutputWindow(ANativeWindow* nativeWindow) {
    std::lock_guard<std::mutex> lock(g_contextMutex);
    if (g_outputWindow == nativeWindow) {
        return;
    }
    g_activeSwapchainEpoch.store(0, std::memory_order_release);
    stopPresenterThread();
    destroySwapchainLocked(true);
    if (g_outputWindow != nullptr) {
        ANativeWindow_release(g_outputWindow);
    }
    g_outputWindow = nativeWindow;
    g_outputWindowConfiguredW = 0;
    g_outputWindowConfiguredH = 0;
    g_outputWindowConfiguredFormat = 0;
    g_outputWindowConfiguredDataspace = 0;
    g_outputWindowHintedFps = 0;
    g_outputWindowBuffersRequested = false;
    g_adaptive.realIntervalEmaNs = 0.0;
    g_adaptive.lastArrivalSteady = {};
    g_presentCount.store(0, std::memory_order_relaxed);
    LOGI("stage3.3c: setOutputWindow window=%p", nativeWindow);
    applyOutputWindowHintsLocked(false);
}

// 阶段 3.3a-iii.b.1：用首帧的 externalFormat 创建延后到运行时的 YCbCr conversion +
// sampler + descriptor set layout + compute pipeline。一次性创建后整个 framegen
// 生命周期内复用。必须在 g_contextMutex 持锁下调用。
bool ensureYcbcrPipelineLocked(const VkAndroidHardwareBufferFormatPropertiesANDROID& fp) {
    if (g_context == nullptr || g_vk == nullptr) {
        return false;
    }
    if (g_context->pipeline != VK_NULL_HANDLE) {
        // 已经建过 — 假定后续 decoder AHB 的 externalFormat 不会变。如果变了我们再处理。
        if (g_context->boundExternalFormat != fp.externalFormat) {
            LOGE("stage3.3a-iii.b.1: externalFormat changed 0x%llx -> 0x%llx (not supported yet)",
                 static_cast<unsigned long long>(g_context->boundExternalFormat),
                 static_cast<unsigned long long>(fp.externalFormat));
        }
        return true;
    }
    if (fp.externalFormat == 0) {
        LOGE("stage3.3a-iii.b.1: externalFormat=0 cannot build conversion "
             "(source=%s vkFormat=%d formatFeatures=0x%x model=%u range=%u xOff=%u yOff=%u "
             "comp=[%u,%u,%u,%u])",
             vulkanDriverSourceName(g_vk->driverSource),
             static_cast<int>(fp.format),
             fp.formatFeatures,
             static_cast<unsigned>(fp.suggestedYcbcrModel),
             static_cast<unsigned>(fp.suggestedYcbcrRange),
             static_cast<unsigned>(fp.suggestedXChromaOffset),
             static_cast<unsigned>(fp.suggestedYChromaOffset),
             static_cast<unsigned>(fp.samplerYcbcrConversionComponents.r),
             static_cast<unsigned>(fp.samplerYcbcrConversionComponents.g),
             static_cast<unsigned>(fp.samplerYcbcrConversionComponents.b),
             static_cast<unsigned>(fp.samplerYcbcrConversionComponents.a));
        return false;
    }

    VkDevice device = g_vk->device;

    // 1. YCbCr conversion（external format 绑定）。
    VkExternalFormatANDROID extFmt{
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_ANDROID,
        .pNext = nullptr,
        .externalFormat = fp.externalFormat,
    };
    const bool hdrYcbcr = g_context->hdrPassthrough;
    const VkSamplerYcbcrModelConversion ycbcrModel = hdrYcbcr
        ? VK_SAMPLER_YCBCR_MODEL_CONVERSION_YCBCR_2020
        : fp.suggestedYcbcrModel;
    const VkSamplerYcbcrRange ycbcrRange = hdrYcbcr
        ? (g_context->hdrFullRange
            ? VK_SAMPLER_YCBCR_RANGE_ITU_FULL
            : VK_SAMPLER_YCBCR_RANGE_ITU_NARROW)
        : fp.suggestedYcbcrRange;

    VkSamplerYcbcrConversionCreateInfo cvtCi{
        .sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_CREATE_INFO,
        .pNext = &extFmt,
        .format = VK_FORMAT_UNDEFINED,
        .ycbcrModel = ycbcrModel,
        .ycbcrRange = ycbcrRange,
        .components = fp.samplerYcbcrConversionComponents,
        .xChromaOffset = fp.suggestedXChromaOffset,
        .yChromaOffset = fp.suggestedYChromaOffset,
        .chromaFilter = (fp.formatFeatures &
                         VK_FORMAT_FEATURE_SAMPLED_IMAGE_YCBCR_CONVERSION_LINEAR_FILTER_BIT)
                            ? VK_FILTER_LINEAR
                            : VK_FILTER_NEAREST,
        .forceExplicitReconstruction = VK_FALSE,
    };
    if (vkCreateSamplerYcbcrConversion(device, &cvtCi, nullptr, &g_context->ycbcrConversion) != VK_SUCCESS) {
        LOGE("stage3.3a-iii.b.1: vkCreateSamplerYcbcrConversion failed");
        return false;
    }

    // 2. sampler 绑 conversion。
    VkSamplerYcbcrConversionInfo cvtInfo{
        .sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO,
        .pNext = nullptr,
        .conversion = g_context->ycbcrConversion,
    };
    VkSamplerCreateInfo samplerCi{
        .sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO,
        .pNext = &cvtInfo,
        .flags = 0,
        .magFilter = cvtCi.chromaFilter,
        .minFilter = cvtCi.chromaFilter,
        .mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST,
        .addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
        .addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
        .addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
        .mipLodBias = 0.0F,
        .anisotropyEnable = VK_FALSE,
        .maxAnisotropy = 1.0F,
        .compareEnable = VK_FALSE,
        .compareOp = VK_COMPARE_OP_NEVER,
        .minLod = 0.0F,
        .maxLod = 0.0F,
        .borderColor = VK_BORDER_COLOR_FLOAT_OPAQUE_BLACK,
        .unnormalizedCoordinates = VK_FALSE,
    };
    if (vkCreateSampler(device, &samplerCi, nullptr, &g_context->ycbcrSampler) != VK_SUCCESS) {
        LOGE("stage3.3a-iii.b.1: vkCreateSampler failed");
        return false;
    }

    // 3. descriptor set layout：binding 0 = combined image sampler with immutable ycbcr sampler，
    // binding 1 = storage image (R8G8B8A8_UNORM)。
    VkSampler immutable = g_context->ycbcrSampler;
    VkDescriptorSetLayoutBinding bindings[2]{};
    bindings[0].binding = 0;
    bindings[0].descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    bindings[0].descriptorCount = 1;
    bindings[0].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    bindings[0].pImmutableSamplers = &immutable;
    bindings[1].binding = 1;
    bindings[1].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    bindings[1].descriptorCount = 1;
    bindings[1].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    bindings[1].pImmutableSamplers = nullptr;
    VkDescriptorSetLayoutCreateInfo dslCi{
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .bindingCount = 2,
        .pBindings = bindings,
    };
    if (vkCreateDescriptorSetLayout(device, &dslCi, nullptr, &g_context->dsLayout) != VK_SUCCESS) {
        LOGE("stage3.3a-iii.b.1: vkCreateDescriptorSetLayout failed");
        return false;
    }

    // 4. pipeline layout（无 push constants，待 iii.b.2 再加）。
    VkPushConstantRange pcRange{
        .stageFlags = VK_SHADER_STAGE_COMPUTE_BIT,
        .offset = 0,
        .size = sizeof(YuvToRgbaPushConstants),
    };

    VkPipelineLayoutCreateInfo plCi{
        .sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .setLayoutCount = 1,
        .pSetLayouts = &g_context->dsLayout,
        .pushConstantRangeCount = 1,
        .pPushConstantRanges = &pcRange,
    };
    if (vkCreatePipelineLayout(device, &plCi, nullptr, &g_context->pipelineLayout) != VK_SUCCESS) {
        LOGE("stage3.3a-iii.b.1: vkCreatePipelineLayout failed");
        return false;
    }

    // 5. compute pipeline。spec const 0 = IS_HDR：HDR 串流时开启 PQ→sRGB tonemap。
    const int32_t isHdrSpec = g_hdrEnabled.load(std::memory_order_acquire) ? 1 : 0;
    VkSpecializationMapEntry specEntry{
        .constantID = 0,
        .offset = 0,
        .size = sizeof(int32_t),
    };
    VkSpecializationInfo specInfo{
        .mapEntryCount = 1,
        .pMapEntries = &specEntry,
        .dataSize = sizeof(int32_t),
        .pData = &isHdrSpec,
    };
    VkComputePipelineCreateInfo pipeCi{
        .sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .stage = {
            .sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .stage = VK_SHADER_STAGE_COMPUTE_BIT,
            .module = g_context->shaderModule,
            .pName = "main",
            .pSpecializationInfo = &specInfo,
        },
        .layout = g_context->pipelineLayout,
        .basePipelineHandle = VK_NULL_HANDLE,
        .basePipelineIndex = -1,
    };
    if (vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &pipeCi, nullptr, &g_context->pipeline) != VK_SUCCESS) {
        LOGE("stage3.3a-iii.b.1: vkCreateComputePipelines failed");
        return false;
    }
    if (g_context->presentShaderModule != VK_NULL_HANDLE) {
        pipeCi.stage.module = g_context->presentShaderModule;
        if (vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &pipeCi, nullptr,
                                     &g_context->presentPipeline) != VK_SUCCESS) {
            LOGE("stage3.3a-iii.b.1: vkCreateComputePipelines present failed");
            return false;
        }
    }
    LOGI("stage3.3a-iii.b.1: pipeline ready IS_HDR=%d presentPipeline=%d presentVkFmt=%d",
         isHdrSpec,
         static_cast<int>(g_context->presentPipeline != VK_NULL_HANDLE),
         static_cast<int>(g_context->presentVkFormat));

    // 6. descriptor pool + 2 个 ping-pong 集合，并预绑 binding 1 = input{0,1}View（GENERAL）。
    // binding 0 (combined sampler with immutable ycbcr sampler) 每帧 dispatch 时再覆盖。
    VkDescriptorPoolSize poolSizes[2]{
        { VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 3 },
        { VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 3 },
    };
    VkDescriptorPoolCreateInfo dpCi{
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .maxSets = 3,
        .poolSizeCount = 2,
        .pPoolSizes = poolSizes,
    };
    if (vkCreateDescriptorPool(device, &dpCi, nullptr, &g_context->dsPool) != VK_SUCCESS) {
        LOGE("stage3.3a-iii.b.1: vkCreateDescriptorPool failed");
        return false;
    }

    VkDescriptorSetLayout setLayouts[3] = {
        g_context->dsLayout,
        g_context->dsLayout,
        g_context->dsLayout,
    };
    VkDescriptorSetAllocateInfo dsAi{
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
        .pNext = nullptr,
        .descriptorPool = g_context->dsPool,
        .descriptorSetCount = 3,
        .pSetLayouts = setLayouts,
    };
    if (vkAllocateDescriptorSets(device, &dsAi, g_context->dsSets) != VK_SUCCESS) {
        LOGE("stage3.3a-iii.b.1: vkAllocateDescriptorSets failed");
        return false;
    }

    VkDescriptorImageInfo dstInfos[3]{
        { VK_NULL_HANDLE, g_context->input0View, VK_IMAGE_LAYOUT_GENERAL },
        { VK_NULL_HANDLE, g_context->input1View, VK_IMAGE_LAYOUT_GENERAL },
        { VK_NULL_HANDLE, g_context->realOutputView, VK_IMAGE_LAYOUT_GENERAL },
    };
    VkWriteDescriptorSet preWrites[3]{};
    for (int i = 0; i < 3; ++i) {
        preWrites[i].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        preWrites[i].dstSet = g_context->dsSets[i];
        preWrites[i].dstBinding = 1;
        preWrites[i].descriptorCount = 1;
        preWrites[i].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
        preWrites[i].pImageInfo = &dstInfos[i];
    }
    vkUpdateDescriptorSets(device, 3, preWrites, 0, nullptr);

    if (!ensureUpscalePipelineLocked()) {
        return false;
    }

    g_context->boundExternalFormat = fp.externalFormat;
    LOGI("stage3.3a-iii.b.1: ycbcr conversion + sampler + pipeline ready "
         "externalFormat=0x%llx model=%u range=%u suggestedModel=%u suggestedRange=%u "
         "hdrMode=%d fullRange=%d chromaFilter=%d",
         static_cast<unsigned long long>(fp.externalFormat),
         static_cast<unsigned>(ycbcrModel),
         static_cast<unsigned>(ycbcrRange),
         static_cast<unsigned>(fp.suggestedYcbcrModel),
         static_cast<unsigned>(fp.suggestedYcbcrRange),
         g_context->hdrMode,
         static_cast<int>(g_context->hdrFullRange),
         static_cast<int>(cvtCi.chromaFilter));
    return true;
}

bool ensureUpscalePipelineLocked() {
    if (g_context == nullptr || g_vk == nullptr || g_vk->device == VK_NULL_HANDLE) {
        return false;
    }
    if (g_context->upscalePipeline != VK_NULL_HANDLE &&
        g_context->upscaleRcasPipeline != VK_NULL_HANDLE &&
        g_context->upscaleDsLayout != VK_NULL_HANDLE) {
        return true;
    }
    if (g_context->upscaleShaderModule == VK_NULL_HANDLE ||
        g_context->upscaleRcasShaderModule == VK_NULL_HANDLE) {
        return false;
    }
    VkDevice device = g_vk->device;
    const VkFormat midFmt = g_context->hdrPassthrough
        ? VK_FORMAT_R16G16B16A16_SFLOAT
        : VK_FORMAT_R8G8B8A8_UNORM;

    VkSamplerCreateInfo rgbaSamplerCi{
        .sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .magFilter = VK_FILTER_LINEAR,
        .minFilter = VK_FILTER_LINEAR,
        .mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST,
        .addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
        .addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
        .addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
        .mipLodBias = 0.0F,
        .anisotropyEnable = VK_FALSE,
        .maxAnisotropy = 1.0F,
        .compareEnable = VK_FALSE,
        .compareOp = VK_COMPARE_OP_NEVER,
        .minLod = 0.0F,
        .maxLod = 0.0F,
        .borderColor = VK_BORDER_COLOR_FLOAT_OPAQUE_BLACK,
        .unnormalizedCoordinates = VK_FALSE,
    };
    if (vkCreateSampler(device, &rgbaSamplerCi, nullptr, &g_context->rgbaSampler) != VK_SUCCESS) {
        LOGE("stage3.3u: vkCreateSampler failed");
        return false;
    }

    VkDescriptorSetLayoutBinding upscaleBindings[2]{};
    upscaleBindings[0].binding = 0;
    upscaleBindings[0].descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    upscaleBindings[0].descriptorCount = 1;
    upscaleBindings[0].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    upscaleBindings[1].binding = 1;
    upscaleBindings[1].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    upscaleBindings[1].descriptorCount = 1;
    upscaleBindings[1].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    VkDescriptorSetLayoutCreateInfo upscaleDslCi{
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .bindingCount = 2,
        .pBindings = upscaleBindings,
    };
    if (vkCreateDescriptorSetLayout(device, &upscaleDslCi, nullptr, &g_context->upscaleDsLayout) != VK_SUCCESS) {
        LOGE("stage3.3u: vkCreateDescriptorSetLayout failed");
        return false;
    }

    VkPipelineLayoutCreateInfo upscalePlCi{
        .sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .setLayoutCount = 1,
        .pSetLayouts = &g_context->upscaleDsLayout,
        .pushConstantRangeCount = 0,
        .pPushConstantRanges = nullptr,
    };
    VkPushConstantRange fsrPushRange = FsrUpscaler::pushConstantRange();
    upscalePlCi.pushConstantRangeCount = 1;
    upscalePlCi.pPushConstantRanges = &fsrPushRange;
    if (vkCreatePipelineLayout(device, &upscalePlCi, nullptr, &g_context->upscalePipelineLayout) != VK_SUCCESS) {
        LOGE("stage3.3u: vkCreatePipelineLayout failed");
        return false;
    }

    auto createUpscalePipeline = [&](VkShaderModule module, VkPipeline* pipeline, const char* tag) -> bool {
        VkComputePipelineCreateInfo pipeCi{
            .sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .stage = {
                .sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,
                .pNext = nullptr,
                .flags = 0,
                .stage = VK_SHADER_STAGE_COMPUTE_BIT,
                .module = module,
                .pName = "main",
                .pSpecializationInfo = nullptr,
            },
            .layout = g_context->upscalePipelineLayout,
            .basePipelineHandle = VK_NULL_HANDLE,
            .basePipelineIndex = -1,
        };
        if (vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &pipeCi, nullptr, pipeline) != VK_SUCCESS) {
            LOGE("stage3.3u: vkCreateComputePipelines(%s) failed", tag);
            return false;
        }
        return true;
    };
    if (!createUpscalePipeline(g_context->upscaleShaderModule,
                               &g_context->upscalePipeline,
                               "fsr-easu") ||
        !createUpscalePipeline(g_context->upscaleRcasShaderModule,
                               &g_context->upscaleRcasPipeline,
                               "fsr-rcas")) {
        return false;
    }

    VkDescriptorPoolSize upscalePoolSizes[2]{
        { VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 2 },
        { VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 2 },
    };
    VkDescriptorPoolCreateInfo upscaleDpCi{
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .maxSets = 2,
        .poolSizeCount = 2,
        .pPoolSizes = upscalePoolSizes,
    };
    if (vkCreateDescriptorPool(device, &upscaleDpCi, nullptr, &g_context->upscaleDsPool) != VK_SUCCESS) {
        LOGE("stage3.3u: vkCreateDescriptorPool failed");
        return false;
    }
    VkDescriptorSetLayout upscaleSetLayouts[2]{
        g_context->upscaleDsLayout,
        g_context->upscaleDsLayout,
    };
    VkDescriptorSet upscaleSets[2]{VK_NULL_HANDLE, VK_NULL_HANDLE};
    VkDescriptorSetAllocateInfo upscaleDsAi{
        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
        .pNext = nullptr,
        .descriptorPool = g_context->upscaleDsPool,
        .descriptorSetCount = 2,
        .pSetLayouts = upscaleSetLayouts,
    };
    if (vkAllocateDescriptorSets(device, &upscaleDsAi, upscaleSets) != VK_SUCCESS) {
        LOGE("stage3.3u: vkAllocateDescriptorSets failed");
        return false;
    }
    g_context->upscaleDsSet = upscaleSets[0];
    g_context->upscaleRcasDsSet = upscaleSets[1];

    VkDescriptorImageInfo upscaleInfos[4]{
        { g_context->rgbaSampler, g_context->lsfgOutputView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL },
        { VK_NULL_HANDLE, g_context->fsrIntermediateView, VK_IMAGE_LAYOUT_GENERAL },
        { g_context->rgbaSampler, g_context->fsrIntermediateView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL },
        { VK_NULL_HANDLE, g_context->interpOutputView, VK_IMAGE_LAYOUT_GENERAL },
    };
    VkWriteDescriptorSet upscaleWrites[4]{};
    for (uint32_t i = 0; i < 2; ++i) {
        upscaleWrites[i * 2].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        upscaleWrites[i * 2].dstSet = upscaleSets[i];
        upscaleWrites[i * 2].dstBinding = 0;
        upscaleWrites[i * 2].descriptorCount = 1;
        upscaleWrites[i * 2].descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        upscaleWrites[i * 2].pImageInfo = &upscaleInfos[i * 2];
        upscaleWrites[(i * 2) + 1].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
        upscaleWrites[(i * 2) + 1].dstSet = upscaleSets[i];
        upscaleWrites[(i * 2) + 1].dstBinding = 1;
        upscaleWrites[(i * 2) + 1].descriptorCount = 1;
        upscaleWrites[(i * 2) + 1].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
        upscaleWrites[(i * 2) + 1].pImageInfo = &upscaleInfos[(i * 2) + 1];
    }
    vkUpdateDescriptorSets(device, 4, upscaleWrites, 0, nullptr);

    LOGI("stage3.3u: fsr1 pipelines ready (bridge=%d midFmt=%d dstFmt=%d) src=%ux%u dst=%ux%u sharp=%.2f",
         static_cast<int>(g_context->usingDualDriverBridge),
         static_cast<int>(midFmt),
         static_cast<int>(g_context->presentVkFormat),
         g_context->width, g_context->height,
         g_context->presentWidth, g_context->presentHeight,
         static_cast<double>(FsrUpscaler::kDefaultRcasSharpnessStops));
    return true;
}

bool enqueueAhbToPresenterLocked(AHardwareBuffer* srcAhb,
                                 const char* tag,
                                 uint64_t sourceFrame,
                                 uint32_t sourceOrder,
                                 std::chrono::nanoseconds pacedInterval = std::chrono::nanoseconds::zero()) {
    if (g_outputWindow == nullptr || srcAhb == nullptr) {
        return false;
    }

    const auto totalStart = std::chrono::steady_clock::now();
    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(srcAhb, &desc);
    const int32_t srcW = static_cast<int32_t>(desc.width);
    const int32_t srcH = static_cast<int32_t>(desc.height);
    const int32_t srcStridePx = static_cast<int32_t>(desc.stride);
    if (srcW <= 0 || srcH <= 0) {
        return false;
    }

    const int32_t displayW = (g_context != nullptr && g_context->presentWidth > 0)
        ? static_cast<int32_t>(g_context->presentWidth)
        : srcW;
    const int32_t displayH = (g_context != nullptr && g_context->presentHeight > 0)
        ? static_cast<int32_t>(g_context->presentHeight)
        : srcH;
    const uint32_t bytesPerPixel = g_context != nullptr ? g_context->bytesPerPixel : 4U;
    const int32_t windowFormat = g_context != nullptr ? g_context->windowFormat : WINDOW_FORMAT_RGBA_8888;
    const int32_t windowDataspace =
        g_context != nullptr ? g_context->windowDataspace : kDataspaceSrgbFull;

    if (g_outputWindowConfiguredW != displayW ||
        g_outputWindowConfiguredH != displayH ||
        g_outputWindowConfiguredFormat != windowFormat ||
        g_outputWindowConfiguredDataspace != windowDataspace) {
        const int32_t rc = ANativeWindow_setBuffersGeometry(
            g_outputWindow, displayW, displayH, windowFormat);
        if (rc != 0) {
            LOGE("stage3.3c: ANativeWindow_setBuffersGeometry rc=%d w=%d h=%d fmt=%d",
                 rc, displayW, displayH, windowFormat);
            return false;
        }
        const int32_t dsRc = ANativeWindow_setBuffersDataSpace(g_outputWindow, windowDataspace);
        g_outputWindowConfiguredW = displayW;
        g_outputWindowConfiguredH = displayH;
        g_outputWindowConfiguredFormat = windowFormat;
        g_outputWindowConfiguredDataspace = windowDataspace;
        g_outputWindowBuffersRequested = false;
        applyOutputWindowHintsLocked(true);
        LOGI("stage3.3c: configured async output window %dx%d fmt=%d dataspace=0x%x dsRc=%d bpp=%u (src=%dx%d stride=%d px)",
             displayW, displayH, windowFormat, windowDataspace, dsRc, bytesPerPixel, srcW, srcH, srcStridePx);
    }

    void* srcPtr = nullptr;
    const auto ahbLockStart = std::chrono::steady_clock::now();
    const int lockResult = AHardwareBuffer_lock(
        srcAhb, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, nullptr, &srcPtr);
    const auto ahbLockEnd = std::chrono::steady_clock::now();
    if (lockResult != 0 || srcPtr == nullptr) {
        LOGE("stage3.3c: AHardwareBuffer_lock enqueue(%s) rc=%d ptr=%p", tag, lockResult, srcPtr);
        return false;
    }

    PresentFrame frame{};
    frame.width = srcW;
    frame.height = srcH;
    frame.displayWidth = displayW;
    frame.displayHeight = displayH;
    frame.bytesPerPixel = bytesPerPixel;
    frame.tag = tag != nullptr ? tag : "";
    try {
        frame.rgba = acquirePresentBuffer(
            static_cast<size_t>(srcW) * static_cast<size_t>(srcH) * bytesPerPixel);
    } catch (const std::exception& e) {
        AHardwareBuffer_unlock(srcAhb, nullptr);
        LOGE("stage3.3c: staging allocation failed tag=%s err=%s", tag, e.what());
        return false;
    }

    const auto copyStart = std::chrono::steady_clock::now();
    const uint8_t* srcRow = static_cast<const uint8_t*>(srcPtr);
    uint8_t* dstRow = frame.rgba.data();
    const size_t srcRowBytes = static_cast<size_t>(srcStridePx) * bytesPerPixel;
    const size_t dstRowBytes = static_cast<size_t>(srcW) * bytesPerPixel;
    for (int32_t y = 0; y < srcH; ++y) {
        std::memcpy(dstRow, srcRow, dstRowBytes);
        srcRow += srcRowBytes;
        dstRow += dstRowBytes;
    }
    const auto copyEnd = std::chrono::steady_clock::now();
    AHardwareBuffer_unlock(srcAhb, nullptr);

    ANativeWindow_acquire(g_outputWindow);
    frame.window = g_outputWindow;
    frame.sourceFrame = sourceFrame;
    frame.sourceOrder = sourceOrder;
    frame.pacedInterval = pacedInterval;
    ensurePresenterThreadLocked();

    uint64_t enqueued = 0;
    size_t queueDepth = 0;
    {
        std::lock_guard<std::mutex> lock(g_presentMutex);
        const bool isZeroFg =
            g_backend.load(std::memory_order_acquire) == static_cast<int32_t>(Backend::kZeroFg);
        const int32_t configuredMax = g_presentQueueMax.load(std::memory_order_acquire);
        const int32_t minForZeroFg = isZeroFg
            ? (g_activeMultiplier.load(std::memory_order_acquire) + 2)
            : 1;
        const size_t maxPresentQueue = static_cast<size_t>(
            std::clamp(std::max(configuredMax, minForZeroFg), 1, 12));
        if (g_presentQueue.size() >= maxPresentQueue) {
            PresentFrame dropped = std::move(g_presentQueue.front());
            g_presentQueue.pop_front();
            releasePresentFrame(dropped);
            g_presentDropped += 1;
            g_statsPresenterDrops.fetch_add(1, std::memory_order_relaxed);
            if (g_presentDropped == 1 || (g_presentDropped % 120) == 0) {
                LOGW("stage3.3c: presenter queue drop count=%llu depth=%zu",
                     static_cast<unsigned long long>(g_presentDropped),
                     g_presentQueue.size());
            }
        }
        g_presentQueue.emplace_back(std::move(frame));
        g_presentEnqueued += 1;
        enqueued = g_presentEnqueued;
        queueDepth = g_presentQueue.size();
        g_statsQueueDepth.store(static_cast<int32_t>(queueDepth), std::memory_order_release);
    }
    g_presentCv.notify_one();

    const int64_t totalMs = elapsedMs(totalStart, std::chrono::steady_clock::now());
    const bool logSample = (enqueued == 1 || (enqueued % 120) == 0);
    if (logSample || totalMs >= 4) {
        LOGI("stage3.3c: enqueue timing tag=%s count=%llu src=%llu/%u total=%lldms "
             "ahbLock=%lldms copy=%lldms depth=%zu src=%dx%d/stride=%d display=%dx%d",
             tag,
             static_cast<unsigned long long>(enqueued),
             static_cast<unsigned long long>(sourceFrame),
             sourceOrder,
             static_cast<long long>(totalMs),
             static_cast<long long>(elapsedMs(ahbLockStart, ahbLockEnd)),
             static_cast<long long>(elapsedMs(copyStart, copyEnd)),
             queueDepth,
             srcW, srcH, srcStridePx,
             displayW, displayH);
    }
    return true;
}

bool ensureDispatchObjectsLocked() {
    if (g_context == nullptr || g_vk == nullptr || g_vk->device == VK_NULL_HANDLE) {
        return false;
    }
    VkDevice device = g_vk->device;
    if (g_context->ownerCmdPool == VK_NULL_HANDLE) {
        g_context->ownerCmdPool = g_vk->cmdPool;
    }

    if (g_context->dispatchCmd == VK_NULL_HANDLE) {
        VkCommandBufferAllocateInfo cmdAi{
            .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
            .pNext = nullptr,
            .commandPool = g_vk->cmdPool,
            .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
            .commandBufferCount = 1,
        };
        if (vkAllocateCommandBuffers(device, &cmdAi, &g_context->dispatchCmd) != VK_SUCCESS) {
            LOGE("stage3.3a-iii.b.2: vkAllocateCommandBuffers failed");
            return false;
        }
    }

    if (g_context->dispatchFence == VK_NULL_HANDLE) {
        VkFenceCreateInfo fci{
            .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
        };
        if (vkCreateFence(device, &fci, nullptr, &g_context->dispatchFence) != VK_SUCCESS) {
            LOGE("stage3.3a-iii.b.2: vkCreateFence failed");
            return false;
        }
    }
    return true;
}

// 阶段 3.3a-iii.b.2：对当前 decoder VkImage + view 提交一次 YUV→RGBA compute dispatch，
// 写到 ping-pong input{0,1}Image。调用方必须持 g_contextMutex，且 g_vk / g_context / pipeline 必备。
// decoder image 假设 AHB queue family 为 FOREIGN_EXT；本函数做 acquire barrier 接管。
// 返回 false 表示本帧 dispatch 失败（不影响后续）。
bool ensureUpscaleObjectsLocked() {
    if (g_context == nullptr || g_vk == nullptr || g_vk->device == VK_NULL_HANDLE) {
        return false;
    }
    VkDevice device = g_vk->device;
    if (g_context->ownerCmdPool == VK_NULL_HANDLE) {
        g_context->ownerCmdPool = g_vk->cmdPool;
    }

    if (g_context->upscaleCmd == VK_NULL_HANDLE) {
        VkCommandBufferAllocateInfo cmdAi{
            .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
            .pNext = nullptr,
            .commandPool = g_vk->cmdPool,
            .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
            .commandBufferCount = 1,
        };
        if (vkAllocateCommandBuffers(device, &cmdAi, &g_context->upscaleCmd) != VK_SUCCESS) {
            LOGE("stage3.3u: vkAllocateCommandBuffers failed");
            return false;
        }
    }

    if (g_context->upscaleFence == VK_NULL_HANDLE) {
        VkFenceCreateInfo fci{
            .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
        };
        if (vkCreateFence(device, &fci, nullptr, &g_context->upscaleFence) != VK_SUCCESS) {
            LOGE("stage3.3u: vkCreateFence failed");
            return false;
        }
    }
    return true;
}

bool ensureZeroFgObjectsLocked() {
    if (g_context == nullptr || g_vk == nullptr || g_vk->device == VK_NULL_HANDLE) {
        return false;
    }
    VkDevice device = g_vk->device;
    if (g_context->ownerCmdPool == VK_NULL_HANDLE) {
        g_context->ownerCmdPool = g_vk->cmdPool;
    }
    if (g_context->zerofgCmd == VK_NULL_HANDLE) {
        VkCommandBufferAllocateInfo cmdAi{
            .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
            .pNext = nullptr,
            .commandPool = g_vk->cmdPool,
            .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
            .commandBufferCount = 1,
        };
        if (vkAllocateCommandBuffers(device, &cmdAi, &g_context->zerofgCmd) != VK_SUCCESS) {
            LOGE("zerofg: vkAllocateCommandBuffers failed");
            return false;
        }
    }
    if (g_context->zerofgFence == VK_NULL_HANDLE) {
        VkFenceCreateInfo fci{
            .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
        };
        if (vkCreateFence(device, &fci, nullptr, &g_context->zerofgFence) != VK_SUCCESS) {
            LOGE("zerofg: vkCreateFence failed");
            return false;
        }
    }
    return true;
}

bool upscaleInterpLocked(bool logThisFrame, int64_t* outWaitMs) {
    if (outWaitMs != nullptr) {
        *outWaitMs = -1;
    }
    if (g_context == nullptr || g_vk == nullptr ||
        g_context->upscalePipeline == VK_NULL_HANDLE ||
        g_context->upscaleRcasPipeline == VK_NULL_HANDLE ||
        g_context->upscaleDsSet == VK_NULL_HANDLE ||
        g_context->upscaleRcasDsSet == VK_NULL_HANDLE) {
        return false;
    }
    if (!ensureUpscaleObjectsLocked()) {
        return false;
    }

    VkDevice device = g_vk->device;
    VkCommandBuffer cmd = g_context->upscaleCmd;
    VkFence fence = g_context->upscaleFence;
    vkResetCommandBuffer(cmd, 0);
    vkResetFences(device, 1, &fence);

    VkCommandBufferBeginInfo cmdBi{
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
        .pNext = nullptr,
        .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
        .pInheritanceInfo = nullptr,
    };
    vkBeginCommandBuffer(cmd, &cmdBi);

    VkImageMemoryBarrier barriers[3]{};
    barriers[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    barriers[0].srcAccessMask = 0;
    barriers[0].dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
    barriers[0].oldLayout = VK_IMAGE_LAYOUT_GENERAL;
    barriers[0].newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    if (g_context->usingZeroFg) {
        barriers[0].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barriers[0].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    } else {
        barriers[0].srcQueueFamilyIndex = VK_QUEUE_FAMILY_EXTERNAL;
        barriers[0].dstQueueFamilyIndex = g_vk->queueFamilyIndex;
    }
    barriers[0].image = g_context->lsfgOutputImage;
    barriers[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    barriers[1].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    barriers[1].srcAccessMask = 0;
    barriers[1].dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    barriers[1].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    barriers[1].newLayout = VK_IMAGE_LAYOUT_GENERAL;
    barriers[1].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barriers[1].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barriers[1].image = g_context->fsrIntermediateImage;
    barriers[1].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    barriers[2].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    barriers[2].srcAccessMask = 0;
    barriers[2].dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    barriers[2].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    barriers[2].newLayout = VK_IMAGE_LAYOUT_GENERAL;
    barriers[2].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barriers[2].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barriers[2].image = g_context->interpOutputImage;
    barriers[2].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    vkCmdPipelineBarrier(cmd,
                         VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                         VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                         0,
                         0, nullptr,
                         0, nullptr,
                         3, barriers);

    const FsrUpscaler::EasuPushConstants easuConstants = FsrUpscaler::buildEasuConstants(
        g_context->width,
        g_context->height,
        g_context->presentWidth,
        g_context->presentHeight);
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, g_context->upscalePipeline);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                            g_context->upscalePipelineLayout, 0, 1, &g_context->upscaleDsSet,
                            0, nullptr);
    vkCmdPushConstants(cmd, g_context->upscalePipelineLayout,
                       VK_SHADER_STAGE_COMPUTE_BIT, 0,
                       sizeof(easuConstants), &easuConstants);
    const uint32_t gx = FsrUpscaler::dispatchGroupCount(g_context->presentWidth);
    const uint32_t gy = FsrUpscaler::dispatchGroupCount(g_context->presentHeight);
    vkCmdDispatch(cmd, gx, gy, 1);

    VkImageMemoryBarrier rcasBarrier{};
    rcasBarrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    rcasBarrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    rcasBarrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
    rcasBarrier.oldLayout = VK_IMAGE_LAYOUT_GENERAL;
    rcasBarrier.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    rcasBarrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    rcasBarrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    rcasBarrier.image = g_context->fsrIntermediateImage;
    rcasBarrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    vkCmdPipelineBarrier(cmd,
                         VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                         VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                         0,
                         0, nullptr,
                         0, nullptr,
                         1, &rcasBarrier);

    const FsrUpscaler::RcasPushConstants rcasConstants = FsrUpscaler::buildRcasConstants();
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, g_context->upscaleRcasPipeline);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                            g_context->upscalePipelineLayout, 0, 1,
                            &g_context->upscaleRcasDsSet, 0, nullptr);
    vkCmdPushConstants(cmd, g_context->upscalePipelineLayout,
                       VK_SHADER_STAGE_COMPUTE_BIT, 0,
                       sizeof(rcasConstants), &rcasConstants);
    vkCmdDispatch(cmd, gx, gy, 1);

    VkImageMemoryBarrier releaseBarrier{};
    releaseBarrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    releaseBarrier.srcAccessMask = VK_ACCESS_SHADER_READ_BIT;
    releaseBarrier.dstAccessMask = 0;
    releaseBarrier.oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    releaseBarrier.newLayout = VK_IMAGE_LAYOUT_GENERAL;
    if (g_context->usingZeroFg) {
        releaseBarrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        releaseBarrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    } else {
        releaseBarrier.srcQueueFamilyIndex = g_vk->queueFamilyIndex;
        releaseBarrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_EXTERNAL;
    }
    releaseBarrier.image = g_context->lsfgOutputImage;
    releaseBarrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    vkCmdPipelineBarrier(cmd,
                         VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                         VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                         0,
                         0, nullptr,
                         0, nullptr,
                         1, &releaseBarrier);

    if (vkEndCommandBuffer(cmd) != VK_SUCCESS) {
        LOGE("stage3.3u: vkEndCommandBuffer failed");
        return false;
    }

    VkSubmitInfo si{
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
        .pNext = nullptr,
        .waitSemaphoreCount = 0,
        .pWaitSemaphores = nullptr,
        .pWaitDstStageMask = nullptr,
        .commandBufferCount = 1,
        .pCommandBuffers = &cmd,
        .signalSemaphoreCount = 0,
        .pSignalSemaphores = nullptr,
    };
    VkResult sres = VK_SUCCESS;
    {
        std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
        sres = vkQueueSubmit(g_vk->queue, 1, &si, fence);
    }
    if (sres != VK_SUCCESS) {
        LOGE("stage3.3u: vkQueueSubmit failed res=%d", sres);
        return false;
    }

    const auto t0 = std::chrono::steady_clock::now();
    VkResult wres = vkWaitForFences(device, 1, &fence, VK_TRUE, 1'000'000'000ULL);
    const auto t1 = std::chrono::steady_clock::now();
    const int64_t waitMs = elapsedMs(t0, t1);
    if (outWaitMs != nullptr) {
        *outWaitMs = waitMs;
    }
    if (wres != VK_SUCCESS) {
        LOGE("stage3.3u: vkWaitForFences res=%d", wres);
        std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
        vkQueueWaitIdle(g_vk->queue);
        return false;
    }
    if (logThisFrame || waitMs >= 4) {
        LOGI("stage3.3u: upscale ok wait=%lldms src=%ux%u dst=%ux%u",
             static_cast<long long>(waitMs),
             g_context->width, g_context->height,
             g_context->presentWidth, g_context->presentHeight);
    }
    return true;
}

// Adaptive pacing policy. Keep this native-side because decoder timestamps and LSFG cost
// are both observed here, not in the Java setup path.
bool shouldBypassFramegenLocked(int64_t timestampNs, float observedInputFps, bool logThisFrame) {
    const int32_t targetFps = g_outputFrameRate.load(std::memory_order_acquire);
    const bool allowHighInputBypass = g_allowHighInputBypass.load(std::memory_order_acquire);
    if (targetFps < 30) {
        if (timestampNs > 0) {
            g_adaptive.lastTimestampNs = timestampNs;
        }
        return false;
    }

    double timestampFps = 0.0;
    if (timestampNs > 0 && g_adaptive.lastTimestampNs > 0 && timestampNs > g_adaptive.lastTimestampNs) {
        const double deltaMs = static_cast<double>(timestampNs - g_adaptive.lastTimestampNs) / 1'000'000.0;
        if (deltaMs >= 1.0 && deltaMs <= 250.0) {
            timestampFps = 1000.0 / deltaMs;
        }
    }
    const double sampleFps = (allowHighInputBypass && timestampFps > 0.0)
        ? timestampFps
        : static_cast<double>(observedInputFps);
    const double maxSampleFps = allowHighInputBypass
        ? static_cast<double>(targetFps) * 1.35
        : 500.0;
    if (sampleFps > 1.0 && sampleFps <= maxSampleFps) {
        if (g_adaptive.inputFpsEma <= 0.0) {
            g_adaptive.inputFpsEma = sampleFps;
        } else {
            g_adaptive.inputFpsEma = (g_adaptive.inputFpsEma * 0.88) +
                                     (sampleFps * 0.12);
        }
        g_statsInputFpsTenths.store(
            static_cast<int32_t>(std::clamp(g_adaptive.inputFpsEma * 10.0, 0.0, 10'000.0)),
            std::memory_order_release);
    }
    if (g_adaptive.inputFpsEma > 0.0) {
        if (targetFps >= 100 && !allowHighInputBypass) {
            if (g_adaptive.highInputBypass) {
                LOGI("stage3.3d: adaptive exit high-input bypass for 2x target=%d inputEma=%.1f",
                     targetFps, g_adaptive.inputFpsEma);
            }
            g_adaptive.highInputBypass = false;
            g_adaptive.highInputFrames = 0;
            g_adaptive.lowInputFrames = 0;
        } else {
            const double enterRatio = allowHighInputBypass ? 0.96 : 0.85;
            const double exitRatio = allowHighInputBypass ? 0.82 : 0.70;
            const uint32_t enterFrames = allowHighInputBypass ? 6U : 4U;
            const uint32_t exitFrames = allowHighInputBypass ? 3U : 24U;
            const double enterFps = static_cast<double>(targetFps) * enterRatio;
            const double exitFps = static_cast<double>(targetFps) * exitRatio;
            if (!g_adaptive.highInputBypass) {
                if (g_adaptive.inputFpsEma >= enterFps) {
                    g_adaptive.highInputFrames += 1;
                    if (g_adaptive.highInputFrames >= enterFrames) {
                        g_adaptive.highInputBypass = true;
                        g_adaptive.highInputFrames = 0;
                        g_adaptive.lowInputFrames = 0;
                        LOGI("stage3.3d: adaptive enter high-input bypass target=%d inputEma=%.1f",
                             targetFps, g_adaptive.inputFpsEma);
                    }
                } else {
                    g_adaptive.highInputFrames = 0;
                }
            } else {
                if (g_adaptive.inputFpsEma <= exitFps) {
                    g_adaptive.lowInputFrames += 1;
                    if (g_adaptive.lowInputFrames >= exitFrames) {
                        g_adaptive.highInputBypass = false;
                        g_adaptive.highInputFrames = 0;
                        g_adaptive.lowInputFrames = 0;
                        LOGI("stage3.3d: adaptive exit high-input bypass target=%d inputEma=%.1f",
                             targetFps, g_adaptive.inputFpsEma);
                    }
                } else {
                    g_adaptive.lowInputFrames = 0;
                }
            }
        }
    }
    if (timestampNs > 0) {
        g_adaptive.lastTimestampNs = timestampNs;
    }

    if (g_adaptive.slowCooldownFrames > 0) {
        g_adaptive.slowCooldownFrames -= 1;
    }

    const bool bypass = g_adaptive.highInputBypass || g_adaptive.slowCooldownFrames > 0;
    const int32_t mode =
        g_adaptive.slowCooldownFrames > 0 ? kModeSlowCooldown :
        g_adaptive.highInputBypass ? kModeHighInputBypass :
        kModeNormal;
    g_statsMode.store(mode, std::memory_order_release);
    if (logThisFrame) {
        LOGI("stage3.3d: adaptive target=%d inputEma=%.1f sample=%.1f bypass=%d high=%d cooldown=%u",
             targetFps,
             g_adaptive.inputFpsEma,
             sampleFps,
             static_cast<int>(bypass),
             static_cast<int>(g_adaptive.highInputBypass),
             g_adaptive.slowCooldownFrames);
    }
    return bypass;
}

void recordLsfgCostLocked(int64_t waitIdleMs, bool logThisFrame) {
    const int32_t targetFps = g_outputFrameRate.load(std::memory_order_acquire);
    if (targetFps < 30 || waitIdleMs < 0) {
        return;
    }

    const double targetBudgetMs = 1000.0 / std::max(1.0, static_cast<double>(targetFps));
    const int32_t configuredSlowMs = g_slowLsfgThresholdMs.load(std::memory_order_acquire);
    const double slowThresholdMs = configuredSlowMs > 0
        ? static_cast<double>(configuredSlowMs)
        : std::max(18.0, targetBudgetMs * 1.25);

    if (static_cast<double>(waitIdleMs) > slowThresholdMs) {
        g_adaptive.slowLsfgFrames += 1;
        if (g_adaptive.slowLsfgFrames >= 2) {
            g_adaptive.slowCooldownFrames = static_cast<uint32_t>(std::max(60, targetFps * 2));
            g_adaptive.slowLsfgFrames = 0;
            LOGW("stage3.3d: adaptive enter slow-LSFG cooldown waitIdle=%lldms threshold=%.1f frames=%u",
                 static_cast<long long>(waitIdleMs),
                 slowThresholdMs,
                 g_adaptive.slowCooldownFrames);
        }
    } else {
        g_adaptive.slowLsfgFrames = 0;
    }
    g_statsLastLsfgWaitMs.store(
        static_cast<int32_t>(std::clamp<int64_t>(waitIdleMs, 0, 60'000)),
        std::memory_order_release);

    if (logThisFrame) {
        LOGI("stage3.3d: lsfg cost waitIdle=%lldms threshold=%.1f slowFrames=%u cooldown=%u",
             static_cast<long long>(waitIdleMs),
             slowThresholdMs,
             g_adaptive.slowLsfgFrames,
             g_adaptive.slowCooldownFrames);
    }
}

void destroyDecoderImportLocked(DecoderAhbImport& import) {
    if (g_vk == nullptr || g_vk->device == VK_NULL_HANDLE) {
        return;
    }
    if (import.view != VK_NULL_HANDLE) {
        vkDestroyImageView(g_vk->device, import.view, nullptr);
        import.view = VK_NULL_HANDLE;
    }
    if (import.image != VK_NULL_HANDLE) {
        vkDestroyImage(g_vk->device, import.image, nullptr);
        import.image = VK_NULL_HANDLE;
    }
    if (import.memory != VK_NULL_HANDLE) {
        vkFreeMemory(g_vk->device, import.memory, nullptr);
        import.memory = VK_NULL_HANDLE;
    }
    import.ahb.reset();
    import.key = nullptr;
}

DecoderAhbImport* findDecoderImportLocked(AHardwareBuffer* decoderAhb, uint64_t useCount) {
    if (g_context == nullptr || decoderAhb == nullptr) {
        return nullptr;
    }
    for (auto& import : g_context->decoderImports) {
        if (import.key == decoderAhb && import.image != VK_NULL_HANDLE && import.view != VK_NULL_HANDLE) {
            import.lastUse = useCount;
            return &import;
        }
    }
    return nullptr;
}

DecoderAhbImport* createDecoderImportLocked(
        AHardwareBuffer* decoderAhb,
        const VkAndroidHardwareBufferFormatPropertiesANDROID& formatProps,
        const VkAndroidHardwareBufferPropertiesANDROID& ahbProps,
        const AHardwareBuffer_Desc& desc,
        uint64_t useCount,
        bool logImport) {
    if (g_context == nullptr || g_vk == nullptr || g_vk->device == VK_NULL_HANDLE) {
        return nullptr;
    }

    constexpr size_t kMaxCachedDecoderImports = 24;
    if (g_context->decoderImports.size() >= kMaxCachedDecoderImports) {
        auto oldest = std::min_element(
            g_context->decoderImports.begin(),
            g_context->decoderImports.end(),
            [](const DecoderAhbImport& a, const DecoderAhbImport& b) {
                return a.lastUse < b.lastUse;
            });
        if (oldest != g_context->decoderImports.end()) {
            LOGI("stage3.3a-ii: evict decoder AHB cache key=%p size=%zu",
                 oldest->key, g_context->decoderImports.size());
            destroyDecoderImportLocked(*oldest);
            g_context->decoderImports.erase(oldest);
        }
    }

    VkExternalFormatANDROID extFmt{
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_ANDROID,
        .pNext = nullptr,
        .externalFormat = formatProps.externalFormat,
    };
    VkExternalMemoryImageCreateInfo extImg{
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,
        .pNext = &extFmt,
        .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID,
    };
    VkImageCreateInfo imgCi{
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .pNext = &extImg,
        .flags = 0,
        .imageType = VK_IMAGE_TYPE_2D,
        .format = VK_FORMAT_UNDEFINED,
        .extent = { desc.width, desc.height, 1 },
        .mipLevels = 1,
        .arrayLayers = desc.layers > 0 ? desc.layers : 1,
        .samples = VK_SAMPLE_COUNT_1_BIT,
        .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_SAMPLED_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
        .queueFamilyIndexCount = 0,
        .pQueueFamilyIndices = nullptr,
        .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
    };

    DecoderAhbImport import{};
    import.key = decoderAhb;
    import.width = desc.width;
    import.height = desc.height;
    import.stride = desc.stride;
    import.externalFormat = formatProps.externalFormat;
    import.allocationSize = ahbProps.allocationSize;
    import.memoryTypeBits = ahbProps.memoryTypeBits;
    import.lastUse = useCount;

    AHardwareBuffer_acquire(decoderAhb);
    import.ahb = AhbPtr(decoderAhb);

    VkResult res = vkCreateImage(g_vk->device, &imgCi, nullptr, &import.image);
    if (res != VK_SUCCESS) {
        LOGE("stage3.3a-ii: vkCreateImage (external) failed res=%d externalFormat=0x%llx",
             res, static_cast<unsigned long long>(formatProps.externalFormat));
        return nullptr;
    }

    uint32_t typeIndex = UINT32_MAX;
    for (uint32_t i = 0; i < g_vk->memProps.memoryTypeCount; ++i) {
        if (ahbProps.memoryTypeBits & (1u << i)) {
            typeIndex = i;
            break;
        }
    }
    if (typeIndex == UINT32_MAX) {
        LOGE("stage3.3a-ii: no compatible memory type (memBits=0x%x)", ahbProps.memoryTypeBits);
        destroyDecoderImportLocked(import);
        return nullptr;
    }

    VkMemoryDedicatedAllocateInfo dedicated{
        .sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO,
        .pNext = nullptr,
        .image = import.image,
        .buffer = VK_NULL_HANDLE,
    };
    VkImportAndroidHardwareBufferInfoANDROID importInfo{
        .sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID,
        .pNext = &dedicated,
        .buffer = import.ahb.get(),
    };
    VkMemoryAllocateInfo alloc{
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .pNext = &importInfo,
        .allocationSize = ahbProps.allocationSize,
        .memoryTypeIndex = typeIndex,
    };
    res = vkAllocateMemory(g_vk->device, &alloc, nullptr, &import.memory);
    if (res != VK_SUCCESS) {
        LOGE("stage3.3a-ii: vkAllocateMemory (AHB import) failed res=%d size=%llu",
             res, static_cast<unsigned long long>(ahbProps.allocationSize));
        destroyDecoderImportLocked(import);
        return nullptr;
    }

    res = vkBindImageMemory(g_vk->device, import.image, import.memory, 0);
    if (res != VK_SUCCESS) {
        LOGE("stage3.3a-ii: vkBindImageMemory failed res=%d", res);
        destroyDecoderImportLocked(import);
        return nullptr;
    }

    VkSamplerYcbcrConversionInfo cvtInfoView{
        .sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO,
        .pNext = nullptr,
        .conversion = g_context->ycbcrConversion,
    };
    VkImageViewCreateInfo viewCi{
        .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
        .pNext = &cvtInfoView,
        .flags = 0,
        .image = import.image,
        .viewType = VK_IMAGE_VIEW_TYPE_2D,
        .format = VK_FORMAT_UNDEFINED,
        .components = {VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY,
                       VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY},
        .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
    };
    res = vkCreateImageView(g_vk->device, &viewCi, nullptr, &import.view);
    if (res != VK_SUCCESS) {
        LOGE("stage3.3a-iii.b.2: vkCreateImageView (decoder ycbcr) failed res=%d", res);
        destroyDecoderImportLocked(import);
        return nullptr;
    }

    g_context->decoderImports.emplace_back(std::move(import));
    DecoderAhbImport& cached = g_context->decoderImports.back();
    if (logImport) {
        LOGI("stage3.3a-ii: decoder AHB import cached key=%p externalFormat=0x%llx "
             "size=%llu memBits=0x%x samplerYcbcrFeatures=0x%x cache=%zu",
             cached.key,
             static_cast<unsigned long long>(cached.externalFormat),
             static_cast<unsigned long long>(cached.allocationSize),
             cached.memoryTypeBits,
             formatProps.formatFeatures,
             g_context->decoderImports.size());
    }
    return &cached;
}

void recordCopyOrBlitToSwapchain(VkCommandBuffer cmd,
                                 VkImage srcImage,
                                 VkImageLayout srcOldLayout,
                                 uint32_t srcW,
                                 uint32_t srcH,
                                 VkFormat srcFmt,
                                 bool srcFromExternal,
                                 uint32_t localQueueFamily,
                                 VkImage dstImage,
                                 uint32_t dstW,
                                 uint32_t dstH,
                                 VkFormat dstFmt);

enum class UpscaleSrcKind : uint8_t {
    kInterp = 0,
    kInput0 = 1,
    kInput1 = 2,
    kRealOutput = 3,
};

// Records single-pass SGSR1 or two-pass FSR1 (EASU+RCAS) directly into g_swapchain.extent,
// falling back to linear blit when mode is bilinear or pipelines are unavailable.
const char* recordSpatialUpscaleToSwapchainLocked(
        VkCommandBuffer cmd,
        VkImage srcImg,
        uint32_t srcW,
        uint32_t srcH,
        VkFormat srcFmt,
        UpscaleSrcKind srcKind,
        uint32_t imgIdx,
        VkImage dstImage,
        uint32_t dstW,
        uint32_t dstH,
        VkFormat dstFmt,
        int32_t upscaleMode,
        bool externalAcquireFromLsfg) {
    const bool directToSwapchain = g_swapchain.supportsStorage;
    VkImage outImg = directToSwapchain ? dstImage : g_swapchain.fallbackOutImage;

    auto pickSgsrDs = [&]() -> VkDescriptorSet {
        switch (srcKind) {
            case UpscaleSrcKind::kInterp:
                return imgIdx < g_swapchain.sgsrInterpDsSets.size()
                    ? g_swapchain.sgsrInterpDsSets[imgIdx] : VK_NULL_HANDLE;
            case UpscaleSrcKind::kInput0:
                return imgIdx < g_swapchain.sgsrInputDsSets[0].size()
                    ? g_swapchain.sgsrInputDsSets[0][imgIdx] : VK_NULL_HANDLE;
            case UpscaleSrcKind::kInput1:
                return imgIdx < g_swapchain.sgsrInputDsSets[1].size()
                    ? g_swapchain.sgsrInputDsSets[1][imgIdx] : VK_NULL_HANDLE;
            case UpscaleSrcKind::kRealOutput:
                return imgIdx < g_swapchain.sgsrRealDsSets.size()
                    ? g_swapchain.sgsrRealDsSets[imgIdx] : VK_NULL_HANDLE;
        }
        return VK_NULL_HANDLE;
    };

    auto pickEasuDs = [&]() -> VkDescriptorSet {
        switch (srcKind) {
            case UpscaleSrcKind::kInterp: return g_swapchain.easuInterpDs;
            case UpscaleSrcKind::kInput0: return g_swapchain.easuInputDs[0];
            case UpscaleSrcKind::kInput1: return g_swapchain.easuInputDs[1];
            case UpscaleSrcKind::kRealOutput: return g_swapchain.easuRealDs;
        }
        return VK_NULL_HANDLE;
    };

    const VkAccessFlags prevSharedAccess =
        VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT |
        VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;

    const VkDescriptorSet sgsrDs = pickSgsrDs();
    if (upscaleMode == kUpscaleModeSgsr1 &&
        g_swapchain.sgsrPipeline != VK_NULL_HANDLE &&
        sgsrDs != VK_NULL_HANDLE &&
        outImg != VK_NULL_HANDLE) {
        VkImageMemoryBarrier pre[2]{};
        pre[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        pre[0].srcAccessMask = externalAcquireFromLsfg ? 0U : prevSharedAccess;
        pre[0].dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        pre[0].oldLayout = VK_IMAGE_LAYOUT_GENERAL;
        pre[0].newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        pre[0].srcQueueFamilyIndex = externalAcquireFromLsfg ? VK_QUEUE_FAMILY_EXTERNAL : VK_QUEUE_FAMILY_IGNORED;
        pre[0].dstQueueFamilyIndex = externalAcquireFromLsfg ? g_vk->queueFamilyIndex : VK_QUEUE_FAMILY_IGNORED;
        pre[0].image = srcImg;
        pre[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        pre[1].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        pre[1].srcAccessMask = directToSwapchain ? 0U : prevSharedAccess;
        pre[1].dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        pre[1].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        pre[1].newLayout = VK_IMAGE_LAYOUT_GENERAL;
        pre[1].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        pre[1].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        pre[1].image = outImg;
        pre[1].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        vkCmdPipelineBarrier(
            cmd,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            0, 0, nullptr, 0, nullptr, 2, pre);

        const SgsrUpscaler::PushConstants pc = SgsrUpscaler::buildPushConstants(
            srcW, srcH, dstW, dstH);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, g_swapchain.sgsrPipeline);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                                g_context->upscalePipelineLayout, 0, 1, &sgsrDs, 0, nullptr);
        vkCmdPushConstants(cmd, g_context->upscalePipelineLayout,
                           VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
        vkCmdDispatch(cmd,
                      SgsrUpscaler::dispatchGroupCount(dstW),
                      SgsrUpscaler::dispatchGroupCount(dstH), 1);

        VkImageMemoryBarrier restoreSrc{
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .pNext = nullptr,
            .srcAccessMask = VK_ACCESS_SHADER_READ_BIT,
            .dstAccessMask = externalAcquireFromLsfg ? 0U : (VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT),
            .oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
            .newLayout = VK_IMAGE_LAYOUT_GENERAL,
            .srcQueueFamilyIndex = externalAcquireFromLsfg ? g_vk->queueFamilyIndex : VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = externalAcquireFromLsfg ? VK_QUEUE_FAMILY_EXTERNAL : VK_QUEUE_FAMILY_IGNORED,
            .image = srcImg,
            .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
        };
        vkCmdPipelineBarrier(
            cmd,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
            0, 0, nullptr, 0, nullptr, 1, &restoreSrc);

        if (directToSwapchain) {
            VkImageMemoryBarrier dstPost{
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .pNext = nullptr,
                .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                .dstAccessMask = 0,
                .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = dstImage,
                .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
            };
            vkCmdPipelineBarrier(
                cmd,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                0, 0, nullptr, 0, nullptr, 1, &dstPost);
        } else {
            recordCopyOrBlitToSwapchain(
                cmd, outImg, VK_IMAGE_LAYOUT_GENERAL,
                dstW, dstH, dstFmt, false, g_vk->queueFamilyIndex, dstImage, dstW, dstH, dstFmt);
        }
        return "sgsr1";
    }

    const VkDescriptorSet easuDs = pickEasuDs();
    if (upscaleMode == kUpscaleModeFsr1 &&
        g_context->upscalePipeline != VK_NULL_HANDLE &&
        g_swapchain.rcasPipeline != VK_NULL_HANDLE &&
        easuDs != VK_NULL_HANDLE &&
        imgIdx < g_swapchain.rcasDsSets.size() &&
        g_swapchain.fsrMidImage != VK_NULL_HANDLE &&
        outImg != VK_NULL_HANDLE) {
        VkImageMemoryBarrier fsrPre[3]{};
        fsrPre[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        fsrPre[0].srcAccessMask = externalAcquireFromLsfg ? 0U : prevSharedAccess;
        fsrPre[0].dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        fsrPre[0].oldLayout = VK_IMAGE_LAYOUT_GENERAL;
        fsrPre[0].newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        fsrPre[0].srcQueueFamilyIndex = externalAcquireFromLsfg ? VK_QUEUE_FAMILY_EXTERNAL : VK_QUEUE_FAMILY_IGNORED;
        fsrPre[0].dstQueueFamilyIndex = externalAcquireFromLsfg ? g_vk->queueFamilyIndex : VK_QUEUE_FAMILY_IGNORED;
        fsrPre[0].image = srcImg;
        fsrPre[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        fsrPre[1].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        fsrPre[1].srcAccessMask = prevSharedAccess;
        fsrPre[1].dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        fsrPre[1].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        fsrPre[1].newLayout = VK_IMAGE_LAYOUT_GENERAL;
        fsrPre[1].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        fsrPre[1].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        fsrPre[1].image = g_swapchain.fsrMidImage;
        fsrPre[1].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        fsrPre[2].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        fsrPre[2].srcAccessMask = directToSwapchain ? 0U : prevSharedAccess;
        fsrPre[2].dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        fsrPre[2].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        fsrPre[2].newLayout = VK_IMAGE_LAYOUT_GENERAL;
        fsrPre[2].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        fsrPre[2].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        fsrPre[2].image = outImg;
        fsrPre[2].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        vkCmdPipelineBarrier(
            cmd,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            0, 0, nullptr, 0, nullptr, 3, fsrPre);

        const FsrUpscaler::EasuPushConstants easuConstants = FsrUpscaler::buildEasuConstants(
            srcW, srcH, dstW, dstH);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, g_context->upscalePipeline);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                                g_context->upscalePipelineLayout, 0, 1, &easuDs, 0, nullptr);
        vkCmdPushConstants(cmd, g_context->upscalePipelineLayout,
                           VK_SHADER_STAGE_COMPUTE_BIT, 0,
                           sizeof(easuConstants), &easuConstants);
        const uint32_t gx = FsrUpscaler::dispatchGroupCount(dstW);
        const uint32_t gy = FsrUpscaler::dispatchGroupCount(dstH);
        vkCmdDispatch(cmd, gx, gy, 1);

        VkImageMemoryBarrier rcasBarrier{
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .pNext = nullptr,
            .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
            .dstAccessMask = VK_ACCESS_SHADER_READ_BIT,
            .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
            .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .image = g_swapchain.fsrMidImage,
            .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
        };
        vkCmdPipelineBarrier(
            cmd,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            0, 0, nullptr, 0, nullptr, 1, &rcasBarrier);

        const FsrUpscaler::RcasPushConstants rcasConstants = FsrUpscaler::buildRcasConstants();
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, g_swapchain.rcasPipeline);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                                g_context->upscalePipelineLayout, 0, 1,
                                &g_swapchain.rcasDsSets[imgIdx], 0, nullptr);
        vkCmdPushConstants(cmd, g_context->upscalePipelineLayout,
                           VK_SHADER_STAGE_COMPUTE_BIT, 0,
                           sizeof(rcasConstants), &rcasConstants);
        vkCmdDispatch(cmd, gx, gy, 1);

        VkImageMemoryBarrier restoreSrc{
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .pNext = nullptr,
            .srcAccessMask = VK_ACCESS_SHADER_READ_BIT,
            .dstAccessMask = externalAcquireFromLsfg ? 0U : (VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT),
            .oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
            .newLayout = VK_IMAGE_LAYOUT_GENERAL,
            .srcQueueFamilyIndex = externalAcquireFromLsfg ? g_vk->queueFamilyIndex : VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = externalAcquireFromLsfg ? VK_QUEUE_FAMILY_EXTERNAL : VK_QUEUE_FAMILY_IGNORED,
            .image = srcImg,
            .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
        };
        vkCmdPipelineBarrier(
            cmd,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
            0, 0, nullptr, 0, nullptr, 1, &restoreSrc);

        if (directToSwapchain) {
            VkImageMemoryBarrier dstPost{
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .pNext = nullptr,
                .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                .dstAccessMask = 0,
                .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = dstImage,
                .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
            };
            vkCmdPipelineBarrier(
                cmd,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                0, 0, nullptr, 0, nullptr, 1, &dstPost);
        } else {
            recordCopyOrBlitToSwapchain(
                cmd, outImg, VK_IMAGE_LAYOUT_GENERAL,
                dstW, dstH, dstFmt, false, g_vk->queueFamilyIndex, dstImage, dstW, dstH, dstFmt);
        }
        return "fsr1";
    }

    recordCopyOrBlitToSwapchain(
        cmd, srcImg, VK_IMAGE_LAYOUT_GENERAL, srcW, srcH, srcFmt,
        externalAcquireFromLsfg, g_vk->queueFamilyIndex, dstImage, dstW, dstH, dstFmt);
    return "bilinear";
}

enum class SwapchainFrameKind : uint8_t {
    kReal = 0,
    kZeroFgInterp = 1,
    kLsfgInterp = 2,
};

void recordCopyOrBlitToSwapchain(VkCommandBuffer cmd,
                                 VkImage srcImage,
                                 VkImageLayout srcOldLayout,
                                 uint32_t srcW,
                                 uint32_t srcH,
                                 VkFormat srcFmt,
                                 bool srcFromExternal,
                                 uint32_t localQueueFamily,
                                 VkImage dstImage,
                                 uint32_t dstW,
                                 uint32_t dstH,
                                 VkFormat dstFmt) {
    VkImageMemoryBarrier pre[2]{};
    pre[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    pre[0].srcAccessMask = srcFromExternal ? 0 : (VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
    pre[0].dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
    pre[0].oldLayout = srcOldLayout;
    pre[0].newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    pre[0].srcQueueFamilyIndex = srcFromExternal ? VK_QUEUE_FAMILY_EXTERNAL : VK_QUEUE_FAMILY_IGNORED;
    pre[0].dstQueueFamilyIndex = srcFromExternal ? localQueueFamily : VK_QUEUE_FAMILY_IGNORED;
    pre[0].image = srcImage;
    pre[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    pre[1].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    pre[1].srcAccessMask = 0;
    pre[1].dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    pre[1].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    pre[1].newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    pre[1].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    pre[1].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    pre[1].image = dstImage;
    pre[1].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    vkCmdPipelineBarrier(
        cmd,
        srcFromExternal ? VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT
                        : (VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT),
        VK_PIPELINE_STAGE_TRANSFER_BIT,
        0, 0, nullptr, 0, nullptr, 2, pre);

    if (srcW == dstW && srcH == dstH && srcFmt == dstFmt) {
        VkImageCopy copyRegion{};
        copyRegion.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        copyRegion.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        copyRegion.extent = {dstW, dstH, 1};
        vkCmdCopyImage(cmd,
                       srcImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                       dstImage, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                       1, &copyRegion);
    } else {
        VkImageBlit blitRegion{};
        blitRegion.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        blitRegion.srcOffsets[0] = {0, 0, 0};
        blitRegion.srcOffsets[1] = {static_cast<int32_t>(srcW), static_cast<int32_t>(srcH), 1};
        blitRegion.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        blitRegion.dstOffsets[0] = {0, 0, 0};
        blitRegion.dstOffsets[1] = {static_cast<int32_t>(dstW), static_cast<int32_t>(dstH), 1};
        vkCmdBlitImage(cmd,
                       srcImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                       dstImage, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                       1, &blitRegion,
                       VK_FILTER_LINEAR);
    }

    VkImageMemoryBarrier post[2]{};
    post[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    post[0].srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
    post[0].dstAccessMask = srcFromExternal ? 0 : (VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
    post[0].oldLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    post[0].newLayout = VK_IMAGE_LAYOUT_GENERAL;
    post[0].srcQueueFamilyIndex = srcFromExternal ? localQueueFamily : VK_QUEUE_FAMILY_IGNORED;
    post[0].dstQueueFamilyIndex = srcFromExternal ? VK_QUEUE_FAMILY_EXTERNAL : VK_QUEUE_FAMILY_IGNORED;
    post[0].image = srcImage;
    post[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    post[1].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    post[1].srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    post[1].dstAccessMask = 0;
    post[1].oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    post[1].newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    post[1].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    post[1].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    post[1].image = dstImage;
    post[1].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    vkCmdPipelineBarrier(
        cmd,
        VK_PIPELINE_STAGE_TRANSFER_BIT,
        srcFromExternal ? VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT
                        : (VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT),
        0, 0, nullptr, 0, nullptr, 2, post);
}

bool submitGpuFrameToSwapchainLocked(SwapchainFrameKind kind,
                                     uint32_t curSlot,
                                     uint32_t prevSlot,
                                     float phase,
                                     bool needFsr,
                                     uint64_t sourceFrame,
                                     uint32_t sourceOrder,
                                     std::chrono::nanoseconds pacedInterval,
                                     const char* tag,
                                     bool logThisFrame,
                                     int64_t* outAcquireUs,
                                     int64_t* outSubmitUs,
                                     int64_t* outRingWaitMs,
                                     int64_t* outAcqBackpressureMs = nullptr,
                                     std::vector<VkPresentToken>* outDeferredTokens = nullptr) {
    if (g_vk == nullptr || g_context == nullptr || g_swapchain.swapchain == VK_NULL_HANDLE) {
        return false;
    }
    if (!ensureSubmitSlotsLocked()) {
        return false;
    }

    VkDevice device = g_vk->device;
    const uint32_t slotIdx = g_context->submitSlotIndex % ContextResources::kZeroFgFrameContextCount;
    auto& slot = g_context->submitSlots[slotIdx];
    const uint32_t queryBase = slotIdx * 2U;

    if (slot.submitted) {
        const auto w0 = std::chrono::steady_clock::now();
        const VkResult wres = vkWaitForFences(device, 1, &slot.inFlightFence, VK_TRUE, 1'000'000'000ULL);
        const int64_t ringWaitMs = elapsedMs(w0, std::chrono::steady_clock::now());
        if (outRingWaitMs != nullptr) {
            *outRingWaitMs = ringWaitMs;
        }
        if (wres != VK_SUCCESS) {
            LOGE("stage3.3c: submitSlot[%u] inFlightFence wait failed res=%d",
                 slotIdx, static_cast<int>(wres));
            std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
            vkQueueWaitIdle(g_vk->queue);
        }
        slot.submitted = false;
        if (slot.queryPending && g_context->gpuQueryPool != VK_NULL_HANDLE) {
            uint64_t timestamps[2]{0, 0};
            if (vkGetQueryPoolResults(
                    device, g_context->gpuQueryPool, queryBase, 2,
                    sizeof(timestamps), timestamps, sizeof(uint64_t),
                    VK_QUERY_RESULT_64_BIT) == VK_SUCCESS &&
                timestamps[1] >= timestamps[0]) {
                const double gpuMs =
                    static_cast<double>(timestamps[1] - timestamps[0]) *
                    static_cast<double>(g_vk->timestampPeriodNs) / 1'000'000.0;
                if ((slot.isInterp || g_context->pureUpscaleOnly) && gpuMs >= 0.0 && gpuMs < 500.0) {
                    g_context->lastGpuInterpMs = gpuMs;
                    if (slot.isInterp) {
                        recordLsfgCostLocked(static_cast<int64_t>(std::llround(gpuMs)), false);
                    }
                }
            }
            slot.queryPending = false;
        }
    }

    // Backpressure gate: wait briefly for presenterLoop to return a swapchain image
    // when in-flight acquired images reach safe headroom instead of slamming VK_TIMEOUT.
    const uint32_t actualImgs = static_cast<uint32_t>(g_swapchain.images.size());
    const uint32_t rawHeadroom = (actualImgs > g_swapchain.minImageCount)
        ? (actualImgs - g_swapchain.minImageCount)
        : 1U;
    uint32_t maxInFlight = std::max<uint32_t>(2U, rawHeadroom);
    if (g_swapchain.presentMode == VK_PRESENT_MODE_FIFO_KHR) {
        const uint32_t activeMult = std::max<uint32_t>(
            1U,
            static_cast<uint32_t>(g_activeMultiplier.load(std::memory_order_acquire)));
        maxInFlight = std::max<uint32_t>(
            2U,
            std::min<uint32_t>(rawHeadroom, std::max<uint32_t>(4U, activeMult + 2U)));
    }
    g_swapchainMaxInFlight.store(maxInFlight, std::memory_order_release);
    int64_t acqBackpressureMs = 0;
    {
        bool needFlushDeferred = false;
        {
            std::lock_guard<std::mutex> pLock(g_presentMutex);
            needFlushDeferred = (g_inFlightAcquired >= maxInFlight) &&
                                outDeferredTokens != nullptr &&
                                !outDeferredTokens->empty();
        }
        if (needFlushDeferred) {
            ensurePresenterThreadLocked();
            {
                std::lock_guard<std::mutex> pLock(g_presentMutex);
                for (auto& tok : *outDeferredTokens) {
                    g_vkPresentQueue.emplace_back(std::move(tok));
                }
                outDeferredTokens->clear();
                const size_t qDepth = g_vkPresentQueue.size() + g_presentQueue.size();
                g_statsQueueDepth.store(static_cast<int32_t>(qDepth), std::memory_order_release);
            }
            g_presentCv.notify_one();
        }

        std::unique_lock<std::mutex> pLock(g_presentMutex);
        if (g_inFlightAcquired >= maxInFlight &&
            (!g_vkPresentQueue.empty() || !g_presentQueue.empty())) {
            const auto bpStart = std::chrono::steady_clock::now();
            const uint64_t waitEpoch = g_swapchain.epoch;
            g_presentSlotCv.wait_for(pLock, std::chrono::milliseconds(35), [&] {
                return g_inFlightAcquired < maxInFlight ||
                       g_presentStop ||
                       g_activeSwapchainEpoch.load(std::memory_order_acquire) != waitEpoch;
            });
            acqBackpressureMs = elapsedMs(bpStart, std::chrono::steady_clock::now());
        }
    }
    if (outAcqBackpressureMs != nullptr) {
        *outAcqBackpressureMs = acqBackpressureMs;
    }

    uint32_t imgIdx = 0;
    const auto acqStart = std::chrono::steady_clock::now();
    const VkResult acqRes = vkAcquireNextImageKHR(
        device, g_swapchain.swapchain, 100'000'000ULL,
        slot.acquireSem, VK_NULL_HANDLE, &imgIdx);
    const int64_t acquireUs = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now() - acqStart).count();
    if (outAcquireUs != nullptr) {
        *outAcquireUs = acquireUs;
    }
    g_lastAcquireUs.store(acquireUs, std::memory_order_release);

    if (acqRes == VK_ERROR_OUT_OF_DATE_KHR) {
        g_swapchainNeedsRecreate.store(true, std::memory_order_release);
        LOGW("stage3.3c: vkAcquireNextImageKHR OUT_OF_DATE");
        return false;
    }
    if (acqRes == VK_ERROR_SURFACE_LOST_KHR) {
        g_swapchainNeedsRecreate.store(true, std::memory_order_release);
        LOGI("stage3.3c: vkAcquireNextImageKHR surface lost (teardown)");
        return false;
    }
    if (acqRes == VK_TIMEOUT || acqRes == VK_NOT_READY) {
        const uint64_t t = g_swapchainAcquireTimeouts.fetch_add(1, std::memory_order_relaxed) + 1;
        if (t == 1 || (t % 60) == 0) {
            uint32_t curInFlight = 0;
            size_t curQ = 0;
            {
                std::lock_guard<std::mutex> pLock(g_presentMutex);
                curInFlight = g_inFlightAcquired;
                curQ = g_vkPresentQueue.size() + g_presentQueue.size();
            }
            LOGW("stage3.3c: vkAcquireNextImageKHR timeout count=%llu res=%d inFlight=%u q=%zu imgs=%u min=%u mode=%s",
                 static_cast<unsigned long long>(t),
                 static_cast<int>(acqRes),
                 curInFlight,
                 curQ,
                 actualImgs,
                 g_swapchain.minImageCount,
                 presentModeName(g_swapchain.presentMode));
        }
        return false;
    }
    if (acqRes == VK_SUBOPTIMAL_KHR) {
        if (!g_swapchain.suboptimalFromPreTransform) {
            g_swapchainNeedsRecreate.store(true, std::memory_order_release);
        }
    } else if (acqRes != VK_SUCCESS) {
        LOGE("stage3.3c: vkAcquireNextImageKHR failed res=%d", static_cast<int>(acqRes));
        g_swapchainNeedsRecreate.store(true, std::memory_order_release);
        return false;
    }

    {
        std::lock_guard<std::mutex> pLock(g_presentMutex);
        g_inFlightAcquired += 1;
    }
    auto abortAcquiredImage = [&]() {
        g_swapchainNeedsRecreate.store(true, std::memory_order_release);
        if (device != VK_NULL_HANDLE && g_vk->queue != VK_NULL_HANDLE &&
            slot.acquireSem != VK_NULL_HANDLE && slot.inFlightFence != VK_NULL_HANDLE) {
            const VkPipelineStageFlags waitStage = VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
            VkSubmitInfo drainInfo{
                .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
                .pNext = nullptr,
                .waitSemaphoreCount = 1,
                .pWaitSemaphores = &slot.acquireSem,
                .pWaitDstStageMask = &waitStage,
                .commandBufferCount = 0,
                .pCommandBuffers = nullptr,
                .signalSemaphoreCount = 0,
                .pSignalSemaphores = nullptr,
            };
            VkResult drainRes = VK_ERROR_DEVICE_LOST;
            {
                std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
                vkResetFences(device, 1, &slot.inFlightFence);
                drainRes = vkQueueSubmit(g_vk->queue, 1, &drainInfo, slot.inFlightFence);
            }
            if (drainRes == VK_SUCCESS) {
                const VkResult wres = vkWaitForFences(
                    device, 1, &slot.inFlightFence, VK_TRUE, 200'000'000ULL);
                if (wres != VK_SUCCESS) {
                    LOGW("stage3.3c: abortAcquiredImage fence drain res=%d", static_cast<int>(wres));
                }
            } else {
                LOGW("stage3.3c: abortAcquiredImage semaphore drain submit res=%d", static_cast<int>(drainRes));
            }
            slot.submitted = false;
            slot.queryPending = false;
            slot.readInputMask = 0;
            slot.readRealOutput = false;
        }
        {
            std::lock_guard<std::mutex> pLock(g_presentMutex);
            if (g_inFlightAcquired > 0) {
                g_inFlightAcquired -= 1;
            }
        }
        g_presentSlotCv.notify_one();
    };

    if (imgIdx >= g_swapchain.images.size() || imgIdx >= g_swapchain.renderDoneSems.size()) {
        abortAcquiredImage();
        return false;
    }

    VkCommandBuffer cmd = slot.cmd;
    VkFence fence = slot.inFlightFence;
    vkResetCommandBuffer(cmd, 0);
    vkResetFences(device, 1, &fence);

    VkCommandBufferBeginInfo beginInfo{
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
        .pNext = nullptr,
        .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
        .pInheritanceInfo = nullptr,
    };
    if (vkBeginCommandBuffer(cmd, &beginInfo) != VK_SUCCESS) {
        abortAcquiredImage();
        return false;
    }

    const bool useQuery = (g_context->gpuQueryPool != VK_NULL_HANDLE);
    if (useQuery) {
        vkCmdResetQueryPool(cmd, g_context->gpuQueryPool, queryBase, 2);
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, g_context->gpuQueryPool, queryBase);
    }

    VkImage dstImage = g_swapchain.images[imgIdx];
    const uint32_t dstW = g_swapchain.extent.width;
    const uint32_t dstH = g_swapchain.extent.height;
    const VkFormat dstFmt = g_swapchain.format;
    const char* effectiveTag = tag != nullptr ? tag : "frame";

    if (kind == SwapchainFrameKind::kReal) {
        const VkImage realSrc = !needFsr
            ? ((curSlot == 0) ? g_context->input0Image : g_context->input1Image)
            : g_context->realOutputImage;
        const uint32_t srcW = !needFsr ? g_context->width : g_context->presentWidth;
        const uint32_t srcH = !needFsr ? g_context->height : g_context->presentHeight;
        const VkFormat srcFmt = !needFsr ? g_context->vkFormat : g_context->presentVkFormat;
        const UpscaleSrcKind srcKind = !needFsr
            ? ((curSlot == 0) ? UpscaleSrcKind::kInput0 : UpscaleSrcKind::kInput1)
            : UpscaleSrcKind::kRealOutput;
        if (g_context->usingDualDriverBridge) {
            bool& needsAcq = !needFsr
                ? g_context->inputNeedsForeignAcquire[curSlot]
                : g_context->realOutputNeedsForeignAcquire;
            if (needsAcq) {
                VkImageMemoryBarrier acq{
                    .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                    .pNext = nullptr,
                    .srcAccessMask = 0,
                    .dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT,
                    .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                    .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT,
                    .dstQueueFamilyIndex = g_vk->queueFamilyIndex,
                    .image = realSrc,
                    .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
                };
                vkCmdPipelineBarrier(
                    cmd,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, 0, nullptr, 0, nullptr, 1, &acq);
                needsAcq = false;
            }
        }
        const int32_t upscaleMode = g_upscaleMode.load(std::memory_order_acquire);
        const bool srcSmallerThanSwapchain = (srcW < dstW || srcH < dstH);
        const bool useSpatialUpscale =
            srcSmallerThanSwapchain &&
            (upscaleMode == kUpscaleModeSgsr1 || upscaleMode == kUpscaleModeFsr1);
        const bool externalAcquireFromLsfg =
            !needFsr && !g_context->usingZeroFg && !g_context->pureUpscaleOnly;
        if (useSpatialUpscale) {
            effectiveTag = recordSpatialUpscaleToSwapchainLocked(
                cmd, realSrc, srcW, srcH, srcFmt, srcKind,
                imgIdx, dstImage, dstW, dstH, dstFmt, upscaleMode,
                externalAcquireFromLsfg);
        } else {
            recordCopyOrBlitToSwapchain(
                cmd, realSrc, VK_IMAGE_LAYOUT_GENERAL, srcW, srcH, srcFmt,
                externalAcquireFromLsfg, g_vk->queueFamilyIndex, dstImage, dstW, dstH, dstFmt);
        }
    } else if (kind == SwapchainFrameKind::kZeroFgInterp) {
        const VkImageUsageFlags inputUsage =
            VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        const VkImageUsageFlags outputUsage = inputUsage | VK_IMAGE_USAGE_TRANSFER_DST_BIT;

        zerofg::Image prevImg{};
        prevImg.image = (prevSlot == 0) ? g_context->input0Image : g_context->input1Image;
        prevImg.view = (prevSlot == 0) ? g_context->input0View : g_context->input1View;
        prevImg.layout = VK_IMAGE_LAYOUT_GENERAL;
        prevImg.format = g_context->vkFormat;
        prevImg.width = g_context->width;
        prevImg.height = g_context->height;
        prevImg.usage = inputUsage;
        prevImg.tiling = VK_IMAGE_TILING_OPTIMAL;
        prevImg.creation_facts_known = true;
        prevImg.sequence = g_context->inputSequence[prevSlot];

        zerofg::Image curImg{};
        curImg.image = (curSlot == 0) ? g_context->input0Image : g_context->input1Image;
        curImg.view = (curSlot == 0) ? g_context->input0View : g_context->input1View;
        curImg.layout = VK_IMAGE_LAYOUT_GENERAL;
        curImg.format = g_context->vkFormat;
        curImg.width = g_context->width;
        curImg.height = g_context->height;
        curImg.usage = inputUsage;
        curImg.tiling = VK_IMAGE_TILING_OPTIMAL;
        curImg.creation_facts_known = true;
        curImg.sequence = g_context->inputSequence[curSlot];

        // GPU-only visibility barrier from preceding yuv_to_rgba dispatch on the same queue,
        // or single-shot FOREIGN_EXT acquire when freshly written by the System Vulkan 1.1 Producer.
        if (g_context->usingDualDriverBridge) {
            const uint32_t slots[2]{ prevSlot, curSlot };
            const VkImage imgs[2]{ prevImg.image, curImg.image };
            for (int i = 0; i < 2; ++i) {
                const uint32_t s = slots[i];
                if (g_context->inputNeedsForeignAcquire[s]) {
                    VkImageMemoryBarrier acq{
                        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                        .pNext = nullptr,
                        .srcAccessMask = 0,
                        .dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT,
                        .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                        .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT,
                        .dstQueueFamilyIndex = g_vk->queueFamilyIndex,
                        .image = imgs[i],
                        .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
                    };
                    vkCmdPipelineBarrier(
                        cmd,
                        VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                        0, 0, nullptr, 0, nullptr, 1, &acq);
                    g_context->inputNeedsForeignAcquire[s] = false;
                }
            }
        } else {
            VkImageMemoryBarrier inBarriers[2]{};
            inBarriers[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
            inBarriers[0].srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
            inBarriers[0].dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT;
            inBarriers[0].oldLayout = VK_IMAGE_LAYOUT_GENERAL;
            inBarriers[0].newLayout = VK_IMAGE_LAYOUT_GENERAL;
            inBarriers[0].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            inBarriers[0].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
            inBarriers[0].image = prevImg.image;
            inBarriers[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
            inBarriers[1] = inBarriers[0];
            inBarriers[1].image = curImg.image;
            vkCmdPipelineBarrier(
                cmd,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                0, 0, nullptr, 0, nullptr, 2, inBarriers);
        }

        const bool directZeroFgToSwapchain =
            !needFsr &&
            g_swapchain.supportsStorage &&
            dstFmt == g_context->vkFormat &&
            dstW == g_context->width &&
            dstH == g_context->height;

        if (directZeroFgToSwapchain) {
            VkImageMemoryBarrier dstPre{
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .pNext = nullptr,
                .srcAccessMask = 0,
                .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = dstImage,
                .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
            };
            vkCmdPipelineBarrier(
                cmd,
                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                0, 0, nullptr, 0, nullptr, 1, &dstPre);

            zerofg::Image swImg{};
            swImg.image = dstImage;
            swImg.view = g_swapchain.views[imgIdx];
            swImg.layout = VK_IMAGE_LAYOUT_GENERAL;
            swImg.format = dstFmt;
            swImg.width = dstW;
            swImg.height = dstH;
            swImg.usage = (g_swapchain.supportsStorage ? VK_IMAGE_USAGE_STORAGE_BIT : 0U) |
                          (g_swapchain.supportsTransferDst ? VK_IMAGE_USAGE_TRANSFER_DST_BIT : 0U);
            swImg.tiling = VK_IMAGE_TILING_OPTIMAL;
            swImg.creation_facts_known = true;

            const zerofg::Status zStatus = g_context->zerofgInterpolator->Interpolate(
                cmd, slotIdx, prevImg, curImg, phase, swImg);
            if (zStatus != zerofg::Status::kSuccess) {
                LOGW("zerofg: direct Interpolate failed phase=%.2f status=%s; scheduling swapchain recreate",
                     phase, zeroFgStatusName(zStatus));
                vkEndCommandBuffer(cmd);
                abortAcquiredImage();
                return false;
            }
            VkImageMemoryBarrier dstPost{
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .pNext = nullptr,
                .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                .dstAccessMask = 0,
                .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = dstImage,
                .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
            };
            vkCmdPipelineBarrier(
                cmd,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                0, 0, nullptr, 0, nullptr, 1, &dstPost);
            effectiveTag = "interp";
        } else {
            const VkAccessFlags prevSharedAccess =
                VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT |
                VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
            VkImageMemoryBarrier outPre{
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .pNext = nullptr,
                .srcAccessMask = g_context->zerofgOutputInitialized ? prevSharedAccess : 0U,
                .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                .oldLayout = g_context->zerofgOutputInitialized
                    ? VK_IMAGE_LAYOUT_GENERAL
                    : VK_IMAGE_LAYOUT_UNDEFINED,
                .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = g_context->lsfgOutputImage,
                .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
            };
            vkCmdPipelineBarrier(
                cmd,
                g_context->zerofgOutputInitialized
                    ? (VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT)
                    : VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                0, 0, nullptr, 0, nullptr, 1, &outPre);

            zerofg::Image outImg{};
            outImg.image = g_context->lsfgOutputImage;
            outImg.view = g_context->lsfgOutputView;
            outImg.layout = VK_IMAGE_LAYOUT_GENERAL;
            outImg.format = g_context->vkFormat;
            outImg.width = g_context->width;
            outImg.height = g_context->height;
            outImg.usage = outputUsage;
            outImg.tiling = VK_IMAGE_TILING_OPTIMAL;
            outImg.creation_facts_known = true;

            const zerofg::Status zStatus = g_context->zerofgInterpolator->Interpolate(
                cmd, slotIdx, prevImg, curImg, phase, outImg);
            if (zStatus != zerofg::Status::kSuccess) {
                LOGW("zerofg: Interpolate failed phase=%.2f status=%s; scheduling swapchain recreate",
                     phase, zeroFgStatusName(zStatus));
                vkEndCommandBuffer(cmd);
                abortAcquiredImage();
                return false;
            }
            g_context->zerofgOutputInitialized = true;

            const int32_t upscaleMode = g_upscaleMode.load(std::memory_order_acquire);
            const bool needSwapchainUpscale =
                needFsr || (g_context->width < dstW || g_context->height < dstH);
            const bool wantBilinear = (upscaleMode == kUpscaleModeBilinear);
            const bool useBilinear =
                needSwapchainUpscale && wantBilinear &&
                canBlitLinear(g_vk->physicalDevice, g_context->vkFormat, dstFmt);
            if (!needSwapchainUpscale || useBilinear) {
                recordCopyOrBlitToSwapchain(
                    cmd, g_context->lsfgOutputImage, VK_IMAGE_LAYOUT_GENERAL,
                    g_context->width, g_context->height, g_context->vkFormat,
                    false, g_vk->queueFamilyIndex, dstImage, dstW, dstH, dstFmt);
                effectiveTag = useBilinear ? "interp-lin" : "interp";
            } else {
                const char* usedScaler = recordSpatialUpscaleToSwapchainLocked(
                    cmd,
                    g_context->lsfgOutputImage,
                    g_context->width,
                    g_context->height,
                    g_context->vkFormat,
                    UpscaleSrcKind::kInterp,
                    imgIdx,
                    dstImage,
                    dstW,
                    dstH,
                    dstFmt,
                    upscaleMode,
                    false);
                effectiveTag = (std::strcmp(usedScaler, "sgsr1") == 0)
                    ? "interp-sgsr1"
                    : (std::strcmp(usedScaler, "fsr1") == 0 ? "interp-fsr1" : "interp-lin");
            }
        }
    } else {
        // LSFG path: lsfgOutputImage already completed via LSFG_3_1::waitIdle().
        if (needFsr && g_context->interpOutputImage != VK_NULL_HANDLE) {
            recordCopyOrBlitToSwapchain(
                cmd, g_context->interpOutputImage, VK_IMAGE_LAYOUT_GENERAL,
                g_context->presentWidth, g_context->presentHeight, g_context->presentVkFormat,
                false, g_vk->queueFamilyIndex, dstImage, dstW, dstH, dstFmt);
            effectiveTag = "interp-up";
        } else {
            recordCopyOrBlitToSwapchain(
                cmd, g_context->lsfgOutputImage, VK_IMAGE_LAYOUT_GENERAL,
                g_context->width, g_context->height, g_context->vkFormat,
                true, g_vk->queueFamilyIndex, dstImage, dstW, dstH, dstFmt);
            effectiveTag = "interp";
        }
    }

    if (useQuery) {
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                            g_context->gpuQueryPool, queryBase + 1U);
    }

    if (vkEndCommandBuffer(cmd) != VK_SUCCESS) {
        abortAcquiredImage();
        return false;
    }

    const VkPipelineStageFlags waitStage =
        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT;
    VkSemaphore renderDoneSem = g_swapchain.renderDoneSems[imgIdx];
    VkSubmitInfo submitInfo{
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
        .pNext = nullptr,
        .waitSemaphoreCount = 1,
        .pWaitSemaphores = &slot.acquireSem,
        .pWaitDstStageMask = &waitStage,
        .commandBufferCount = 1,
        .pCommandBuffers = &cmd,
        .signalSemaphoreCount = 1,
        .pSignalSemaphores = &renderDoneSem,
    };

    const auto subStart = std::chrono::steady_clock::now();
    VkResult subRes = VK_SUCCESS;
    {
        std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
        subRes = vkQueueSubmit(g_vk->queue, 1, &submitInfo, fence);
    }
    const int64_t submitUs = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now() - subStart).count();
    if (outSubmitUs != nullptr) {
        *outSubmitUs = submitUs;
    }
    g_lastSubmitUs.store(submitUs, std::memory_order_release);
    if (subRes != VK_SUCCESS) {
        LOGE("stage3.3c: submitGpuFrameToSwapchain vkQueueSubmit failed res=%d", static_cast<int>(subRes));
        abortAcquiredImage();
        return false;
    }

    slot.submitted = true;
    slot.queryPending = useQuery;
    slot.isInterp = (kind != SwapchainFrameKind::kReal);
    if (kind == SwapchainFrameKind::kReal) {
        slot.readInputMask = !needFsr ? static_cast<uint8_t>(1U << curSlot) : 0U;
        slot.readRealOutput = needFsr;
    } else if (kind == SwapchainFrameKind::kZeroFgInterp) {
        slot.readInputMask = static_cast<uint8_t>((1U << prevSlot) | (1U << curSlot));
        slot.readRealOutput = false;
    } else {
        slot.readInputMask = 0U;
        slot.readRealOutput = false;
    }
    g_context->submitSlotIndex = (slotIdx + 1U) % ContextResources::kZeroFgFrameContextCount;

    VkPresentToken token{};
    token.queue = g_vk->queue;
    token.swapchain = g_swapchain.swapchain;
    token.epoch = g_swapchain.epoch;
    token.imageIndex = imgIdx;
    token.waitSem = renderDoneSem;
    token.presentMode = g_swapchain.presentMode;
    token.sourceFrame = sourceFrame;
    token.sourceOrder = sourceOrder;
    token.pacedInterval = pacedInterval;
    token.tag = effectiveTag;
    token.enqueuedAt = std::chrono::steady_clock::now();

    size_t qDepth = 0;
    if (outDeferredTokens != nullptr) {
        outDeferredTokens->emplace_back(std::move(token));
        qDepth = outDeferredTokens->size();
    } else {
        ensurePresenterThreadLocked();
        {
            std::lock_guard<std::mutex> lock(g_presentMutex);
            g_vkPresentQueue.emplace_back(std::move(token));
            qDepth = g_vkPresentQueue.size() + g_presentQueue.size();
            g_statsQueueDepth.store(static_cast<int32_t>(qDepth), std::memory_order_release);
        }
        g_presentCv.notify_one();
    }

    if (logThisFrame) {
        LOGI("stage3.3c: vk-submit tag=%s slot=%u img=%u mode=%s acq=%lldus sub=%lldus gpuMs=%.2f q=%zu",
             effectiveTag, slotIdx, imgIdx, presentModeName(g_swapchain.presentMode),
             static_cast<long long>(acquireUs),
             static_cast<long long>(submitUs),
             g_context->lastGpuInterpMs,
             qDepth);
    }
    return true;
}

// Dual-driver bridge safety: wait for every still-in-flight Turnip submit slot that
// reads input{targetSlot} (or realOutput when the Producer will overwrite it).
void waitSubmitSlotsReadingBuffersLocked(uint32_t targetSlot, bool waitRealOutput) {
    if (g_context == nullptr || g_vk == nullptr || g_vk->device == VK_NULL_HANDLE) {
        return;
    }
    const uint8_t targetBit = static_cast<uint8_t>(1U << (targetSlot & 1U));
    for (auto& s : g_context->submitSlots) {
        if (!s.submitted || s.inFlightFence == VK_NULL_HANDLE) {
            continue;
        }
        const bool readsTarget = (s.readInputMask & targetBit) != 0U;
        const bool readsReal = waitRealOutput && s.readRealOutput;
        if (!readsTarget && !readsReal) {
            continue;
        }
        const VkResult wres = vkWaitForFences(
            g_vk->device, 1, &s.inFlightFence, VK_TRUE, 1'000'000'000ULL);
        if (wres != VK_SUCCESS) {
            LOGW("stage3.3a-bridge: waitSubmitSlotsReadingBuffers fence res=%d (slot=%u real=%d)",
                 static_cast<int>(wres), targetSlot, static_cast<int>(waitRealOutput));
            std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
            vkQueueWaitIdle(g_vk->queue);
        }
        s.submitted = false;
        s.queryPending = false;
        s.readInputMask = 0U;
        s.readRealOutput = false;
    }
}

// Per-frame decoder AHB import target: convert YUV to the LSFG shared RGBA input,
// then either bypass to the real frame or invoke LSFG for one interpolated output.
bool dispatchYuvToRgbaLocked(DecoderAhbImport& decoderImport,
                             int64_t timestampNs,
                             float observedInputFps,
                             int64_t sourceIntervalNs) {
    if (g_context == nullptr || g_vk == nullptr) {
        return false;
    }
    const bool bridgeMode = g_context->usingDualDriverBridge;
    if (!bridgeMode &&
        (g_context->pipeline == VK_NULL_HANDLE ||
         g_context->dsSets[0] == VK_NULL_HANDLE ||
         g_context->dsSets[2] == VK_NULL_HANDLE)) {
        return false;
    }
    VkDevice device = g_vk->device;
    const auto frameStart = std::chrono::steady_clock::now();
    int64_t waitFenceMs = 0;
    int64_t lsfgPresentMs = 0;
    int64_t lsfgWaitIdleMs = -1;

    const uint64_t nextDispatchCount = g_context->dispatchCount + 1;
    const bool logThisFrame = (nextDispatchCount == 1 || (nextDispatchCount % 60) == 0);
    const int64_t prevTimestampNs = g_adaptive.lastTimestampNs;
    // Use the non-blocking callback-thread arrival EMA instead of worker-thread
    // wall-clock deltas, breaking the acqWait -> slower dtReal -> deeper acqWait
    // positive-feedback self-lock.
    if (sourceIntervalNs >= 4'000'000LL && sourceIntervalNs <= 150'000'000LL) {
        g_adaptive.realIntervalEmaNs = static_cast<double>(sourceIntervalNs);
    }
    const bool bypassFramegen = shouldBypassFramegenLocked(timestampNs, observedInputFps, logThisFrame);
    double inputGapMs = 0.0;
    bool cadenceBreak = false;
    if (timestampNs > 0 && prevTimestampNs > 0 && timestampNs > prevTimestampNs) {
        inputGapMs = static_cast<double>(timestampNs - prevTimestampNs) / 1'000'000.0;
        const int32_t targetFps = g_outputFrameRate.load(std::memory_order_acquire);
        if (targetFps >= 100) {
            const bool allowHighInputBypass = g_allowHighInputBypass.load(std::memory_order_acquire);
            const int32_t activeMult = std::max(1, g_activeMultiplier.load(std::memory_order_acquire));
            const double expectedSourceFps = allowHighInputBypass
                ? static_cast<double>(targetFps)
                : std::max(24.0, static_cast<double>(targetFps) / static_cast<double>(activeMult));
            const double expectedGapMs = 1000.0 / expectedSourceFps;
            const double breakGapMs = allowHighInputBypass
                ? std::max(90.0, expectedGapMs * 10.0)
                : (activeMult >= 3
                    ? std::max(60.0, expectedGapMs * 2.6)
                    : std::max(60.0, expectedGapMs * 3.5));
            cadenceBreak = inputGapMs > breakGapMs;
        }
    }
    if (cadenceBreak) {
        if (g_allowHighInputBypass.load(std::memory_order_acquire) &&
            g_adaptive.highInputBypass) {
            g_adaptive.highInputBypass = false;
            g_adaptive.highInputFrames = 0;
            g_adaptive.lowInputFrames = 0;
            LOGI("stage3.3d: adaptive exit high-input bypass on cadence gap=%.2fms inputEma=%.1f",
                 inputGapMs,
                 g_adaptive.inputFpsEma);
        }
        g_adaptive.cadenceBreakFrames += 1;
        const bool allowHighInputBypass = g_allowHighInputBypass.load(std::memory_order_acquire);
        g_adaptive.interpSuppressFrames = std::max(
            g_adaptive.interpSuppressFrames,
            allowHighInputBypass ? 1U : kCadenceRecoverySuppressFrames);
        g_statsMode.store(kModeCadenceRecover, std::memory_order_release);
        if (!allowHighInputBypass || inputGapMs >= 140.0) {
            clearPresenterQueue("cadence");
        }
        if (g_adaptive.cadenceBreakFrames == 1 ||
            (g_adaptive.cadenceBreakFrames % 60) == 0 ||
            logThisFrame) {
            LOGW("stage3.3d: cadence break suppress interp gap=%.2fms count=%u recover=%u inputEma=%.1f",
                 inputGapMs,
                 g_adaptive.cadenceBreakFrames,
                 g_adaptive.interpSuppressFrames,
                 g_adaptive.inputFpsEma);
        }
    } else {
        g_adaptive.cadenceBreakFrames = 0;
    }
    const bool suppressInterp = g_adaptive.interpSuppressFrames > 0;
    const uint32_t slot = g_context->pingPongIndex & 1U;
    const VkImage decoderImage = decoderImport.image;
    const VkImageView decoderView = decoderImport.view;
    const VkImage inputImage = (slot == 0) ? g_context->input0Image : g_context->input1Image;
    const VkImage realOutputImage = g_context->realOutputImage;
    const bool pureUpscale = g_context->pureUpscaleOnly;
    const bool swapchainActive = ensureSwapchainLocked();
    const bool needFsr = !pureUpscale &&
        (g_context->width != g_context->presentWidth ||
         g_context->height != g_context->presentHeight);
    const bool skipRealOutputPass = pureUpscale || (swapchainActive && !needFsr);

    if (bridgeMode) {
        // Producer already converted decoderAhb into input{slot} (and realOutput if !skipRealOutputPass)
        // and released them to VK_QUEUE_FAMILY_FOREIGN_EXT.
        waitFenceMs = std::max<int64_t>(0, g_context->lastBridgeMs);
        g_context->dispatchCount += 1;
        g_context->inputInitialized[slot] = true;
        g_context->inputSequence[slot] = g_context->dispatchCount;
    } else {
    // 1. 用本帧 decoder view 覆写 binding 0（immutable sampler 由 layout 提供，sampler 字段忽略）。
    VkDescriptorImageInfo srcInfo{
        .sampler = VK_NULL_HANDLE,
        .imageView = decoderView,
        .imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
    };
    VkWriteDescriptorSet writeSrc[2]{};
    writeSrc[0] = {
        .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,
        .pNext = nullptr,
        .dstSet = g_context->dsSets[slot],
        .dstBinding = 0,
        .dstArrayElement = 0,
        .descriptorCount = 1,
        .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
        .pImageInfo = &srcInfo,
        .pBufferInfo = nullptr,
        .pTexelBufferView = nullptr,
    };
    writeSrc[1] = writeSrc[0];
    writeSrc[1].dstSet = g_context->dsSets[2];
    vkUpdateDescriptorSets(device, skipRealOutputPass ? 1U : 2U, writeSrc, 0, nullptr);

    if (!ensureDispatchObjectsLocked()) {
        return false;
    }
    VkCommandBuffer cmd = g_context->dispatchCmd;
    VkFence fence = g_context->dispatchFence;
    vkResetCommandBuffer(cmd, 0);
    vkResetFences(device, 1, &fence);

    VkCommandBufferBeginInfo cmdBi{
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
        .pNext = nullptr,
        .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
        .pInheritanceInfo = nullptr,
    };
    vkBeginCommandBuffer(cmd, &cmdBi);

    // 3. acquire + WAR/WAW barriers:
    //  - decoder image: MediaCodec/ImageReader 外部队列 → 我方 queue family；
    //  - ZeroFG 路径：等待同队列在途 compute/transfer 读取完成后再覆写 inputImage / realOutputImage；
    //  - LSFG 路径：保留外部队列 acquire 语义。
    if (g_context->usingZeroFg) {
        VkImageMemoryBarrier decoderBarrier{};
        decoderBarrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        decoderBarrier.srcAccessMask = 0;
        decoderBarrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        decoderBarrier.oldLayout = decoderImport.layoutInitialized
            ? VK_IMAGE_LAYOUT_GENERAL
            : VK_IMAGE_LAYOUT_UNDEFINED;
        decoderBarrier.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        decoderBarrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT;
        decoderBarrier.dstQueueFamilyIndex = g_vk->queueFamilyIndex;
        decoderBarrier.image = decoderImage;
        decoderBarrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        vkCmdPipelineBarrier(cmd,
                             VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                             0,
                             0, nullptr,
                             0, nullptr,
                             1U, &decoderBarrier);

        VkImageMemoryBarrier dstBarriers[2]{};
        dstBarriers[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        dstBarriers[0].srcAccessMask = g_context->inputInitialized[slot]
            ? (VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT)
            : 0U;
        dstBarriers[0].dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        dstBarriers[0].oldLayout = g_context->inputInitialized[slot]
            ? VK_IMAGE_LAYOUT_GENERAL
            : VK_IMAGE_LAYOUT_UNDEFINED;
        dstBarriers[0].newLayout = VK_IMAGE_LAYOUT_GENERAL;
        dstBarriers[0].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        dstBarriers[0].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        dstBarriers[0].image = inputImage;
        dstBarriers[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        dstBarriers[1].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        dstBarriers[1].srcAccessMask = 0;
        dstBarriers[1].dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        dstBarriers[1].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        dstBarriers[1].newLayout = VK_IMAGE_LAYOUT_GENERAL;
        dstBarriers[1].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        dstBarriers[1].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        dstBarriers[1].image = realOutputImage;
        dstBarriers[1].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        vkCmdPipelineBarrier(cmd,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                             0,
                             0, nullptr,
                             0, nullptr,
                             skipRealOutputPass ? 1U : 2U, dstBarriers);
    } else {
        VkImageMemoryBarrier barriers[3]{};
        barriers[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barriers[0].srcAccessMask = 0;
        barriers[0].dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        barriers[0].oldLayout = decoderImport.layoutInitialized
            ? VK_IMAGE_LAYOUT_GENERAL
            : VK_IMAGE_LAYOUT_UNDEFINED;
        barriers[0].newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        barriers[0].srcQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT;
        barriers[0].dstQueueFamilyIndex = g_vk->queueFamilyIndex;
        barriers[0].image = decoderImage;
        barriers[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        barriers[1].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barriers[1].srcAccessMask = 0;
        barriers[1].dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        barriers[1].oldLayout = g_context->inputInitialized[slot]
            ? VK_IMAGE_LAYOUT_GENERAL
            : VK_IMAGE_LAYOUT_UNDEFINED;
        barriers[1].newLayout = VK_IMAGE_LAYOUT_GENERAL;
        barriers[1].srcQueueFamilyIndex = VK_QUEUE_FAMILY_EXTERNAL;
        barriers[1].dstQueueFamilyIndex = g_vk->queueFamilyIndex;
        barriers[1].image = inputImage;
        barriers[1].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        barriers[2].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
        barriers[2].srcAccessMask = 0;
        barriers[2].dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        barriers[2].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        barriers[2].newLayout = VK_IMAGE_LAYOUT_GENERAL;
        barriers[2].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barriers[2].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barriers[2].image = realOutputImage;
        barriers[2].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

        vkCmdPipelineBarrier(cmd,
                             VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                             0,
                             0, nullptr,
                             0, nullptr,
                             skipRealOutputPass ? 2U : 3U, barriers);
    }

    // 4. dispatch。
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, g_context->pipeline);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                            g_context->pipelineLayout, 0, 1, &g_context->dsSets[slot],
                            0, nullptr);
    const YuvToRgbaPushConstants pc{
        .srcUvScaleX = g_context->srcUvScaleX,
        .srcUvScaleY = g_context->srcUvScaleY,
    };
    vkCmdPushConstants(cmd,
                       g_context->pipelineLayout,
                       VK_SHADER_STAGE_COMPUTE_BIT,
                       0,
                       sizeof(pc),
                       &pc);
    const uint32_t gx = (g_context->width + 7U) / 8U;
    const uint32_t gy = (g_context->height + 7U) / 8U;
    vkCmdDispatch(cmd, gx, gy, 1);

    const uint32_t presentGx = (g_context->presentWidth + 7U) / 8U;
    const uint32_t presentGy = (g_context->presentHeight + 7U) / 8U;
    if (!skipRealOutputPass) {
        if (g_context->presentPipeline != VK_NULL_HANDLE) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                              g_context->presentPipeline);
        }
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                                g_context->pipelineLayout, 0, 1, &g_context->dsSets[2],
                                0, nullptr);
        vkCmdDispatch(cmd, presentGx, presentGy, 1);
    }

    VkImageMemoryBarrier releaseBarriers[2]{};
    releaseBarriers[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    releaseBarriers[0].srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    releaseBarriers[0].dstAccessMask = 0;
    releaseBarriers[0].oldLayout = VK_IMAGE_LAYOUT_GENERAL;
    releaseBarriers[0].newLayout = VK_IMAGE_LAYOUT_GENERAL;
    if (g_context->usingZeroFg || pureUpscale) {
        releaseBarriers[0].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        releaseBarriers[0].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    } else {
        releaseBarriers[0].srcQueueFamilyIndex = g_vk->queueFamilyIndex;
        releaseBarriers[0].dstQueueFamilyIndex = VK_QUEUE_FAMILY_EXTERNAL;
    }
    releaseBarriers[0].image = inputImage;
    releaseBarriers[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    releaseBarriers[1].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    releaseBarriers[1].srcAccessMask = VK_ACCESS_SHADER_READ_BIT;
    releaseBarriers[1].dstAccessMask = 0;
    releaseBarriers[1].oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    releaseBarriers[1].newLayout = VK_IMAGE_LAYOUT_GENERAL;
    releaseBarriers[1].srcQueueFamilyIndex = g_vk->queueFamilyIndex;
    releaseBarriers[1].dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT;
    releaseBarriers[1].image = decoderImage;
    releaseBarriers[1].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    vkCmdPipelineBarrier(cmd,
                         VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                         VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                         0,
                         0, nullptr,
                         0, nullptr,
                         2, releaseBarriers);

    if (vkEndCommandBuffer(cmd) != VK_SUCCESS) {
        LOGE("stage3.3a-iii.b.2: vkEndCommandBuffer failed");
        return false;
    }

    VkSubmitInfo si{
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
        .pNext = nullptr,
        .waitSemaphoreCount = 0,
        .pWaitSemaphores = nullptr,
        .pWaitDstStageMask = nullptr,
        .commandBufferCount = 1,
        .pCommandBuffers = &cmd,
        .signalSemaphoreCount = 0,
        .pSignalSemaphores = nullptr,
    };
    VkResult sres = VK_SUCCESS;
    {
        std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
        sres = vkQueueSubmit(g_vk->queue, 1, &si, fence);
    }
    if (sres != VK_SUCCESS) {
        LOGE("stage3.3a-iii.b.2: vkQueueSubmit failed res=%d", sres);
        return false;
    }

    // 1s 上限，足够覆盖 4K dispatch；超时算失败。
    // Wait once here to protect MediaCodec's Image.close() from reusing decoderImage mid-read.
    const auto t0 = std::chrono::steady_clock::now();
    VkResult wres = vkWaitForFences(device, 1, &fence, VK_TRUE, 1'000'000'000ULL);
    const auto t1 = std::chrono::steady_clock::now();
    waitFenceMs = elapsedMs(t0, t1);
    if (wres != VK_SUCCESS) {
        LOGE("stage3.3a-iii.b.2: vkWaitForFences res=%d", wres);
        std::lock_guard<std::mutex> qLock(g_vkQueueMutex);
        vkQueueWaitIdle(g_vk->queue);
        return false;
    }

    g_context->dispatchCount += 1;
    g_context->inputInitialized[slot] = true;
    g_context->inputSequence[slot] = g_context->dispatchCount;
    decoderImport.layoutInitialized = true;
    if (logThisFrame) {
        LOGI("stage3.3a-iii.b.2: dispatch ok slot=%u count=%llu fgGroups=%ux%u fg=%ux%u "
             "realGroups=%ux%u present=%ux%u waitFence=%lldms",
             slot,
             static_cast<unsigned long long>(g_context->dispatchCount),
             gx, gy, g_context->width, g_context->height,
             presentGx, presentGy, g_context->presentWidth, g_context->presentHeight,
             static_cast<long long>(waitFenceMs));
    }
    } // end non-bridge Turnip YUV->RGBA compute pass

    // Pure spatial upscale 1x fast path: single-frame YUV->RGB -> SGSR1/FSR1 -> Swapchain,
    // skipping ZeroFG/LSFG, ZeroPacer, and 2-frame buffering for minimal latency.
    if (pureUpscale) {
        g_activeMultiplier.store(1, std::memory_order_release);
        const int32_t upMode = g_upscaleMode.load(std::memory_order_acquire);
        if (swapchainActive && ensureSubmitSlotsLocked()) {
            submitGpuFrameToSwapchainLocked(
                SwapchainFrameKind::kReal, slot, slot, 0.0F, /*needFsr=*/false,
                g_context->dispatchCount, 0, std::chrono::nanoseconds::zero(),
                "upscale-1x", logThisFrame, nullptr, nullptr, nullptr);
            if (logThisFrame) {
                LOGI("upscale1x: pureUpscale=1 upscale=%s src=%ux%u dst=%ux%u path=vk-swapchain(%s) "
                     "fenceMs=%lld gpuMs=%.2f driver=%s",
                     upscaleModeName(upMode),
                     g_context->width, g_context->height,
                     g_swapchain.extent.width, g_swapchain.extent.height,
                     presentModeName(g_swapchain.presentMode),
                     static_cast<long long>(waitFenceMs),
                     g_context->lastGpuInterpMs,
                     vulkanDriverSourceName(g_vk->driverSource));
            }
        } else {
            enqueueAhbToPresenterLocked(
                (slot == 0) ? g_context->input0.get() : g_context->input1.get(),
                "upscale-1x-fallback", g_context->dispatchCount, 0);
        }
        g_context->pingPongIndex ^= 1U;
        return true;
    }

    // 阶段 3.3b：input AHB 内容已就绪，请求 LSFG 用 input0/input1 生成中间帧到 output AHB。
    // LSFG 内部按调用次数 frameIdx % 2 选 input slot，与本侧 pingPongIndex 对齐。
    // 第一次调用时另一 slot 还没有数据，生成结果是 garbage —— output 还没回贴 SurfaceView，
    // 视觉无副作用；只要不报 vulkan error / 不 crash 就算通过。
    AHardwareBuffer* realAhb = g_context->realOutput.get();
    if (bypassFramegen) {
        // LSFG state is not advanced during bypass. Suppress the first generated
        // output after recovery so it can re-prime on consecutive fresh inputs.
        g_adaptive.interpSuppressFrames = std::max(g_adaptive.interpSuppressFrames, 1U);
        const auto b0 = std::chrono::steady_clock::now();
        if (swapchainActive) {
            submitGpuFrameToSwapchainLocked(
                SwapchainFrameKind::kReal, slot, slot ^ 1U, 0.0F, needFsr,
                g_context->dispatchCount, 0, std::chrono::nanoseconds::zero(),
                "real-bypass", logThisFrame, nullptr, nullptr, nullptr);
        } else {
            enqueueAhbToPresenterLocked(realAhb, "real-bypass", g_context->dispatchCount, 0);
        }
        const auto b1 = std::chrono::steady_clock::now();
        const int64_t enqueueMs = elapsedMs(b0, b1);
        const int64_t totalMs = elapsedMs(frameStart, b1);
        if (logThisFrame) {
            LOGI("stage3.3c: enqueue tag=real-bypass path=%s elapsed=%lldms",
                 swapchainActive ? "vk-swapchain" : "ahb-cpu",
                 static_cast<long long>(enqueueMs));
        }
        if (logThisFrame || totalMs >= kSlowFrameMs) {
            LOGI("stage3.3e: dispatch total count=%llu bypass=1 path=%s total=%lldms "
                 "fence=%lldms enqueue=%lldms inputEma=%.1f",
                 static_cast<unsigned long long>(g_context->dispatchCount),
                 swapchainActive ? "vk-swapchain" : "ahb-cpu",
                 static_cast<long long>(totalMs),
                 static_cast<long long>(waitFenceMs),
                 static_cast<long long>(enqueueMs),
                 static_cast<double>(g_adaptive.inputFpsEma));
        }
        return true;
    }

    bool hasValidInterp = false;
    bool zeroFgEnqueuedInline = false;
    int32_t zeroFgGeneratedCount = 0;
    int32_t zeroFgRequestedGen = 0;
    int64_t zeroFgUpscaleTotalMs = -1;
    int64_t dispatchAcqWaitMs = 0;
    std::chrono::nanoseconds batchSlotInterval{0};
    if (g_context->usingZeroFg) {
        const int32_t targetFps = g_outputFrameRate.load(std::memory_order_acquire);
        const int32_t desiredGenCount = resolveZeroFgGenCountLocked(targetFps, g_adaptive.inputFpsEma);
        zeroFgRequestedGen = desiredGenCount;
        g_activeMultiplier.store(desiredGenCount + 1, std::memory_order_release);

        const uint32_t prevSlot = slot ^ 1U;
        const bool canRunZeroFg =
            !suppressInterp &&
            desiredGenCount > 0 &&
            g_context->zerofgInterpolator != nullptr &&
            g_context->inputInitialized[prevSlot] &&
            g_context->inputInitialized[slot] &&
            g_context->inputSequence[prevSlot] > 0 &&
            g_context->inputSequence[slot] > g_context->inputSequence[prevSlot];

        const int32_t presentMode = g_presentMode.load(std::memory_order_acquire);
        batchSlotInterval = computeZeroPacerSlotInterval(
            canRunZeroFg ? (desiredGenCount + 1) : 1,
            targetFps);

        if (swapchainActive && canRunZeroFg && ensureSubmitSlotsLocked()) {
            // Fast fused GPU zero-copy path:
            //   - 0 CPU copies (bypasses AHardwareBuffer_lock + ANativeWindow_lock)
            //   - 0 extra vkWaitForFences between ZeroFG / FSR1 / Present
            //   - Skips FSR1 EASU+RCAS entirely when fgExtent == presentExtent
            //   - Submits the entire batch before pushing tokens to g_vkPresentQueue
            //     so presenterLoop never contends with worker on g_vkQueueMutex mid-batch.
            std::vector<VkPresentToken> batchTokens;
            batchTokens.reserve(static_cast<size_t>(desiredGenCount) + 1U);

            int64_t totalSubmitUs = 0;
            int64_t totalAcquireUs = 0;
            int64_t totalRingWaitMs = 0;
            int64_t totalAcqBackpressureMs = 0;
            if (presentMode == 1) {
                int64_t realBpMs = 0;
                submitGpuFrameToSwapchainLocked(
                    SwapchainFrameKind::kReal, slot, prevSlot, 0.0F, needFsr,
                    g_context->dispatchCount, 0, batchSlotInterval,
                    "real-pair", false, nullptr, nullptr, nullptr, &realBpMs, &batchTokens);
                totalAcqBackpressureMs += realBpMs;
            }

            const auto batchStart = std::chrono::steady_clock::now();
            for (int32_t i = 0; i < desiredGenCount; ++i) {
                const float phase =
                    static_cast<float>(i + 1) / static_cast<float>(desiredGenCount + 1);
                const uint32_t order = static_cast<uint32_t>(presentMode == 1 ? (i + 1) : i);
                int64_t acqUs = 0;
                int64_t subUs = 0;
                int64_t ringWaitMs = 0;
                int64_t acqBpMs = 0;
                const bool ok = submitGpuFrameToSwapchainLocked(
                    SwapchainFrameKind::kZeroFgInterp, slot, prevSlot, phase, needFsr,
                    g_context->dispatchCount, order, batchSlotInterval,
                    needFsr ? "interp-up" : "interp",
                    logThisFrame && i == 0,
                    &acqUs, &subUs, &ringWaitMs, &acqBpMs, &batchTokens);
                totalAcquireUs += acqUs;
                totalSubmitUs += subUs;
                totalRingWaitMs += ringWaitMs;
                totalAcqBackpressureMs += acqBpMs;
                if (!ok) {
                    break;
                }
                g_context->lsfgPresentCount += 1;
                zeroFgGeneratedCount += 1;
            }
            const auto batchEnd = std::chrono::steady_clock::now();

            if (presentMode != 1) {
                int64_t realBpMs = 0;
                submitGpuFrameToSwapchainLocked(
                    SwapchainFrameKind::kReal, slot, prevSlot, 0.0F, needFsr,
                    g_context->dispatchCount, static_cast<uint32_t>(zeroFgGeneratedCount),
                    batchSlotInterval,
                    zeroFgGeneratedCount > 0 ? "real-pair" : "real",
                    false, nullptr, nullptr, nullptr, &realBpMs, &batchTokens);
                totalAcqBackpressureMs += realBpMs;
            }

            if (!batchTokens.empty()) {
                ensurePresenterThreadLocked();
                {
                    std::lock_guard<std::mutex> lock(g_presentMutex);
                    for (auto& tok : batchTokens) {
                        g_vkPresentQueue.emplace_back(std::move(tok));
                    }
                    const size_t qDepth = g_vkPresentQueue.size() + g_presentQueue.size();
                    g_statsQueueDepth.store(static_cast<int32_t>(qDepth), std::memory_order_release);
                }
                g_presentCv.notify_one();
            }

            zeroFgEnqueuedInline = true;
            hasValidInterp = zeroFgGeneratedCount > 0;
            lsfgPresentMs = elapsedMs(batchStart, batchEnd);
            lsfgWaitIdleMs = totalRingWaitMs;
            dispatchAcqWaitMs = totalAcqBackpressureMs;
            if (logThisFrame) {
                const bool anyUpscale = needFsr ||
                    g_context->width < g_swapchain.extent.width ||
                    g_context->height < g_swapchain.extent.height;
                const char* scalerName = !anyUpscale
                    ? "native"
                    : upscaleModeName(g_upscaleMode.load(std::memory_order_acquire));
                LOGI("zerofg: batch mult=%dx gen=%d/%d zeropacer=%d path=vk-swapchain(%s) fg=%ux%u scaler=%s "
                     "dtRealMs=%.2f slotMs=%.2f record=%lldms ringWait=%lldms acqWait=%lldms gpuMs=%.2f "
                     "acq=%lldus sub=%lldus q=%d drop=%llu timeout=%llu bridgeMs=%lld",
                     desiredGenCount + 1,
                     zeroFgGeneratedCount,
                     desiredGenCount,
                     static_cast<int>(g_zeroPacerEnabled.load(std::memory_order_acquire)),
                     presentModeName(g_swapchain.presentMode),
                     g_context->width,
                     g_context->height,
                     scalerName,
                     g_adaptive.realIntervalEmaNs / 1'000'000.0,
                     static_cast<double>(batchSlotInterval.count()) / 1'000'000.0,
                     static_cast<long long>(lsfgPresentMs),
                     static_cast<long long>(totalRingWaitMs),
                     static_cast<long long>(totalAcqBackpressureMs),
                     g_context->lastGpuInterpMs,
                     static_cast<long long>(totalAcquireUs),
                     static_cast<long long>(totalSubmitUs),
                     g_statsQueueDepth.load(std::memory_order_acquire),
                     static_cast<unsigned long long>(g_statsPresenterDrops.load(std::memory_order_acquire)),
                     static_cast<unsigned long long>(g_swapchainAcquireTimeouts.load(std::memory_order_relaxed)),
                     static_cast<long long>(g_context->lastBridgeMs));
            }
        } else if (swapchainActive && !canRunZeroFg && ensureSubmitSlotsLocked()) {
            submitGpuFrameToSwapchainLocked(
                SwapchainFrameKind::kReal, slot, prevSlot, 0.0F, needFsr,
                g_context->dispatchCount, 0, batchSlotInterval,
                "real", logThisFrame, nullptr, nullptr, nullptr);
            zeroFgEnqueuedInline = true;
        } else if (canRunZeroFg && ensureZeroFgObjectsLocked()) {
            const uint32_t baseCtxIdx = g_context->zerofgFrameContextIndex;
            const VkImageUsageFlags inputUsage =
                VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
            const VkImageUsageFlags outputUsage = inputUsage | VK_IMAGE_USAGE_TRANSFER_DST_BIT;

            zerofg::Image prevImg{};
            prevImg.image = (prevSlot == 0) ? g_context->input0Image : g_context->input1Image;
            prevImg.view = (prevSlot == 0) ? g_context->input0View : g_context->input1View;
            prevImg.layout = VK_IMAGE_LAYOUT_GENERAL;
            prevImg.format = g_context->vkFormat;
            prevImg.width = g_context->width;
            prevImg.height = g_context->height;
            prevImg.usage = inputUsage;
            prevImg.tiling = VK_IMAGE_TILING_OPTIMAL;
            prevImg.creation_facts_known = true;
            prevImg.sequence = g_context->inputSequence[prevSlot];

            zerofg::Image curImg{};
            curImg.image = (slot == 0) ? g_context->input0Image : g_context->input1Image;
            curImg.view = (slot == 0) ? g_context->input0View : g_context->input1View;
            curImg.layout = VK_IMAGE_LAYOUT_GENERAL;
            curImg.format = g_context->vkFormat;
            curImg.width = g_context->width;
            curImg.height = g_context->height;
            curImg.usage = inputUsage;
            curImg.tiling = VK_IMAGE_TILING_OPTIMAL;
            curImg.creation_facts_known = true;
            curImg.sequence = g_context->inputSequence[slot];

            zerofg::Image outImg{};
            outImg.image = g_context->lsfgOutputImage;
            outImg.view = g_context->lsfgOutputView;
            outImg.layout = VK_IMAGE_LAYOUT_GENERAL;
            outImg.format = g_context->vkFormat;
            outImg.width = g_context->width;
            outImg.height = g_context->height;
            outImg.usage = outputUsage;
            outImg.tiling = VK_IMAGE_TILING_OPTIMAL;
            outImg.creation_facts_known = true;

            if (presentMode == 1) {
                enqueueAhbToPresenterLocked(
                    realAhb, "real-pair", g_context->dispatchCount, 0, batchSlotInterval);
            }

            int64_t totalRecordMs = 0;
            int64_t totalWaitMs = 0;
            for (int32_t i = 0; i < desiredGenCount; ++i) {
                const float phase =
                    static_cast<float>(i + 1) / static_cast<float>(desiredGenCount + 1);
                const uint32_t frameCtxIdx =
                    (baseCtxIdx + static_cast<uint32_t>(i)) % ContextResources::kZeroFgFrameContextCount;

                const auto p0 = std::chrono::steady_clock::now();
                VkCommandBuffer zCmd = g_context->zerofgCmd;
                VkFence zFence = g_context->zerofgFence;
                vkResetCommandBuffer(zCmd, 0);
                vkResetFences(device, 1, &zFence);

                VkCommandBufferBeginInfo zBegin{
                    .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
                    .pNext = nullptr,
                    .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
                    .pInheritanceInfo = nullptr,
                };
                if (vkBeginCommandBuffer(zCmd, &zBegin) != VK_SUCCESS) {
                    LOGW("zerofg: vkBeginCommandBuffer failed phase=%.2f", phase);
                    break;
                }

                VkImageMemoryBarrier outBarrier{};
                outBarrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
                outBarrier.srcAccessMask = 0;
                outBarrier.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_SHADER_WRITE_BIT;
                outBarrier.oldLayout = g_context->zerofgOutputInitialized
                    ? VK_IMAGE_LAYOUT_GENERAL
                    : VK_IMAGE_LAYOUT_UNDEFINED;
                outBarrier.newLayout = VK_IMAGE_LAYOUT_GENERAL;
                outBarrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                outBarrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
                outBarrier.image = g_context->lsfgOutputImage;
                outBarrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
                vkCmdPipelineBarrier(
                    zCmd,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    0, 0, nullptr, 0, nullptr, 1, &outBarrier);

                // Keep prev/cur sequence identical across all phases of this pair so ZeroFG v1.3.0
                // triggers SetPairRepeat(true) and reuses the pyramid & optical flow on i >= 1.
                const zerofg::Status zStatus = g_context->zerofgInterpolator->Interpolate(
                    zCmd, frameCtxIdx, prevImg, curImg, phase, outImg);
                if (zStatus != zerofg::Status::kSuccess || vkEndCommandBuffer(zCmd) != VK_SUCCESS) {
                    LOGW("zerofg: Interpolate failed phase=%.2f status=%s; stopping batch",
                         phase, zeroFgStatusName(zStatus));
                    break;
                }

                const auto p1 = std::chrono::steady_clock::now();
                VkSubmitInfo zSubmit{
                    .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
                    .pNext = nullptr,
                    .waitSemaphoreCount = 0,
                    .pWaitSemaphores = nullptr,
                    .pWaitDstStageMask = nullptr,
                    .commandBufferCount = 1,
                    .pCommandBuffers = &zCmd,
                    .signalSemaphoreCount = 0,
                    .pSignalSemaphores = nullptr,
                };
                if (vkQueueSubmit(g_vk->queue, 1, &zSubmit, zFence) != VK_SUCCESS ||
                    vkWaitForFences(device, 1, &zFence, VK_TRUE, 1'000'000'000ULL) != VK_SUCCESS) {
                    LOGW("zerofg: queue submit/wait failed phase=%.2f; stopping batch", phase);
                    vkQueueWaitIdle(g_vk->queue);
                    break;
                }
                const auto p2 = std::chrono::steady_clock::now();
                totalRecordMs += elapsedMs(p0, p1);
                totalWaitMs += elapsedMs(p1, p2);
                g_context->zerofgOutputInitialized = true;
                g_context->zerofgFrameContextIndex += 1U;
                g_context->lsfgPresentCount += 1;
                zeroFgGeneratedCount += 1;

                int64_t upMs = -1;
                AHardwareBuffer* interpAhb = !g_context->outputs.empty() ? g_context->outputs[0].get() : nullptr;
                bool interpUpscaled = false;
                if (upscaleInterpLocked(logThisFrame && i == 0, &upMs)) {
                    interpAhb = g_context->interpOutput.get();
                    interpUpscaled = true;
                    zeroFgUpscaleTotalMs = (zeroFgUpscaleTotalMs < 0 ? 0 : zeroFgUpscaleTotalMs) + upMs;
                }
                const uint32_t order = static_cast<uint32_t>(presentMode == 1 ? (i + 1) : i);
                enqueueAhbToPresenterLocked(
                    interpAhb,
                    interpUpscaled ? "interp-up" : "interp",
                    g_context->dispatchCount,
                    order,
                    batchSlotInterval);
            }

            if (presentMode != 1) {
                enqueueAhbToPresenterLocked(
                    realAhb,
                    zeroFgGeneratedCount > 0 ? "real-pair" : "real",
                    g_context->dispatchCount,
                    static_cast<uint32_t>(zeroFgGeneratedCount),
                    batchSlotInterval);
            }

            zeroFgEnqueuedInline = true;
            hasValidInterp = zeroFgGeneratedCount > 0;
            lsfgPresentMs = totalRecordMs;
            lsfgWaitIdleMs = totalWaitMs;
            if (hasValidInterp) {
                recordLsfgCostLocked(lsfgWaitIdleMs, logThisFrame);
            }
            if (logThisFrame) {
                LOGI("zerofg: batch mult=%dx gen=%d/%d zeropacer=%d dtRealMs=%.2f slotMs=%.2f "
                     "record=%lldms waitFence=%lldms upscale=%lldms q=%d drop=%llu",
                     desiredGenCount + 1,
                     zeroFgGeneratedCount,
                     desiredGenCount,
                     static_cast<int>(g_zeroPacerEnabled.load(std::memory_order_acquire)),
                     g_adaptive.realIntervalEmaNs / 1'000'000.0,
                     static_cast<double>(batchSlotInterval.count()) / 1'000'000.0,
                     static_cast<long long>(lsfgPresentMs),
                     static_cast<long long>(lsfgWaitIdleMs),
                     static_cast<long long>(zeroFgUpscaleTotalMs),
                     g_statsQueueDepth.load(std::memory_order_acquire),
                     static_cast<unsigned long long>(g_statsPresenterDrops.load(std::memory_order_acquire)));
            }
        }
        g_context->pingPongIndex = (slot + 1U) & 1U;
    } else {
        try {
            std::vector<int> noOutSems;
            const auto p0 = std::chrono::steady_clock::now();
            LSFG_3_1::presentContext(g_context->contextId, -1, noOutSems);
            const auto p1 = std::chrono::steady_clock::now();
            LSFG_3_1::waitIdle();
            const auto p2 = std::chrono::steady_clock::now();
            lsfgPresentMs = elapsedMs(p0, p1);
            lsfgWaitIdleMs = elapsedMs(p1, p2);
            if (logThisFrame) {
                LOGI("stage3.3b: LSFG present=%lldms waitIdle=%lldms ctx=%d slot=%u",
                     static_cast<long long>(lsfgPresentMs),
                     static_cast<long long>(lsfgWaitIdleMs),
                     g_context->contextId, slot);
            }
            g_context->pingPongIndex = (g_context->pingPongIndex + 1U) & 1U;
            g_context->lsfgPresentCount += 1;
            recordLsfgCostLocked(lsfgWaitIdleMs, logThisFrame);
            hasValidInterp = g_context->lsfgPresentCount > 1 && !g_context->outputs.empty();
        } catch (const std::exception& e) {
            LOGE("stage3.3b: LSFG presentContext threw: %s", e.what());
            return false;
        }
    }

    const bool showInterp = hasValidInterp && !suppressInterp;
    const uint32_t interpSuppressBefore = g_adaptive.interpSuppressFrames;
    if (hasValidInterp && suppressInterp &&
        (cadenceBreak || interpSuppressBefore == 1 || logThisFrame)) {
        LOGI("stage3.3d: interp recovery real-only break=%d suppress=%u",
             static_cast<int>(cadenceBreak),
             interpSuppressBefore);
    }
    if (g_adaptive.interpSuppressFrames > 0) {
        g_adaptive.interpSuppressFrames -= 1;
    }
    int64_t upscaleWaitMs = zeroFgUpscaleTotalMs;
    const auto b0 = std::chrono::steady_clock::now();
    if (!zeroFgEnqueuedInline) {
        AHardwareBuffer* interpAhb = !g_context->outputs.empty() ? g_context->outputs[0].get() : nullptr;
        bool interpUpscaled = false;
        if (showInterp && (!swapchainActive || needFsr) && upscaleInterpLocked(logThisFrame, &upscaleWaitMs)) {
            interpAhb = g_context->interpOutput.get();
            interpUpscaled = true;
        }
        if (swapchainActive) {
            if (showInterp) {
                const int32_t presentMode = g_presentMode.load(std::memory_order_acquire);
                if (presentMode == 1) {
                    submitGpuFrameToSwapchainLocked(
                        SwapchainFrameKind::kReal, slot, slot ^ 1U, 0.0F, needFsr,
                        g_context->dispatchCount, 0, batchSlotInterval,
                        "real-pair", false, nullptr, nullptr, nullptr);
                    submitGpuFrameToSwapchainLocked(
                        SwapchainFrameKind::kLsfgInterp, slot, slot ^ 1U, 0.5F, needFsr && interpUpscaled,
                        g_context->dispatchCount, 1, batchSlotInterval,
                        interpUpscaled ? "interp-up" : "interp", logThisFrame, nullptr, nullptr, nullptr);
                } else {
                    submitGpuFrameToSwapchainLocked(
                        SwapchainFrameKind::kLsfgInterp, slot, slot ^ 1U, 0.5F, needFsr && interpUpscaled,
                        g_context->dispatchCount, 0, batchSlotInterval,
                        interpUpscaled ? "interp-up" : "interp", logThisFrame, nullptr, nullptr, nullptr);
                    submitGpuFrameToSwapchainLocked(
                        SwapchainFrameKind::kReal, slot, slot ^ 1U, 0.0F, needFsr,
                        g_context->dispatchCount, 1, batchSlotInterval,
                        "real-pair", false, nullptr, nullptr, nullptr);
                }
            } else {
                submitGpuFrameToSwapchainLocked(
                    SwapchainFrameKind::kReal, slot, slot ^ 1U, 0.0F, needFsr,
                    g_context->dispatchCount, 0, batchSlotInterval,
                    "real", logThisFrame, nullptr, nullptr, nullptr);
            }
        } else if (showInterp) {
            const int32_t presentMode = g_presentMode.load(std::memory_order_acquire);
            if (presentMode == 1) {
                enqueueAhbToPresenterLocked(realAhb, "real-pair", g_context->dispatchCount, 0, batchSlotInterval);
                enqueueAhbToPresenterLocked(interpAhb, interpUpscaled ? "interp-up" : "interp", g_context->dispatchCount, 1, batchSlotInterval);
            } else {
                enqueueAhbToPresenterLocked(interpAhb, interpUpscaled ? "interp-up" : "interp", g_context->dispatchCount, 0, batchSlotInterval);
                enqueueAhbToPresenterLocked(realAhb, "real-pair", g_context->dispatchCount, 1, batchSlotInterval);
            }
        } else {
            enqueueAhbToPresenterLocked(realAhb, "real", g_context->dispatchCount, 0, batchSlotInterval);
        }
    }
    const auto b1 = std::chrono::steady_clock::now();
    const int64_t enqueueMs = elapsedMs(b0, b1);
    const int64_t totalMs = elapsedMs(frameStart, b1);
    g_lastDispatchAcqWaitMs.store(dispatchAcqWaitMs, std::memory_order_release);
    if (logThisFrame) {
        const char* enqueueTag = "real";
        if (showInterp) {
            const int32_t presentMode = g_presentMode.load(std::memory_order_acquire);
            enqueueTag = presentMode == 1
                ? "real+interp"
                : "interp+real";
        } else if (hasValidInterp && suppressInterp) {
            enqueueTag = cadenceBreak ? "real-cadence" : "real-recover";
        }
        LOGI("stage3.3c: enqueue tag=%s path=%s elapsed=%lldms",
             enqueueTag,
             swapchainActive ? "vk-swapchain" : "ahb-cpu",
             static_cast<long long>(enqueueMs));
    }
    if (logThisFrame || (totalMs - dispatchAcqWaitMs) >= kSlowFrameMs) {
        const char* dispatchScaler = !needFsr
            ? "native"
            : (g_upscaleMode.load(std::memory_order_acquire) == kUpscaleModeBilinear
                ? "bilinear" : "fsr1");
        LOGI("stage3.3e: dispatch total count=%llu bypass=0 validInterp=%d showInterp=%d cadenceBreak=%d "
             "interpSuppress=%u path=%s scaler=%s total=%lldms "
             "fence=%lldms lsfgPresent=%lldms lsfgWaitIdle=%lldms upscale=%lldms enqueue=%lldms inputEma=%.1f",
             static_cast<unsigned long long>(g_context->dispatchCount),
             static_cast<int>(hasValidInterp),
             static_cast<int>(showInterp),
             static_cast<int>(cadenceBreak),
             interpSuppressBefore,
             swapchainActive ? "vk-swapchain" : "ahb-cpu",
             dispatchScaler,
             static_cast<long long>(totalMs),
             static_cast<long long>(waitFenceMs),
             static_cast<long long>(lsfgPresentMs),
             static_cast<long long>(lsfgWaitIdleMs),
             static_cast<long long>(upscaleWaitMs),
             static_cast<long long>(enqueueMs),
             static_cast<double>(g_adaptive.inputFpsEma));
    }
    return true;
}

bool probeImportDecoderAhb(AHardwareBuffer* decoderAhb,
                           int64_t timestampNs,
                           float observedInputFps,
                           int64_t sourceIntervalNs) {
    if (decoderAhb == nullptr) {
        return false;
    }
    if (g_ycbcrImportUnavailable.load(std::memory_order_acquire)) {
        return false;
    }
    if (g_contextBootState.load(std::memory_order_acquire) != ContextBootState::kReady) {
        return false;
    }
    const auto probeStart = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lock(g_contextMutex);
    if (g_vk == nullptr || g_vk->device == VK_NULL_HANDLE) {
        return false;
    }

    static uint64_t s_importCount = 0;
    ++s_importCount;
    const bool logImport = (s_importCount == 1) || (s_importCount % 60 == 0) ||
                           (g_vk->driverSource == VulkanDriverSource::kTurnip && s_importCount <= 3);

    if (g_context != nullptr && g_context->usingDualDriverBridge) {
        if (g_ahbProducer == nullptr || !g_ahbProducer->isInitialized()) {
            LOGE("stage3.3a-bridge: producer missing -> trip fallback-direct");
            g_ycbcrImportUnavailable.store(true, std::memory_order_release);
            return false;
        }
        const uint32_t slot = g_context->pingPongIndex & 1U;
        const bool swapchainActive = ensureSwapchainLocked();
        const bool needFsr = (g_context->width != g_context->presentWidth ||
                              g_context->height != g_context->presentHeight);
        const bool skipRealOutputPass = swapchainActive && !needFsr;

        waitSubmitSlotsReadingBuffersLocked(slot, !skipRealOutputPass);

        int64_t bridgeMs = -1;
        std::string bridgeErr;
        if (!g_ahbProducer->convertFrame(
                decoderAhb, slot, skipRealOutputPass, logImport, &bridgeMs, &bridgeErr)) {
            LOGE("stage3.3a-bridge: convertFrame failed (%s) -> trip fallback-direct",
                 bridgeErr.c_str());
            g_ycbcrImportUnavailable.store(true, std::memory_order_release);
            return false;
        }
        g_context->lastBridgeMs = bridgeMs;
        g_context->inputNeedsForeignAcquire[slot] = true;
        if (!skipRealOutputPass) {
            g_context->realOutputNeedsForeignAcquire = true;
        }

        DecoderAhbImport dummyImport{};
        const bool dispatchOk = dispatchYuvToRgbaLocked(
            dummyImport, timestampNs, observedInputFps, sourceIntervalNs);
        const int64_t totalMs = elapsedMs(probeStart, std::chrono::steady_clock::now());
        if (logImport || totalMs >= kSlowFrameMs) {
            LOGI("stage3.3e: pipeline total source=bridge count=%llu total=%lldms dispatchOk=%d cache=0 bridgeMs=%lld",
                 static_cast<unsigned long long>(s_importCount),
                 static_cast<long long>(totalMs),
                 static_cast<int>(dispatchOk),
                 static_cast<long long>(bridgeMs));
        }
        return dispatchOk;
    }

    DecoderAhbImport* cachedImport = findDecoderImportLocked(decoderAhb, s_importCount);
    if (cachedImport != nullptr && g_context != nullptr && g_context->pipeline != VK_NULL_HANDLE) {
        if (logImport) {
            LOGI("stage3.3a-ii: decoder AHB cache hit key=%p externalFormat=0x%llx cache=%zu",
                 cachedImport->key,
                 static_cast<unsigned long long>(cachedImport->externalFormat),
                 g_context->decoderImports.size());
        }
        const bool dispatchOk = dispatchYuvToRgbaLocked(
            *cachedImport,
            timestampNs,
            observedInputFps,
            sourceIntervalNs);
        const int64_t totalMs = elapsedMs(probeStart, std::chrono::steady_clock::now());
        const int64_t acqWaitMs = g_lastDispatchAcqWaitMs.load(std::memory_order_acquire);
        if (logImport || (totalMs - acqWaitMs) >= kSlowFrameMs) {
            LOGI("stage3.3e: pipeline total source=cache-hit count=%llu total=%lldms dispatchOk=%d cache=%zu",
                 static_cast<unsigned long long>(s_importCount),
                 static_cast<long long>(totalMs),
                 static_cast<int>(dispatchOk),
                 g_context != nullptr ? g_context->decoderImports.size() : 0);
        }
        return dispatchOk;
    }

    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(decoderAhb, &desc);

    VkAndroidHardwareBufferFormatPropertiesANDROID formatProps{
        .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID,
        .pNext = nullptr,
    };
    VkAndroidHardwareBufferPropertiesANDROID ahbProps{
        .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID,
        .pNext = &formatProps,
    };
    VkResult res = vkGetAndroidHardwareBufferPropertiesANDROID(g_vk->device, decoderAhb, &ahbProps);
    if (logImport || res != VK_SUCCESS || formatProps.externalFormat == 0) {
        LOGI("stage3.3a-ii: AHB diag source=%s res=%d desc=%ux%u/layers=%u/fmt=0x%x/usage=0x%llx/stride=%u "
             "ahbAllocSize=%llu memTypeBits=0x%x vkFmt=%d extFmt=0x%llx features=0x%x "
             "sugModel=%u sugRange=%u xOff=%u yOff=%u comp=[%u,%u,%u,%u]",
             vulkanDriverSourceName(g_vk->driverSource),
             res,
             desc.width, desc.height, desc.layers, desc.format,
             static_cast<unsigned long long>(desc.usage),
             desc.stride,
             static_cast<unsigned long long>(ahbProps.allocationSize),
             ahbProps.memoryTypeBits,
             static_cast<int>(formatProps.format),
             static_cast<unsigned long long>(formatProps.externalFormat),
             formatProps.formatFeatures,
             static_cast<unsigned>(formatProps.suggestedYcbcrModel),
             static_cast<unsigned>(formatProps.suggestedYcbcrRange),
             static_cast<unsigned>(formatProps.suggestedXChromaOffset),
             static_cast<unsigned>(formatProps.suggestedYChromaOffset),
             static_cast<unsigned>(formatProps.samplerYcbcrConversionComponents.r),
             static_cast<unsigned>(formatProps.samplerYcbcrConversionComponents.g),
             static_cast<unsigned>(formatProps.samplerYcbcrConversionComponents.b),
             static_cast<unsigned>(formatProps.samplerYcbcrConversionComponents.a));
    }
    if (res != VK_SUCCESS) {
        LOGE("stage3.3a-ii: vkGetAndroidHardwareBufferPropertiesANDROID failed res=%d source=%s -> trip fallback-direct",
             res, vulkanDriverSourceName(g_vk->driverSource));
        g_ycbcrImportUnavailable.store(true, std::memory_order_release);
        return false;
    }

    const bool pipelineReady = ensureYcbcrPipelineLocked(formatProps);
    if (!pipelineReady || g_context == nullptr || g_context->pipeline == VK_NULL_HANDLE) {
        LOGE("stage3.3a-ii: YCbCr pipeline unavailable (source=%s extFmt=0x%llx features=0x%x) -> trip fallback-direct",
             vulkanDriverSourceName(g_vk->driverSource),
             static_cast<unsigned long long>(formatProps.externalFormat),
             formatProps.formatFeatures);
        g_ycbcrImportUnavailable.store(true, std::memory_order_release);
        return false;
    }

    const auto importStart = std::chrono::steady_clock::now();
    cachedImport = createDecoderImportLocked(
        decoderAhb,
        formatProps,
        ahbProps,
        desc,
        s_importCount,
        logImport);
    const auto importEnd = std::chrono::steady_clock::now();
    if (cachedImport == nullptr) {
        LOGE("stage3.3a-ii: createDecoderImportLocked failed (source=%s extFmt=0x%llx) -> trip fallback-direct",
             vulkanDriverSourceName(g_vk->driverSource),
             static_cast<unsigned long long>(formatProps.externalFormat));
        g_ycbcrImportUnavailable.store(true, std::memory_order_release);
        return false;
    }
    if (logImport) {
        LOGI("stage3.3a-ii: decoder AHB cache miss importElapsed=%lldms key=%p",
             static_cast<long long>(
                 std::chrono::duration_cast<std::chrono::milliseconds>(importEnd - importStart).count()),
             cachedImport->key);
    }
    const bool dispatchOk = dispatchYuvToRgbaLocked(
        *cachedImport,
        timestampNs,
        observedInputFps,
        sourceIntervalNs);
    const int64_t totalMs = elapsedMs(probeStart, std::chrono::steady_clock::now());
    if (logImport || totalMs >= kSlowFrameMs) {
        LOGI("stage3.3e: pipeline total source=cache-miss count=%llu total=%lldms import=%lldms dispatchOk=%d cache=%zu",
             static_cast<unsigned long long>(s_importCount),
             static_cast<long long>(totalMs),
             static_cast<long long>(elapsedMs(importStart, importEnd)),
             static_cast<int>(dispatchOk),
             g_context != nullptr ? g_context->decoderImports.size() : 0);
    }
    return dispatchOk;
}

bool probeImportDecoderAhbLegacy(AHardwareBuffer* decoderAhb, int64_t timestampNs, float observedInputFps) {
    if (decoderAhb == nullptr) {
        return false;
    }
    if (g_contextBootState.load(std::memory_order_acquire) != ContextBootState::kReady) {
        return false;
    }
    std::lock_guard<std::mutex> lock(g_contextMutex);
    if (g_vk == nullptr || g_vk->device == VK_NULL_HANDLE) {
        return false;
    }
    // 节流：每帧都进来，但日志只在第 1 次和每 60 次打印一次。
    static uint64_t s_importCount = 0;
    ++s_importCount;
    const bool logImport = (s_importCount == 1) || (s_importCount % 60 == 0);

    VkAndroidHardwareBufferFormatPropertiesANDROID formatProps{
        .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID,
        .pNext = nullptr,
    };
    VkAndroidHardwareBufferPropertiesANDROID ahbProps{
        .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID,
        .pNext = &formatProps,
    };
    VkResult res = vkGetAndroidHardwareBufferPropertiesANDROID(g_vk->device, decoderAhb, &ahbProps);
    if (res != VK_SUCCESS) {
        LOGE("stage3.3a-ii: vkGetAndroidHardwareBufferPropertiesANDROID failed res=%d", res);
        return false;
    }

    // iii.b.1: 首次接收到 decoder AHB 时建立 ycbcr conversion + compute pipeline。
    // 失败不阻断 probe，让 iii.a 的 import-only 路径仍可观察。
    const bool pipelineReady = ensureYcbcrPipelineLocked(formatProps);

    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(decoderAhb, &desc);

    VkExternalFormatANDROID extFmt{
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_ANDROID,
        .pNext = nullptr,
        .externalFormat = formatProps.externalFormat,
    };
    VkExternalMemoryImageCreateInfo extImg{
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,
        .pNext = &extFmt,
        .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID,
    };
    VkImageCreateInfo imgCi{
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .pNext = &extImg,
        .flags = 0,
        .imageType = VK_IMAGE_TYPE_2D,
        .format = VK_FORMAT_UNDEFINED,
        .extent = { desc.width, desc.height, 1 },
        .mipLevels = 1,
        .arrayLayers = desc.layers > 0 ? desc.layers : 1,
        .samples = VK_SAMPLE_COUNT_1_BIT,
        .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_SAMPLED_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
        .queueFamilyIndexCount = 0,
        .pQueueFamilyIndices = nullptr,
        .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
    };

    VkImage image = VK_NULL_HANDLE;
    res = vkCreateImage(g_vk->device, &imgCi, nullptr, &image);
    if (res != VK_SUCCESS) {
        LOGE("stage3.3a-ii: vkCreateImage (external) failed res=%d externalFormat=0x%llx",
             res, static_cast<unsigned long long>(formatProps.externalFormat));
        return false;
    }

    uint32_t typeIndex = UINT32_MAX;
    for (uint32_t i = 0; i < g_vk->memProps.memoryTypeCount; ++i) {
        if (ahbProps.memoryTypeBits & (1u << i)) {
            typeIndex = i;
            break;
        }
    }
    if (typeIndex == UINT32_MAX) {
        LOGE("stage3.3a-ii: no compatible memory type (memBits=0x%x)", ahbProps.memoryTypeBits);
        vkDestroyImage(g_vk->device, image, nullptr);
        return false;
    }

    VkMemoryDedicatedAllocateInfo dedicated{
        .sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO,
        .pNext = nullptr,
        .image = image,
        .buffer = VK_NULL_HANDLE,
    };
    VkImportAndroidHardwareBufferInfoANDROID importInfo{
        .sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID,
        .pNext = &dedicated,
        .buffer = decoderAhb,
    };
    VkMemoryAllocateInfo alloc{
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .pNext = &importInfo,
        .allocationSize = ahbProps.allocationSize,
        .memoryTypeIndex = typeIndex,
    };
    VkDeviceMemory memory = VK_NULL_HANDLE;
    res = vkAllocateMemory(g_vk->device, &alloc, nullptr, &memory);
    if (res != VK_SUCCESS) {
        LOGE("stage3.3a-ii: vkAllocateMemory (AHB import) failed res=%d size=%llu",
             res, static_cast<unsigned long long>(ahbProps.allocationSize));
        vkDestroyImage(g_vk->device, image, nullptr);
        return false;
    }

    res = vkBindImageMemory(g_vk->device, image, memory, 0);
    if (res != VK_SUCCESS) {
        LOGE("stage3.3a-ii: vkBindImageMemory failed res=%d", res);
        vkFreeMemory(g_vk->device, memory, nullptr);
        vkDestroyImage(g_vk->device, image, nullptr);
        return false;
    }

    if (logImport) {
        LOGI("stage3.3a-ii: decoder AHB import ok externalFormat=0x%llx size=%llu memBits=0x%x "
             "samplerYcbcrFeatures=0x%x",
             static_cast<unsigned long long>(formatProps.externalFormat),
             static_cast<unsigned long long>(ahbProps.allocationSize),
             ahbProps.memoryTypeBits,
             formatProps.formatFeatures);
    }

    // 阶段 3.3a-iii.b.2：建立 decoder image view（绑 ycbcr conversion）+ 提交一次 YUV→RGBA dispatch。
    bool dispatchOk = false;
    if (pipelineReady && g_context != nullptr && g_context->pipeline != VK_NULL_HANDLE) {
        VkSamplerYcbcrConversionInfo cvtInfoView{
            .sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO,
            .pNext = nullptr,
            .conversion = g_context->ycbcrConversion,
        };
        VkImageViewCreateInfo viewCi{
            .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
            .pNext = &cvtInfoView,
            .flags = 0,
            .image = image,
            .viewType = VK_IMAGE_VIEW_TYPE_2D,
            .format = VK_FORMAT_UNDEFINED,
            .components = {VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY,
                           VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY},
            .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
        };
        VkImageView decoderView = VK_NULL_HANDLE;
        VkResult vres = vkCreateImageView(g_vk->device, &viewCi, nullptr, &decoderView);
        if (vres != VK_SUCCESS) {
            LOGE("stage3.3a-iii.b.2: vkCreateImageView (decoder ycbcr) failed res=%d", vres);
        } else {
            DecoderAhbImport transientImport{};
            transientImport.image = image;
            transientImport.view = decoderView;
            dispatchOk = dispatchYuvToRgbaLocked(transientImport, timestampNs, observedInputFps, 0);
            vkDestroyImageView(g_vk->device, decoderView, nullptr);
        }
    }

    vkFreeMemory(g_vk->device, memory, nullptr);
    vkDestroyImage(g_vk->device, image, nullptr);
    return dispatchOk || !pipelineReady;
}

} // namespace FramegenPipeline
