#include "framegen_ahb_producer.hpp"
#include "framegen_vulkan_loader.hpp"

#include "yuv_to_rgba.comp.spv.h"
#include "yuv_to_rgb10a2.comp.spv.h"

#include <android/log.h>

#include <algorithm>
#include <chrono>
#include <cstring>
#include <string>
#include <vector>

#define LOG_TAG "Framegen"
#define LOGI(...) ((void)__android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__))
#define LOGW(...) ((void)__android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__))
#define LOGE(...) ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))

namespace FramegenPipeline {
namespace {

struct ProducerPushConstants {
    float srcUvScaleX{1.0F};
    float srcUvScaleY{1.0F};
};

int64_t elapsedMs(std::chrono::steady_clock::time_point a,
                  std::chrono::steady_clock::time_point b) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(b - a).count();
}

bool hasExtension(const std::vector<VkExtensionProperties>& exts, const char* name) {
    for (const auto& e : exts) {
        if (std::strcmp(e.extensionName, name) == 0) {
            return true;
        }
    }
    return false;
}

uint32_t findMemoryType(const VkPhysicalDeviceMemoryProperties& memProps, uint32_t typeBits) {
    for (uint32_t i = 0; i < memProps.memoryTypeCount; ++i) {
        if (typeBits & (1u << i)) {
            return i;
        }
    }
    return UINT32_MAX;
}

struct TargetImport {
    AHardwareBuffer* ahb{nullptr};
    VkImage image{VK_NULL_HANDLE};
    VkDeviceMemory memory{VK_NULL_HANDLE};
    VkImageView view{VK_NULL_HANDLE};
    uint32_t width{0};
    uint32_t height{0};
};

struct DecoderImport {
    AHardwareBuffer* key{nullptr};
    VkImage image{VK_NULL_HANDLE};
    VkDeviceMemory memory{VK_NULL_HANDLE};
    VkImageView view{VK_NULL_HANDLE};
    uint64_t externalFormat{0};
    uint64_t lastUse{0};
    bool layoutInitialized{false};
};

struct DeviceDispatch {
    PFN_vkGetDeviceProcAddr getDeviceProcAddr{nullptr};
    PFN_vkDestroyDevice destroyDevice{nullptr};
    PFN_vkGetDeviceQueue getDeviceQueue{nullptr};
    PFN_vkDeviceWaitIdle deviceWaitIdle{nullptr};
    PFN_vkCreateCommandPool createCommandPool{nullptr};
    PFN_vkDestroyCommandPool destroyCommandPool{nullptr};
    PFN_vkAllocateCommandBuffers allocateCommandBuffers{nullptr};
    PFN_vkResetCommandBuffer resetCommandBuffer{nullptr};
    PFN_vkBeginCommandBuffer beginCommandBuffer{nullptr};
    PFN_vkEndCommandBuffer endCommandBuffer{nullptr};
    PFN_vkCreateFence createFence{nullptr};
    PFN_vkDestroyFence destroyFence{nullptr};
    PFN_vkResetFences resetFences{nullptr};
    PFN_vkWaitForFences waitForFences{nullptr};
    PFN_vkQueueSubmit queueSubmit{nullptr};
    PFN_vkCreateImage createImage{nullptr};
    PFN_vkDestroyImage destroyImage{nullptr};
    PFN_vkAllocateMemory allocateMemory{nullptr};
    PFN_vkFreeMemory freeMemory{nullptr};
    PFN_vkBindImageMemory bindImageMemory{nullptr};
    PFN_vkCreateImageView createImageView{nullptr};
    PFN_vkDestroyImageView destroyImageView{nullptr};
    PFN_vkCreateShaderModule createShaderModule{nullptr};
    PFN_vkDestroyShaderModule destroyShaderModule{nullptr};
    PFN_vkCreateSampler createSampler{nullptr};
    PFN_vkDestroySampler destroySampler{nullptr};
    PFN_vkCreateSamplerYcbcrConversion createSamplerYcbcrConversion{nullptr};
    PFN_vkDestroySamplerYcbcrConversion destroySamplerYcbcrConversion{nullptr};
    PFN_vkCreateDescriptorSetLayout createDescriptorSetLayout{nullptr};
    PFN_vkDestroyDescriptorSetLayout destroyDescriptorSetLayout{nullptr};
    PFN_vkCreatePipelineLayout createPipelineLayout{nullptr};
    PFN_vkDestroyPipelineLayout destroyPipelineLayout{nullptr};
    PFN_vkCreateComputePipelines createComputePipelines{nullptr};
    PFN_vkDestroyPipeline destroyPipeline{nullptr};
    PFN_vkCreateDescriptorPool createDescriptorPool{nullptr};
    PFN_vkDestroyDescriptorPool destroyDescriptorPool{nullptr};
    PFN_vkAllocateDescriptorSets allocateDescriptorSets{nullptr};
    PFN_vkUpdateDescriptorSets updateDescriptorSets{nullptr};
    PFN_vkCmdPipelineBarrier cmdPipelineBarrier{nullptr};
    PFN_vkCmdBindPipeline cmdBindPipeline{nullptr};
    PFN_vkCmdBindDescriptorSets cmdBindDescriptorSets{nullptr};
    PFN_vkCmdPushConstants cmdPushConstants{nullptr};
    PFN_vkCmdDispatch cmdDispatch{nullptr};
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID getAhbProps{nullptr};

    template <typename T>
    void load(VkDevice device, T& fn, const char* name, const char* fallback = nullptr) {
        fn = reinterpret_cast<T>(getDeviceProcAddr(device, name));
        if (fn == nullptr && fallback != nullptr) {
            fn = reinterpret_cast<T>(getDeviceProcAddr(device, fallback));
        }
    }

    bool loadAll(VkDevice device, PFN_vkGetDeviceProcAddr gdpa) {
        getDeviceProcAddr = gdpa;
        if (gdpa == nullptr) return false;
        load(device, destroyDevice, "vkDestroyDevice");
        load(device, getDeviceQueue, "vkGetDeviceQueue");
        load(device, deviceWaitIdle, "vkDeviceWaitIdle");
        load(device, createCommandPool, "vkCreateCommandPool");
        load(device, destroyCommandPool, "vkDestroyCommandPool");
        load(device, allocateCommandBuffers, "vkAllocateCommandBuffers");
        load(device, resetCommandBuffer, "vkResetCommandBuffer");
        load(device, beginCommandBuffer, "vkBeginCommandBuffer");
        load(device, endCommandBuffer, "vkEndCommandBuffer");
        load(device, createFence, "vkCreateFence");
        load(device, destroyFence, "vkDestroyFence");
        load(device, resetFences, "vkResetFences");
        load(device, waitForFences, "vkWaitForFences");
        load(device, queueSubmit, "vkQueueSubmit");
        load(device, createImage, "vkCreateImage");
        load(device, destroyImage, "vkDestroyImage");
        load(device, allocateMemory, "vkAllocateMemory");
        load(device, freeMemory, "vkFreeMemory");
        load(device, bindImageMemory, "vkBindImageMemory");
        load(device, createImageView, "vkCreateImageView");
        load(device, destroyImageView, "vkDestroyImageView");
        load(device, createShaderModule, "vkCreateShaderModule");
        load(device, destroyShaderModule, "vkDestroyShaderModule");
        load(device, createSampler, "vkCreateSampler");
        load(device, destroySampler, "vkDestroySampler");
        load(device, createSamplerYcbcrConversion,
             "vkCreateSamplerYcbcrConversion", "vkCreateSamplerYcbcrConversionKHR");
        load(device, destroySamplerYcbcrConversion,
             "vkDestroySamplerYcbcrConversion", "vkDestroySamplerYcbcrConversionKHR");
        load(device, createDescriptorSetLayout, "vkCreateDescriptorSetLayout");
        load(device, destroyDescriptorSetLayout, "vkDestroyDescriptorSetLayout");
        load(device, createPipelineLayout, "vkCreatePipelineLayout");
        load(device, destroyPipelineLayout, "vkDestroyPipelineLayout");
        load(device, createComputePipelines, "vkCreateComputePipelines");
        load(device, destroyPipeline, "vkDestroyPipeline");
        load(device, createDescriptorPool, "vkCreateDescriptorPool");
        load(device, destroyDescriptorPool, "vkDestroyDescriptorPool");
        load(device, allocateDescriptorSets, "vkAllocateDescriptorSets");
        load(device, updateDescriptorSets, "vkUpdateDescriptorSets");
        load(device, cmdPipelineBarrier, "vkCmdPipelineBarrier");
        load(device, cmdBindPipeline, "vkCmdBindPipeline");
        load(device, cmdBindDescriptorSets, "vkCmdBindDescriptorSets");
        load(device, cmdPushConstants, "vkCmdPushConstants");
        load(device, cmdDispatch, "vkCmdDispatch");
        load(device, getAhbProps, "vkGetAndroidHardwareBufferPropertiesANDROID");

        return destroyDevice != nullptr &&
               getDeviceQueue != nullptr &&
               createCommandPool != nullptr &&
               allocateCommandBuffers != nullptr &&
               createFence != nullptr &&
               queueSubmit != nullptr &&
               waitForFences != nullptr &&
               createImage != nullptr &&
               allocateMemory != nullptr &&
               bindImageMemory != nullptr &&
               createImageView != nullptr &&
               createShaderModule != nullptr &&
               createSampler != nullptr &&
               createSamplerYcbcrConversion != nullptr &&
               destroySamplerYcbcrConversion != nullptr &&
               createDescriptorSetLayout != nullptr &&
               createPipelineLayout != nullptr &&
               createComputePipelines != nullptr &&
               createDescriptorPool != nullptr &&
               allocateDescriptorSets != nullptr &&
               updateDescriptorSets != nullptr &&
               cmdPipelineBarrier != nullptr &&
               cmdBindPipeline != nullptr &&
               cmdBindDescriptorSets != nullptr &&
               cmdPushConstants != nullptr &&
               cmdDispatch != nullptr &&
               getAhbProps != nullptr;
    }
};

struct InstanceDispatch {
    PFN_vkGetInstanceProcAddr gipa{nullptr};
    PFN_vkDestroyInstance destroyInstance{nullptr};
    PFN_vkEnumeratePhysicalDevices enumPhysDevices{nullptr};
    PFN_vkGetPhysicalDeviceProperties getPhysProps{nullptr};
    PFN_vkGetPhysicalDeviceMemoryProperties getPhysMemProps{nullptr};
    PFN_vkGetPhysicalDeviceQueueFamilyProperties getQueueFamilyProps{nullptr};
    PFN_vkEnumerateDeviceExtensionProperties enumDevExts{nullptr};
    PFN_vkGetPhysicalDeviceFeatures2 getPhysFeatures2{nullptr};
    PFN_vkCreateDevice createDevice{nullptr};
    PFN_vkGetDeviceProcAddr getDeviceProcAddr{nullptr};

    template <typename T>
    void load(VkInstance instance, T& fn, const char* name, const char* fallback = nullptr) {
        fn = reinterpret_cast<T>(gipa(instance, name));
        if (fn == nullptr && fallback != nullptr) {
            fn = reinterpret_cast<T>(gipa(instance, fallback));
        }
    }

    bool loadAll(VkInstance instance, PFN_vkGetInstanceProcAddr procAddr) {
        gipa = procAddr;
        if (gipa == nullptr) return false;
        load(instance, destroyInstance, "vkDestroyInstance");
        load(instance, enumPhysDevices, "vkEnumeratePhysicalDevices");
        load(instance, getPhysProps, "vkGetPhysicalDeviceProperties");
        load(instance, getPhysMemProps, "vkGetPhysicalDeviceMemoryProperties");
        load(instance, getQueueFamilyProps, "vkGetPhysicalDeviceQueueFamilyProperties");
        load(instance, enumDevExts, "vkEnumerateDeviceExtensionProperties");
        load(instance, getPhysFeatures2,
             "vkGetPhysicalDeviceFeatures2", "vkGetPhysicalDeviceFeatures2KHR");
        load(instance, createDevice, "vkCreateDevice");
        load(instance, getDeviceProcAddr, "vkGetDeviceProcAddr");
        return destroyInstance != nullptr &&
               enumPhysDevices != nullptr &&
               getPhysProps != nullptr &&
               getPhysMemProps != nullptr &&
               getQueueFamilyProps != nullptr &&
               enumDevExts != nullptr &&
               createDevice != nullptr &&
               getDeviceProcAddr != nullptr;
    }
};

constexpr const char* kProducerRequiredExts[] = {
    VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME,
    VK_KHR_DEDICATED_ALLOCATION_EXTENSION_NAME,
    VK_KHR_GET_MEMORY_REQUIREMENTS_2_EXTENSION_NAME,
    VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME,
    VK_KHR_SAMPLER_YCBCR_CONVERSION_EXTENSION_NAME,
    VK_KHR_MAINTENANCE1_EXTENSION_NAME,
    VK_KHR_BIND_MEMORY_2_EXTENSION_NAME,
    VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME,
};

bool createSystemDevice(InstanceDispatch& id,
                        VkInstance& outInstance,
                        VkPhysicalDevice& outPhys,
                        VkDevice& outDevice,
                        uint32_t& outQueueFamily,
                        VkPhysicalDeviceMemoryProperties& outMemProps,
                        std::string& outGpuName,
                        std::string* outError) {
    PFN_vkGetInstanceProcAddr gipa = acquireSystemVulkanGipa();
    if (gipa == nullptr) {
        if (outError) *outError = "system-libvulkan-unavailable";
        return false;
    }
    auto createInstance = reinterpret_cast<PFN_vkCreateInstance>(gipa(nullptr, "vkCreateInstance"));
    if (createInstance == nullptr) {
        if (outError) *outError = "system-vkCreateInstance-null";
        return false;
    }

    const VkApplicationInfo appInfo{
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
        .pNext = nullptr,
        .pApplicationName = "moonlight-ahb-producer",
        .applicationVersion = 1,
        .pEngineName = "moonlight",
        .engineVersion = 1,
        .apiVersion = VK_API_VERSION_1_1,
    };
    const VkInstanceCreateInfo instCi{
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .pApplicationInfo = &appInfo,
        .enabledLayerCount = 0,
        .ppEnabledLayerNames = nullptr,
        .enabledExtensionCount = 0,
        .ppEnabledExtensionNames = nullptr,
    };
    VkResult res = createInstance(&instCi, nullptr, &outInstance);
    if (res != VK_SUCCESS || outInstance == VK_NULL_HANDLE) {
        if (outError) *outError = "system-vkCreateInstance-res=" + std::to_string(res);
        return false;
    }
    if (!id.loadAll(outInstance, gipa)) {
        if (outError) *outError = "system-instance-procs-missing";
        if (id.destroyInstance != nullptr) id.destroyInstance(outInstance, nullptr);
        outInstance = VK_NULL_HANDLE;
        return false;
    }

    uint32_t gpuCount = 0;
    if (id.enumPhysDevices(outInstance, &gpuCount, nullptr) != VK_SUCCESS || gpuCount == 0) {
        if (outError) *outError = "system-no-physical-devices";
        id.destroyInstance(outInstance, nullptr);
        outInstance = VK_NULL_HANDLE;
        return false;
    }
    std::vector<VkPhysicalDevice> gpus(gpuCount);
    id.enumPhysDevices(outInstance, &gpuCount, gpus.data());

    std::string missingSummary;
    for (auto gpu : gpus) {
        uint32_t extCount = 0;
        if (id.enumDevExts(gpu, nullptr, &extCount, nullptr) != VK_SUCCESS) continue;
        std::vector<VkExtensionProperties> exts(extCount);
        if (extCount > 0 && id.enumDevExts(gpu, nullptr, &extCount, exts.data()) != VK_SUCCESS) {
            continue;
        }
        std::string missing;
        for (const char* req : kProducerRequiredExts) {
            if (!hasExtension(exts, req)) {
                if (!missing.empty()) missing += ",";
                missing += req;
            }
        }
        if (!missing.empty()) {
            missingSummary = missing;
            continue;
        }

        uint32_t qfCount = 0;
        id.getQueueFamilyProps(gpu, &qfCount, nullptr);
        std::vector<VkQueueFamilyProperties> qfs(qfCount);
        if (qfCount > 0) id.getQueueFamilyProps(gpu, &qfCount, qfs.data());
        uint32_t chosenQf = UINT32_MAX;
        for (uint32_t i = 0; i < qfCount; ++i) {
            if ((qfs[i].queueFlags & VK_QUEUE_COMPUTE_BIT) != 0) {
                chosenQf = i;
                break;
            }
        }
        if (chosenQf == UINT32_MAX) continue;

        VkPhysicalDeviceSamplerYcbcrConversionFeatures ycbcrSup{
            .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SAMPLER_YCBCR_CONVERSION_FEATURES,
            .pNext = nullptr,
        };
        if (id.getPhysFeatures2 != nullptr) {
            VkPhysicalDeviceFeatures2 f2{
                .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2,
                .pNext = &ycbcrSup,
            };
            id.getPhysFeatures2(gpu, &f2);
            if (ycbcrSup.samplerYcbcrConversion != VK_TRUE) {
                missingSummary = "samplerYcbcrConversion-feature-false";
                continue;
            }
        }

        outPhys = gpu;
        outQueueFamily = chosenQf;
        break;
    }

    if (outPhys == VK_NULL_HANDLE) {
        if (outError) {
            *outError = "system-gpu-missing=[" + missingSummary + "]";
        }
        id.destroyInstance(outInstance, nullptr);
        outInstance = VK_NULL_HANDLE;
        return false;
    }

    VkPhysicalDeviceProperties props{};
    id.getPhysProps(outPhys, &props);
    outGpuName = props.deviceName;
    id.getPhysMemProps(outPhys, &outMemProps);

    const float qPrio = 1.0F;
    const VkDeviceQueueCreateInfo qCi{
        .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .queueFamilyIndex = outQueueFamily,
        .queueCount = 1,
        .pQueuePriorities = &qPrio,
    };
    VkPhysicalDeviceSamplerYcbcrConversionFeatures ycbcrEnable{
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SAMPLER_YCBCR_CONVERSION_FEATURES,
        .pNext = nullptr,
        .samplerYcbcrConversion = VK_TRUE,
    };
    const VkDeviceCreateInfo devCi{
        .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
        .pNext = &ycbcrEnable,
        .flags = 0,
        .queueCreateInfoCount = 1,
        .pQueueCreateInfos = &qCi,
        .enabledLayerCount = 0,
        .ppEnabledLayerNames = nullptr,
        .enabledExtensionCount = static_cast<uint32_t>(
            sizeof(kProducerRequiredExts) / sizeof(kProducerRequiredExts[0])),
        .ppEnabledExtensionNames = kProducerRequiredExts,
        .pEnabledFeatures = nullptr,
    };
    res = id.createDevice(outPhys, &devCi, nullptr, &outDevice);
    if (res != VK_SUCCESS || outDevice == VK_NULL_HANDLE) {
        if (outError) *outError = "system-vkCreateDevice-res=" + std::to_string(res);
        id.destroyInstance(outInstance, nullptr);
        outInstance = VK_NULL_HANDLE;
        return false;
    }
    return true;
}

} // namespace

struct AhbProducer::Impl {
    InstanceDispatch id{};
    DeviceDispatch dd{};
    VkInstance instance{VK_NULL_HANDLE};
    VkPhysicalDevice physDevice{VK_NULL_HANDLE};
    VkDevice device{VK_NULL_HANDLE};
    VkQueue queue{VK_NULL_HANDLE};
    uint32_t queueFamily{UINT32_MAX};
    VkPhysicalDeviceMemoryProperties memProps{};
    std::string gpuName;

    VkCommandPool cmdPool{VK_NULL_HANDLE};
    VkCommandBuffer cmd{VK_NULL_HANDLE};
    VkFence fence{VK_NULL_HANDLE};

    // Target state
    TargetImport targets[3]{}; // 0=input0, 1=input1, 2=realOutput
    uint32_t fgWidth{0};
    uint32_t fgHeight{0};
    uint32_t presentWidth{0};
    uint32_t presentHeight{0};
    VkFormat targetFormat{VK_FORMAT_R8G8B8A8_UNORM};
    bool hdrPassthrough{false};
    bool hdrFullRange{false};
    float srcUvScaleX{1.0F};
    float srcUvScaleY{1.0F};

    // YCbCr compute pipeline (built lazily on first decoder AHB externalFormat)
    VkShaderModule shaderModule{VK_NULL_HANDLE};
    uint64_t boundExternalFormat{0};
    VkSamplerYcbcrConversion ycbcrConversion{VK_NULL_HANDLE};
    VkSampler ycbcrSampler{VK_NULL_HANDLE};
    VkDescriptorSetLayout dsLayout{VK_NULL_HANDLE};
    VkPipelineLayout pipelineLayout{VK_NULL_HANDLE};
    VkPipeline pipeline{VK_NULL_HANDLE};
    VkDescriptorPool dsPool{VK_NULL_HANDLE};
    VkDescriptorSet dsSets[3]{VK_NULL_HANDLE, VK_NULL_HANDLE, VK_NULL_HANDLE};

    // Decoder AHB cache (LRU 24)
    std::vector<DecoderImport> decoderImports;
    uint64_t useCounter{0};

    void destroyTarget(TargetImport& t) {
        if (device == VK_NULL_HANDLE) return;
        if (t.view != VK_NULL_HANDLE) dd.destroyImageView(device, t.view, nullptr);
        if (t.image != VK_NULL_HANDLE) dd.destroyImage(device, t.image, nullptr);
        if (t.memory != VK_NULL_HANDLE) dd.freeMemory(device, t.memory, nullptr);
        t = {};
    }

    void destroyDecoderImport(DecoderImport& d) {
        if (device != VK_NULL_HANDLE) {
            if (d.view != VK_NULL_HANDLE) dd.destroyImageView(device, d.view, nullptr);
            if (d.image != VK_NULL_HANDLE) dd.destroyImage(device, d.image, nullptr);
            if (d.memory != VK_NULL_HANDLE) dd.freeMemory(device, d.memory, nullptr);
        }
        if (d.key != nullptr) {
            AHardwareBuffer_release(d.key);
        }
        d = {};
    }

    void destroyPipelineObjects() {
        if (device == VK_NULL_HANDLE) return;
        if (dsPool != VK_NULL_HANDLE) {
            dd.destroyDescriptorPool(device, dsPool, nullptr);
            dsPool = VK_NULL_HANDLE;
            dsSets[0] = dsSets[1] = dsSets[2] = VK_NULL_HANDLE;
        }
        if (pipeline != VK_NULL_HANDLE) {
            dd.destroyPipeline(device, pipeline, nullptr);
            pipeline = VK_NULL_HANDLE;
        }
        if (pipelineLayout != VK_NULL_HANDLE) {
            dd.destroyPipelineLayout(device, pipelineLayout, nullptr);
            pipelineLayout = VK_NULL_HANDLE;
        }
        if (dsLayout != VK_NULL_HANDLE) {
            dd.destroyDescriptorSetLayout(device, dsLayout, nullptr);
            dsLayout = VK_NULL_HANDLE;
        }
        if (ycbcrSampler != VK_NULL_HANDLE) {
            dd.destroySampler(device, ycbcrSampler, nullptr);
            ycbcrSampler = VK_NULL_HANDLE;
        }
        if (ycbcrConversion != VK_NULL_HANDLE) {
            dd.destroySamplerYcbcrConversion(device, ycbcrConversion, nullptr);
            ycbcrConversion = VK_NULL_HANDLE;
        }
        boundExternalFormat = 0;
    }

    bool importTargetAhb(AHardwareBuffer* ahb, uint32_t w, uint32_t h, TargetImport& out, std::string* outError) {
        if (ahb == nullptr) return true;
        VkAndroidHardwareBufferFormatPropertiesANDROID fmtProps{
            .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID,
            .pNext = nullptr,
        };
        VkAndroidHardwareBufferPropertiesANDROID ahbProps{
            .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID,
            .pNext = &fmtProps,
        };
        VkResult res = dd.getAhbProps(device, ahb, &ahbProps);
        if (res != VK_SUCCESS) {
            if (outError) *outError = "producer-target-getAhbProps-res=" + std::to_string(res);
            return false;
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
            .format = targetFormat,
            .extent = { w, h, 1 },
            .mipLevels = 1,
            .arrayLayers = 1,
            .samples = VK_SAMPLE_COUNT_1_BIT,
            .tiling = VK_IMAGE_TILING_OPTIMAL,
            .usage = VK_IMAGE_USAGE_STORAGE_BIT,
            .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
            .queueFamilyIndexCount = 0,
            .pQueueFamilyIndices = nullptr,
            .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
        };
        res = dd.createImage(device, &imgCi, nullptr, &out.image);
        if (res != VK_SUCCESS) {
            if (outError) *outError = "producer-target-createImage-res=" + std::to_string(res);
            return false;
        }
        const uint32_t typeIndex = findMemoryType(memProps, ahbProps.memoryTypeBits);
        if (typeIndex == UINT32_MAX) {
            destroyTarget(out);
            if (outError) *outError = "producer-target-no-mem-type";
            return false;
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
        res = dd.allocateMemory(device, &alloc, nullptr, &out.memory);
        if (res != VK_SUCCESS) {
            destroyTarget(out);
            if (outError) *outError = "producer-target-allocMem-res=" + std::to_string(res);
            return false;
        }
        res = dd.bindImageMemory(device, out.image, out.memory, 0);
        if (res != VK_SUCCESS) {
            destroyTarget(out);
            if (outError) *outError = "producer-target-bindMem-res=" + std::to_string(res);
            return false;
        }
        VkImageViewCreateInfo viewCi{
            .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .image = out.image,
            .viewType = VK_IMAGE_VIEW_TYPE_2D,
            .format = targetFormat,
            .components = {VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY,
                           VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY},
            .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
        };
        res = dd.createImageView(device, &viewCi, nullptr, &out.view);
        if (res != VK_SUCCESS) {
            destroyTarget(out);
            if (outError) *outError = "producer-target-createView-res=" + std::to_string(res);
            return false;
        }
        out.ahb = ahb;
        out.width = w;
        out.height = h;
        return true;
    }

    bool ensurePipeline(const VkAndroidHardwareBufferFormatPropertiesANDROID& fp, std::string* outError) {
        if (pipeline != VK_NULL_HANDLE) {
            if (boundExternalFormat != fp.externalFormat) {
                LOGW("ahb-producer: externalFormat changed 0x%llx -> 0x%llx; rebuilding pipeline",
                     static_cast<unsigned long long>(boundExternalFormat),
                     static_cast<unsigned long long>(fp.externalFormat));
                destroyPipelineObjects();
                for (auto& d : decoderImports) destroyDecoderImport(d);
                decoderImports.clear();
            } else {
                return true;
            }
        }
        if (fp.externalFormat == 0) {
            if (outError) *outError = "producer-externalFormat-0";
            return false;
        }
        if (shaderModule == VK_NULL_HANDLE) {
            if (outError) *outError = "producer-shader-module-null";
            return false;
        }

        VkExternalFormatANDROID extFmt{
            .sType = VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_ANDROID,
            .pNext = nullptr,
            .externalFormat = fp.externalFormat,
        };
        const VkSamplerYcbcrModelConversion ycbcrModel = hdrPassthrough
            ? VK_SAMPLER_YCBCR_MODEL_CONVERSION_YCBCR_2020
            : fp.suggestedYcbcrModel;
        const VkSamplerYcbcrRange ycbcrRange = hdrPassthrough
            ? (hdrFullRange ? VK_SAMPLER_YCBCR_RANGE_ITU_FULL : VK_SAMPLER_YCBCR_RANGE_ITU_NARROW)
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
        VkResult res = dd.createSamplerYcbcrConversion(device, &cvtCi, nullptr, &ycbcrConversion);
        if (res != VK_SUCCESS) {
            if (outError) *outError = "producer-createYcbcrConv-res=" + std::to_string(res);
            return false;
        }
        VkSamplerYcbcrConversionInfo cvtInfo{
            .sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO,
            .pNext = nullptr,
            .conversion = ycbcrConversion,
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
        res = dd.createSampler(device, &samplerCi, nullptr, &ycbcrSampler);
        if (res != VK_SUCCESS) {
            destroyPipelineObjects();
            if (outError) *outError = "producer-createSampler-res=" + std::to_string(res);
            return false;
        }

        VkSampler immutable = ycbcrSampler;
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
        VkDescriptorSetLayoutCreateInfo dslCi{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .bindingCount = 2,
            .pBindings = bindings,
        };
        res = dd.createDescriptorSetLayout(device, &dslCi, nullptr, &dsLayout);
        if (res != VK_SUCCESS) {
            destroyPipelineObjects();
            if (outError) *outError = "producer-createDsl-res=" + std::to_string(res);
            return false;
        }

        VkPushConstantRange pcRange{
            .stageFlags = VK_SHADER_STAGE_COMPUTE_BIT,
            .offset = 0,
            .size = sizeof(ProducerPushConstants),
        };
        VkPipelineLayoutCreateInfo plCi{
            .sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .setLayoutCount = 1,
            .pSetLayouts = &dsLayout,
            .pushConstantRangeCount = 1,
            .pPushConstantRanges = &pcRange,
        };
        res = dd.createPipelineLayout(device, &plCi, nullptr, &pipelineLayout);
        if (res != VK_SUCCESS) {
            destroyPipelineObjects();
            if (outError) *outError = "producer-createPipelineLayout-res=" + std::to_string(res);
            return false;
        }

        struct SpecData {
            int32_t isHdr;
            int32_t realPass;
        } specData{ hdrPassthrough ? 1 : 0, 0 };
        VkSpecializationMapEntry specEntries[2]{
            { .constantID = 0, .offset = 0, .size = sizeof(int32_t) },
            { .constantID = 1, .offset = sizeof(int32_t), .size = sizeof(int32_t) },
        };
        VkSpecializationInfo specInfo{
            .mapEntryCount = 2,
            .pMapEntries = specEntries,
            .dataSize = sizeof(specData),
            .pData = &specData,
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
                .module = shaderModule,
                .pName = "main",
                .pSpecializationInfo = &specInfo,
            },
            .layout = pipelineLayout,
            .basePipelineHandle = VK_NULL_HANDLE,
            .basePipelineIndex = -1,
        };
        res = dd.createComputePipelines(device, VK_NULL_HANDLE, 1, &pipeCi, nullptr, &pipeline);
        if (res != VK_SUCCESS) {
            destroyPipelineObjects();
            if (outError) *outError = "producer-createComputePipeline-res=" + std::to_string(res);
            return false;
        }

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
        res = dd.createDescriptorPool(device, &dpCi, nullptr, &dsPool);
        if (res != VK_SUCCESS) {
            destroyPipelineObjects();
            if (outError) *outError = "producer-createDescPool-res=" + std::to_string(res);
            return false;
        }
        VkDescriptorSetLayout layouts[3]{ dsLayout, dsLayout, dsLayout };
        VkDescriptorSetAllocateInfo dsAi{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
            .pNext = nullptr,
            .descriptorPool = dsPool,
            .descriptorSetCount = 3,
            .pSetLayouts = layouts,
        };
        res = dd.allocateDescriptorSets(device, &dsAi, dsSets);
        if (res != VK_SUCCESS) {
            destroyPipelineObjects();
            if (outError) *outError = "producer-allocDescSets-res=" + std::to_string(res);
            return false;
        }

        // Pre-bind storage image outputs (binding 1) for input0, input1, and optional realOutput.
        VkDescriptorImageInfo dstInfos[3]{};
        VkWriteDescriptorSet writes[3]{};
        uint32_t writeCount = 0;
        for (uint32_t i = 0; i < 3; ++i) {
            if (targets[i].view == VK_NULL_HANDLE) continue;
            dstInfos[writeCount] = {
                .sampler = VK_NULL_HANDLE,
                .imageView = targets[i].view,
                .imageLayout = VK_IMAGE_LAYOUT_GENERAL,
            };
            writes[writeCount] = {
                .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,
                .pNext = nullptr,
                .dstSet = dsSets[i],
                .dstBinding = 1,
                .dstArrayElement = 0,
                .descriptorCount = 1,
                .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                .pImageInfo = &dstInfos[writeCount],
            };
            ++writeCount;
        }
        if (writeCount > 0) {
            dd.updateDescriptorSets(device, writeCount, writes, 0, nullptr);
        }

        boundExternalFormat = fp.externalFormat;
        LOGI("ahb-producer: pipeline ready extFmt=0x%llx model=%u range=%u hdr=%d fullRange=%d "
             "targetFmt=%d fg=%ux%u present=%ux%u srcUv=%.4fx%.4f",
             static_cast<unsigned long long>(boundExternalFormat),
             static_cast<unsigned>(ycbcrModel),
             static_cast<unsigned>(ycbcrRange),
             static_cast<int>(hdrPassthrough),
             static_cast<int>(hdrFullRange),
             static_cast<int>(targetFormat),
             fgWidth, fgHeight, presentWidth, presentHeight,
             static_cast<double>(srcUvScaleX), static_cast<double>(srcUvScaleY));
        return true;
    }

    DecoderImport* getOrImportDecoder(AHardwareBuffer* ahb, bool logVerbose, std::string* outError) {
        ++useCounter;
        for (auto& d : decoderImports) {
            if (d.key == ahb) {
                d.lastUse = useCounter;
                return &d;
            }
        }
        AHardwareBuffer_Desc desc{};
        AHardwareBuffer_describe(ahb, &desc);
        VkAndroidHardwareBufferFormatPropertiesANDROID fmtProps{
            .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID,
            .pNext = nullptr,
        };
        VkAndroidHardwareBufferPropertiesANDROID ahbProps{
            .sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID,
            .pNext = &fmtProps,
        };
        VkResult res = dd.getAhbProps(device, ahb, &ahbProps);
        if (res != VK_SUCCESS) {
            LOGE("ahb-producer: getAhbProps(decoder) failed res=%d fmt=0x%x size=%ux%u",
                 res, desc.format, desc.width, desc.height);
            if (outError) *outError = "producer-decoder-getAhbProps-res=" + std::to_string(res);
            return nullptr;
        }
        if (!ensurePipeline(fmtProps, outError)) {
            return nullptr;
        }

        constexpr size_t kMaxCache = 24;
        if (decoderImports.size() >= kMaxCache) {
            auto oldest = std::min_element(
                decoderImports.begin(), decoderImports.end(),
                [](const DecoderImport& a, const DecoderImport& b) { return a.lastUse < b.lastUse; });
            if (oldest != decoderImports.end()) {
                destroyDecoderImport(*oldest);
                decoderImports.erase(oldest);
            }
        }

        VkExternalFormatANDROID extFmt{
            .sType = VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_ANDROID,
            .pNext = nullptr,
            .externalFormat = fmtProps.externalFormat,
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

        DecoderImport imp{};
        AHardwareBuffer_acquire(ahb);
        imp.key = ahb;
        imp.externalFormat = fmtProps.externalFormat;
        imp.lastUse = useCounter;

        res = dd.createImage(device, &imgCi, nullptr, &imp.image);
        if (res != VK_SUCCESS) {
            destroyDecoderImport(imp);
            if (outError) *outError = "producer-decoder-createImage-res=" + std::to_string(res);
            return nullptr;
        }
        const uint32_t typeIndex = findMemoryType(memProps, ahbProps.memoryTypeBits);
        if (typeIndex == UINT32_MAX) {
            destroyDecoderImport(imp);
            if (outError) *outError = "producer-decoder-no-mem-type";
            return nullptr;
        }
        VkMemoryDedicatedAllocateInfo dedicated{
            .sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO,
            .pNext = nullptr,
            .image = imp.image,
            .buffer = VK_NULL_HANDLE,
        };
        VkImportAndroidHardwareBufferInfoANDROID importInfo{
            .sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID,
            .pNext = &dedicated,
            .buffer = imp.key,
        };
        VkMemoryAllocateInfo alloc{
            .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
            .pNext = &importInfo,
            .allocationSize = ahbProps.allocationSize,
            .memoryTypeIndex = typeIndex,
        };
        res = dd.allocateMemory(device, &alloc, nullptr, &imp.memory);
        if (res != VK_SUCCESS) {
            destroyDecoderImport(imp);
            if (outError) *outError = "producer-decoder-allocMem-res=" + std::to_string(res);
            return nullptr;
        }
        res = dd.bindImageMemory(device, imp.image, imp.memory, 0);
        if (res != VK_SUCCESS) {
            destroyDecoderImport(imp);
            if (outError) *outError = "producer-decoder-bindMem-res=" + std::to_string(res);
            return nullptr;
        }
        VkSamplerYcbcrConversionInfo cvtViewInfo{
            .sType = VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO,
            .pNext = nullptr,
            .conversion = ycbcrConversion,
        };
        VkImageViewCreateInfo viewCi{
            .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
            .pNext = &cvtViewInfo,
            .flags = 0,
            .image = imp.image,
            .viewType = VK_IMAGE_VIEW_TYPE_2D,
            .format = VK_FORMAT_UNDEFINED,
            .components = {VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY,
                           VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY},
            .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
        };
        res = dd.createImageView(device, &viewCi, nullptr, &imp.view);
        if (res != VK_SUCCESS) {
            destroyDecoderImport(imp);
            if (outError) *outError = "producer-decoder-createView-res=" + std::to_string(res);
            return nullptr;
        }

        decoderImports.emplace_back(imp);
        if (logVerbose || decoderImports.size() == 1) {
            LOGI("ahb-producer: cached decoder AHB key=%p fmt=0x%x %ux%u extFmt=0x%llx cache=%zu",
                 imp.key, desc.format, desc.width, desc.height,
                 static_cast<unsigned long long>(imp.externalFormat),
                 decoderImports.size());
        }
        return &decoderImports.back();
    }
};

AhbProducer::AhbProducer() : impl_(new Impl()) {}

AhbProducer::~AhbProducer() {
    shutdown();
    delete impl_;
    impl_ = nullptr;
}

bool AhbProducer::init(std::string* outError) {
    if (initialized_) return true;
    if (!createSystemDevice(impl_->id, impl_->instance, impl_->physDevice, impl_->device,
                            impl_->queueFamily, impl_->memProps, impl_->gpuName, outError)) {
        return false;
    }
    PFN_vkGetDeviceProcAddr gdpa = impl_->id.getDeviceProcAddr;
    if (!impl_->dd.loadAll(impl_->device, gdpa)) {
        if (outError) *outError = "system-device-procs-missing";
        shutdown();
        return false;
    }
    impl_->dd.getDeviceQueue(impl_->device, impl_->queueFamily, 0, &impl_->queue);

    VkCommandPoolCreateInfo poolCi{
        .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
        .pNext = nullptr,
        .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT,
        .queueFamilyIndex = impl_->queueFamily,
    };
    VkResult res = impl_->dd.createCommandPool(impl_->device, &poolCi, nullptr, &impl_->cmdPool);
    if (res != VK_SUCCESS) {
        if (outError) *outError = "system-createCmdPool-res=" + std::to_string(res);
        shutdown();
        return false;
    }
    VkCommandBufferAllocateInfo cmdAi{
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
        .pNext = nullptr,
        .commandPool = impl_->cmdPool,
        .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
        .commandBufferCount = 1,
    };
    res = impl_->dd.allocateCommandBuffers(impl_->device, &cmdAi, &impl_->cmd);
    if (res != VK_SUCCESS) {
        if (outError) *outError = "system-allocCmd-res=" + std::to_string(res);
        shutdown();
        return false;
    }
    VkFenceCreateInfo fenceCi{
        .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
    };
    res = impl_->dd.createFence(impl_->device, &fenceCi, nullptr, &impl_->fence);
    if (res != VK_SUCCESS) {
        if (outError) *outError = "system-createFence-res=" + std::to_string(res);
        shutdown();
        return false;
    }
    initialized_ = true;
    LOGI("ahb-producer: System Vulkan 1.1 Producer ready gpu=\"%s\" qf=%u",
         impl_->gpuName.c_str(), impl_->queueFamily);
    return true;
}

bool AhbProducer::configureTargets(AHardwareBuffer* input0,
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
                                   std::string* outError) {
    if (!initialized_ && !init(outError)) {
        return false;
    }
    clearTargets();

    impl_->fgWidth = fgWidth;
    impl_->fgHeight = fgHeight;
    impl_->presentWidth = presentWidth;
    impl_->presentHeight = presentHeight;
    impl_->targetFormat = targetFormat;
    impl_->hdrPassthrough = hdrPassthrough;
    impl_->hdrFullRange = hdrFullRange;
    impl_->srcUvScaleX = srcUvScaleX;
    impl_->srcUvScaleY = srcUvScaleY;

    const bool useRgb10 = (targetFormat == VK_FORMAT_A2B10G10R10_UNORM_PACK32);
    const uint32_t* spvCode = useRgb10 ? k_yuv_to_rgb10a2_spv : k_yuv_to_rgba_spv;
    const size_t spvSize = useRgb10 ? k_yuv_to_rgb10a2_spv_size : k_yuv_to_rgba_spv_size;

    VkShaderModuleCreateInfo smCi{
        .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
        .pNext = nullptr,
        .flags = 0,
        .codeSize = spvSize,
        .pCode = spvCode,
    };
    VkResult res = impl_->dd.createShaderModule(impl_->device, &smCi, nullptr, &impl_->shaderModule);
    if (res != VK_SUCCESS) {
        if (outError) *outError = "producer-createShaderModule-res=" + std::to_string(res);
        clearTargets();
        return false;
    }

    if (!impl_->importTargetAhb(input0, fgWidth, fgHeight, impl_->targets[0], outError) ||
        !impl_->importTargetAhb(input1, fgWidth, fgHeight, impl_->targets[1], outError) ||
        !impl_->importTargetAhb(realOutput, presentWidth, presentHeight, impl_->targets[2], outError)) {
        clearTargets();
        return false;
    }
    LOGI("ahb-producer: targets configured fg=%ux%u present=%ux%u fmt=%d hdr=%d fullRange=%d uv=%.4fx%.4f",
         fgWidth, fgHeight, presentWidth, presentHeight,
         static_cast<int>(targetFormat),
         static_cast<int>(hdrPassthrough),
         static_cast<int>(hdrFullRange),
         static_cast<double>(srcUvScaleX),
         static_cast<double>(srcUvScaleY));
    return true;
}

void AhbProducer::clearTargets() {
    if (impl_ == nullptr || impl_->device == VK_NULL_HANDLE) return;
    if (impl_->dd.deviceWaitIdle != nullptr) {
        impl_->dd.deviceWaitIdle(impl_->device);
    }
    impl_->destroyPipelineObjects();
    for (auto& d : impl_->decoderImports) impl_->destroyDecoderImport(d);
    impl_->decoderImports.clear();
    for (auto& t : impl_->targets) impl_->destroyTarget(t);
    if (impl_->shaderModule != VK_NULL_HANDLE) {
        impl_->dd.destroyShaderModule(impl_->device, impl_->shaderModule, nullptr);
        impl_->shaderModule = VK_NULL_HANDLE;
    }
}

void AhbProducer::clearDecoderCache() {
    if (impl_ == nullptr) return;
    if (impl_->device != VK_NULL_HANDLE && impl_->dd.deviceWaitIdle != nullptr) {
        impl_->dd.deviceWaitIdle(impl_->device);
    }
    for (auto& d : impl_->decoderImports) impl_->destroyDecoderImport(d);
    impl_->decoderImports.clear();
}

void AhbProducer::shutdown() {
    if (impl_ == nullptr) return;
    clearTargets();
    if (impl_->device != VK_NULL_HANDLE) {
        if (impl_->fence != VK_NULL_HANDLE) {
            impl_->dd.destroyFence(impl_->device, impl_->fence, nullptr);
            impl_->fence = VK_NULL_HANDLE;
        }
        if (impl_->cmdPool != VK_NULL_HANDLE) {
            impl_->dd.destroyCommandPool(impl_->device, impl_->cmdPool, nullptr);
            impl_->cmdPool = VK_NULL_HANDLE;
            impl_->cmd = VK_NULL_HANDLE;
        }
        impl_->dd.destroyDevice(impl_->device, nullptr);
        impl_->device = VK_NULL_HANDLE;
    }
    if (impl_->instance != VK_NULL_HANDLE) {
        impl_->id.destroyInstance(impl_->instance, nullptr);
        impl_->instance = VK_NULL_HANDLE;
    }
    impl_->physDevice = VK_NULL_HANDLE;
    impl_->queue = VK_NULL_HANDLE;
    impl_->queueFamily = UINT32_MAX;
    initialized_ = false;
}

bool AhbProducer::convertFrame(AHardwareBuffer* decoderAhb,
                               uint32_t slot,
                               bool skipRealOutputPass,
                               bool logVerbose,
                               int64_t* outBridgeMs,
                               std::string* outError) {
    if (!initialized_ || decoderAhb == nullptr) {
        if (outError) *outError = "producer-not-initialized";
        return false;
    }
    const uint32_t s = slot & 1U;
    if (impl_->targets[s].image == VK_NULL_HANDLE) {
        if (outError) *outError = "producer-target-slot-null";
        return false;
    }
    const bool writeRealOutput = !skipRealOutputPass && impl_->targets[2].image != VK_NULL_HANDLE;

    const auto tStart = std::chrono::steady_clock::now();
    DecoderImport* dec = impl_->getOrImportDecoder(decoderAhb, logVerbose, outError);
    if (dec == nullptr || impl_->pipeline == VK_NULL_HANDLE) {
        return false;
    }

    VkDescriptorImageInfo srcInfo{
        .sampler = VK_NULL_HANDLE,
        .imageView = dec->view,
        .imageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
    };
    VkWriteDescriptorSet writes[2]{};
    writes[0] = {
        .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,
        .pNext = nullptr,
        .dstSet = impl_->dsSets[s],
        .dstBinding = 0,
        .dstArrayElement = 0,
        .descriptorCount = 1,
        .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
        .pImageInfo = &srcInfo,
    };
    uint32_t writeCount = 1;
    if (writeRealOutput) {
        writes[1] = writes[0];
        writes[1].dstSet = impl_->dsSets[2];
        writeCount = 2;
    }
    impl_->dd.updateDescriptorSets(impl_->device, writeCount, writes, 0, nullptr);

    impl_->dd.resetCommandBuffer(impl_->cmd, 0);
    impl_->dd.resetFences(impl_->device, 1, &impl_->fence);

    VkCommandBufferBeginInfo bi{
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
        .pNext = nullptr,
        .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
    };
    impl_->dd.beginCommandBuffer(impl_->cmd, &bi);

    VkImageMemoryBarrier acq[3]{};
    acq[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    acq[0].srcAccessMask = 0;
    acq[0].dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
    acq[0].oldLayout = dec->layoutInitialized ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_UNDEFINED;
    acq[0].newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    acq[0].srcQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT;
    acq[0].dstQueueFamilyIndex = impl_->queueFamily;
    acq[0].image = dec->image;
    acq[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    // Discard previous content (caller already waited for all Turnip slots reading this buffer).
    acq[1].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    acq[1].srcAccessMask = 0;
    acq[1].dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    acq[1].oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    acq[1].newLayout = VK_IMAGE_LAYOUT_GENERAL;
    acq[1].srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    acq[1].dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    acq[1].image = impl_->targets[s].image;
    acq[1].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    uint32_t acqCount = 2;

    if (writeRealOutput) {
        acq[2] = acq[1];
        acq[2].image = impl_->targets[2].image;
        acqCount = 3;
    }
    impl_->dd.cmdPipelineBarrier(
        impl_->cmd,
        VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
        0, 0, nullptr, 0, nullptr, acqCount, acq);

    impl_->dd.cmdBindPipeline(impl_->cmd, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->pipeline);
    const ProducerPushConstants pc{
        .srcUvScaleX = impl_->srcUvScaleX,
        .srcUvScaleY = impl_->srcUvScaleY,
    };
    impl_->dd.cmdPushConstants(
        impl_->cmd, impl_->pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);

    // Dispatch 1: input{slot} at fgWidth x fgHeight
    impl_->dd.cmdBindDescriptorSets(
        impl_->cmd, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->pipelineLayout, 0, 1,
        &impl_->dsSets[s], 0, nullptr);
    impl_->dd.cmdDispatch(impl_->cmd, (impl_->fgWidth + 7U) / 8U, (impl_->fgHeight + 7U) / 8U, 1);

    // Dispatch 2: optional realOutput at presentWidth x presentHeight (separate workgroup count)
    if (writeRealOutput) {
        impl_->dd.cmdBindDescriptorSets(
            impl_->cmd, VK_PIPELINE_BIND_POINT_COMPUTE, impl_->pipelineLayout, 0, 1,
            &impl_->dsSets[2], 0, nullptr);
        impl_->dd.cmdDispatch(
            impl_->cmd, (impl_->presentWidth + 7U) / 8U, (impl_->presentHeight + 7U) / 8U, 1);
    }

    // Release decoderAhb and written target AHBs back to VK_QUEUE_FAMILY_FOREIGN_EXT.
    VkImageMemoryBarrier rel[3]{};
    rel[0].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    rel[0].srcAccessMask = VK_ACCESS_SHADER_READ_BIT;
    rel[0].dstAccessMask = 0;
    rel[0].oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    rel[0].newLayout = VK_IMAGE_LAYOUT_GENERAL;
    rel[0].srcQueueFamilyIndex = impl_->queueFamily;
    rel[0].dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT;
    rel[0].image = dec->image;
    rel[0].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};

    rel[1].sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    rel[1].srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    rel[1].dstAccessMask = 0;
    rel[1].oldLayout = VK_IMAGE_LAYOUT_GENERAL;
    rel[1].newLayout = VK_IMAGE_LAYOUT_GENERAL;
    rel[1].srcQueueFamilyIndex = impl_->queueFamily;
    rel[1].dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT;
    rel[1].image = impl_->targets[s].image;
    rel[1].subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    uint32_t relCount = 2;

    if (writeRealOutput) {
        rel[2] = rel[1];
        rel[2].image = impl_->targets[2].image;
        relCount = 3;
    }
    impl_->dd.cmdPipelineBarrier(
        impl_->cmd,
        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
        VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
        0, 0, nullptr, 0, nullptr, relCount, rel);

    if (impl_->dd.endCommandBuffer(impl_->cmd) != VK_SUCCESS) {
        if (outError) *outError = "producer-endCmd-failed";
        return false;
    }

    VkSubmitInfo si{
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
        .pNext = nullptr,
        .waitSemaphoreCount = 0,
        .pWaitSemaphores = nullptr,
        .pWaitDstStageMask = nullptr,
        .commandBufferCount = 1,
        .pCommandBuffers = &impl_->cmd,
        .signalSemaphoreCount = 0,
        .pSignalSemaphores = nullptr,
    };
    VkResult res = impl_->dd.queueSubmit(impl_->queue, 1, &si, impl_->fence);
    if (res != VK_SUCCESS) {
        if (outError) *outError = "producer-queueSubmit-res=" + std::to_string(res);
        return false;
    }
    res = impl_->dd.waitForFences(impl_->device, 1, &impl_->fence, VK_TRUE, 1'000'000'000ULL);
    if (res != VK_SUCCESS) {
        if (outError) *outError = "producer-waitFence-res=" + std::to_string(res);
        return false;
    }

    dec->layoutInitialized = true;
    const int64_t ms = elapsedMs(tStart, std::chrono::steady_clock::now());
    if (outBridgeMs != nullptr) {
        *outBridgeMs = ms;
    }
    return true;
}

bool AhbProducer::probeStandardAhbImport(AHardwareBuffer* ahb,
                                         uint32_t width,
                                         uint32_t height,
                                         VkFormat format,
                                         std::string* outDetail) {
    if (ahb == nullptr) {
        if (outDetail) *outDetail = "probe-ahb-null";
        return false;
    }
    AhbProducer producer;
    std::string err;
    if (!producer.init(&err)) {
        if (outDetail) *outDetail = err;
        return false;
    }
    TargetImport t{};
    producer.impl_->targetFormat = format;
    if (!producer.impl_->importTargetAhb(ahb, width, height, t, &err)) {
        if (outDetail) *outDetail = err;
        return false;
    }
    producer.impl_->destroyTarget(t);
    if (outDetail) *outDetail = "ok(" + producer.impl_->gpuName + ")";
    return true;
}

} // namespace FramegenPipeline
