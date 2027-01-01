#pragma once

#ifndef VK_NO_PROTOTYPES
#define VK_NO_PROTOTYPES
#endif
#ifndef VK_USE_PLATFORM_ANDROID_KHR
#define VK_USE_PLATFORM_ANDROID_KHR 1
#endif
#include <vulkan/vulkan.h>
#include <android/hardware_buffer.h>

#include <cstdint>
#include <string>

namespace FramegenPipeline {

// Isolated System Vulkan 1.1 Producer for dual-driver zero-copy bridging:
//   MediaCodec decoderAhb (QCOM private YUV) -> System Vulkan 1.1 (YUV->RGBA8/RGB10A2)
//   -> standard owned AHB -> Turnip Vulkan 1.3 Consumer (ZeroFG + FSR1 + Swapchain).
//
// Strictly uses local PFN_vk* tables loaded from system libvulkan.so; NEVER includes volk.h.
class AhbProducer {
public:
    AhbProducer();
    ~AhbProducer();

    AhbProducer(const AhbProducer&) = delete;
    AhbProducer& operator=(const AhbProducer&) = delete;

    // Initializes the long-lived System Vulkan 1.1 instance/device/queue/command pool.
    // Returns true on success; populates outError on failure.
    bool init(std::string* outError = nullptr);
    bool isInitialized() const { return initialized_; }

    // Registers owned RGBA8/RGB10A2 target AHBs to write into via compute storage image.
    // Must call clearTargets() before ContextResources destroys those AHardwareBuffers.
    bool configureTargets(AHardwareBuffer* input0,
                          AHardwareBuffer* input1,
                          AHardwareBuffer* realOutput,
                          uint32_t fgWidth,
                          uint32_t fgHeight,
                          uint32_t presentWidth,
                          uint32_t presentHeight,
                          VkFormat targetFormat,
                          bool hdrPassthrough,
                          bool hdrFullRange,
                          float srcUvScaleX,
                          float srcUvScaleY,
                          std::string* outError = nullptr);

    // Destroys owned target VkImage/VkDeviceMemory/VkImageView and YCbCr pipeline.
    void clearTargets();

    // Destroys cached MediaCodec decoder AHB imports.
    void clearDecoderCache();

    // Full teardown (targets, decoder cache, command pool, device, instance).
    void shutdown();

    // Converts one MediaCodec decoderAhb into input{slot} (and realOutput if !skipRealOutputPass),
    // releases target AHBs to VK_QUEUE_FAMILY_FOREIGN_EXT, submits with 0 wait semaphores,
    // and waits on the producer fence. Returns producer GPU elapsed time via outBridgeMs.
    bool convertFrame(AHardwareBuffer* decoderAhb,
                      uint32_t slot,
                      bool skipRealOutputPass,
                      bool logVerbose,
                      int64_t* outBridgeMs,
                      std::string* outError = nullptr);

    // Lightweight probe for probeZeroFgSelfTest(): imports a standard RGBA8 AHB as STORAGE_BIT
    // on the System Vulkan 1.1 device without touching global volk.
    static bool probeStandardAhbImport(AHardwareBuffer* ahb,
                                       uint32_t width,
                                       uint32_t height,
                                       VkFormat format,
                                       std::string* outDetail);

private:
    struct Impl;
    Impl* impl_{nullptr};
    bool initialized_{false};
};

} // namespace FramegenPipeline
