#include "pyrowave_vulkan_decoder.hpp"
#include "framegen_vulkan_loader.hpp"
#include "framegen_zerofg_common.hpp"
#include "fsr_upscaler.hpp"
#include "sgsr_upscaler.hpp"

#include <android/data_space.h>
#include <android/log.h>
#include <android/native_window.h>
#include <dlfcn.h>
#include <sys/system_properties.h>
#include <volk.h>
#include <vulkan/vulkan_core.h>

#include "pyrowave_api.h"
#include "pyrowave_hdr_metadata.h"
#include "pyrowave_hdr_presentation.hpp"
#include "pyrowave_dynamic_hdr.hpp"
#include "moonlight-common-c/src/DynamicHdr.h"

#include "pyrowave_yuv_to_rgba.comp.spv.h"
#include "pyrowave_yuv_to_rgb10a2.comp.spv.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstring>
#include <deque>
#include <limits>
#include <mutex>
#include <thread>
#include <utility>
#include <vector>

#define LOG_TAG "Framegen"
#define LOGI(...) ((void)__android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__))
#define LOGW(...) ((void)__android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__))
#define LOGE(...) ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))

namespace FramegenPipeline {
namespace {

constexpr std::uint32_t kMaxWidth = 8192;
constexpr std::uint32_t kMaxHeight = 8192;
constexpr std::uint64_t kMaxPixels = 8192ull * 8192ull;
// A frame-level wait must be recoverable if a vendor driver loses the queue or
// PyroWave fails to signal the hand-off semaphore. Teardown still performs the
// device-level wait needed to destroy Vulkan resources safely.
constexpr std::uint64_t kGpuWaitTimeoutNs = 5'000'000'000ULL;
constexpr std::uint64_t kAcquireTimeoutNs = 100'000'000ULL;
bool valid_dimensions(int width, int height) {
    return width > 0 && height > 0 && (width & 1) == 0 && (height & 1) == 0 &&
           static_cast<std::uint32_t>(width) <= kMaxWidth &&
           static_cast<std::uint32_t>(height) <= kMaxHeight &&
           static_cast<std::uint64_t>(width) * static_cast<std::uint64_t>(height) <= kMaxPixels;
}

template<typename T>
void destroy_handle(VkDevice device, T &handle, void (*destroy)(VkDevice, T, const VkAllocationCallbacks*)) {
    if (device != VK_NULL_HANDLE && handle != VK_NULL_HANDLE) {
        destroy(device, handle, nullptr);
        handle = VK_NULL_HANDLE;
    }
}

struct api_t {
    void *library{nullptr};
    using get_version_fn = void (*)(std::uint32_t *, std::uint32_t *, std::uint32_t *);
    using create_device_fn = pyrowave_result (*)(const pyrowave_device_create_info *, pyrowave_device *);
    using create_default_device_fn = pyrowave_result (*)(pyrowave_device *);
    using destroy_device_fn = void (*)(pyrowave_device);
    using prefers_fragment_path_fn = bool (*)(pyrowave_device);
    using set_queue_type_fn = pyrowave_result (*)(pyrowave_device, VkQueueFlagBits);
    using create_decoder_fn = pyrowave_result (*)(const pyrowave_decoder_create_info *, pyrowave_decoder *);
    using clear_decoder_fn = void (*)(pyrowave_decoder);
    using destroy_decoder_fn = void (*)(pyrowave_decoder);
    using push_fn = pyrowave_result (*)(pyrowave_decoder, const void *, size_t);
    using ready_fn = bool (*)(pyrowave_decoder, bool);
    using decode_gpu_fn = pyrowave_result (*)(pyrowave_decoder,
                                              const pyrowave_gpu_sync_operation *,
                                              const pyrowave_gpu_sync_operation *,
                                              const pyrowave_gpu_buffers *);
    using get_color_metadata_fn = bool (*)(pyrowave_decoder, pyrowave_color_metadata *);

    get_version_fn get_version{nullptr};
    create_device_fn create_device{nullptr};
    create_default_device_fn create_default_device{nullptr};
    destroy_device_fn destroy_device{nullptr};
    prefers_fragment_path_fn prefers_fragment_path{nullptr};
    set_queue_type_fn set_queue_type{nullptr};
    create_decoder_fn create_decoder{nullptr};
    clear_decoder_fn clear_decoder{nullptr};
    destroy_decoder_fn destroy_decoder{nullptr};
    push_fn push{nullptr};
    ready_fn ready{nullptr};
    decode_gpu_fn decode_gpu{nullptr};
    get_color_metadata_fn get_color_metadata{nullptr};

    template<typename T>
    T symbol(const char *name) const {
        return reinterpret_cast<T>(dlsym(library, name));
    }

    bool load() {
        if (library != nullptr) return true;
        library = dlopen("libpyrowave-shared.so", RTLD_NOW | RTLD_LOCAL);
        if (library == nullptr) return false;
        get_version = symbol<get_version_fn>("pyrowave_get_api_version");
        create_device = symbol<create_device_fn>("pyrowave_create_device");
        create_default_device = symbol<create_default_device_fn>("pyrowave_create_default_device");
        destroy_device = symbol<destroy_device_fn>("pyrowave_device_destroy");
        prefers_fragment_path = symbol<prefers_fragment_path_fn>("pyrowave_decoder_device_prefers_fragment_path");
        set_queue_type = symbol<set_queue_type_fn>("pyrowave_device_set_queue_type");
        create_decoder = symbol<create_decoder_fn>("pyrowave_decoder_create");
        clear_decoder = symbol<clear_decoder_fn>("pyrowave_decoder_clear");
        destroy_decoder = symbol<destroy_decoder_fn>("pyrowave_decoder_destroy");
        push = symbol<push_fn>("pyrowave_decoder_push_packet");
        ready = symbol<ready_fn>("pyrowave_decoder_decode_is_ready");
        decode_gpu = symbol<decode_gpu_fn>("pyrowave_decoder_decode_gpu_buffer");
        get_color_metadata = symbol<get_color_metadata_fn>("pyrowave_decoder_get_color_metadata");

        std::uint32_t major = 0, minor = 0, patch = 0;
        if (get_version != nullptr) get_version(&major, &minor, &patch);
        const bool valid = get_version != nullptr && major == PYROWAVE_API_VERSION_MAJOR &&
                           minor == PYROWAVE_API_VERSION_MINOR && patch == PYROWAVE_API_VERSION_PATCH &&
                           create_device != nullptr && create_default_device != nullptr && destroy_device != nullptr &&
                           prefers_fragment_path != nullptr && set_queue_type != nullptr &&
                           create_decoder != nullptr && clear_decoder != nullptr && destroy_decoder != nullptr &&
                           push != nullptr && ready != nullptr && decode_gpu != nullptr &&
                           get_color_metadata != nullptr;
        if (!valid) {
            LOGW("PyroWave Vulkan decoder ABI is unavailable (version %u.%u.%u)", major, minor, patch);
            dlclose(library);
            library = nullptr;
            return false;
        }
        return true;
    }

    void unload() noexcept {
        if (library != nullptr) dlclose(library);
        library = nullptr;
        get_version = nullptr;
        create_device = nullptr;
        create_default_device = nullptr;
        destroy_device = nullptr;
        prefers_fragment_path = nullptr;
        set_queue_type = nullptr;
        create_decoder = nullptr;
        clear_decoder = nullptr;
        destroy_decoder = nullptr;
        push = nullptr;
        ready = nullptr;
        decode_gpu = nullptr;
        get_color_metadata = nullptr;
    }

    ~api_t() { unload(); }
};

bool has_extension(VkPhysicalDevice gpu, const char *name) {
    std::uint32_t count = 0;
    if (vkEnumerateDeviceExtensionProperties(gpu, nullptr, &count, nullptr) != VK_SUCCESS) return false;
    std::vector<VkExtensionProperties> extensions(count);
    if (vkEnumerateDeviceExtensionProperties(gpu, nullptr, &count, extensions.data()) != VK_SUCCESS) return false;
    return std::any_of(extensions.begin(), extensions.end(), [name](const auto &ext) {
        return std::strcmp(ext.extensionName, name) == 0;
    });
}

bool has_instance_extension(const char *name) {
    std::uint32_t count = 0;
    if (vkEnumerateInstanceExtensionProperties(nullptr, &count, nullptr) != VK_SUCCESS) return false;
    std::vector<VkExtensionProperties> extensions(count);
    if (vkEnumerateInstanceExtensionProperties(nullptr, &count, extensions.data()) != VK_SUCCESS) return false;
    return std::any_of(extensions.begin(), extensions.end(), [name](const auto &ext) {
        return std::strcmp(ext.extensionName, name) == 0;
    });
}

std::uint32_t find_memory_type(const VkPhysicalDeviceMemoryProperties &props,
                               std::uint32_t bits,
                               VkMemoryPropertyFlags preferred) {
    std::uint32_t fallback = std::numeric_limits<std::uint32_t>::max();
    for (std::uint32_t i = 0; i < props.memoryTypeCount; ++i) {
        if ((bits & (1u << i)) == 0) continue;
        if ((props.memoryTypes[i].propertyFlags & preferred) == preferred) return i;
        if (fallback == std::numeric_limits<std::uint32_t>::max()) fallback = i;
    }
    return fallback;
}

struct image_t {
    VkImage image{VK_NULL_HANDLE};
    VkDeviceMemory memory{VK_NULL_HANDLE};
    VkImageView view{VK_NULL_HANDLE};
};

void destroy_image(VkDevice device, image_t &image) {
    destroy_handle(device, image.view, vkDestroyImageView);
    destroy_handle(device, image.image, vkDestroyImage);
    if (device != VK_NULL_HANDLE && image.memory != VK_NULL_HANDLE) {
        vkFreeMemory(device, image.memory, nullptr);
        image.memory = VK_NULL_HANDLE;
    }
}

struct shader_constants {
    float scale_x{1.0F};
    float scale_y{1.0F};
    float full_range{1.0F};
    float reserved{0.0F};
    float hdr_mode{0.0F};
    float source_peak_nits{1000.0F};
    float target_peak_nits{1000.0F};
    float saturation{1.0F};
    float padding{0.0F};
};

constexpr std::size_t kRgbRingSize = 4;

const char* present_mode_name(VkPresentModeKHR mode) {
    switch (mode) {
        case VK_PRESENT_MODE_IMMEDIATE_KHR: return "IMMEDIATE";
        case VK_PRESENT_MODE_MAILBOX_KHR: return "MAILBOX";
        case VK_PRESENT_MODE_FIFO_KHR: return "FIFO";
        case VK_PRESENT_MODE_FIFO_RELAXED_KHR: return "FIFO_RELAXED";
        default: return "OTHER";
    }
}

bool log_vulkan_failure(const char *stage, VkResult result) {
    LOGW("PyroWave Vulkan setup failed at %s (VkResult=%d)", stage, static_cast<int>(result));
    return false;
}

} // namespace

struct PyrowaveVulkanDecoder::impl {
    // Lock order: mutex -> present_mutex -> queue_mutex (leaf lock).
    // present_thread NEVER acquires mutex.
    std::mutex mutex;
    std::mutex queue_mutex;
    api_t api;
    int width{0};
    int height{0};
    int hdr_mode{0};
    bool full_range{true};
    bool fragment_path{false};
    ANativeWindow *window{nullptr};

    static void pyrowave_queue_lock(void *userdata) {
        static_cast<impl *>(userdata)->queue_mutex.lock();
    }
    static void pyrowave_queue_unlock(void *userdata) {
        static_cast<impl *>(userdata)->queue_mutex.unlock();
    }

    VkInstance instance{VK_NULL_HANDLE};
    VkPhysicalDevice physical_device{VK_NULL_HANDLE};
    VkDevice device{VK_NULL_HANDLE};
    PFN_vkSetHdrMetadataEXT set_hdr_metadata{nullptr};
    bool vivid_native_supported{false};
    bool ext_fmt_supported{false};
    bool ext_fmt_enabled{false};
    ZeroFgDeviceCaps zerofg_caps{};
    VkQueue queue{VK_NULL_HANDLE};
    std::uint32_t queue_family{VK_QUEUE_FAMILY_IGNORED};
    std::uint32_t queue_timestamp_valid_bits{0};
    bool timestamp_queries_supported{false};
    float timestamp_period_ns{0.0F};
    VkQueryPool convert_query_pool{VK_NULL_HANDLE};
    VkQueryPool frame_query_pool{VK_NULL_HANDLE};
    bool convert_query_pending{false};
    VkPhysicalDeviceMemoryProperties memory_properties{};
    VkSurfaceKHR surface{VK_NULL_HANDLE};
    VkSwapchainKHR swapchain{VK_NULL_HANDLE};
    VkFormat swapchain_format{VK_FORMAT_UNDEFINED};
    VkColorSpaceKHR swapchain_color_space{VK_COLOR_SPACE_SRGB_NONLINEAR_KHR};
    VkExtent2D swapchain_extent{};
    VkPresentModeKHR swapchain_present_mode{VK_PRESENT_MODE_FIFO_KHR};
    std::uint32_t raw_min_image_count{2};
    bool swapchain_supports_storage{false};
    bool swapchain_supports_transfer_dst{false};
    bool swapchain_hdr_metadata_applied{false};
    std::vector<VkImage> swapchain_images;
    std::vector<VkImageView> swapchain_views;
    VkSemaphore acquire_semaphore{VK_NULL_HANDLE};
    VkSemaphore decode_complete_semaphore{VK_NULL_HANDLE};
    VkCommandPool command_pool{VK_NULL_HANDLE};
    VkCommandBuffer command_buffer{VK_NULL_HANDLE};
    VkCommandBuffer convert_cmd{VK_NULL_HANDLE};
    VkFence submit_fence{VK_NULL_HANDLE};
    VkFence convert_done_fence{VK_NULL_HANDLE};
    VkFence drain_fence{VK_NULL_HANDLE};
    bool convert_submitted{false};

    // ZeroFG session state and offscreen RGB ring.
    std::atomic<bool> framegen_requested{false};
    std::atomic<bool> zerofg_active{false};
    std::atomic<bool> swapchain_needs_recreate{false};
    std::atomic<uint64_t> active_swapchain_epoch{0};
    uint64_t applied_config_epoch{0};
    int32_t applied_sdr_present_mode{kSwapchainModeMailbox};
    int32_t applied_hdr_present_mode{kSwapchainModeMailbox};
    int32_t applied_multiplier_mode{static_cast<int32_t>(MultiplierMode::k2x)};
    int32_t applied_internal_width{864};
    int32_t applied_upscale_mode{kUpscaleModeFsr1};
    bool applied_global_upscale_enabled{false};
    VkExtent2D fg_extent{};
    bool fg_scaled{false};
    bool real_rgb_separate{false};
    bool real_rgb_at_stream_extent{false};
    const char *zerofg_fallback_reason{"disabled"};
    std::unique_ptr<zerofg::Interpolator> zerofg_interpolator;
    zerofg::Backend zerofg_backend{zerofg::Backend::kAuto};

    std::array<image_t, kRgbRingSize> rgb_ring{};
    std::array<bool, kRgbRingSize> rgb_initialized{};
    std::array<image_t, kRgbRingSize> real_rgb_ring{};
    std::array<bool, kRgbRingSize> real_rgb_initialized{};
    std::vector<VkDescriptorSet> descriptor_sets_rgb;
    std::vector<VkDescriptorSet> descriptor_sets_real_rgb;
    VkDescriptorPool descriptor_pool_rgb{VK_NULL_HANDLE};
    image_t fg_interp_out{};
    bool fg_interp_out_initialized{false};
    image_t fsr_mid{};
    image_t direct_stream_rgb{};
    VkDescriptorPool direct_convert_pool{VK_NULL_HANDLE};
    VkDescriptorSet direct_convert_ds{VK_NULL_HANDLE};
    VkShaderModule fsr_easu_shader{VK_NULL_HANDLE};
    VkShaderModule fsr_rcas_shader{VK_NULL_HANDLE};
    VkShaderModule sgsr_shader{VK_NULL_HANDLE};
    VkDescriptorSetLayout fsr_ds_layout{VK_NULL_HANDLE};
    VkPipelineLayout fsr_pipeline_layout{VK_NULL_HANDLE};
    VkPipeline fsr_easu_pipeline{VK_NULL_HANDLE};
    VkPipeline fsr_rcas_pipeline{VK_NULL_HANDLE};
    VkPipeline sgsr_pipeline{VK_NULL_HANDLE};
    VkDescriptorPool fsr_ds_pool{VK_NULL_HANDLE};
    VkDescriptorSet fsr_easu_ds{VK_NULL_HANDLE};
    std::vector<VkDescriptorSet> fsr_rcas_ds_sets;
    std::vector<VkDescriptorSet> sgsr_ds_sets;
    VkDescriptorSet direct_easu_ds{VK_NULL_HANDLE};
    std::vector<VkDescriptorSet> direct_sgsr_ds_sets;
    std::array<VkDescriptorSet, kRgbRingSize> real_easu_ds{};
    std::array<std::vector<VkDescriptorSet>, kRgbRingSize> real_sgsr_ds_sets{};
    std::uint64_t direct_upscale_frames{0};
    double direct_gpu_ms_sum{0.0};
    std::uint32_t direct_gpu_ms_samples{0};
    std::size_t rgb_write_cursor{0};
    int prev_rgb_index{-1};
    std::uint64_t frame_sequence{0};
    std::uint64_t prev_sequence{0};
    std::chrono::steady_clock::time_point last_arrival_steady{};
    ArrivalIntervalFilter arrival_filter{};

    struct FrameSlot {
        VkCommandBuffer cmd{VK_NULL_HANDLE};
        VkFence fence{VK_NULL_HANDLE};
        VkSemaphore acquire_sem{VK_NULL_HANDLE};
        VkSemaphore render_done_sem{VK_NULL_HANDLE};
        bool submitted{false};
        bool query_pending{false};
        bool query_is_interp{false};
        std::uint32_t query_slot{0};
        int rgb_ref_a{-1};
        int rgb_ref_b{-1};
    };
    std::array<FrameSlot, kZeroFgFrameContextCount> frame_slots{};
    std::uint32_t frame_slot_cursor{0};

    struct PresentToken {
        VkQueue queue{VK_NULL_HANDLE};
        VkSwapchainKHR swapchain{VK_NULL_HANDLE};
        std::uint32_t image_index{0};
        VkSemaphore wait_sem{VK_NULL_HANDLE};
        std::uint64_t epoch{0};
        bool is_interp{false};
        std::chrono::nanoseconds paced_interval{0};
        std::chrono::steady_clock::time_point enqueued_at{};
    };
    std::mutex present_mutex;
    std::condition_variable present_cv;
    std::condition_variable present_slot_cv;
    std::deque<PresentToken> present_queue;
    std::thread present_thread;
    bool present_stop{false};
    std::uint32_t in_flight_acquired{0};
    std::atomic<std::uint32_t> max_in_flight{2};

    std::atomic<std::uint64_t> fg_real_frames{0};
    std::atomic<std::uint64_t> fg_interp_frames{0};
    std::atomic<std::uint64_t> fg_drops{0};
    std::atomic<std::uint64_t> fg_acquire_timeouts{0};
    std::atomic<std::uint64_t> fg_present_timeouts{0};
    std::atomic<std::uint64_t> fg_interp_skipped{0};
    std::atomic<std::uint64_t> fg_bp_skipped{0};
    std::atomic<std::int32_t> fg_queue_depth{0};
    std::atomic<std::int32_t> fg_last_wait_ms{0};
    std::atomic<std::int32_t> fg_last_blit_ms{0};
    std::atomic<std::uint64_t> perf_present_us_sum{0};
    std::atomic<std::uint64_t> perf_q2p_us_sum{0};
    std::atomic<std::uint64_t> perf_present_samples{0};

    struct PerfWindow {
        std::uint64_t real_frames{0};
        double pyro_decode_submit_ms_sum{0.0};
        double convert_wait_ms_sum{0.0};
        double convert_submit_ms_sum{0.0};
        double zerofg_submit_ms_sum{0.0};
        double acq_wait_ms_sum{0.0};
        double acq_bp_ms_sum{0.0};
        double gpu_convert_ms_sum{0.0};
        std::uint32_t gpu_convert_samples{0};
        double gpu_interp_ms_sum{0.0};
        std::uint32_t gpu_interp_samples{0};
        double gpu_copy_ms_sum{0.0};
        std::uint32_t gpu_copy_samples{0};
        std::uint64_t ema_skips{0};
        void reset() noexcept { *this = PerfWindow{}; }
    };
    PerfWindow perf_window{};
    double last_convert_wait_ms{0.0};
    std::uint64_t perf_logged_real_frames{0};

    VkShaderModule conversion_shader{VK_NULL_HANDLE};
    VkDescriptorSetLayout descriptor_layout{VK_NULL_HANDLE};
    VkPipelineLayout pipeline_layout{VK_NULL_HANDLE};
    VkPipeline conversion_pipeline{VK_NULL_HANDLE};
    VkDescriptorPool descriptor_pool{VK_NULL_HANDLE};
    std::vector<VkDescriptorSet> descriptor_sets;
    VkSampler sampler{VK_NULL_HANDLE};
    VkBuffer mapping_buffer{VK_NULL_HANDLE};
    VkDeviceMemory mapping_memory{VK_NULL_HANDLE};
    void* mapping_data{nullptr};
    bool mapping_coherent{false};
    int dynamic_hdr_format{DYNAMIC_HDR_FORMAT_NONE};
    float target_peak_nits{1000.0F};
    moonlight::pyrowave::dynamic_hdr_scene dynamic_scene{};
    bool dynamic_frame_applied{false};
    bool dynamic_hdr_logged{false};
    moonlight::pyrowave::dynamic_hdr_presentation dynamic_presentation{
        moonlight::pyrowave::dynamic_hdr_presentation::pending};
    std::array<image_t, 3> planes{};
    std::array<pyrowave_image_view, 3> plane_views{};

    // These objects are deliberately kept alive for the borrowed-device API.
    VkApplicationInfo app_info{};
    VkInstanceCreateInfo instance_create_info{};
    std::vector<const char *> instance_extensions;
    VkDeviceQueueCreateInfo queue_create_info{};
    float queue_priority{1.0F};
    VkPhysicalDeviceFeatures2 enabled_features{};
    VkPhysicalDeviceVulkan12Features enabled_vulkan12_features{};
    VkPhysicalDeviceVulkan13Features enabled_vulkan13_features{};
    VkPhysicalDeviceHdrVividFeaturesHUAWEI enabled_vivid_features{};
    VkDeviceCreateInfo device_create_info{};
    std::vector<const char *> device_extensions;
    pyrowave_device_create_queue_info queue_info{};
    VulkanLoaderResult loader_result{};
    PFN_vkGetInstanceProcAddr vk_gipa{nullptr};
    VolkDeviceTable device_table{};
    VulkanDriverPropsInfo driver_props{};
    std::string gpu_name;
    bool active_registered{false};
    pyrowave_device pyrowave_device_handle{nullptr};
    pyrowave_decoder decoder{nullptr};
    moonlight::pyrowave::hdr_static_snapshot hdr_snapshot{};
    bool hdr_metadata_missing_logged{false};
    bool hdr_metadata_invalid_logged{false};
    bool hdr_metadata_extension_missing_logged{false};
    std::uint64_t submitted_frames{0};
    std::uint64_t last_decode_time_us{0};
    std::uint64_t last_present_time_us{0};
    const char *last_submit_failure{nullptr};
    bool submit_failed{false};
    bool decode_signal_pending{false};

    int submit_failure(const char *stage, int code = 0, std::size_t size = 0) {
        submit_failed = true;
        if (last_submit_failure != stage) {
            LOGW("PyroWave Vulkan submit failed at %s (frame=%llu, code=%d, size=%zu)",
                 stage,
                 static_cast<unsigned long long>(submitted_frames),
                 code,
                 size);
            last_submit_failure = stage;
        }
        return -1;
    }

    bool consume_pending_decode_signal() {
        if (!decode_signal_pending) return true;
        if (device == VK_NULL_HANDLE || queue == VK_NULL_HANDLE ||
            decode_complete_semaphore == VK_NULL_HANDLE || drain_fence == VK_NULL_HANDLE) {
            LOGW("PyroWave Vulkan could not drain decode completion semaphore: sync objects unavailable");
            return false;
        }

        const VkPipelineStageFlags wait_stage = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
        VkSubmitInfo submit{
            .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
            .pNext = nullptr,
            .waitSemaphoreCount = 1,
            .pWaitSemaphores = &decode_complete_semaphore,
            .pWaitDstStageMask = &wait_stage,
            .commandBufferCount = 0,
            .pCommandBuffers = nullptr,
            .signalSemaphoreCount = 0,
            .pSignalSemaphores = nullptr,
        };
        VkResult submit_result = VK_ERROR_DEVICE_LOST;
        {
            std::lock_guard<std::mutex> q_lock(queue_mutex);
            submit_result = vkQueueSubmit(queue, 1, &submit, drain_fence);
        }
        if (submit_result != VK_SUCCESS) {
            LOGW("PyroWave Vulkan could not drain decode completion semaphore at queue submit (VkResult=%d)",
                 static_cast<int>(submit_result));
            return false;
        }
        const auto wait_result = vkWaitForFences(device, 1, &drain_fence, VK_TRUE, kGpuWaitTimeoutNs);
        if (wait_result != VK_SUCCESS) {
            LOGW("PyroWave Vulkan could not drain decode completion semaphore at fence wait (VkResult=%d)",
                 static_cast<int>(wait_result));
            return false;
        }
        const auto reset_result = vkResetFences(device, 1, &drain_fence);
        if (reset_result != VK_SUCCESS) {
            LOGW("PyroWave Vulkan could not reset decode drain fence (VkResult=%d)",
                 static_cast<int>(reset_result));
            return false;
        }
        decode_signal_pending = false;
        return true;
    }

    int submit_failure_after_decode(const char *stage, int code = 0, std::size_t size = 0) {
        if (!consume_pending_decode_signal()) {
            LOGW("PyroWave Vulkan decode completion remains pending after %s", stage);
        }
        return submit_failure(stage, code, size);
    }

    bool init_instance() {
        std::lock_guard<std::recursive_mutex> loader_lock(vulkanLoaderMutex());
        loader_result = acquireVulkanLoader(VulkanDriverRole::kPyroWave);
        vk_gipa = loader_result.gipa;
        if (vk_gipa == nullptr || !activateGlobalVolk(loader_result)) {
            LOGW("PyroWave Vulkan setup failed: Vulkan loader unavailable (%s)",
                 loader_result.fallbackReason.c_str());
            return false;
        }
        LOGI("PyroWave Vulkan loader ready source=%s label=\"%s\" fallback=\"%s\" restartRequired=%d epoch=%llu",
             vulkanDriverSourceName(loader_result.source),
             loader_result.sourceLabel.c_str(),
             loader_result.fallbackReason.c_str(),
             loader_result.restartRequired ? 1 : 0,
             static_cast<unsigned long long>(loader_result.configEpoch));
        if (!active_registered) {
            adjustActivePyrowaveDecoders(1);
            active_registered = true;
        }
        app_info = {
            .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
            .pNext = nullptr,
            .pApplicationName = "moonlight-pyrowave",
            .applicationVersion = 1,
            .pEngineName = "moonlight",
            .engineVersion = 1,
            .apiVersion = VK_API_VERSION_1_3,
        };
        instance_extensions = { VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_ANDROID_SURFACE_EXTENSION_NAME };
        if (hdr_mode != 0) {
            if (!has_instance_extension(VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME)) {
                LOGW("PyroWave Vulkan setup failed at instance extension: VK_EXT_swapchain_colorspace unavailable");
                return false;
            }
            instance_extensions.push_back(VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME);
        }
        instance_create_info = {
            .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .pApplicationInfo = &app_info,
            .enabledLayerCount = 0,
            .ppEnabledLayerNames = nullptr,
            .enabledExtensionCount = static_cast<std::uint32_t>(instance_extensions.size()),
            .ppEnabledExtensionNames = instance_extensions.data(),
        };
        const auto result = vkCreateInstance(&instance_create_info, nullptr, &instance);
        if (result != VK_SUCCESS) return log_vulkan_failure("vkCreateInstance", result);
        volkLoadInstance(instance);
        return true;
    }

    bool init_surface() {
        if (window == nullptr || instance == VK_NULL_HANDLE) return false;
        VkAndroidSurfaceCreateInfoKHR surface_info{
            .sType = VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR,
            .pNext = nullptr,
            .flags = 0,
            .window = window,
        };
        const auto result = vkCreateAndroidSurfaceKHR(instance, &surface_info, nullptr, &surface);
        return result == VK_SUCCESS ? true : log_vulkan_failure("vkCreateAndroidSurfaceKHR", result);
    }

    bool choose_device() {
        std::uint32_t count = 0;
        const auto enumerate_result = vkEnumeratePhysicalDevices(instance, &count, nullptr);
        if (enumerate_result != VK_SUCCESS) return log_vulkan_failure("enumerate-physical-devices", enumerate_result);
        if (count == 0) {
            LOGW("PyroWave Vulkan setup failed: no physical devices");
            return false;
        }
        std::vector<VkPhysicalDevice> devices(count);
        const auto devices_result = vkEnumeratePhysicalDevices(instance, &count, devices.data());
        if (devices_result != VK_SUCCESS) return log_vulkan_failure("enumerate-physical-devices-data", devices_result);
        const bool vivid_requested =
            dynamic_hdr_format == DYNAMIC_HDR_FORMAT_VIVID_PQ ||
            dynamic_hdr_format == DYNAMIC_HDR_FORMAT_VIVID_HLG;

        for (auto candidate : devices) {
            VkPhysicalDeviceProperties props{};
            vkGetPhysicalDeviceProperties(candidate, &props);
            if (VK_VERSION_MAJOR(props.apiVersion) < 1 || VK_VERSION_MINOR(props.apiVersion) < 3) continue;
            if (!has_extension(candidate, VK_KHR_SWAPCHAIN_EXTENSION_NAME)) continue;
            const bool hdr_metadata_supported = has_extension(candidate, VK_EXT_HDR_METADATA_EXTENSION_NAME);
            if (vivid_requested &&
                (!has_extension(candidate, VK_HUAWEI_HDR_VIVID_EXTENSION_NAME) || !hdr_metadata_supported)) {
                continue;
            }
            // HDR10/PQ needs VK_EXT_hdr_metadata so supplied static metadata
            // can be applied before presentation. HLG may still present with
            // its HLG colorspace when the host has no mastering metadata; a
            // supplied HLG snapshot is applied only when the extension exists.
            if (hdr_mode == 1 && !hdr_metadata_supported) {
                LOGW("PyroWave HDR10 decoder disabled: VK_EXT_hdr_metadata is unavailable");
                continue;
            }

            std::uint32_t family_count = 0;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &family_count, nullptr);
            std::vector<VkQueueFamilyProperties> families(family_count);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &family_count, families.data());
            for (std::uint32_t i = 0; i < family_count; ++i) {
                if ((families[i].queueFlags & (VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT)) !=
                    (VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT)) continue;
                VkBool32 present = VK_FALSE;
                if (vkGetPhysicalDeviceSurfaceSupportKHR(candidate, i, surface, &present) != VK_SUCCESS || !present) continue;
                physical_device = candidate;
                queue_family = i;
                queue_timestamp_valid_bits = families[i].timestampValidBits;
                break;
            }
            if (physical_device != VK_NULL_HANDLE) break;
        }
        if (physical_device == VK_NULL_HANDLE) return false;

        vkGetPhysicalDeviceMemoryProperties(physical_device, &memory_properties);
        VkPhysicalDeviceProperties dev_props{};
        vkGetPhysicalDeviceProperties(physical_device, &dev_props);
        gpu_name = dev_props.deviceName;
        driver_props = queryVulkanDriverProps(
            physical_device,
            std::min<uint32_t>(dev_props.apiVersion, VK_API_VERSION_1_3),
            vk_gipa,
            instance);
        LOGI("PyroWave Vulkan selected GPU=\"%s\" driverName=\"%s\" driverInfo=\"%s\" "
             "apiVer=%u.%u.%u driverVer=0x%x source=%s",
             gpu_name.c_str(),
             driver_props.driverName.c_str(),
             driver_props.driverInfo.c_str(),
             VK_VERSION_MAJOR(dev_props.apiVersion),
             VK_VERSION_MINOR(dev_props.apiVersion),
             VK_VERSION_PATCH(dev_props.apiVersion),
             dev_props.driverVersion,
             vulkanDriverSourceName(loader_result.source));
        if (queue_timestamp_valid_bits > 0 && dev_props.limits.timestampPeriod > 0.0F) {
            timestamp_queries_supported = true;
            timestamp_period_ns = dev_props.limits.timestampPeriod;
        } else {
            timestamp_queries_supported = false;
            timestamp_period_ns = 0.0F;
        }
        VkPhysicalDeviceSubgroupProperties subgroup_props{};
        subgroup_props.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES;
        VkPhysicalDeviceSubgroupSizeControlProperties subgroup_size_props{};
        subgroup_size_props.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_SIZE_CONTROL_PROPERTIES;
        subgroup_props.pNext = &subgroup_size_props;
        VkPhysicalDeviceProperties2 props2{};
        props2.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
        props2.pNext = &subgroup_props;
        vkGetPhysicalDeviceProperties2(physical_device, &props2);

        VkPhysicalDeviceFeatures2 supported{};
        supported.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
        VkPhysicalDeviceVulkan13Features supported13{};
        VkPhysicalDeviceVulkan12Features supported12{};
        supported12.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;
        supported13.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;
        supported.pNext = &supported12;
        supported12.pNext = &supported13;
        VkPhysicalDeviceHdrVividFeaturesHUAWEI supported_vivid{};
        supported_vivid.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_HDR_VIVID_FEATURES_HUAWEI;
        const bool vivid_extension_supported =
            (dynamic_hdr_format == DYNAMIC_HDR_FORMAT_VIVID_PQ || dynamic_hdr_format == DYNAMIC_HDR_FORMAT_VIVID_HLG) && hdr_mode != 0 &&
            dynamic_presentation != moonlight::pyrowave::dynamic_hdr_presentation::application_mapped &&
            has_extension(physical_device, VK_HUAWEI_HDR_VIVID_EXTENSION_NAME) &&
            has_extension(physical_device, VK_EXT_HDR_METADATA_EXTENSION_NAME);
        if (vivid_extension_supported) supported13.pNext = &supported_vivid;
        vkGetPhysicalDeviceFeatures2(physical_device, &supported);
        if (vivid_requested && (!vivid_extension_supported || !supported_vivid.hdrVivid)) {
            LOGW("PyroWave native Vivid requested but VK_HUAWEI_hdr_vivid/hdrVivid is unavailable");
            return false;
        }
        if (!supported13.subgroupSizeControl) {
            LOGW("PyroWave GPU decoder disabled: subgroup size control is unavailable");
            return false;
        }

        ext_fmt_supported = supported.features.shaderStorageImageExtendedFormats == VK_TRUE;
        enabled_features = {};
        enabled_features.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
        enabled_features.features.shaderInt16 = supported.features.shaderInt16;
        enabled_features.features.shaderStorageImageWriteWithoutFormat = supported.features.shaderStorageImageWriteWithoutFormat;
        enabled_features.features.shaderStorageImageExtendedFormats = ext_fmt_supported ? VK_TRUE : VK_FALSE;
        ext_fmt_enabled = enabled_features.features.shaderStorageImageExtendedFormats == VK_TRUE;
        enabled_vulkan12_features = {};
        enabled_vulkan12_features.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;
        enabled_vulkan12_features.storageBuffer8BitAccess = supported12.storageBuffer8BitAccess;
        enabled_vulkan12_features.shaderFloat16 = supported12.shaderFloat16;
        enabled_vulkan12_features.shaderInt8 = supported12.shaderInt8;
        enabled_vulkan12_features.timelineSemaphore = supported12.timelineSemaphore;
        enabled_vulkan13_features = {};
        enabled_vulkan13_features.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;
        enabled_vulkan13_features.subgroupSizeControl = VK_TRUE;
        enabled_vulkan13_features.computeFullSubgroups = supported13.computeFullSubgroups;
        enabled_vulkan13_features.synchronization2 = supported13.synchronization2;
        enabled_vulkan13_features.maintenance4 = supported13.maintenance4;
        enabled_features.pNext = &enabled_vulkan12_features;
        enabled_vulkan12_features.pNext = &enabled_vulkan13_features;

        zerofg_caps = {};
        zerofg_caps.effectiveApiVersion = std::min<uint32_t>(dev_props.apiVersion, VK_API_VERSION_1_3);
        zerofg_caps.synchronization2Enabled = enabled_vulkan13_features.synchronization2 == VK_TRUE;
        zerofg_caps.shaderStorageImageExtendedFormatsEnabled = ext_fmt_enabled;
        zerofg_caps.shaderFloat16Supported = supported12.shaderFloat16 == VK_TRUE;
        zerofg_caps.shaderFloat16Enabled = enabled_vulkan12_features.shaderFloat16 == VK_TRUE;
        zerofg_caps.subgroupProps = subgroup_props;
        zerofg_caps.subgroupSizeControlProps = subgroup_size_props;
        zerofg_caps.subgroupSizeControlSupported = supported13.subgroupSizeControl == VK_TRUE;
        zerofg_caps.subgroupSizeControlEnabled = enabled_vulkan13_features.subgroupSizeControl == VK_TRUE;
        zerofg_caps.computeFullSubgroupsSupported = supported13.computeFullSubgroups == VK_TRUE;
        zerofg_caps.computeFullSubgroupsEnabled = enabled_vulkan13_features.computeFullSubgroups == VK_TRUE;
        zerofg_caps.maintenance4Supported = supported13.maintenance4 == VK_TRUE;
        zerofg_caps.maintenance4Enabled = enabled_vulkan13_features.maintenance4 == VK_TRUE;

        if (!ext_fmt_enabled) {
            LOGW("PyroWave ZeroFG disabled: shaderStorageImageExtendedFormats is unsupported; falling back to direct output");
        }
        vivid_native_supported = vivid_extension_supported && supported_vivid.hdrVivid;
        enabled_vivid_features = {};
        enabled_vivid_features.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_HDR_VIVID_FEATURES_HUAWEI;
        if (vivid_native_supported) {
            enabled_vivid_features.hdrVivid = VK_TRUE;
            enabled_vulkan13_features.pNext = &enabled_vivid_features;
        }

        queue_create_info = {
            .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .queueFamilyIndex = queue_family,
            .queueCount = 1,
            .pQueuePriorities = &queue_priority,
        };
        device_extensions = { VK_KHR_SWAPCHAIN_EXTENSION_NAME };
        if (has_extension(physical_device, VK_EXT_HDR_METADATA_EXTENSION_NAME)) {
            device_extensions.push_back(VK_EXT_HDR_METADATA_EXTENSION_NAME);
        }
        if (vivid_native_supported) device_extensions.push_back(VK_HUAWEI_HDR_VIVID_EXTENSION_NAME);
        device_create_info = {
            .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
            .pNext = &enabled_features,
            .flags = 0,
            .queueCreateInfoCount = 1,
            .pQueueCreateInfos = &queue_create_info,
            .enabledLayerCount = 0,
            .ppEnabledLayerNames = nullptr,
            .enabledExtensionCount = static_cast<std::uint32_t>(device_extensions.size()),
            .ppEnabledExtensionNames = device_extensions.data(),
            .pEnabledFeatures = nullptr,
        };
        const auto create_device_result = vkCreateDevice(physical_device, &device_create_info, nullptr, &device);
        if (vivid_native_supported &&
            (create_device_result == VK_ERROR_FEATURE_NOT_PRESENT || create_device_result == VK_ERROR_EXTENSION_NOT_PRESENT)) {
            LOGW("PyroWave Vivid feature was reported but could not be enabled (VkResult=%d)",
                 static_cast<int>(create_device_result));
            return false;
        }
        if (create_device_result != VK_SUCCESS) return log_vulkan_failure("vkCreateDevice", create_device_result);
        volkLoadDeviceTable(&device_table, device);
        volkLoadDevice(device);
        if (has_extension(physical_device, VK_EXT_HDR_METADATA_EXTENSION_NAME)) {
            set_hdr_metadata = reinterpret_cast<PFN_vkSetHdrMetadataEXT>(
                vkGetDeviceProcAddr(device, "vkSetHdrMetadataEXT"));
        }
        if (hdr_mode == 1 && set_hdr_metadata == nullptr) {
            LOGW("PyroWave HDR10 decoder disabled: vkSetHdrMetadataEXT is unavailable");
            return false;
        }
        if (dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::native_vivid &&
            (!vivid_native_supported || set_hdr_metadata == nullptr)) {
            LOGW("PyroWave native Vivid consumer is unavailable after Surface recreation");
            return false;
        }
        vkGetDeviceQueue(device, queue_family, 0, &queue);
        queue_info = { queue, queue_family, 0 };

        pyrowave_device_create_info pyro_info{
            .GetInstanceProcAddr = vk_gipa,
            .instance = instance,
            .physical_device = physical_device,
            .device = device,
            .instance_create_info = &instance_create_info,
            .device_create_info = &device_create_info,
            .queue_info = &queue_info,
            .queue_info_count = 1,
            .queue_lock_callback = &impl::pyrowave_queue_lock,
            .queue_unlock_callback = &impl::pyrowave_queue_unlock,
            .userdata = this,
        };
        const auto pyro_result = api.create_device(&pyro_info, &pyrowave_device_handle);
        const auto queue_result = pyrowave_device_handle == nullptr
            ? PYROWAVE_ERROR_GENERIC
            : api.set_queue_type(pyrowave_device_handle, VK_QUEUE_GRAPHICS_BIT);
        if (pyro_result != PYROWAVE_SUCCESS || pyrowave_device_handle == nullptr ||
            queue_result != PYROWAVE_SUCCESS) {
            LOGW("PyroWave Vulkan setup failed at PyroWave device/queue (device=%d queue=%d null=%d)",
                 static_cast<int>(pyro_result), static_cast<int>(queue_result),
                 pyrowave_device_handle == nullptr ? 1 : 0);
            return false;
        }
        // These planes live on the same VkDevice; Linux DRM external-memory
        // support is not required for an Android Surface decoder.
        fragment_path = api.prefers_fragment_path(pyrowave_device_handle);
        return true;
    }

    bool create_command_objects() {
        VkCommandPoolCreateInfo pool_info{
            .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
            .pNext = nullptr,
            .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT,
            .queueFamilyIndex = queue_family,
        };
        const auto pool_result = vkCreateCommandPool(device, &pool_info, nullptr, &command_pool);
        if (pool_result != VK_SUCCESS) return log_vulkan_failure("vkCreateCommandPool", pool_result);
        VkCommandBufferAllocateInfo allocate_info{
            .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
            .pNext = nullptr,
            .commandPool = command_pool,
            .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
            .commandBufferCount = 1,
        };
        const auto allocate_result = vkAllocateCommandBuffers(device, &allocate_info, &command_buffer);
        if (allocate_result != VK_SUCCESS) return log_vulkan_failure("vkAllocateCommandBuffers", allocate_result);
        const auto convert_cmd_result = vkAllocateCommandBuffers(device, &allocate_info, &convert_cmd);
        if (convert_cmd_result != VK_SUCCESS) return log_vulkan_failure("vkAllocateCommandBuffers(convert)", convert_cmd_result);
        VkFenceCreateInfo fence_info{ .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO };
        VkSemaphoreCreateInfo semaphore_info{ .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO };
        const auto submit_fence_result = vkCreateFence(device, &fence_info, nullptr, &submit_fence);
        if (submit_fence_result != VK_SUCCESS) return log_vulkan_failure("vkCreateFence(submit)", submit_fence_result);
        const auto convert_fence_result = vkCreateFence(device, &fence_info, nullptr, &convert_done_fence);
        if (convert_fence_result != VK_SUCCESS) return log_vulkan_failure("vkCreateFence(convert)", convert_fence_result);
        const auto drain_fence_result = vkCreateFence(device, &fence_info, nullptr, &drain_fence);
        if (drain_fence_result != VK_SUCCESS) return log_vulkan_failure("vkCreateFence(drain)", drain_fence_result);
        const auto acquire_semaphore_result = vkCreateSemaphore(device, &semaphore_info, nullptr, &acquire_semaphore);
        if (acquire_semaphore_result != VK_SUCCESS) {
            return log_vulkan_failure("vkCreateSemaphore(acquire)", acquire_semaphore_result);
        }
        const auto decode_semaphore_result = vkCreateSemaphore(device, &semaphore_info, nullptr, &decode_complete_semaphore);
        if (decode_semaphore_result != VK_SUCCESS) {
            return log_vulkan_failure("vkCreateSemaphore(decode-complete)", decode_semaphore_result);
        }
        for (std::size_t i = 0; i < frame_slots.size(); ++i) {
            auto &slot = frame_slots[i];
            slot = {};
            slot.query_slot = static_cast<std::uint32_t>(i);
            if (vkAllocateCommandBuffers(device, &allocate_info, &slot.cmd) != VK_SUCCESS) {
                return log_vulkan_failure("vkAllocateCommandBuffers(slot)", VK_ERROR_OUT_OF_HOST_MEMORY);
            }
            if (vkCreateFence(device, &fence_info, nullptr, &slot.fence) != VK_SUCCESS) {
                return log_vulkan_failure("vkCreateFence(slot)", VK_ERROR_OUT_OF_HOST_MEMORY);
            }
            if (vkCreateSemaphore(device, &semaphore_info, nullptr, &slot.acquire_sem) != VK_SUCCESS) {
                return log_vulkan_failure("vkCreateSemaphore(slot-acquire)", VK_ERROR_OUT_OF_HOST_MEMORY);
            }
            if (vkCreateSemaphore(device, &semaphore_info, nullptr, &slot.render_done_sem) != VK_SUCCESS) {
                return log_vulkan_failure("vkCreateSemaphore(slot-render-done)", VK_ERROR_OUT_OF_HOST_MEMORY);
            }
        }
        if (timestamp_queries_supported) {
            VkQueryPoolCreateInfo conv_qp{
                .sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO,
                .pNext = nullptr,
                .flags = 0,
                .queryType = VK_QUERY_TYPE_TIMESTAMP,
                .queryCount = 2u,
                .pipelineStatistics = 0,
            };
            if (vkCreateQueryPool(device, &conv_qp, nullptr, &convert_query_pool) != VK_SUCCESS) {
                convert_query_pool = VK_NULL_HANDLE;
            }
            VkQueryPoolCreateInfo frame_qp{
                .sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO,
                .pNext = nullptr,
                .flags = 0,
                .queryType = VK_QUERY_TYPE_TIMESTAMP,
                .queryCount = kZeroFgFrameContextCount * 2u,
                .pipelineStatistics = 0,
            };
            if (vkCreateQueryPool(device, &frame_qp, nullptr, &frame_query_pool) != VK_SUCCESS) {
                frame_query_pool = VK_NULL_HANDLE;
            }
            if (convert_query_pool == VK_NULL_HANDLE && frame_query_pool == VK_NULL_HANDLE) {
                timestamp_queries_supported = false;
            }
        }
        return true;
    }

    bool apply_hdr_metadata(const moonlight::pyrowave::dynamic_hdr_payload& vivid = {}) {
        if (hdr_mode == 0 || !hdr_snapshot.enabled || !hdr_snapshot.valid) return vivid.size == 0;
        if (swapchain == VK_NULL_HANDLE) return false;
        if (set_hdr_metadata == nullptr) {
            // HLG can still be presented through its HLG swapchain colorspace
            // when the optional static-metadata extension is unavailable.
            // HDR10/PQ is rejected during device preflight instead.
            if (hdr_mode == 2) {
                if (!hdr_metadata_extension_missing_logged) {
                    LOGW("PyroWave HLG presentation is continuing without VK_EXT_hdr_metadata");
                    hdr_metadata_extension_missing_logged = true;
                }
                return true;
            }
            return false;
        }

        const bool application_mapped = dynamic_frame_applied &&
            dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::application_mapped;
        // The helper validates and submits only to the live swapchain passed
        // here. The Vivid view is borrowed from this submit, never cached.
        return moonlight::pyrowave::apply_swapchain_hdr_metadata(
            device, swapchain, set_hdr_metadata, hdr_snapshot.metadata,
            application_mapped, target_peak_nits, vivid.data, vivid.size);
    }

    bool set_hdr_metadata_snapshot(bool enabled, const std::uint8_t *bytes, std::size_t length) {
        const auto previous = hdr_snapshot;
        const auto update = hdr_snapshot.update(enabled, bytes, length);
        if (update == moonlight::pyrowave::hdr_snapshot_update::cleared) {
            hdr_metadata_missing_logged = false;
            hdr_metadata_invalid_logged = false;
            dynamic_frame_applied = false;
            return true;
        }
        if (update == moonlight::pyrowave::hdr_snapshot_update::invalid) {
            if (!hdr_metadata_invalid_logged) {
                LOGW("PyroWave HDR metadata rejected: invalid Sunshine SS_HDR_METADATA (mode=%d size=%zu); keeping valid snapshot",
                     hdr_mode, length);
                hdr_metadata_invalid_logged = true;
            }
        } else if (update == moonlight::pyrowave::hdr_snapshot_update::accepted) {
            hdr_metadata_invalid_logged = false;
        }
        if (!hdr_snapshot.valid) {
            if (hdr_mode != 0 && !hdr_metadata_missing_logged) {
                LOGW("PyroWave HDR mode %d running without Sunshine static HDR metadata; "
                     "presenting degraded HDR colorspace", hdr_mode);
                hdr_metadata_missing_logged = true;
            }
            return true;
        }
        hdr_metadata_missing_logged = false;
        if (swapchain == VK_NULL_HANDLE) return true;
        const auto applied = apply_hdr_metadata();
        if (!applied) {
            hdr_snapshot = previous;
            LOGW("PyroWave HDR metadata could not be applied to the current swapchain (mode=%d)", hdr_mode);
        }
        return applied;
    }

    std::uint32_t compute_max_in_flight(std::uint32_t actual_imgs, std::uint32_t active_mult) const {
        const std::uint32_t raw_headroom = (actual_imgs > raw_min_image_count)
            ? (actual_imgs - raw_min_image_count)
            : 1u;
        std::uint32_t limit = std::max<std::uint32_t>(2u, raw_headroom);
        if (swapchain_present_mode == VK_PRESENT_MODE_FIFO_KHR) {
            limit = std::max<std::uint32_t>(
                2u,
                std::min<std::uint32_t>(
                    raw_headroom,
                    std::max<std::uint32_t>(4u, active_mult + 2u)));
        }
        return limit;
    }

    bool create_swapchain() {
        std::uint32_t format_count = 0;
        const auto format_result = vkGetPhysicalDeviceSurfaceFormatsKHR(physical_device, surface, &format_count, nullptr);
        if (format_result != VK_SUCCESS) return log_vulkan_failure("surface-formats", format_result);
        if (format_count == 0) {
            LOGW("PyroWave Vulkan setup failed: Surface exposes no formats");
            return false;
        }
        std::vector<VkSurfaceFormatKHR> formats(format_count);
        const auto formats_result = vkGetPhysicalDeviceSurfaceFormatsKHR(physical_device, surface, &format_count, formats.data());
        if (formats_result != VK_SUCCESS) return log_vulkan_failure("surface-formats-data", formats_result);
        const bool hdr = hdr_mode != 0;
        const VkFormat preferred_hdr = VK_FORMAT_A2B10G10R10_UNORM_PACK32;
        const VkColorSpaceKHR hdr_space = hdr_mode == 2
            ? VK_COLOR_SPACE_HDR10_HLG_EXT
            : VK_COLOR_SPACE_HDR10_ST2084_EXT;
        VkSurfaceFormatKHR selected{};
        bool hdr_ds_override = false;
        if (hdr) {
            auto it = std::find_if(formats.begin(), formats.end(), [&](const auto &f) {
                return f.format == preferred_hdr && f.colorSpace == hdr_space;
            });
            if (it == formats.end()) {
                char prop_val[PROP_VALUE_MAX]{};
                const int prop_len = __system_property_get("debug.moonlight.fg_hdr_ds_override", prop_val);
                const bool allow_override = prop_len <= 0 || !(prop_val[0] == '0' && prop_val[1] == '\0');
                if (allow_override) {
                    it = std::find_if(formats.begin(), formats.end(), [&](const auto &f) {
                        return f.format == preferred_hdr &&
                               f.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
                    });
                    if (it != formats.end()) {
                        hdr_ds_override = true;
                        LOGI("PyroWave HDR swapchain fallback: selected fmt=%d/cs=%d with ANativeWindow dataspace override",
                             static_cast<int>(it->format), static_cast<int>(it->colorSpace));
                    }
                }
            }
            if (it == formats.end()) {
                LOGW("PyroWave Vulkan setup failed: HDR Surface format/colorspace unavailable");
                return false;
            }
            selected = *it;
        } else {
            auto it = std::find_if(formats.begin(), formats.end(), [](const auto &f) {
                return f.format == VK_FORMAT_R8G8B8A8_UNORM && f.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
            });
            // The conversion shader declares an rgba8 storage image. Do not
            // silently accept BGRA8 (or an arbitrary first format), because
            // that either fails image-view creation or swaps red/blue.
            if (it == formats.end()) {
                LOGW("PyroWave Vulkan setup failed: RGBA8 sRGB Surface format unavailable");
                return false;
            }
            selected = *it;
        }
        VkFormatProperties format_properties{};
        vkGetPhysicalDeviceFormatProperties(physical_device, selected.format, &format_properties);
        if ((format_properties.optimalTilingFeatures & VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT) == 0) {
            LOGW("PyroWave GPU decoder disabled: selected Surface format lacks storage-image support");
            return false;
        }
        VkSurfaceCapabilitiesKHR caps{};
        const auto caps_result = vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physical_device, surface, &caps);
        if (caps_result != VK_SUCCESS) return log_vulkan_failure("surface-capabilities", caps_result);
        if ((caps.supportedUsageFlags & VK_IMAGE_USAGE_STORAGE_BIT) == 0) {
            LOGW("PyroWave GPU decoder disabled: Surface swapchain has no storage-image usage");
            return false;
        }
        VkExtent2D extent = caps.currentExtent;
        if (extent.width == std::numeric_limits<std::uint32_t>::max()) {
            extent.width = std::clamp<std::uint32_t>(static_cast<std::uint32_t>(width), caps.minImageExtent.width, caps.maxImageExtent.width);
            extent.height = std::clamp<std::uint32_t>(static_cast<std::uint32_t>(height), caps.minImageExtent.height, caps.maxImageExtent.height);
        }
        std::uint32_t image_count = std::max(2u, caps.minImageCount);
        raw_min_image_count = caps.minImageCount;
        const bool hdr_mode_active = hdr_mode != 0;
        const SharedZeroFgConfig shared = readSharedZeroFgConfig();
        applied_sdr_present_mode = shared.sdrSwapchainMode;
        applied_hdr_present_mode = shared.hdrSwapchainMode;
        applied_multiplier_mode = shared.multiplierMode;
        applied_config_epoch = getSharedConfigEpoch();
        const bool zerofg_wanted =
            framegen_requested.load(std::memory_order_acquire) &&
            shared.backend == static_cast<int32_t>(Backend::kZeroFg) &&
            dynamic_presentation != moonlight::pyrowave::dynamic_hdr_presentation::native_vivid;
        if (zerofg_wanted) {
            image_count = caps.minImageCount + 6u;
        }
        if (caps.maxImageCount != 0) image_count = std::min(image_count, caps.maxImageCount);

        VkImageUsageFlags image_usage = VK_IMAGE_USAGE_STORAGE_BIT;
        swapchain_supports_storage = true;
        swapchain_supports_transfer_dst =
            (caps.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_DST_BIT) != 0;
        if (swapchain_supports_transfer_dst) {
            image_usage |= VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        } else if (zerofg_wanted) {
            LOGW("PyroWave ZeroFG: swapchain lacks VK_IMAGE_USAGE_TRANSFER_DST_BIT; falling back to direct output");
        }

        std::uint32_t present_mode_count = 0;
        std::vector<VkPresentModeKHR> present_modes;
        if (vkGetPhysicalDeviceSurfacePresentModesKHR(physical_device, surface, &present_mode_count, nullptr) == VK_SUCCESS &&
            present_mode_count > 0) {
            present_modes.resize(present_mode_count);
            vkGetPhysicalDeviceSurfacePresentModesKHR(physical_device, surface, &present_mode_count, present_modes.data());
        }
        auto has_present_mode = [&](VkPresentModeKHR mode) {
            return std::find(present_modes.begin(), present_modes.end(), mode) != present_modes.end();
        };
        const int32_t configured_mode = hdr_mode_active
            ? shared.hdrSwapchainMode
            : shared.sdrSwapchainMode;
        VkPresentModeKHR chosen_present_mode = VK_PRESENT_MODE_FIFO_KHR;
        if (configured_mode == kSwapchainModeMailbox && has_present_mode(VK_PRESENT_MODE_MAILBOX_KHR)) {
            chosen_present_mode = VK_PRESENT_MODE_MAILBOX_KHR;
        } else if (configured_mode == kSwapchainModeMailbox && !has_present_mode(VK_PRESENT_MODE_MAILBOX_KHR)) {
            LOGI("PyroWave Vulkan: MAILBOX unsupported for %s; falling back to FIFO",
                 hdr_mode_active ? "HDR" : "SDR");
        }

        VkSurfaceTransformFlagBitsKHR pre_transform = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
        if ((caps.supportedTransforms & VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR) == 0) {
            // The conversion shader writes upright frames and does not apply
            // app-side pre-rotation. Prefer letting the compositor rotate the
            // window; only follow currentTransform when the driver rejects
            // identity preTransform entirely.
            pre_transform = caps.currentTransform;
            if (pre_transform != VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR) {
                LOGW("PyroWave Vulkan: identity preTransform unavailable (transform=%u); presentation may rotate",
                     static_cast<unsigned>(pre_transform));
            }
        }
        const VkCompositeAlphaFlagBitsKHR composite_alpha =
            (caps.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                ? VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR
                : (caps.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR)
                    ? VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR
                    : VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR;
        VkSwapchainCreateInfoKHR swap_info{
            .sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR,
            .pNext = nullptr,
            .flags = 0,
            .surface = surface,
            .minImageCount = image_count,
            .imageFormat = selected.format,
            .imageColorSpace = selected.colorSpace,
            .imageExtent = extent,
            .imageArrayLayers = 1,
            .imageUsage = image_usage,
            .imageSharingMode = VK_SHARING_MODE_EXCLUSIVE,
            .queueFamilyIndexCount = 0,
            .pQueueFamilyIndices = nullptr,
            .preTransform = pre_transform,
            .compositeAlpha = composite_alpha,
            .presentMode = chosen_present_mode,
            .clipped = VK_TRUE,
            .oldSwapchain = VK_NULL_HANDLE,
        };
        const auto swapchain_result = vkCreateSwapchainKHR(device, &swap_info, nullptr, &swapchain);
        if (swapchain_result != VK_SUCCESS) return log_vulkan_failure("vkCreateSwapchainKHR", swapchain_result);
        if (hdr_ds_override) {
            const int32_t hdr_ds = hdr_mode == 2
                ? static_cast<int32_t>(ADATASPACE_BT2020_HLG)
                : static_cast<int32_t>(ADATASPACE_BT2020_PQ);
            const int32_t ds_rc = ANativeWindow_setBuffersDataSpace(window, hdr_ds);
            if (ds_rc != 0) {
                LOGW("PyroWave HDR swapchain override failed: ANativeWindow_setBuffersDataSpace(0x%x) rc=%d",
                     static_cast<unsigned>(hdr_ds), ds_rc);
                vkDestroySwapchainKHR(device, swapchain, nullptr);
                swapchain = VK_NULL_HANDLE;
                return false;
            }
            LOGI("PyroWave HDR swapchain override active: dataspace=0x%x dsRc=0",
                 static_cast<unsigned>(hdr_ds));
        }
        swapchain_format = selected.format;
        swapchain_color_space = selected.colorSpace;
        swapchain_extent = extent;
        swapchain_present_mode = chosen_present_mode;
        swapchain_needs_recreate.store(false, std::memory_order_release);
        active_swapchain_epoch.fetch_add(1, std::memory_order_acq_rel);
        std::uint32_t count = 0;
        const auto image_count_result = vkGetSwapchainImagesKHR(device, swapchain, &count, nullptr);
        if (image_count_result != VK_SUCCESS) return log_vulkan_failure("swapchain-images", image_count_result);
        if (count == 0) {
            LOGW("PyroWave Vulkan setup failed: swapchain has no images");
            return false;
        }
        swapchain_images.resize(count);
        const auto images_result = vkGetSwapchainImagesKHR(device, swapchain, &count, swapchain_images.data());
        if (images_result != VK_SUCCESS) return log_vulkan_failure("swapchain-images-data", images_result);
        swapchain_views.resize(count);
        for (std::uint32_t i = 0; i < count; ++i) {
            VkImageViewCreateInfo view_info{
                .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
                .pNext = nullptr,
                .flags = 0,
                .image = swapchain_images[i],
                .viewType = VK_IMAGE_VIEW_TYPE_2D,
                .format = swapchain_format,
                .components = { VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY,
                                VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY },
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
            };
            const auto view_result = vkCreateImageView(device, &view_info, nullptr, &swapchain_views[i]);
            if (view_result != VK_SUCCESS) return log_vulkan_failure("vkCreateImageView(swapchain)", view_result);
        }
        const std::uint32_t active_mult = static_cast<std::uint32_t>(
            std::max(1, activeMultiplierForMode(applied_multiplier_mode)));
        max_in_flight.store(compute_max_in_flight(count, active_mult), std::memory_order_release);
        swapchain_hdr_metadata_applied = apply_hdr_metadata();
        return swapchain_hdr_metadata_applied;
    }

    bool create_planes() {
        const bool high_precision = hdr_mode != 0;
        const VkFormat format = high_precision ? VK_FORMAT_R16_UNORM : VK_FORMAT_R8_UNORM;
        VkFormatProperties properties{};
        vkGetPhysicalDeviceFormatProperties(physical_device, format, &properties);
        constexpr VkFormatFeatureFlags required_features = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
            VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT |
            VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT | VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT;
        if ((properties.optimalTilingFeatures & required_features) != required_features) {
            LOGW("PyroWave Vulkan plane format %d lacks required features (available=0x%x, required=0x%x)",
                 static_cast<int>(format), properties.optimalTilingFeatures, required_features);
            return false;
        }
        for (std::size_t i = 0; i < planes.size(); ++i) {
            const std::uint32_t w = static_cast<std::uint32_t>(i == 0 ? width : width / 2);
            const std::uint32_t h = static_cast<std::uint32_t>(i == 0 ? height : height / 2);
            VkImageCreateInfo image_info{
                .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
                .pNext = nullptr,
                .flags = 0,
                .imageType = VK_IMAGE_TYPE_2D,
                .format = format,
                .extent = { w, h, 1 },
                .mipLevels = 1,
                .arrayLayers = 1,
                .samples = VK_SAMPLE_COUNT_1_BIT,
                .tiling = VK_IMAGE_TILING_OPTIMAL,
                .usage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
                .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
                .queueFamilyIndexCount = 0,
                .pQueueFamilyIndices = nullptr,
                .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
            };
            const auto image_result = vkCreateImage(device, &image_info, nullptr, &planes[i].image);
            if (image_result != VK_SUCCESS) return log_vulkan_failure("vkCreateImage(plane)", image_result);
            VkMemoryRequirements requirements{};
            vkGetImageMemoryRequirements(device, planes[i].image, &requirements);
            const std::uint32_t memory_type = find_memory_type(memory_properties, requirements.memoryTypeBits,
                                                               VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            if (memory_type == std::numeric_limits<std::uint32_t>::max()) {
                LOGW("PyroWave Vulkan setup failed: no memory type for plane %zu", i);
                return false;
            }
            VkMemoryAllocateInfo allocation{
                .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
                .pNext = nullptr,
                .allocationSize = requirements.size,
                .memoryTypeIndex = memory_type,
            };
            const auto memory_result = vkAllocateMemory(device, &allocation, nullptr, &planes[i].memory);
            if (memory_result != VK_SUCCESS) return log_vulkan_failure("vkAllocateMemory(plane)", memory_result);
            const auto bind_result = vkBindImageMemory(device, planes[i].image, planes[i].memory, 0);
            if (bind_result != VK_SUCCESS) return log_vulkan_failure("vkBindImageMemory(plane)", bind_result);
            VkImageViewCreateInfo view_info{
                .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
                .pNext = nullptr,
                .flags = 0,
                .image = planes[i].image,
                .viewType = VK_IMAGE_VIEW_TYPE_2D,
                .format = format,
                .components = { VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY,
                                VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY },
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
            };
            const auto view_result = vkCreateImageView(device, &view_info, nullptr, &planes[i].view);
            if (view_result != VK_SUCCESS) return log_vulkan_failure("vkCreateImageView(plane)", view_result);
            plane_views[i] = {
                .image = planes[i].image,
                .width = w,
                .height = h,
                .image_format = format,
                .view_format = format,
                .mip_level = 0,
                .layer = 0,
                .aspect = VK_IMAGE_ASPECT_COLOR_BIT,
                .swizzle = VK_COMPONENT_SWIZZLE_IDENTITY,
                .layout = VK_IMAGE_LAYOUT_GENERAL,
            };
        }

        VkCommandBufferBeginInfo begin_info{
            .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
            .pNext = nullptr,
            .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
            .pInheritanceInfo = nullptr,
        };
        const auto reset_command_result = vkResetCommandBuffer(command_buffer, 0);
        if (reset_command_result != VK_SUCCESS) {
            return log_vulkan_failure("vkResetCommandBuffer(planes)", reset_command_result);
        }
        const auto begin_result = vkBeginCommandBuffer(command_buffer, &begin_info);
        if (begin_result != VK_SUCCESS) return log_vulkan_failure("vkBeginCommandBuffer(planes)", begin_result);
        const VkAccessFlags plane_write_access = fragment_path
            ? VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
            : VK_ACCESS_SHADER_WRITE_BIT;
        const VkPipelineStageFlags plane_write_stage = fragment_path
            ? VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
            : VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        std::array<VkImageMemoryBarrier, 3> barriers{};
        for (std::size_t i = 0; i < planes.size(); ++i) {
            barriers[i] = {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .pNext = nullptr,
                .srcAccessMask = 0,
                .dstAccessMask = plane_write_access,
                .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = planes[i].image,
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
            };
        }
        vkCmdPipelineBarrier(command_buffer, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                             plane_write_stage, 0, 0, nullptr, 0, nullptr,
                             static_cast<std::uint32_t>(barriers.size()), barriers.data());
        const auto end_result = vkEndCommandBuffer(command_buffer);
        if (end_result != VK_SUCCESS) return log_vulkan_failure("vkEndCommandBuffer(planes)", end_result);
        VkSubmitInfo submit{ .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1,
                             .pCommandBuffers = &command_buffer };
        const auto queue_result = [&]() {
            std::lock_guard<std::mutex> q_lock(queue_mutex);
            return vkQueueSubmit(queue, 1, &submit, submit_fence);
        }();
        if (queue_result != VK_SUCCESS) return log_vulkan_failure("vkQueueSubmit(planes)", queue_result);
        const auto fence_result = vkWaitForFences(device, 1, &submit_fence, VK_TRUE, kGpuWaitTimeoutNs);
        if (fence_result != VK_SUCCESS) return log_vulkan_failure("vkWaitForFences(planes)", fence_result);
        const auto reset_result = vkResetFences(device, 1, &submit_fence);
        if (reset_result != VK_SUCCESS) return log_vulkan_failure("vkResetFences(planes)", reset_result);
        return true;
    }

    bool create_mapping_buffer() {
        VkBufferCreateInfo info{.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO,
            .size = sizeof(moonlight::pyrowave::dynamic_hdr_mapping),
            .usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, .sharingMode = VK_SHARING_MODE_EXCLUSIVE};
        auto result = vkCreateBuffer(device, &info, nullptr, &mapping_buffer);
        if (result != VK_SUCCESS) return log_vulkan_failure("vkCreateBuffer(HDR mapping)", result);
        VkMemoryRequirements requirements{};
        vkGetBufferMemoryRequirements(device, mapping_buffer, &requirements);
        std::uint32_t type = UINT32_MAX;
        for (std::uint32_t i = 0; i < memory_properties.memoryTypeCount; ++i) {
            const auto flags = memory_properties.memoryTypes[i].propertyFlags;
            if ((requirements.memoryTypeBits & (1U << i)) == 0 ||
                (flags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) == 0) continue;
            type = i;
            if ((flags & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0) break;
        }
        if (type == UINT32_MAX) return false;
        mapping_coherent = (memory_properties.memoryTypes[type].propertyFlags &
                            VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0;
        VkMemoryAllocateInfo allocation{.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
            .allocationSize = requirements.size, .memoryTypeIndex = type};
        result = vkAllocateMemory(device, &allocation, nullptr, &mapping_memory);
        if (result != VK_SUCCESS) return log_vulkan_failure("vkAllocateMemory(HDR mapping)", result);
        result = vkBindBufferMemory(device, mapping_buffer, mapping_memory, 0);
        if (result != VK_SUCCESS) return log_vulkan_failure("vkBindBufferMemory(HDR mapping)", result);
        result = vkMapMemory(device, mapping_memory, 0, VK_WHOLE_SIZE, 0, &mapping_data);
        return result == VK_SUCCESS ? true : log_vulkan_failure("vkMapMemory(HDR mapping)", result);
    }

    bool update_dynamic_mapping(const std::uint8_t* metadata, std::size_t length,
                                moonlight::pyrowave::dynamic_hdr_payload& vivid) {
        if (dynamic_hdr_format == DYNAMIC_HDR_FORMAT_NONE) return true;
        moonlight::pyrowave::dynamic_hdr_scene scene;
        if (!moonlight::pyrowave::parse_dynamic_hdr_frame(metadata, length, dynamic_hdr_format, width, height, scene, &vivid)) {
            LOGW("PyroWave dynamic HDR frame rejected: format=%d metadata_bytes=%zu", dynamic_hdr_format, length);
            return false;
        }
        using moonlight::pyrowave::dynamic_hdr_presentation;
        if (dynamic_presentation == dynamic_hdr_presentation::pending) {
            dynamic_presentation = moonlight::pyrowave::select_dynamic_hdr_presentation(
                dynamic_hdr_format == DYNAMIC_HDR_FORMAT_VIVID_PQ || dynamic_hdr_format == DYNAMIC_HDR_FORMAT_VIVID_HLG,
                vivid_native_supported,
                set_hdr_metadata != nullptr, hdr_snapshot);
        }
        if (dynamic_presentation == dynamic_hdr_presentation::native_vivid) {
            if (!vivid_native_supported || set_hdr_metadata == nullptr ||
                !hdr_snapshot.enabled || !hdr_snapshot.valid || vivid.data == nullptr || vivid.size == 0) return false;
            dynamic_scene = scene;
            dynamic_frame_applied = true;
            return true;
        }
        if (dynamic_presentation == dynamic_hdr_presentation::unsupported) {
            LOGW("PyroWave dynamic HDR presentation is unavailable: format=%d static_metadata=%d vivid_native=%d",
                 dynamic_hdr_format, hdr_snapshot.valid ? 1 : 0, vivid_native_supported ? 1 : 0);
            return false;
        }
        vivid = {}; // The software path must not also invoke native tone mapping.
        // Build from every accepted frame. Curves, per-component MMR pieces,
        // Dolby matrices and trim blocks may change without changing the
        // luminance summary, so a summary-only dirty check would reuse stale
        // presentation state. The mapping is small enough for this bounded
        // host-visible upload; no GPU readback or extra frame copy is needed.
        moonlight::pyrowave::dynamic_hdr_mapping mapping;
        if (mapping_data == nullptr || !moonlight::pyrowave::build_dynamic_hdr_mapping(scene, target_peak_nits, mapping)) return false;
        std::memcpy(mapping_data, &mapping, sizeof(mapping));
        if (!mapping_coherent) {
            VkMappedMemoryRange range{.sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE,
                .memory = mapping_memory, .offset = 0, .size = VK_WHOLE_SIZE};
            const auto result = vkFlushMappedMemoryRanges(device, 1, &range);
            if (result != VK_SUCCESS) return log_vulkan_failure("vkFlushMappedMemoryRanges(HDR mapping)", result);
        }
        dynamic_scene = scene;
        dynamic_frame_applied = true;
        return true;
    }

    bool create_conversion_pipeline() {
        if (hdr_mode != 0 && !create_mapping_buffer()) return false;
        const auto *code = hdr_mode != 0 ? k_pyrowave_yuv_to_rgb10a2_spv : k_pyrowave_yuv_to_rgba_spv;
        const auto size = hdr_mode != 0 ? k_pyrowave_yuv_to_rgb10a2_spv_size : k_pyrowave_yuv_to_rgba_spv_size;
        VkShaderModuleCreateInfo shader_info{ .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
                                              .codeSize = size, .pCode = code };
        const auto shader_result = vkCreateShaderModule(device, &shader_info, nullptr, &conversion_shader);
        if (shader_result != VK_SUCCESS) return log_vulkan_failure("vkCreateShaderModule", shader_result);
        VkDescriptorSetLayoutBinding bindings[5]{};
        for (std::uint32_t i = 0; i < 3; ++i) {
            bindings[i] = { i, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr };
        }
        bindings[3] = { 3, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr };
        bindings[4] = { 4, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr };
        VkDescriptorSetLayoutCreateInfo layout_info{ .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,
                                                     .bindingCount = hdr_mode != 0 ? 5U : 4U, .pBindings = bindings };
        const auto layout_result = vkCreateDescriptorSetLayout(device, &layout_info, nullptr, &descriptor_layout);
        if (layout_result != VK_SUCCESS) return log_vulkan_failure("vkCreateDescriptorSetLayout", layout_result);
        VkPushConstantRange push_range{ VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(shader_constants) };
        VkPipelineLayoutCreateInfo pipeline_layout_info{ .sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,
                                                         .setLayoutCount = 1, .pSetLayouts = &descriptor_layout,
                                                         .pushConstantRangeCount = 1, .pPushConstantRanges = &push_range };
        const auto pipeline_layout_result = vkCreatePipelineLayout(device, &pipeline_layout_info, nullptr, &pipeline_layout);
        if (pipeline_layout_result != VK_SUCCESS) return log_vulkan_failure("vkCreatePipelineLayout", pipeline_layout_result);
        VkComputePipelineCreateInfo pipeline_info{ .sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO,
            .stage = { .sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,
                       .stage = VK_SHADER_STAGE_COMPUTE_BIT, .module = conversion_shader, .pName = "main" },
            .layout = pipeline_layout };
        const auto pipeline_result = vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &pipeline_info, nullptr, &conversion_pipeline);
        if (pipeline_result != VK_SUCCESS) return log_vulkan_failure("vkCreateComputePipelines", pipeline_result);
        const auto set_count = static_cast<std::uint32_t>(swapchain_views.size());
        VkDescriptorPoolSize sizes[3] = { { VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 3 * set_count },
                                          { VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, set_count },
                                          { VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, set_count } };
        VkDescriptorPoolCreateInfo pool_info{ .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
                                              .maxSets = set_count, .poolSizeCount = hdr_mode != 0 ? 3U : 2U, .pPoolSizes = sizes };
        const auto pool_result = vkCreateDescriptorPool(device, &pool_info, nullptr, &descriptor_pool);
        if (pool_result != VK_SUCCESS) return log_vulkan_failure("vkCreateDescriptorPool", pool_result);
        const std::vector<VkDescriptorSetLayout> layouts(set_count, descriptor_layout);
        descriptor_sets.resize(set_count);
        VkDescriptorSetAllocateInfo allocation{ .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
                                                .descriptorPool = descriptor_pool, .descriptorSetCount = set_count,
                                                .pSetLayouts = layouts.data() };
        const auto descriptor_result = vkAllocateDescriptorSets(device, &allocation, descriptor_sets.data());
        if (descriptor_result != VK_SUCCESS) return log_vulkan_failure("vkAllocateDescriptorSets", descriptor_result);
        VkSamplerCreateInfo sampler_info{ .sType = VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO,
            .magFilter = VK_FILTER_LINEAR, .minFilter = VK_FILTER_LINEAR,
            .mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST,
            .addressModeU = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
            .addressModeV = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
            .addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
            .maxLod = 0.0f, .borderColor = VK_BORDER_COLOR_FLOAT_OPAQUE_BLACK };
        const auto sampler_result = vkCreateSampler(device, &sampler_info, nullptr, &sampler);
        if (sampler_result != VK_SUCCESS) return log_vulkan_failure("vkCreateSampler", sampler_result);
        // Plane, LUT and output-view handles remain fixed until resource
        // recreation. Pre-bind one set per swapchain image instead of writing
        // all bindings again on every frame.
        VkDescriptorImageInfo sources[3]{};
        for (std::size_t i = 0; i < 3; ++i) sources[i] = {sampler, planes[i].view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        const VkDescriptorBufferInfo mapping_info{mapping_buffer, 0, sizeof(moonlight::pyrowave::dynamic_hdr_mapping)};
        for (std::size_t image = 0; image < descriptor_sets.size(); ++image) {
            const VkDescriptorImageInfo destination{VK_NULL_HANDLE, swapchain_views[image], VK_IMAGE_LAYOUT_GENERAL};
            VkWriteDescriptorSet writes[5]{};
            for (std::uint32_t i = 0; i < 3; ++i) {
                writes[i] = {.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = descriptor_sets[image],
                    .dstBinding = i, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                    .pImageInfo = &sources[i]};
            }
            writes[3] = {.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = descriptor_sets[image],
                .dstBinding = 3, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                .pImageInfo = &destination};
            writes[4] = {.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = descriptor_sets[image],
                .dstBinding = 4, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                .pBufferInfo = &mapping_info};
            vkUpdateDescriptorSets(device, hdr_mode != 0 ? 5U : 4U, writes, 0, nullptr);
        }
        return true;
    }

    bool can_blit_linear(VkFormat src_fmt, VkFormat dst_fmt) const {
        if (physical_device == VK_NULL_HANDLE || vkGetPhysicalDeviceFormatProperties == nullptr) {
            return false;
        }
        VkFormatProperties src_props{};
        vkGetPhysicalDeviceFormatProperties(physical_device, src_fmt, &src_props);
        const VkFormatFeatureFlags src_req =
            VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
        if ((src_props.optimalTilingFeatures & src_req) != src_req) {
            return false;
        }
        VkFormatProperties dst_props{};
        vkGetPhysicalDeviceFormatProperties(physical_device, dst_fmt, &dst_props);
        return (dst_props.optimalTilingFeatures & VK_FORMAT_FEATURE_BLIT_DST_BIT) != 0;
    }

    bool create_device_image(VkExtent2D extent, VkFormat format, VkImageUsageFlags usage,
                             image_t &out, const char *label) {
        VkImageCreateInfo image_info{
            .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .imageType = VK_IMAGE_TYPE_2D,
            .format = format,
            .extent = { extent.width, extent.height, 1 },
            .mipLevels = 1,
            .arrayLayers = 1,
            .samples = VK_SAMPLE_COUNT_1_BIT,
            .tiling = VK_IMAGE_TILING_OPTIMAL,
            .usage = usage,
            .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
            .queueFamilyIndexCount = 0,
            .pQueueFamilyIndices = nullptr,
            .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
        };
        if (vkCreateImage(device, &image_info, nullptr, &out.image) != VK_SUCCESS) {
            return log_vulkan_failure(label, VK_ERROR_OUT_OF_DEVICE_MEMORY);
        }
        VkMemoryRequirements req{};
        vkGetImageMemoryRequirements(device, out.image, &req);
        const std::uint32_t mem_type = find_memory_type(
            memory_properties, req.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        if (mem_type == std::numeric_limits<std::uint32_t>::max()) {
            destroy_image(device, out);
            return false;
        }
        VkMemoryAllocateInfo alloc{
            .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
            .allocationSize = req.size,
            .memoryTypeIndex = mem_type,
        };
        if (vkAllocateMemory(device, &alloc, nullptr, &out.memory) != VK_SUCCESS ||
            vkBindImageMemory(device, out.image, out.memory, 0) != VK_SUCCESS) {
            destroy_image(device, out);
            return log_vulkan_failure(label, VK_ERROR_OUT_OF_DEVICE_MEMORY);
        }
        VkImageViewCreateInfo view_info{
            .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
            .image = out.image,
            .viewType = VK_IMAGE_VIEW_TYPE_2D,
            .format = format,
            .components = { VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY,
                            VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY },
            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
        };
        if (vkCreateImageView(device, &view_info, nullptr, &out.view) != VK_SUCCESS) {
            destroy_image(device, out);
            return log_vulkan_failure(label, VK_ERROR_OUT_OF_DEVICE_MEMORY);
        }
        return true;
    }

    bool is_stream_smaller_than_swapchain() const noexcept {
        const std::uint32_t sw = static_cast<std::uint32_t>(std::max(0, width));
        const std::uint32_t sh = static_cast<std::uint32_t>(std::max(0, height));
        return sw > 0u && sh > 0u &&
               (swapchain_extent.width >= sw + 16u || swapchain_extent.height >= sh + 16u);
    }

    bool want_direct_upscale() const noexcept {
        return swapchain_supports_storage &&
               shouldUsePyrowaveDirectUpscalePure(
                   static_cast<uint32_t>(std::max(0, width)),
                   static_cast<uint32_t>(std::max(0, height)),
                   swapchain_extent.width,
                   swapchain_extent.height,
                   applied_global_upscale_enabled,
                   applied_upscale_mode,
                   dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::native_vivid);
    }

    void destroy_upscale_resources() noexcept {
        destroy_handle(device, fsr_ds_pool, vkDestroyDescriptorPool);
        fsr_easu_ds = VK_NULL_HANDLE;
        fsr_rcas_ds_sets.clear();
        sgsr_ds_sets.clear();
        direct_easu_ds = VK_NULL_HANDLE;
        direct_sgsr_ds_sets.clear();
        real_easu_ds.fill(VK_NULL_HANDLE);
        for (auto &sets : real_sgsr_ds_sets) sets.clear();
        destroy_handle(device, direct_convert_pool, vkDestroyDescriptorPool);
        direct_convert_ds = VK_NULL_HANDLE;
        destroy_handle(device, fsr_easu_pipeline, vkDestroyPipeline);
        destroy_handle(device, fsr_rcas_pipeline, vkDestroyPipeline);
        destroy_handle(device, sgsr_pipeline, vkDestroyPipeline);
        destroy_handle(device, fsr_pipeline_layout, vkDestroyPipelineLayout);
        destroy_handle(device, fsr_ds_layout, vkDestroyDescriptorSetLayout);
        destroy_handle(device, fsr_easu_shader, vkDestroyShaderModule);
        destroy_handle(device, fsr_rcas_shader, vkDestroyShaderModule);
        destroy_handle(device, sgsr_shader, vkDestroyShaderModule);
        destroy_image(device, fsr_mid);
        destroy_image(device, fg_interp_out);
        destroy_image(device, direct_stream_rgb);
        fg_interp_out_initialized = false;
        direct_upscale_frames = 0;
        direct_gpu_ms_sum = 0.0;
        direct_gpu_ms_samples = 0;
    }

    bool create_upscale_resources() {
        destroy_upscale_resources();
        const bool need_interp_out = fg_scaled && (zerofg_interpolator != nullptr);
        const bool need_direct_rgb = is_stream_smaller_than_swapchain() && swapchain_supports_storage;
        const bool need_real_upscale =
            real_rgb_separate && real_rgb_at_stream_extent &&
            (real_rgb_ring[0].view != VK_NULL_HANDLE);
        if (!swapchain_supports_storage || (!need_interp_out && !need_direct_rgb && !need_real_upscale)) {
            return true;
        }
        if (need_interp_out) {
            const VkImageUsageFlags fg_out_usage =
                VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT |
                VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
            if (!create_device_image(fg_extent, swapchain_format, fg_out_usage,
                                     fg_interp_out, "pyrowave-fg-interp-out")) {
                return false;
            }
        }
        if (need_direct_rgb) {
            const VkExtent2D stream_ext{
                static_cast<std::uint32_t>(std::max(1, width)),
                static_cast<std::uint32_t>(std::max(1, height)),
            };
            const VkImageUsageFlags direct_usage =
                VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
            if (!create_device_image(stream_ext, swapchain_format, direct_usage,
                                     direct_stream_rgb, "pyrowave-direct-stream-rgb")) {
                LOGW("PyroWave 1x upscale: direct_stream_rgb alloc failed; keeping direct shader");
            } else if (descriptor_layout != VK_NULL_HANDLE) {
                VkDescriptorPoolSize conv_sizes[3] = {
                    { VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 3 },
                    { VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1 },
                    { VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1 },
                };
                VkDescriptorPoolCreateInfo conv_pool_ci{
                    .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
                    .maxSets = 1,
                    .poolSizeCount = hdr_mode != 0 ? 3U : 2U,
                    .pPoolSizes = conv_sizes,
                };
                if (vkCreateDescriptorPool(device, &conv_pool_ci, nullptr, &direct_convert_pool) == VK_SUCCESS) {
                    VkDescriptorSetAllocateInfo conv_ai{
                        .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
                        .descriptorPool = direct_convert_pool,
                        .descriptorSetCount = 1,
                        .pSetLayouts = &descriptor_layout,
                    };
                    if (vkAllocateDescriptorSets(device, &conv_ai, &direct_convert_ds) == VK_SUCCESS) {
                        VkDescriptorImageInfo sources[3]{};
                        for (std::size_t i = 0; i < 3; ++i) {
                            sources[i] = { sampler, planes[i].view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL };
                        }
                        const VkDescriptorImageInfo dst{ VK_NULL_HANDLE, direct_stream_rgb.view, VK_IMAGE_LAYOUT_GENERAL };
                        const VkDescriptorBufferInfo mapping_info{ mapping_buffer, 0, sizeof(moonlight::pyrowave::dynamic_hdr_mapping) };
                        VkWriteDescriptorSet writes[5]{};
                        for (std::uint32_t b = 0; b < 3; ++b) {
                            writes[b] = { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = direct_convert_ds,
                                .dstBinding = b, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                                .pImageInfo = &sources[b] };
                        }
                        writes[3] = { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = direct_convert_ds,
                            .dstBinding = 3, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                            .pImageInfo = &dst };
                        writes[4] = { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = direct_convert_ds,
                            .dstBinding = 4, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                            .pBufferInfo = &mapping_info };
                        vkUpdateDescriptorSets(device, hdr_mode != 0 ? 5U : 4U, writes, 0, nullptr);
                    }
                }
            }
        }
        const VkFormat mid_fmt = hdr_mode != 0
            ? VK_FORMAT_R16G16B16A16_SFLOAT
            : VK_FORMAT_R8G8B8A8_UNORM;
        if (!create_device_image(swapchain_extent, mid_fmt,
                                 VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                                 fsr_mid, "pyrowave-fsr-mid")) {
            return !need_interp_out;
        }

        const auto easu_blob = FsrUpscaler::easuShaderForIntermediateFormat(mid_fmt);
        const auto rcas_blob = FsrUpscaler::rcasShaderForOutputFormat(swapchain_format);
        const auto sgsr_blob = SgsrUpscaler::shaderForOutputFormat(swapchain_format);
        VkShaderModuleCreateInfo easu_sm{
            .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
            .codeSize = easu_blob.size,
            .pCode = easu_blob.code,
        };
        VkShaderModuleCreateInfo rcas_sm{
            .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
            .codeSize = rcas_blob.size,
            .pCode = rcas_blob.code,
        };
        VkShaderModuleCreateInfo sgsr_sm{
            .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
            .codeSize = sgsr_blob.size,
            .pCode = sgsr_blob.code,
        };
        if (vkCreateShaderModule(device, &easu_sm, nullptr, &fsr_easu_shader) != VK_SUCCESS ||
            vkCreateShaderModule(device, &rcas_sm, nullptr, &fsr_rcas_shader) != VK_SUCCESS) {
            LOGW("PyroWave upscale: FSR1 shader module creation failed; bilinear fallback only");
            return true;
        }
        if (vkCreateShaderModule(device, &sgsr_sm, nullptr, &sgsr_shader) != VK_SUCCESS) {
            LOGW("PyroWave upscale: SGSR1 shader module creation failed; FSR1/bilinear only");
            sgsr_shader = VK_NULL_HANDLE;
        }

        VkDescriptorSetLayoutBinding bindings[2]{};
        bindings[0] = { 0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr };
        bindings[1] = { 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr };
        VkDescriptorSetLayoutCreateInfo dsl_ci{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,
            .bindingCount = 2,
            .pBindings = bindings,
        };
        if (vkCreateDescriptorSetLayout(device, &dsl_ci, nullptr, &fsr_ds_layout) != VK_SUCCESS) {
            return true;
        }
        VkPushConstantRange push_range = FsrUpscaler::pushConstantRange();
        VkPipelineLayoutCreateInfo pl_ci{
            .sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,
            .setLayoutCount = 1,
            .pSetLayouts = &fsr_ds_layout,
            .pushConstantRangeCount = 1,
            .pPushConstantRanges = &push_range,
        };
        if (vkCreatePipelineLayout(device, &pl_ci, nullptr, &fsr_pipeline_layout) != VK_SUCCESS) {
            return true;
        }
        auto create_pipe = [&](VkShaderModule mod, VkPipeline &out_pipe) -> bool {
            VkComputePipelineCreateInfo ci{
                .sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO,
                .stage = {
                    .sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,
                    .stage = VK_SHADER_STAGE_COMPUTE_BIT,
                    .module = mod,
                    .pName = "main",
                },
                .layout = fsr_pipeline_layout,
            };
            return vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &ci, nullptr, &out_pipe) == VK_SUCCESS;
        };
        if (!create_pipe(fsr_easu_shader, fsr_easu_pipeline) ||
            !create_pipe(fsr_rcas_shader, fsr_rcas_pipeline)) {
            destroy_handle(device, fsr_easu_pipeline, vkDestroyPipeline);
            destroy_handle(device, fsr_rcas_pipeline, vkDestroyPipeline);
            LOGW("PyroWave upscale: FSR1 pipeline creation failed; bilinear fallback only");
            return true;
        }
        if (sgsr_shader != VK_NULL_HANDLE && !create_pipe(sgsr_shader, sgsr_pipeline)) {
            destroy_handle(device, sgsr_pipeline, vkDestroyPipeline);
            LOGW("PyroWave upscale: SGSR1 pipeline creation failed; FSR1/bilinear only");
        }

        const auto sw_count = static_cast<std::uint32_t>(swapchain_views.size());
        const bool has_interp = (fg_interp_out.view != VK_NULL_HANDLE);
        const bool has_direct = (direct_stream_rgb.view != VK_NULL_HANDLE && direct_convert_ds != VK_NULL_HANDLE);
        std::uint32_t total_sets = sw_count; // fsr_rcas_ds_sets
        if (has_interp) total_sets += 1u + sw_count;
        if (has_direct) total_sets += 1u + sw_count;
        if (need_real_upscale) total_sets += static_cast<std::uint32_t>(kRgbRingSize) * (1u + sw_count);

        VkDescriptorPoolSize pool_sizes[2]{
            { VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, total_sets },
            { VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, total_sets },
        };
        VkDescriptorPoolCreateInfo dp_ci{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
            .maxSets = total_sets,
            .poolSizeCount = 2,
            .pPoolSizes = pool_sizes,
        };
        if (vkCreateDescriptorPool(device, &dp_ci, nullptr, &fsr_ds_pool) != VK_SUCCESS) {
            return true;
        }
        std::vector<VkDescriptorSetLayout> layouts(total_sets, fsr_ds_layout);
        std::vector<VkDescriptorSet> sets(total_sets, VK_NULL_HANDLE);
        VkDescriptorSetAllocateInfo ds_ai{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
            .descriptorPool = fsr_ds_pool,
            .descriptorSetCount = total_sets,
            .pSetLayouts = layouts.data(),
        };
        if (vkAllocateDescriptorSets(device, &ds_ai, sets.data()) != VK_SUCCESS) {
            return true;
        }

        auto bind_pair = [&](VkDescriptorSet ds, VkImageView src_view, VkImageView dst_view) {
            VkDescriptorImageInfo src_info{ sampler, src_view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL };
            VkDescriptorImageInfo dst_info{ VK_NULL_HANDLE, dst_view, VK_IMAGE_LAYOUT_GENERAL };
            VkWriteDescriptorSet writes[2]{};
            writes[0] = { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = ds,
                .dstBinding = 0, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                .pImageInfo = &src_info };
            writes[1] = { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = ds,
                .dstBinding = 1, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                .pImageInfo = &dst_info };
            vkUpdateDescriptorSets(device, 2, writes, 0, nullptr);
        };

        std::size_t cursor = 0;
        // RCAS: fsr_mid -> swapchain_views[i] (shared across interp, real, and 1x direct)
        fsr_rcas_ds_sets.assign(sets.begin() + cursor, sets.begin() + cursor + sw_count);
        cursor += sw_count;
        for (std::size_t i = 0; i < fsr_rcas_ds_sets.size(); ++i) {
            bind_pair(fsr_rcas_ds_sets[i], fsr_mid.view, swapchain_views[i]);
        }

        if (has_interp) {
            fsr_easu_ds = sets[cursor++];
            bind_pair(fsr_easu_ds, fg_interp_out.view, fsr_mid.view);
            sgsr_ds_sets.assign(sets.begin() + cursor, sets.begin() + cursor + sw_count);
            cursor += sw_count;
            for (std::size_t i = 0; i < sgsr_ds_sets.size(); ++i) {
                bind_pair(sgsr_ds_sets[i], fg_interp_out.view, swapchain_views[i]);
            }
        }

        if (has_direct) {
            direct_easu_ds = sets[cursor++];
            bind_pair(direct_easu_ds, direct_stream_rgb.view, fsr_mid.view);
            direct_sgsr_ds_sets.assign(sets.begin() + cursor, sets.begin() + cursor + sw_count);
            cursor += sw_count;
            for (std::size_t i = 0; i < direct_sgsr_ds_sets.size(); ++i) {
                bind_pair(direct_sgsr_ds_sets[i], direct_stream_rgb.view, swapchain_views[i]);
            }
        }

        if (need_real_upscale) {
            for (std::size_t r = 0; r < kRgbRingSize; ++r) {
                real_easu_ds[r] = sets[cursor++];
                bind_pair(real_easu_ds[r], real_rgb_ring[r].view, fsr_mid.view);
                real_sgsr_ds_sets[r].assign(sets.begin() + cursor, sets.begin() + cursor + sw_count);
                cursor += sw_count;
                for (std::size_t i = 0; i < real_sgsr_ds_sets[r].size(); ++i) {
                    bind_pair(real_sgsr_ds_sets[r][i], real_rgb_ring[r].view, swapchain_views[i]);
                }
            }
        }
        return true;
    }

    void destroy_rgb_ring() noexcept {
        for (auto &img : rgb_ring) destroy_image(device, img);
        rgb_initialized.fill(false);
        for (auto &img : real_rgb_ring) destroy_image(device, img);
        real_rgb_initialized.fill(false);
        prev_rgb_index = -1;
        prev_sequence = 0;
        frame_sequence = 0;
        rgb_write_cursor = 0;
        destroy_handle(device, descriptor_pool_rgb, vkDestroyDescriptorPool);
        descriptor_sets_rgb.clear();
        descriptor_sets_real_rgb.clear();
        real_rgb_separate = false;
        real_rgb_at_stream_extent = false;
        destroy_upscale_resources();
    }

    bool create_rgb_ring() {
        destroy_rgb_ring();
        if (swapchain_extent.width == 0 || swapchain_extent.height == 0 ||
            fg_extent.width == 0 || fg_extent.height == 0 ||
            swapchain_format == VK_FORMAT_UNDEFINED) {
            return false;
        }
        real_rgb_at_stream_extent = is_stream_smaller_than_swapchain() && swapchain_supports_storage;
        real_rgb_separate = fg_scaled || real_rgb_at_stream_extent;
        const VkExtent2D real_extent = real_rgb_at_stream_extent
            ? VkExtent2D{ static_cast<std::uint32_t>(std::max(1, width)),
                          static_cast<std::uint32_t>(std::max(1, height)) }
            : swapchain_extent;
        const VkImageUsageFlags fg_usage =
            VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT |
            VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        const VkImageUsageFlags real_usage =
            VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
            (real_rgb_at_stream_extent ? VK_IMAGE_USAGE_SAMPLED_BIT : 0u);
        for (std::size_t i = 0; i < kRgbRingSize; ++i) {
            if (!create_device_image(fg_extent, swapchain_format, fg_usage,
                                     rgb_ring[i], "pyrowave-fg-rgb-ring")) {
                return false;
            }
            if (real_rgb_separate) {
                if (!create_device_image(real_extent, swapchain_format, real_usage,
                                         real_rgb_ring[i], "pyrowave-real-rgb-ring")) {
                    return false;
                }
            }
        }
        const auto fg_set_count = static_cast<std::uint32_t>(kRgbRingSize);
        const std::uint32_t total_sets = real_rgb_separate ? (fg_set_count * 2u) : fg_set_count;
        VkDescriptorPoolSize sizes[3] = {
            { VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 3 * total_sets },
            { VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, total_sets },
            { VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, total_sets },
        };
        VkDescriptorPoolCreateInfo pool_info{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
            .maxSets = total_sets,
            .poolSizeCount = hdr_mode != 0 ? 3U : 2U,
            .pPoolSizes = sizes,
        };
        if (vkCreateDescriptorPool(device, &pool_info, nullptr, &descriptor_pool_rgb) != VK_SUCCESS) {
            return log_vulkan_failure("vkCreateDescriptorPool(rgb-ring)", VK_ERROR_OUT_OF_HOST_MEMORY);
        }
        const std::vector<VkDescriptorSetLayout> layouts(total_sets, descriptor_layout);
        std::vector<VkDescriptorSet> all_sets(total_sets);
        VkDescriptorSetAllocateInfo alloc{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
            .descriptorPool = descriptor_pool_rgb,
            .descriptorSetCount = total_sets,
            .pSetLayouts = layouts.data(),
        };
        if (vkAllocateDescriptorSets(device, &alloc, all_sets.data()) != VK_SUCCESS) {
            return log_vulkan_failure("vkAllocateDescriptorSets(rgb-ring)", VK_ERROR_OUT_OF_HOST_MEMORY);
        }
        descriptor_sets_rgb.assign(all_sets.begin(), all_sets.begin() + fg_set_count);
        if (real_rgb_separate) {
            descriptor_sets_real_rgb.assign(all_sets.begin() + fg_set_count, all_sets.end());
        }
        VkDescriptorImageInfo sources[3]{};
        for (std::size_t i = 0; i < 3; ++i) {
            sources[i] = { sampler, planes[i].view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL };
        }
        const VkDescriptorBufferInfo mapping_info{ mapping_buffer, 0, sizeof(moonlight::pyrowave::dynamic_hdr_mapping) };
        auto bind_ring_set = [&](VkDescriptorSet ds, VkImageView dst_view) {
            const VkDescriptorImageInfo dst{ VK_NULL_HANDLE, dst_view, VK_IMAGE_LAYOUT_GENERAL };
            VkWriteDescriptorSet writes[5]{};
            for (std::uint32_t b = 0; b < 3; ++b) {
                writes[b] = { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = ds,
                    .dstBinding = b, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                    .pImageInfo = &sources[b] };
            }
            writes[3] = { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = ds,
                .dstBinding = 3, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                .pImageInfo = &dst };
            writes[4] = { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = ds,
                .dstBinding = 4, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                .pBufferInfo = &mapping_info };
            vkUpdateDescriptorSets(device, hdr_mode != 0 ? 5U : 4U, writes, 0, nullptr);
        };
        for (std::size_t i = 0; i < kRgbRingSize; ++i) {
            bind_ring_set(descriptor_sets_rgb[i], rgb_ring[i].view);
            if (real_rgb_separate) {
                bind_ring_set(descriptor_sets_real_rgb[i], real_rgb_ring[i].view);
            }
        }
        return true;
    }

    void destroy_zerofg_locked() noexcept {
        zerofg_active.store(false, std::memory_order_release);
        setPyrowaveZeroFgStatsActive(false);
        zerofg_interpolator.reset();
        destroy_rgb_ring();
        fg_queue_depth.store(0, std::memory_order_release);
    }

    void wait_slot_fence(FrameSlot &slot) {
        if (!slot.submitted) return;
        const VkResult wr = vkWaitForFences(device, 1, &slot.fence, VK_TRUE, kGpuWaitTimeoutNs);
        if (wr != VK_SUCCESS) {
            LOGW("PyroWave ZeroFG: wait slot fence failed res=%d", static_cast<int>(wr));
            std::lock_guard<std::mutex> q_lock(queue_mutex);
            vkDeviceWaitIdle(device);
        }
        if (slot.query_pending && frame_query_pool != VK_NULL_HANDLE && timestamp_period_ns > 0.0F) {
            std::uint64_t timestamps[2]{0, 0};
            const std::uint32_t query_base = slot.query_slot * 2u;
            if (vkGetQueryPoolResults(
                    device, frame_query_pool, query_base, 2,
                    sizeof(timestamps), timestamps, sizeof(std::uint64_t),
                    VK_QUERY_RESULT_64_BIT) == VK_SUCCESS &&
                timestamps[1] >= timestamps[0]) {
                const double gpu_ms =
                    static_cast<double>(timestamps[1] - timestamps[0]) *
                    static_cast<double>(timestamp_period_ns) / 1'000'000.0;
                if (gpu_ms >= 0.0 && gpu_ms < 500.0) {
                    if (slot.query_is_interp) {
                        perf_window.gpu_interp_ms_sum += gpu_ms;
                        perf_window.gpu_interp_samples += 1u;
                    } else {
                        perf_window.gpu_copy_ms_sum += gpu_ms;
                        perf_window.gpu_copy_samples += 1u;
                    }
                }
            }
        }
        slot.query_pending = false;
        vkResetFences(device, 1, &slot.fence);
        slot.submitted = false;
        slot.rgb_ref_a = -1;
        slot.rgb_ref_b = -1;
    }

    void wait_rgb_slot_free(int rgb_index) {
        for (auto &slot : frame_slots) {
            if (slot.submitted && (slot.rgb_ref_a == rgb_index || slot.rgb_ref_b == rgb_index)) {
                wait_slot_fence(slot);
            }
        }
    }

    void wait_convert_fence_if_pending() {
        last_convert_wait_ms = 0.0;
        if (!convert_submitted) return;
        const auto w0 = std::chrono::steady_clock::now();
        const VkResult wr = vkWaitForFences(device, 1, &convert_done_fence, VK_TRUE, kGpuWaitTimeoutNs);
        last_convert_wait_ms = static_cast<double>(
            std::chrono::duration_cast<std::chrono::microseconds>(
                std::chrono::steady_clock::now() - w0).count()) / 1000.0;
        if (wr != VK_SUCCESS) {
            LOGW("PyroWave ZeroFG: wait convert fence failed res=%d", static_cast<int>(wr));
            std::lock_guard<std::mutex> q_lock(queue_mutex);
            vkDeviceWaitIdle(device);
        }
        if (convert_query_pending && convert_query_pool != VK_NULL_HANDLE && timestamp_period_ns > 0.0F) {
            std::uint64_t timestamps[2]{0, 0};
            if (vkGetQueryPoolResults(
                    device, convert_query_pool, 0, 2,
                    sizeof(timestamps), timestamps, sizeof(std::uint64_t),
                    VK_QUERY_RESULT_64_BIT) == VK_SUCCESS &&
                timestamps[1] >= timestamps[0]) {
                const double gpu_ms =
                    static_cast<double>(timestamps[1] - timestamps[0]) *
                    static_cast<double>(timestamp_period_ns) / 1'000'000.0;
                if (gpu_ms >= 0.0 && gpu_ms < 500.0) {
                    perf_window.gpu_convert_ms_sum += gpu_ms;
                    perf_window.gpu_convert_samples += 1u;
                }
            }
        }
        convert_query_pending = false;
        vkResetFences(device, 1, &convert_done_fence);
        convert_submitted = false;
    }

    void publish_zerofg_stats() {
        StatsSnapshot snap{};
        snap.realFrames = fg_real_frames.load(std::memory_order_acquire);
        snap.interpolatedFrames = fg_interp_frames.load(std::memory_order_acquire);
        snap.presenterDrops = fg_drops.load(std::memory_order_acquire);
        snap.queueDepth = fg_queue_depth.load(std::memory_order_acquire);
        snap.outputFrameRate = getSharedOutputFrameRate();
        snap.inputFpsTenths = static_cast<int32_t>(std::lround(arrival_filter.inputFpsEma * 10.0));
        snap.mode = 0;
        snap.lastLsfgWaitMs = fg_last_wait_ms.load(std::memory_order_acquire);
        snap.lastBlitMs = fg_last_blit_ms.load(std::memory_order_acquire);
        updatePyrowaveZeroFgStats(snap);
    }

    void present_loop() {
        std::chrono::steady_clock::time_point next_present_at{};
        for (;;) {
            PresentToken token{};
            std::size_t remaining_queue = 0;
            {
                std::unique_lock<std::mutex> lock(present_mutex);
                present_cv.wait(lock, [this] { return present_stop || !present_queue.empty(); });
                if (present_stop && present_queue.empty()) break;
                token = present_queue.front();
                present_queue.pop_front();
                remaining_queue = present_queue.size();
                fg_queue_depth.store(static_cast<int32_t>(remaining_queue), std::memory_order_release);
            }
            const bool pacer_on = isSharedZeroPacerEnabled();
            std::chrono::nanoseconds interval = std::chrono::nanoseconds::zero();
            if (pacer_on) {
                interval = token.paced_interval;
                const std::size_t active_mult = static_cast<std::size_t>(std::max(1, getSharedActiveMultiplier()));
                const std::size_t max_flight = static_cast<std::size_t>(
                    std::max<std::uint32_t>(2u, max_in_flight.load(std::memory_order_acquire)));
                const std::size_t queued_before_pop = remaining_queue + 1u;
                if (interval > std::chrono::nanoseconds::zero()) {
                    if (queued_before_pop >= max_flight || queued_before_pop >= active_mult + 2u) {
                        interval = std::chrono::nanoseconds((interval.count() * 75) / 100);
                    } else if (queued_before_pop >= active_mult + 1u) {
                        interval = std::chrono::nanoseconds((interval.count() * 88) / 100);
                    }
                }
            }
            if (pacer_on && interval > std::chrono::nanoseconds::zero()) {
                (void)pacePresenterFrame(next_present_at, interval);
            } else {
                next_present_at = {};
            }

            const auto present_t0 = std::chrono::steady_clock::now();
            VkResult res = VK_ERROR_OUT_OF_DATE_KHR;
            if (token.swapchain != VK_NULL_HANDLE &&
                token.queue != VK_NULL_HANDLE &&
                token.epoch == active_swapchain_epoch.load(std::memory_order_acquire)) {
                VkPresentInfoKHR present_info{
                    .sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR,
                    .pNext = nullptr,
                    .waitSemaphoreCount = token.wait_sem != VK_NULL_HANDLE ? 1u : 0u,
                    .pWaitSemaphores = token.wait_sem != VK_NULL_HANDLE ? &token.wait_sem : nullptr,
                    .swapchainCount = 1,
                    .pSwapchains = &token.swapchain,
                    .pImageIndices = &token.image_index,
                    .pResults = nullptr,
                };
                std::lock_guard<std::mutex> q_lock(queue_mutex);
                if (token.epoch == active_swapchain_epoch.load(std::memory_order_acquire)) {
                    res = vkQueuePresentKHR(token.queue, &present_info);
                }
            }
            {
                std::lock_guard<std::mutex> lock(present_mutex);
                if (in_flight_acquired > 0) in_flight_acquired -= 1;
            }
            present_slot_cv.notify_one();

            const auto now = std::chrono::steady_clock::now();
            const std::int64_t present_us = std::chrono::duration_cast<std::chrono::microseconds>(
                now - present_t0).count();
            const std::int64_t q2p_us = std::chrono::duration_cast<std::chrono::microseconds>(
                now - token.enqueued_at).count();
            const std::int64_t total_ms = q2p_us / 1000;
            fg_last_blit_ms.store(static_cast<std::int32_t>(std::clamp<std::int64_t>(total_ms, 0, 60000)),
                                  std::memory_order_release);
            if (res == VK_SUCCESS || res == VK_SUBOPTIMAL_KHR) {
                perf_present_us_sum.fetch_add(static_cast<std::uint64_t>(std::max<std::int64_t>(0, present_us)),
                                              std::memory_order_relaxed);
                perf_q2p_us_sum.fetch_add(static_cast<std::uint64_t>(std::max<std::int64_t>(0, q2p_us)),
                                          std::memory_order_relaxed);
                perf_present_samples.fetch_add(1, std::memory_order_relaxed);
                if (token.is_interp) {
                    fg_interp_frames.fetch_add(1, std::memory_order_relaxed);
                } else {
                    fg_real_frames.fetch_add(1, std::memory_order_relaxed);
                }
            } else if (res == VK_TIMEOUT || res == VK_NOT_READY) {
                const std::uint64_t t = fg_present_timeouts.fetch_add(1, std::memory_order_relaxed) + 1;
                fg_drops.fetch_add(1, std::memory_order_relaxed);
                if (t == 1 || (t % 60) == 0) {
                    LOGW("PyroWave ZeroFG: vkQueuePresentKHR timeout count=%llu res=%d epoch=%llu",
                         static_cast<unsigned long long>(t),
                         static_cast<int>(res),
                         static_cast<unsigned long long>(token.epoch));
                }
            } else if (res == VK_ERROR_OUT_OF_DATE_KHR) {
                swapchain_needs_recreate.store(true, std::memory_order_release);
                fg_drops.fetch_add(1, std::memory_order_relaxed);
                LOGW("PyroWave ZeroFG: vkQueuePresentKHR OUT_OF_DATE epoch=%llu; scheduling recreate",
                     static_cast<unsigned long long>(token.epoch));
            } else {
                swapchain_needs_recreate.store(true, std::memory_order_release);
                fg_drops.fetch_add(1, std::memory_order_relaxed);
                LOGW("PyroWave ZeroFG: vkQueuePresentKHR res=%d epoch=%llu",
                     static_cast<int>(res), static_cast<unsigned long long>(token.epoch));
            }
        }
    }

    void ensure_present_thread() {
        std::lock_guard<std::mutex> lock(present_mutex);
        if (!present_thread.joinable()) {
            present_stop = false;
            present_thread = std::thread([this] { present_loop(); });
        }
    }

    void stop_present_thread() noexcept {
        std::thread thread_to_join;
        {
            std::lock_guard<std::mutex> lock(present_mutex);
            present_stop = true;
            present_queue.clear();
            in_flight_acquired = 0;
            fg_queue_depth.store(0, std::memory_order_release);
            thread_to_join = std::move(present_thread);
        }
        present_cv.notify_all();
        present_slot_cv.notify_all();
        if (thread_to_join.joinable()) thread_to_join.join();
        std::lock_guard<std::mutex> lock(present_mutex);
        present_stop = false;
    }

    bool want_fsr_upscale() const noexcept {
        return shouldUsePyrowaveFsrUpscalePure(
            static_cast<uint32_t>(std::max(0, width)),
            fg_extent.width,
            swapchain_extent.width,
            applied_upscale_mode);
    }

    const char *effective_scaler_name() const noexcept {
        if (!zerofg_active.load(std::memory_order_acquire)) {
            if (!want_direct_upscale()) {
                return "native";
            }
            return applied_upscale_mode == kUpscaleModeSgsr1 ? "sgsr1" : "fsr1";
        }
        if (!fg_scaled && !real_rgb_at_stream_extent) {
            return "native";
        }
        if (applied_upscale_mode == kUpscaleModeBilinear) {
            return "bilinear";
        }
        if (applied_upscale_mode == kUpscaleModeSgsr1) {
            return "sgsr1";
        }
        return "fsr1";
    }

    void configure_zerofg_locked() {
        destroy_zerofg_locked();
        const SharedZeroFgConfig shared = readSharedZeroFgConfig();
        applied_internal_width = shared.internalWidth;
        applied_upscale_mode = shared.upscaleMode;
        applied_global_upscale_enabled = shared.globalUpscaleEnabled;
        const PureExtent2D pure_fg = computeInternalExtentPure(
            swapchain_extent.width, swapchain_extent.height, shared.internalWidth);
        fg_extent = { pure_fg.width, pure_fg.height };
        fg_scaled = (fg_extent.width != swapchain_extent.width ||
                     fg_extent.height != swapchain_extent.height);
        const bool wanted = framegen_requested.load(std::memory_order_acquire);
        if (!wanted) {
            zerofg_fallback_reason = "disabled";
        } else if (shared.backend != static_cast<int32_t>(Backend::kZeroFg)) {
            zerofg_fallback_reason = "backend-not-zerofg";
        } else if (dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::native_vivid) {
            zerofg_fallback_reason = "native-vivid-direct";
        } else if (!ext_fmt_enabled) {
            zerofg_fallback_reason = "missing-shaderStorageImageExtendedFormats";
        } else if (!zerofg_caps.synchronization2Enabled) {
            zerofg_fallback_reason = "missing-synchronization2";
        } else if (!swapchain_supports_transfer_dst) {
            zerofg_fallback_reason = "missing-swapchain-transfer-dst";
        } else if (!create_rgb_ring()) {
            zerofg_fallback_reason = "rgb-ring-create-failed";
            destroy_rgb_ring();
        } else {
            zerofg::Status status = zerofg::Status::kSuccess;
            zerofg_interpolator = createZeroFgInterpolator(
                instance, physical_device, device, zerofg_caps,
                fg_extent.width, fg_extent.height,
                swapchain_format, kZeroFgFrameContextCount,
                &zerofg_backend, &status, vk_gipa);
            if (!zerofg_interpolator) {
                zerofg_fallback_reason = zeroFgStatusName(status);
                destroy_rgb_ring();
            } else {
                zerofg_fallback_reason = "none";
                fg_real_frames.store(0, std::memory_order_relaxed);
                fg_interp_frames.store(0, std::memory_order_relaxed);
                fg_drops.store(0, std::memory_order_relaxed);
                fg_acquire_timeouts.store(0, std::memory_order_relaxed);
                fg_present_timeouts.store(0, std::memory_order_relaxed);
                fg_interp_skipped.store(0, std::memory_order_relaxed);
                fg_bp_skipped.store(0, std::memory_order_relaxed);
                fg_queue_depth.store(0, std::memory_order_relaxed);
                perf_present_us_sum.store(0, std::memory_order_relaxed);
                perf_q2p_us_sum.store(0, std::memory_order_relaxed);
                perf_present_samples.store(0, std::memory_order_relaxed);
                perf_window.reset();
                perf_logged_real_frames = 0;
                last_arrival_steady = {};
                arrival_filter.reset();
                ensure_present_thread();
                zerofg_active.store(true, std::memory_order_release);
                setPyrowaveZeroFgStatsActive(true);
            }
        }
        if (!create_upscale_resources() && zerofg_active.load(std::memory_order_acquire) && fg_scaled) {
            LOGW("PyroWave ZeroFG: upscale resource creation failed; falling back to direct output");
            destroy_zerofg_locked();
            zerofg_fallback_reason = "upscale-resources-failed";
            (void)create_upscale_resources();
        }
        const char *scaler_name = effective_scaler_name();
        LOGI("PyroWave pipeline ready: %ux%u stream=%dx%d fg=%ux%u scaler=%s globalUp=%d hdr=%d dynFmt=%d dynPres=%s fmt=%d cs=%d "
             "presentMode=%s imgCount=%zu min=%u maxInFlight=%u tsQuery=%d transferDst=%d "
             "extFmtSup=%d extFmtEn=%d sync2=%d zerofg=%s reason=%s hdrMeta=%d",
             swapchain_extent.width, swapchain_extent.height,
             width, height,
             fg_extent.width, fg_extent.height, scaler_name,
             applied_global_upscale_enabled ? 1 : 0,
             hdr_mode, dynamic_hdr_format,
             dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::native_vivid
                 ? "native-vivid"
                 : (dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::application_mapped
                     ? "application-mapped" : "static-or-pending"),
             static_cast<int>(swapchain_format), static_cast<int>(swapchain_color_space),
             present_mode_name(swapchain_present_mode), swapchain_images.size(),
             raw_min_image_count,
             max_in_flight.load(std::memory_order_acquire),
             timestamp_queries_supported ? 1 : 0,
             swapchain_supports_transfer_dst ? 1 : 0,
             ext_fmt_supported ? 1 : 0, ext_fmt_enabled ? 1 : 0,
             zerofg_caps.synchronization2Enabled ? 1 : 0,
             zerofg_active.load(std::memory_order_acquire)
                 ? (zerofg_backend == zerofg::Backend::kCompat ? "on(kCompat)" : "on(kAuto)")
                 : "off",
             zerofg_fallback_reason, swapchain_hdr_metadata_applied ? 1 : 0);
    }

    bool recreate_swapchain_and_zerofg_locked(const char *reason) {
        if (device == VK_NULL_HANDLE || surface == VK_NULL_HANDLE) return false;
        LOGI("PyroWave recreating swapchain (reason=%s)", reason);
        active_swapchain_epoch.fetch_add(1, std::memory_order_acq_rel);
        stop_present_thread();
        {
            std::lock_guard<std::mutex> q_lock(queue_mutex);
            vkDeviceWaitIdle(device);
        }
        wait_convert_fence_if_pending();
        for (auto &slot : frame_slots) wait_slot_fence(slot);
        destroy_zerofg_locked();
        destroy_handle(device, descriptor_pool, vkDestroyDescriptorPool);
        descriptor_sets.clear();
        for (auto view : swapchain_views) destroy_handle(device, view, vkDestroyImageView);
        swapchain_views.clear();
        destroy_handle(device, swapchain, vkDestroySwapchainKHR);
        swapchain_images.clear();
        swapchain_supports_storage = false;
        if (!create_swapchain()) {
            LOGW("PyroWave swapchain recreate failed at create_swapchain");
            return false;
        }
        // Rebuild direct descriptor sets for the new swapchain views.
        const auto set_count = static_cast<std::uint32_t>(swapchain_views.size());
        VkDescriptorPoolSize sizes[3] = {
            { VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 3 * set_count },
            { VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, set_count },
            { VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, set_count },
        };
        VkDescriptorPoolCreateInfo pool_info{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
            .maxSets = set_count,
            .poolSizeCount = hdr_mode != 0 ? 3U : 2U,
            .pPoolSizes = sizes,
        };
        if (vkCreateDescriptorPool(device, &pool_info, nullptr, &descriptor_pool) != VK_SUCCESS) {
            return log_vulkan_failure("vkCreateDescriptorPool(recreate)", VK_ERROR_OUT_OF_HOST_MEMORY);
        }
        const std::vector<VkDescriptorSetLayout> layouts(set_count, descriptor_layout);
        descriptor_sets.resize(set_count);
        VkDescriptorSetAllocateInfo allocation{
            .sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
            .descriptorPool = descriptor_pool,
            .descriptorSetCount = set_count,
            .pSetLayouts = layouts.data(),
        };
        if (vkAllocateDescriptorSets(device, &allocation, descriptor_sets.data()) != VK_SUCCESS) {
            return log_vulkan_failure("vkAllocateDescriptorSets(recreate)", VK_ERROR_OUT_OF_HOST_MEMORY);
        }
        VkDescriptorImageInfo sources[3]{};
        for (std::size_t i = 0; i < 3; ++i) {
            sources[i] = { sampler, planes[i].view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL };
        }
        const VkDescriptorBufferInfo mapping_info{ mapping_buffer, 0, sizeof(moonlight::pyrowave::dynamic_hdr_mapping) };
        for (std::size_t image = 0; image < descriptor_sets.size(); ++image) {
            const VkDescriptorImageInfo destination{ VK_NULL_HANDLE, swapchain_views[image], VK_IMAGE_LAYOUT_GENERAL };
            VkWriteDescriptorSet writes[5]{};
            for (std::uint32_t i = 0; i < 3; ++i) {
                writes[i] = { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = descriptor_sets[image],
                    .dstBinding = i, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                    .pImageInfo = &sources[i] };
            }
            writes[3] = { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = descriptor_sets[image],
                .dstBinding = 3, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                .pImageInfo = &destination };
            writes[4] = { .sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet = descriptor_sets[image],
                .dstBinding = 4, .descriptorCount = 1, .descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                .pBufferInfo = &mapping_info };
            vkUpdateDescriptorSets(device, hdr_mode != 0 ? 5U : 4U, writes, 0, nullptr);
        }
        configure_zerofg_locked();
        return true;
    }

    bool ready_for_submit() const {
        return decoder != nullptr && swapchain != VK_NULL_HANDLE && conversion_pipeline != VK_NULL_HANDLE;
    }

    bool initialize_locked() {
        if (!api.load()) {
            LOGW("PyroWave Vulkan decoder initialization failed: runtime library unavailable");
            release_locked();
            return false;
        }
        if (!init_instance()) {
            LOGW("PyroWave Vulkan decoder initialization failed: Vulkan instance setup");
            release_locked();
            return false;
        }
        if (window == nullptr || !init_surface()) {
            LOGW("PyroWave Vulkan decoder initialization failed: Android Surface setup");
            release_locked();
            return false;
        }
        if (!choose_device()) {
            LOGW("PyroWave Vulkan decoder initialization failed: no compatible device");
            release_locked();
            return false;
        }
        if (!create_command_objects()) {
            LOGW("PyroWave Vulkan decoder initialization failed: command/sync objects");
            release_locked();
            return false;
        }
        if (!create_swapchain()) {
            LOGW("PyroWave Vulkan decoder initialization failed: swapchain");
            release_locked();
            return false;
        }
        if (!create_planes()) {
            LOGW("PyroWave Vulkan decoder initialization failed: YUV planes");
            release_locked();
            return false;
        }
        if (!create_conversion_pipeline()) {
            LOGW("PyroWave Vulkan decoder initialization failed: conversion pipeline");
            release_locked();
            return false;
        }
        pyrowave_decoder_create_info info{
            .device = pyrowave_device_handle,
            .width = width,
            .height = height,
            .chroma = PYROWAVE_CHROMA_SUBSAMPLING_420,
            .fragment_path = fragment_path,
        };
        if (api.create_decoder(&info, &decoder) != PYROWAVE_SUCCESS || decoder == nullptr) {
            LOGW("PyroWave Vulkan decoder initialization failed: decoder creation");
            release_locked();
            return false;
        }
        configure_zerofg_locked();
        return true;
    }

    bool record_rgb_to_swapchain(VkCommandBuffer cmd, int rgb_index, std::uint32_t img_idx, VkImage dst_image) {
        if (real_rgb_separate && real_rgb_at_stream_extent) {
            VkImage src_image = real_rgb_ring[rgb_index].image;
            const std::uint32_t src_w = static_cast<std::uint32_t>(std::max(1, width));
            const std::uint32_t src_h = static_cast<std::uint32_t>(std::max(1, height));
            const bool want_sgsr =
                applied_upscale_mode == kUpscaleModeSgsr1 &&
                sgsr_pipeline != VK_NULL_HANDLE &&
                img_idx < real_sgsr_ds_sets[rgb_index].size();
            const bool want_fsr =
                applied_upscale_mode == kUpscaleModeFsr1 &&
                fsr_easu_pipeline != VK_NULL_HANDLE &&
                fsr_rcas_pipeline != VK_NULL_HANDLE &&
                real_easu_ds[rgb_index] != VK_NULL_HANDLE &&
                img_idx < fsr_rcas_ds_sets.size();
            if (want_sgsr) {
                VkImageMemoryBarrier dst_pre{
                    .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                    .srcAccessMask = 0,
                    .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                    .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                    .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .image = dst_image,
                    .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                };
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                                     VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                                     0, nullptr, 0, nullptr, 1, &dst_pre);
                const auto sgsr_pc = SgsrUpscaler::buildPushConstants(
                    src_w, src_h, swapchain_extent.width, swapchain_extent.height);
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, sgsr_pipeline);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                                        fsr_pipeline_layout, 0, 1,
                                        &real_sgsr_ds_sets[rgb_index][img_idx], 0, nullptr);
                vkCmdPushConstants(cmd, fsr_pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT,
                                   0, sizeof(sgsr_pc), &sgsr_pc);
                vkCmdDispatch(cmd,
                              SgsrUpscaler::dispatchGroupCount(swapchain_extent.width),
                              SgsrUpscaler::dispatchGroupCount(swapchain_extent.height), 1);
                VkImageMemoryBarrier dst_post{
                    .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                    .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                    .dstAccessMask = 0,
                    .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                    .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .image = dst_image,
                    .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                };
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                     VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0,
                                     0, nullptr, 0, nullptr, 1, &dst_post);
                return true;
            }
            if (want_fsr) {
                VkImageMemoryBarrier fsr_pre[2]{};
                fsr_pre[0] = {
                    .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                    .srcAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT,
                    .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                    .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                    .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .image = fsr_mid.image,
                    .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                };
                fsr_pre[1] = {
                    .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                    .srcAccessMask = 0,
                    .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                    .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                    .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .image = dst_image,
                    .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                };
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                     VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                                     0, nullptr, 0, nullptr, 2, fsr_pre);
                const auto easu_pc = FsrUpscaler::buildEasuConstants(
                    src_w, src_h, swapchain_extent.width, swapchain_extent.height);
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, fsr_easu_pipeline);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                                        fsr_pipeline_layout, 0, 1,
                                        &real_easu_ds[rgb_index], 0, nullptr);
                vkCmdPushConstants(cmd, fsr_pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT,
                                   0, sizeof(easu_pc), &easu_pc);
                const std::uint32_t gx = FsrUpscaler::dispatchGroupCount(swapchain_extent.width);
                const std::uint32_t gy = FsrUpscaler::dispatchGroupCount(swapchain_extent.height);
                vkCmdDispatch(cmd, gx, gy, 1);

                VkImageMemoryBarrier rcas_barrier{
                    .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                    .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                    .dstAccessMask = VK_ACCESS_SHADER_READ_BIT,
                    .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                    .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .image = fsr_mid.image,
                    .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                };
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                     VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                                     0, nullptr, 0, nullptr, 1, &rcas_barrier);

                const auto rcas_pc = FsrUpscaler::buildRcasConstants();
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, fsr_rcas_pipeline);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                                        fsr_pipeline_layout, 0, 1,
                                        &fsr_rcas_ds_sets[img_idx], 0, nullptr);
                vkCmdPushConstants(cmd, fsr_pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT,
                                   0, sizeof(rcas_pc), &rcas_pc);
                vkCmdDispatch(cmd, gx, gy, 1);

                VkImageMemoryBarrier dst_post{
                    .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                    .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                    .dstAccessMask = 0,
                    .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                    .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .image = dst_image,
                    .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                };
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                     VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0,
                                     0, nullptr, 0, nullptr, 1, &dst_post);
                return true;
            }
            // Bilinear blit fallback from stream-resolution real_rgb_ring -> swapchain
            VkImageMemoryBarrier blit_pre[2]{};
            blit_pre[0] = {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT,
                .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
                .oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                .newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = src_image,
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
            };
            blit_pre[1] = {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = 0,
                .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
                .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = dst_image,
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
            };
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                                 VK_PIPELINE_STAGE_TRANSFER_BIT, 0,
                                 0, nullptr, 0, nullptr, 2, blit_pre);
            VkImageBlit blit_region{};
            blit_region.srcSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 };
            blit_region.srcOffsets[0] = { 0, 0, 0 };
            blit_region.srcOffsets[1] = { static_cast<std::int32_t>(src_w), static_cast<std::int32_t>(src_h), 1 };
            blit_region.dstSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 };
            blit_region.dstOffsets[0] = { 0, 0, 0 };
            blit_region.dstOffsets[1] = {
                static_cast<std::int32_t>(swapchain_extent.width),
                static_cast<std::int32_t>(swapchain_extent.height), 1 };
            vkCmdBlitImage(cmd,
                           src_image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                           dst_image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                           1, &blit_region, VK_FILTER_LINEAR);
            VkImageMemoryBarrier blit_post[2]{};
            blit_post[0] = {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
                .dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT,
                .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = src_image,
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
            };
            blit_post[1] = {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
                .dstAccessMask = 0,
                .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = dst_image,
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
            };
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                                 VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                                 0, 0, nullptr, 0, nullptr, 2, blit_post);
            return true;
        }
        VkImage src_image = real_rgb_separate ? real_rgb_ring[rgb_index].image : rgb_ring[rgb_index].image;
        const VkImageLayout src_idle_layout = real_rgb_separate
            ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL
            : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        VkImageMemoryBarrier pre[2]{};
        pre[0] = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .srcAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT,
            .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
            .oldLayout = src_idle_layout,
            .newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .image = src_image,
            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
        };
        pre[1] = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .srcAccessMask = 0,
            .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
            .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
            .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .image = dst_image,
            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
        };
        vkCmdPipelineBarrier(cmd,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                             VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0, 0, nullptr, 0, nullptr, 2, pre);
        VkImageCopy copy_region{};
        copy_region.srcSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 };
        copy_region.dstSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 };
        copy_region.extent = { swapchain_extent.width, swapchain_extent.height, 1 };
        vkCmdCopyImage(cmd,
                       src_image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                       dst_image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                       1, &copy_region);
        VkImageMemoryBarrier post[2]{};
        post[0] = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
            .dstAccessMask = real_rgb_separate ? VK_ACCESS_TRANSFER_READ_BIT : VK_ACCESS_SHADER_READ_BIT,
            .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
            .newLayout = src_idle_layout,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .image = src_image,
            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
        };
        post[1] = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
            .dstAccessMask = 0,
            .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
            .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .image = dst_image,
            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
        };
        vkCmdPipelineBarrier(cmd,
                             VK_PIPELINE_STAGE_TRANSFER_BIT,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                             0, 0, nullptr, 0, nullptr, 2, post);
        return true;
    }

    bool wait_for_present_slot() {
        std::unique_lock<std::mutex> lock(present_mutex);
        return present_slot_cv.wait_for(lock, std::chrono::milliseconds(35), [this] {
            const std::uint32_t limit = std::max<std::uint32_t>(
                2u, max_in_flight.load(std::memory_order_acquire));
            return present_stop ||
                   swapchain_needs_recreate.load(std::memory_order_acquire) ||
                   in_flight_acquired < limit;
        });
    }

    void sync_live_config_locked() {
        const uint64_t current_epoch = getSharedConfigEpoch();
        if (current_epoch == applied_config_epoch && !swapchain_needs_recreate.load(std::memory_order_acquire)) {
            return;
        }
        const SharedZeroFgConfig shared = readSharedZeroFgConfig();
        const bool present_mode_changed =
            (hdr_mode != 0 ? shared.hdrSwapchainMode != applied_hdr_present_mode
                           : shared.sdrSwapchainMode != applied_sdr_present_mode);
        const bool wanted_zerofg =
            framegen_requested.load(std::memory_order_acquire) &&
            shared.backend == static_cast<int32_t>(Backend::kZeroFg) &&
            dynamic_presentation != moonlight::pyrowave::dynamic_hdr_presentation::native_vivid;
        const bool active_zerofg = zerofg_active.load(std::memory_order_acquire);
        const PureExtent2D wanted_fg = computeInternalExtentPure(
            swapchain_extent.width, swapchain_extent.height, shared.internalWidth);
        const bool fg_scale_changed =
            active_zerofg && wanted_zerofg &&
            (wanted_fg.width != fg_extent.width || wanted_fg.height != fg_extent.height);
        const bool need_swapchain_recreate =
            swapchain_needs_recreate.load(std::memory_order_acquire) ||
            present_mode_changed ||
            (wanted_zerofg != active_zerofg) ||
            fg_scale_changed;
        const bool mult_changed = shared.multiplierMode != applied_multiplier_mode;
        const bool upscale_changed = shared.upscaleMode != applied_upscale_mode;
        const bool global_upscale_changed = shared.globalUpscaleEnabled != applied_global_upscale_enabled;

        if (need_swapchain_recreate) {
            const char *reason =
                swapchain_needs_recreate.load(std::memory_order_acquire) ? "out-of-date" :
                present_mode_changed ? "present-mode-change" :
                fg_scale_changed ? "internal-scale-change" :
                wanted_zerofg ? "zerofg-enable" : "zerofg-disable";
            (void)recreate_swapchain_and_zerofg_locked(reason);
        } else if (mult_changed || upscale_changed || global_upscale_changed) {
            if (upscale_changed || global_upscale_changed) {
                applied_upscale_mode = shared.upscaleMode;
                applied_global_upscale_enabled = shared.globalUpscaleEnabled;
                LOGI("PyroWave live upscale config -> mode=%s globalUp=%d",
                     effective_scaler_name(),
                     applied_global_upscale_enabled ? 1 : 0);
            }
            if (mult_changed) {
                applied_multiplier_mode = shared.multiplierMode;
                const std::uint32_t active_mult = static_cast<std::uint32_t>(
                    std::max(1, activeMultiplierForMode(applied_multiplier_mode)));
                max_in_flight.store(
                    compute_max_in_flight(static_cast<std::uint32_t>(swapchain_images.size()), active_mult),
                    std::memory_order_release);
                prev_rgb_index = -1;
                prev_sequence = 0;
                arrival_filter.reset();
                last_arrival_steady = {};
                LOGI("PyroWave ZeroFG live multiplier mode -> %d (maxInFlight=%u)",
                     shared.multiplierMode, max_in_flight.load(std::memory_order_acquire));
            }
            applied_config_epoch = current_epoch;
        } else {
            applied_config_epoch = current_epoch;
        }
    }

    int submit_locked_zerofg(std::size_t length,
                             std::size_t metadata_length,
                             std::chrono::steady_clock::time_point decode_start,
                             std::chrono::steady_clock::time_point decode_end) {
        const auto present_start = decode_end;
        const auto convert_t0 = present_start;
        // Pick the next offscreen RGB ring slot and guarantee no in-flight ZeroFG
        // or copy submission is still referencing it.
        const int curr_rgb = static_cast<int>(rgb_write_cursor % kRgbRingSize);
        rgb_write_cursor++;
        wait_rgb_slot_free(curr_rgb);

        // 1. Convert YUV planes[0..2] -> rgb_ring[curr_rgb].
        if (vkResetCommandBuffer(convert_cmd, 0) != VK_SUCCESS) {
            return submit_failure_after_decode("reset-convert-cmd", 0, length);
        }
        VkCommandBufferBeginInfo begin_info{
            .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
            .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
        };
        if (vkBeginCommandBuffer(convert_cmd, &begin_info) != VK_SUCCESS) {
            return submit_failure_after_decode("begin-convert-cmd", 0, length);
        }
        const bool use_conv_query = (convert_query_pool != VK_NULL_HANDLE);
        if (use_conv_query) {
            vkCmdResetQueryPool(convert_cmd, convert_query_pool, 0, 2);
        }
        if (dynamic_hdr_format != DYNAMIC_HDR_FORMAT_NONE &&
            dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::application_mapped) {
            VkMemoryBarrier metadata_visibility{
                .sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_HOST_WRITE_BIT,
                .dstAccessMask = VK_ACCESS_SHADER_READ_BIT,
            };
            vkCmdPipelineBarrier(convert_cmd, VK_PIPELINE_STAGE_HOST_BIT,
                                 VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                                 1, &metadata_visibility, 0, nullptr, 0, nullptr);
        }
        const VkAccessFlags plane_write_access = fragment_path
            ? VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
            : VK_ACCESS_SHADER_WRITE_BIT;
        const VkPipelineStageFlags plane_write_stage = fragment_path
            ? VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
            : VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        std::array<VkImageMemoryBarrier, 5> barriers{};
        for (std::size_t i = 0; i < 3; ++i) {
            barriers[i] = {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = plane_write_access,
                .dstAccessMask = VK_ACCESS_SHADER_READ_BIT,
                .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = planes[i].image,
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
            };
        }
        barriers[3] = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .srcAccessMask = rgb_initialized[curr_rgb] ? VK_ACCESS_SHADER_READ_BIT : 0u,
            .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
            .oldLayout = rgb_initialized[curr_rgb]
                ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                : VK_IMAGE_LAYOUT_UNDEFINED,
            .newLayout = VK_IMAGE_LAYOUT_GENERAL,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .image = rgb_ring[curr_rgb].image,
            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
        };
        std::uint32_t pre_barrier_count = 4u;
        if (real_rgb_separate) {
            barriers[4] = {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = real_rgb_initialized[curr_rgb]
                    ? static_cast<VkAccessFlags>(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT)
                    : VkAccessFlags{0u},
                .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = real_rgb_ring[curr_rgb].image,
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
            };
            pre_barrier_count = 5u;
        }
        vkCmdPipelineBarrier(convert_cmd, plane_write_stage | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                             0, nullptr, 0, nullptr, pre_barrier_count, barriers.data());
        vkCmdBindPipeline(convert_cmd, VK_PIPELINE_BIND_POINT_COMPUTE, conversion_pipeline);
        vkCmdBindDescriptorSets(convert_cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline_layout,
                                0, 1, &descriptor_sets_rgb[curr_rgb], 0, nullptr);
        const shader_constants constants{
            .scale_x = 1.0F,
            .scale_y = 1.0F,
            .full_range = full_range ? 1.0F : 0.0F,
            .reserved = dynamic_hdr_format != DYNAMIC_HDR_FORMAT_NONE &&
                dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::application_mapped ? 1.0F : 0.0F,
            .hdr_mode = static_cast<float>(hdr_mode),
            .source_peak_nits = hdr_mode == 2 ? dynamic_scene.hlg_nominal_peak_nits : 10000.0F,
            .target_peak_nits = target_peak_nits,
            .saturation = dynamic_scene.hdr10plus.saturation_weight,
            .padding = 0.0F,
        };
        vkCmdPushConstants(convert_cmd, pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT,
                           0, sizeof(constants), &constants);
        if (use_conv_query) {
            vkCmdWriteTimestamp(convert_cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, convert_query_pool, 0);
        }
        vkCmdDispatch(convert_cmd, (fg_extent.width + 7) / 8, (fg_extent.height + 7) / 8, 1);
        if (real_rgb_separate) {
            const VkExtent2D real_disp = real_rgb_at_stream_extent
                ? VkExtent2D{ static_cast<std::uint32_t>(std::max(1, width)),
                              static_cast<std::uint32_t>(std::max(1, height)) }
                : swapchain_extent;
            vkCmdBindDescriptorSets(convert_cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline_layout,
                                    0, 1, &descriptor_sets_real_rgb[curr_rgb], 0, nullptr);
            vkCmdDispatch(convert_cmd, (real_disp.width + 7) / 8, (real_disp.height + 7) / 8, 1);
        }
        if (use_conv_query) {
            vkCmdWriteTimestamp(convert_cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, convert_query_pool, 1);
        }

        std::array<VkImageMemoryBarrier, 5> post_convert{};
        for (std::size_t i = 0; i < 3; ++i) {
            post_convert[i] = {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_SHADER_READ_BIT,
                .dstAccessMask = plane_write_access,
                .oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = planes[i].image,
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
            };
        }
        post_convert[3] = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
            .dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT,
            .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
            .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
            .image = rgb_ring[curr_rgb].image,
            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
        };
        std::uint32_t post_barrier_count = 4u;
        if (real_rgb_separate) {
            post_convert[4] = {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                .dstAccessMask = real_rgb_at_stream_extent
                    ? static_cast<VkAccessFlags>(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT)
                    : static_cast<VkAccessFlags>(VK_ACCESS_TRANSFER_READ_BIT),
                .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                .newLayout = real_rgb_at_stream_extent
                    ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                    : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = real_rgb_ring[curr_rgb].image,
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
            };
            post_barrier_count = 5u;
        }
        vkCmdPipelineBarrier(convert_cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                             plane_write_stage | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0, 0, nullptr, 0, nullptr, post_barrier_count, post_convert.data());
        if (vkEndCommandBuffer(convert_cmd) != VK_SUCCESS) {
            return submit_failure_after_decode("end-convert-cmd", 0, length);
        }
        const VkPipelineStageFlags wait_stage = plane_write_stage | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        VkSubmitInfo convert_submit{
            .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
            .waitSemaphoreCount = 1,
            .pWaitSemaphores = &decode_complete_semaphore,
            .pWaitDstStageMask = &wait_stage,
            .commandBufferCount = 1,
            .pCommandBuffers = &convert_cmd,
        };
        VkResult convert_res = VK_ERROR_DEVICE_LOST;
        {
            std::lock_guard<std::mutex> q_lock(queue_mutex);
            convert_res = vkQueueSubmit(queue, 1, &convert_submit, convert_done_fence);
        }
        if (convert_res != VK_SUCCESS) {
            return submit_failure_after_decode("submit-convert-cmd", convert_res, length);
        }
        // Conversion submission owns the decode completion wait; next frame waits
        // on convert_done_fence before overwriting planes[0..2].
        decode_signal_pending = false;
        convert_submitted = true;
        convert_query_pending = use_conv_query;
        rgb_initialized[curr_rgb] = true;
        if (real_rgb_separate) {
            real_rgb_initialized[curr_rgb] = true;
        }
        const auto convert_t1 = std::chrono::steady_clock::now();
        const double convert_submit_ms = static_cast<double>(
            std::chrono::duration_cast<std::chrono::microseconds>(convert_t1 - convert_t0).count()) / 1000.0;

        // Track real frame interval EMA for ZeroPacer with jitter/drop outlier rejection.
        const auto now_arrival = std::chrono::steady_clock::now();
        if (last_arrival_steady.time_since_epoch().count() != 0) {
            const double dt_ns = static_cast<double>(
                std::chrono::duration_cast<std::chrono::nanoseconds>(now_arrival - last_arrival_steady).count());
            if (!arrival_filter.update(dt_ns)) {
                perf_window.ema_skips += 1;
            }
        }
        last_arrival_steady = now_arrival;

        // Update strictly increasing sequence counter.
        const std::uint64_t cur_sequence = ++frame_sequence;
        const SharedZeroFgConfig shared = readSharedZeroFgConfig();
        const int32_t gen_count = resolveZeroFgGenCount(
            shared.multiplierMode, shared.outputFrameRate, arrival_filter.inputFpsEma);
        const bool can_interp =
            zerofg_interpolator != nullptr &&
            prev_rgb_index >= 0 &&
            prev_sequence != 0 &&
            cur_sequence == prev_sequence + 1 &&
            gen_count > 0;
        const int32_t interp_count = can_interp ? gen_count : 0;
        const int32_t total_in_batch = interp_count + 1;
        const auto phases = computeZeroFgPhases(interp_count);
        const auto batch_interval = computeZeroPacerSlotInterval(
            shared.zeroPacerEnabled,
            total_in_batch,
            shared.outputFrameRate,
            shared.activeMultiplier,
            arrival_filter.emaNs,
            arrival_filter.inputFpsEma);
        const std::uint64_t epoch = active_swapchain_epoch.load(std::memory_order_acquire);

        const VkImageUsageFlags rgb_usage =
            VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT |
            VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;

        int64_t total_wait_ms = 0;
        double batch_acq_bp_ms = 0.0;
        double batch_acq_wait_ms = 0.0;
        std::vector<PresentToken> batch_tokens;
        batch_tokens.reserve(static_cast<std::size_t>(std::max(1, total_in_batch)));
        auto flush_batch_tokens = [&]() {
            if (batch_tokens.empty()) return;
            {
                std::lock_guard<std::mutex> lock(present_mutex);
                for (auto &tok : batch_tokens) {
                    present_queue.push_back(std::move(tok));
                }
                batch_tokens.clear();
                fg_queue_depth.store(static_cast<int32_t>(present_queue.size()), std::memory_order_release);
            }
            present_cv.notify_one();
        };
        const auto zfg_t0 = std::chrono::steady_clock::now();
        auto submit_swapchain_frame = [&](bool is_interp, float phase) -> bool {
            if (swapchain_needs_recreate.load(std::memory_order_acquire)) {
                return false;
            }
            // Anti-deadlock safeguard: if in-flight images hit max_in_flight while
            // holding deferred tokens from this batch, flush them to present_loop first.
            bool need_flush_deferred = false;
            if (!batch_tokens.empty()) {
                const std::uint32_t limit = std::max<std::uint32_t>(
                    2u, max_in_flight.load(std::memory_order_acquire));
                std::lock_guard<std::mutex> lock(present_mutex);
                need_flush_deferred = (in_flight_acquired >= limit);
            }
            if (need_flush_deferred) {
                flush_batch_tokens();
            }
            const auto wait_t0 = std::chrono::steady_clock::now();
            const bool slot_ready = wait_for_present_slot();
            const auto bp_t1 = std::chrono::steady_clock::now();
            batch_acq_bp_ms += static_cast<double>(
                std::chrono::duration_cast<std::chrono::microseconds>(bp_t1 - wait_t0).count()) / 1000.0;
            if (!slot_ready || swapchain_needs_recreate.load(std::memory_order_acquire)) {
                if (!slot_ready) {
                    fg_bp_skipped.fetch_add(1, std::memory_order_relaxed);
                }
                return false;
            }
            const std::uint32_t slot_idx = frame_slot_cursor % kZeroFgFrameContextCount;
            frame_slot_cursor++;
            FrameSlot &slot = frame_slots[slot_idx];
            wait_slot_fence(slot);
            total_wait_ms += std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - wait_t0).count();

            std::uint32_t img_idx = 0;
            const auto acq_t0 = std::chrono::steady_clock::now();
            const VkResult acq = vkAcquireNextImageKHR(
                device, swapchain, kAcquireTimeoutNs, slot.acquire_sem, VK_NULL_HANDLE, &img_idx);
            const auto acq_t1 = std::chrono::steady_clock::now();
            batch_acq_wait_ms += static_cast<double>(
                std::chrono::duration_cast<std::chrono::microseconds>(acq_t1 - acq_t0).count()) / 1000.0;
            if (acq == VK_ERROR_OUT_OF_DATE_KHR) {
                swapchain_needs_recreate.store(true, std::memory_order_release);
                LOGW("PyroWave ZeroFG: vkAcquireNextImageKHR OUT_OF_DATE; scheduling recreate");
                return false;
            }
            if (acq == VK_TIMEOUT || acq == VK_NOT_READY) {
                const std::uint64_t t = fg_acquire_timeouts.fetch_add(1, std::memory_order_relaxed) + 1;
                if (t == 1 || (t % 60) == 0) {
                    std::uint32_t cur_in_flight = 0;
                    std::size_t cur_q = 0;
                    {
                        std::lock_guard<std::mutex> lock(present_mutex);
                        cur_in_flight = in_flight_acquired;
                        cur_q = present_queue.size();
                    }
                    LOGW("PyroWave ZeroFG: vkAcquireNextImageKHR timeout count=%llu res=%d "
                         "inFlight=%u q=%zu imgs=%zu min=%u mode=%s isInterp=%d",
                         static_cast<unsigned long long>(t),
                         static_cast<int>(acq),
                         cur_in_flight,
                         cur_q,
                         swapchain_images.size(),
                         raw_min_image_count,
                         present_mode_name(swapchain_present_mode),
                         is_interp ? 1 : 0);
                }
                return false;
            }
            if (acq != VK_SUCCESS && acq != VK_SUBOPTIMAL_KHR) {
                swapchain_needs_recreate.store(true, std::memory_order_release);
                LOGW("PyroWave ZeroFG: vkAcquireNextImageKHR failed res=%d; scheduling recreate", static_cast<int>(acq));
                return false;
            }
            if (img_idx >= swapchain_images.size()) {
                return false;
            }
            {
                std::lock_guard<std::mutex> lock(present_mutex);
                in_flight_acquired += 1;
            }
            auto release_acquired = [this, &slot]() {
                if (device != VK_NULL_HANDLE && queue != VK_NULL_HANDLE &&
                    slot.acquire_sem != VK_NULL_HANDLE && slot.fence != VK_NULL_HANDLE) {
                    const VkPipelineStageFlags wait_stage = VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
                    VkSubmitInfo drain_info{
                        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
                        .pNext = nullptr,
                        .waitSemaphoreCount = 1,
                        .pWaitSemaphores = &slot.acquire_sem,
                        .pWaitDstStageMask = &wait_stage,
                        .commandBufferCount = 0,
                        .pCommandBuffers = nullptr,
                        .signalSemaphoreCount = 0,
                        .pSignalSemaphores = nullptr,
                    };
                    VkResult drain_res = VK_ERROR_DEVICE_LOST;
                    {
                        std::lock_guard<std::mutex> q_lock(queue_mutex);
                        vkResetFences(device, 1, &slot.fence);
                        drain_res = vkQueueSubmit(queue, 1, &drain_info, slot.fence);
                    }
                    if (drain_res == VK_SUCCESS) {
                        const VkResult wr = vkWaitForFences(
                            device, 1, &slot.fence, VK_TRUE, 200'000'000ULL);
                        if (wr != VK_SUCCESS) {
                            LOGW("PyroWave ZeroFG: release_acquired fence drain res=%d", static_cast<int>(wr));
                        }
                    } else {
                        LOGW("PyroWave ZeroFG: release_acquired semaphore drain submit res=%d", static_cast<int>(drain_res));
                    }
                    slot.submitted = false;
                    slot.query_pending = false;
                }
                {
                    std::lock_guard<std::mutex> lock(present_mutex);
                    if (in_flight_acquired > 0) in_flight_acquired -= 1;
                }
                present_slot_cv.notify_one();
            };

            VkCommandBuffer cmd = slot.cmd;
            if (vkResetCommandBuffer(cmd, 0) != VK_SUCCESS ||
                vkBeginCommandBuffer(cmd, &begin_info) != VK_SUCCESS) {
                release_acquired();
                return false;
            }
            const bool use_frame_query = (frame_query_pool != VK_NULL_HANDLE);
            const std::uint32_t query_base = slot.query_slot * 2u;
            if (use_frame_query) {
                vkCmdResetQueryPool(cmd, frame_query_pool, query_base, 2);
                vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, frame_query_pool, query_base);
            }
            VkImage dst_img = swapchain_images[img_idx];
            if (is_interp) {
                zerofg::Image prev_img{};
                prev_img.image = rgb_ring[prev_rgb_index].image;
                prev_img.view = rgb_ring[prev_rgb_index].view;
                prev_img.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                prev_img.format = swapchain_format;
                prev_img.width = fg_extent.width;
                prev_img.height = fg_extent.height;
                prev_img.usage = rgb_usage;
                prev_img.tiling = VK_IMAGE_TILING_OPTIMAL;
                prev_img.creation_facts_known = true;
                prev_img.sequence = prev_sequence;

                zerofg::Image cur_img{};
                cur_img.image = rgb_ring[curr_rgb].image;
                cur_img.view = rgb_ring[curr_rgb].view;
                cur_img.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                cur_img.format = swapchain_format;
                cur_img.width = fg_extent.width;
                cur_img.height = fg_extent.height;
                cur_img.usage = rgb_usage;
                cur_img.tiling = VK_IMAGE_TILING_OPTIMAL;
                cur_img.creation_facts_known = true;
                cur_img.sequence = cur_sequence;

                if (!fg_scaled) {
                    VkImageMemoryBarrier dst_pre{
                        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                        .srcAccessMask = 0,
                        .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                        .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                        .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .image = dst_img,
                        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                    };
                    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                                         VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                                         0, 0, nullptr, 0, nullptr, 1, &dst_pre);

                    zerofg::Image sw_img{};
                    sw_img.image = dst_img;
                    sw_img.view = swapchain_views[img_idx];
                    sw_img.layout = VK_IMAGE_LAYOUT_GENERAL;
                    sw_img.format = swapchain_format;
                    sw_img.width = swapchain_extent.width;
                    sw_img.height = swapchain_extent.height;
                    sw_img.usage = VK_IMAGE_USAGE_STORAGE_BIT |
                                   (swapchain_supports_transfer_dst ? VK_IMAGE_USAGE_TRANSFER_DST_BIT : 0u);
                    sw_img.tiling = VK_IMAGE_TILING_OPTIMAL;
                    sw_img.creation_facts_known = true;

                    const zerofg::Status z_status = zerofg_interpolator->Interpolate(
                        cmd, slot_idx, prev_img, cur_img, phase, sw_img);
                    if (z_status != zerofg::Status::kSuccess) {
                        LOGW("PyroWave ZeroFG: Interpolate failed phase=%.2f status=%s",
                             phase, zeroFgStatusName(z_status));
                        vkEndCommandBuffer(cmd);
                        release_acquired();
                        swapchain_needs_recreate.store(true, std::memory_order_release);
                        return false;
                    }
                    VkImageMemoryBarrier dst_post{
                        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                        .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                        .dstAccessMask = 0,
                        .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                        .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .image = dst_img,
                        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                    };
                    vkCmdPipelineBarrier(cmd,
                                         VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                                         VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                                         0, 0, nullptr, 0, nullptr, 1, &dst_post);
                } else {
                    const VkAccessFlags prev_shared_access =
                        VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT |
                        VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
                    VkImageMemoryBarrier out_pre{
                        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                        .srcAccessMask = fg_interp_out_initialized ? prev_shared_access : 0u,
                        .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                        .oldLayout = fg_interp_out_initialized
                            ? VK_IMAGE_LAYOUT_GENERAL
                            : VK_IMAGE_LAYOUT_UNDEFINED,
                        .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .image = fg_interp_out.image,
                        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                    };
                    vkCmdPipelineBarrier(
                        cmd,
                        fg_interp_out_initialized
                            ? (VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT)
                            : VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                        0, 0, nullptr, 0, nullptr, 1, &out_pre);

                    zerofg::Image fg_out{};
                    fg_out.image = fg_interp_out.image;
                    fg_out.view = fg_interp_out.view;
                    fg_out.layout = VK_IMAGE_LAYOUT_GENERAL;
                    fg_out.format = swapchain_format;
                    fg_out.width = fg_extent.width;
                    fg_out.height = fg_extent.height;
                    fg_out.usage = rgb_usage;
                    fg_out.tiling = VK_IMAGE_TILING_OPTIMAL;
                    fg_out.creation_facts_known = true;

                    const zerofg::Status z_status = zerofg_interpolator->Interpolate(
                        cmd, slot_idx, prev_img, cur_img, phase, fg_out);
                    if (z_status != zerofg::Status::kSuccess) {
                        LOGW("PyroWave ZeroFG: scaled Interpolate failed phase=%.2f status=%s",
                             phase, zeroFgStatusName(z_status));
                        vkEndCommandBuffer(cmd);
                        release_acquired();
                        swapchain_needs_recreate.store(true, std::memory_order_release);
                        return false;
                    }
                    fg_interp_out_initialized = true;

                    const bool can_sgsr =
                        sgsr_pipeline != VK_NULL_HANDLE &&
                        img_idx < sgsr_ds_sets.size();
                    const bool can_fsr =
                        fsr_easu_pipeline != VK_NULL_HANDLE &&
                        fsr_rcas_pipeline != VK_NULL_HANDLE &&
                        fsr_easu_ds != VK_NULL_HANDLE &&
                        img_idx < fsr_rcas_ds_sets.size();
                    const bool want_fsr = want_fsr_upscale();
                    const bool use_sgsr =
                        want_fsr && applied_upscale_mode == kUpscaleModeSgsr1 && can_sgsr;
                    const bool use_bilinear =
                        (!want_fsr && can_blit_linear(swapchain_format, swapchain_format)) ||
                        (!use_sgsr && !can_fsr);

                    if (use_sgsr) {
                        VkImageMemoryBarrier sgsr_pre[2]{};
                        sgsr_pre[0] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                            .dstAccessMask = VK_ACCESS_SHADER_READ_BIT,
                            .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = fg_interp_out.image,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        sgsr_pre[1] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = 0,
                            .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                            .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                            .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = dst_img,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        vkCmdPipelineBarrier(
                            cmd,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, 0, nullptr, 0, nullptr, 2, sgsr_pre);

                        const auto sgsr_pc = SgsrUpscaler::buildPushConstants(
                            fg_extent.width, fg_extent.height,
                            swapchain_extent.width, swapchain_extent.height);
                        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, sgsr_pipeline);
                        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                                                fsr_pipeline_layout, 0, 1, &sgsr_ds_sets[img_idx], 0, nullptr);
                        vkCmdPushConstants(cmd, fsr_pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT,
                                           0, sizeof(sgsr_pc), &sgsr_pc);
                        const std::uint32_t gx = SgsrUpscaler::dispatchGroupCount(swapchain_extent.width);
                        const std::uint32_t gy = SgsrUpscaler::dispatchGroupCount(swapchain_extent.height);
                        vkCmdDispatch(cmd, gx, gy, 1);

                        VkImageMemoryBarrier sgsr_post[2]{};
                        sgsr_post[0] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = VK_ACCESS_SHADER_READ_BIT,
                            .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                            .oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                            .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = fg_interp_out.image,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        sgsr_post[1] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                            .dstAccessMask = 0,
                            .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = dst_img,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        vkCmdPipelineBarrier(
                            cmd,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT |
                                VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                            0, 0, nullptr, 0, nullptr, 2, sgsr_post);
                    } else if (use_bilinear) {
                        VkImageMemoryBarrier blit_pre[2]{};
                        blit_pre[0] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                            .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
                            .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = fg_interp_out.image,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        blit_pre[1] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = 0,
                            .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
                            .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                            .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = dst_img,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        vkCmdPipelineBarrier(
                            cmd,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                            VK_PIPELINE_STAGE_TRANSFER_BIT,
                            0, 0, nullptr, 0, nullptr, 2, blit_pre);

                        VkImageBlit blit_region{};
                        blit_region.srcSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 };
                        blit_region.srcOffsets[0] = { 0, 0, 0 };
                        blit_region.srcOffsets[1] = {
                            static_cast<std::int32_t>(fg_extent.width),
                            static_cast<std::int32_t>(fg_extent.height), 1 };
                        blit_region.dstSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 };
                        blit_region.dstOffsets[0] = { 0, 0, 0 };
                        blit_region.dstOffsets[1] = {
                            static_cast<std::int32_t>(swapchain_extent.width),
                            static_cast<std::int32_t>(swapchain_extent.height), 1 };
                        vkCmdBlitImage(cmd,
                                       fg_interp_out.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                                       dst_img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                                       1, &blit_region, VK_FILTER_LINEAR);

                        VkImageMemoryBarrier blit_post[2]{};
                        blit_post[0] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
                            .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                            .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                            .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = fg_interp_out.image,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        blit_post[1] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
                            .dstAccessMask = 0,
                            .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                            .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = dst_img,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        vkCmdPipelineBarrier(
                            cmd,
                            VK_PIPELINE_STAGE_TRANSFER_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT |
                                VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                            0, 0, nullptr, 0, nullptr, 2, blit_post);
                    } else {
                        VkImageMemoryBarrier fsr_pre[3]{};
                        fsr_pre[0] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                            .dstAccessMask = VK_ACCESS_SHADER_READ_BIT,
                            .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = fg_interp_out.image,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        fsr_pre[1] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = prev_shared_access,
                            .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                            .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                            .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = fsr_mid.image,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        fsr_pre[2] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = 0,
                            .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                            .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                            .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = dst_img,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        vkCmdPipelineBarrier(
                            cmd,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, 0, nullptr, 0, nullptr, 3, fsr_pre);

                        const auto easu_pc = FsrUpscaler::buildEasuConstants(
                            fg_extent.width, fg_extent.height,
                            swapchain_extent.width, swapchain_extent.height);
                        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, fsr_easu_pipeline);
                        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                                                fsr_pipeline_layout, 0, 1, &fsr_easu_ds, 0, nullptr);
                        vkCmdPushConstants(cmd, fsr_pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT,
                                           0, sizeof(easu_pc), &easu_pc);
                        const std::uint32_t gx = FsrUpscaler::dispatchGroupCount(swapchain_extent.width);
                        const std::uint32_t gy = FsrUpscaler::dispatchGroupCount(swapchain_extent.height);
                        vkCmdDispatch(cmd, gx, gy, 1);

                        VkImageMemoryBarrier rcas_barrier{
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                            .dstAccessMask = VK_ACCESS_SHADER_READ_BIT,
                            .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = fsr_mid.image,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        vkCmdPipelineBarrier(cmd,
                                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                             0, 0, nullptr, 0, nullptr, 1, &rcas_barrier);

                        const auto rcas_pc = FsrUpscaler::buildRcasConstants();
                        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, fsr_rcas_pipeline);
                        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE,
                                                fsr_pipeline_layout, 0, 1, &fsr_rcas_ds_sets[img_idx], 0, nullptr);
                        vkCmdPushConstants(cmd, fsr_pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT,
                                           0, sizeof(rcas_pc), &rcas_pc);
                        vkCmdDispatch(cmd, gx, gy, 1);

                        VkImageMemoryBarrier fsr_post[2]{};
                        fsr_post[0] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = VK_ACCESS_SHADER_READ_BIT,
                            .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                            .oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                            .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = fg_interp_out.image,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        fsr_post[1] = {
                            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                            .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                            .dstAccessMask = 0,
                            .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                            .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                            .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                            .image = dst_img,
                            .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                        };
                        vkCmdPipelineBarrier(
                            cmd,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT |
                                VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                            0, 0, nullptr, 0, nullptr, 2, fsr_post);
                    }
                }
            } else {
                record_rgb_to_swapchain(cmd, curr_rgb, img_idx, dst_img);
            }
            if (use_frame_query) {
                vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, frame_query_pool, query_base + 1u);
            }
            if (vkEndCommandBuffer(cmd) != VK_SUCCESS) {
                release_acquired();
                return false;
            }
            const VkPipelineStageFlags acq_stage =
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT;
            VkSubmitInfo frame_submit{
                .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
                .waitSemaphoreCount = 1,
                .pWaitSemaphores = &slot.acquire_sem,
                .pWaitDstStageMask = &acq_stage,
                .commandBufferCount = 1,
                .pCommandBuffers = &cmd,
                .signalSemaphoreCount = 1,
                .pSignalSemaphores = &slot.render_done_sem,
            };
            VkResult sub_res = VK_ERROR_DEVICE_LOST;
            {
                std::lock_guard<std::mutex> q_lock(queue_mutex);
                sub_res = vkQueueSubmit(queue, 1, &frame_submit, slot.fence);
            }
            if (sub_res != VK_SUCCESS) {
                LOGW("PyroWave ZeroFG: frame vkQueueSubmit failed res=%d", static_cast<int>(sub_res));
                release_acquired();
                swapchain_needs_recreate.store(true, std::memory_order_release);
                return false;
            }
            slot.submitted = true;
            slot.query_pending = use_frame_query;
            slot.query_is_interp = is_interp;
            slot.rgb_ref_a = curr_rgb;
            slot.rgb_ref_b = is_interp ? prev_rgb_index : -1;

            PresentToken token{};
            token.queue = queue;
            token.swapchain = swapchain;
            token.image_index = img_idx;
            token.wait_sem = slot.render_done_sem;
            token.epoch = epoch;
            token.is_interp = is_interp;
            token.paced_interval = batch_interval;
            token.enqueued_at = std::chrono::steady_clock::now();
            batch_tokens.push_back(std::move(token));
            return true;
        };

        for (int32_t i = 0; i < interp_count; ++i) {
            if (!submit_swapchain_frame(true, phases[i])) {
                fg_interp_skipped.fetch_add(static_cast<std::uint64_t>(interp_count - i),
                                            std::memory_order_relaxed);
                break;
            }
        }
        (void)submit_swapchain_frame(false, 1.0F);
        flush_batch_tokens();
        const auto zfg_t1 = std::chrono::steady_clock::now();
        const double zerofg_submit_ms = static_cast<double>(
            std::chrono::duration_cast<std::chrono::microseconds>(zfg_t1 - zfg_t0).count()) / 1000.0;
        const double pyro_decode_submit_ms = static_cast<double>(
            std::chrono::duration_cast<std::chrono::microseconds>(decode_end - decode_start).count()) / 1000.0;

        perf_window.real_frames += 1;
        perf_window.pyro_decode_submit_ms_sum += pyro_decode_submit_ms;
        perf_window.convert_wait_ms_sum += last_convert_wait_ms;
        perf_window.convert_submit_ms_sum += convert_submit_ms;
        perf_window.zerofg_submit_ms_sum += zerofg_submit_ms;
        perf_window.acq_wait_ms_sum += batch_acq_wait_ms;
        perf_window.acq_bp_ms_sum += batch_acq_bp_ms;
        if (perf_window.real_frames >= 60) {
            perf_logged_real_frames += perf_window.real_frames;
            const double denom = static_cast<double>(perf_window.real_frames);
            const std::uint64_t pres_n = perf_present_samples.exchange(0, std::memory_order_acq_rel);
            const std::uint64_t pres_us_sum = perf_present_us_sum.exchange(0, std::memory_order_acq_rel);
            const std::uint64_t q2p_us_sum = perf_q2p_us_sum.exchange(0, std::memory_order_acq_rel);
            const double avg_pres_us = pres_n > 0 ? static_cast<double>(pres_us_sum) / static_cast<double>(pres_n) : 0.0;
            const double avg_q2p_ms = pres_n > 0 ? (static_cast<double>(q2p_us_sum) / static_cast<double>(pres_n)) / 1000.0 : 0.0;
            const double avg_gpu_conv_ms = perf_window.gpu_convert_samples > 0
                ? perf_window.gpu_convert_ms_sum / static_cast<double>(perf_window.gpu_convert_samples) : -1.0;
            const double avg_gpu_interp_ms = perf_window.gpu_interp_samples > 0
                ? perf_window.gpu_interp_ms_sum / static_cast<double>(perf_window.gpu_interp_samples) : -1.0;
            const double avg_gpu_copy_ms = perf_window.gpu_copy_samples > 0
                ? perf_window.gpu_copy_ms_sum / static_cast<double>(perf_window.gpu_copy_samples) : -1.0;
            std::uint32_t cur_in_flight = 0;
            std::size_t cur_q = 0;
            {
                std::lock_guard<std::mutex> lock(present_mutex);
                cur_in_flight = in_flight_acquired;
                cur_q = present_queue.size();
            }
            const char *scaler_name = effective_scaler_name();
            LOGI("PyroWave ZeroFG perf: frames=%llu inFps=%.1f activeMult=%d mode=%s fg=%ux%u scaler=%s "
                 "pyroDecodeSubmitMs=%.2f convertWaitMs=%.2f convertSubmitMs=%.2f "
                 "zerofgSubmitMs=%.2f acqWaitMs=%.2f acqBackpressureMs=%.2f "
                 "presentUs=%.0f queueToPresentMs=%.2f "
                 "gpuConvertMs=%.2f gpuInterpMs=%.2f(n=%u) gpuCopyMs=%.2f "
                 "inFlight=%u/%u q=%zu timeouts=%llu presTimeouts=%llu drops=%llu "
                 "interpSkip=%llu bpSkip=%llu emaSkips=%llu",
                 static_cast<unsigned long long>(perf_logged_real_frames),
                 arrival_filter.inputFpsEma,
                 shared.activeMultiplier,
                 present_mode_name(swapchain_present_mode),
                 fg_extent.width,
                 fg_extent.height,
                 scaler_name,
                 perf_window.pyro_decode_submit_ms_sum / denom,
                 perf_window.convert_wait_ms_sum / denom,
                 perf_window.convert_submit_ms_sum / denom,
                 perf_window.zerofg_submit_ms_sum / denom,
                 perf_window.acq_wait_ms_sum / denom,
                 perf_window.acq_bp_ms_sum / denom,
                 avg_pres_us,
                 avg_q2p_ms,
                 avg_gpu_conv_ms,
                 avg_gpu_interp_ms,
                 perf_window.gpu_interp_samples,
                 avg_gpu_copy_ms,
                 cur_in_flight,
                 max_in_flight.load(std::memory_order_acquire),
                 cur_q,
                 static_cast<unsigned long long>(fg_acquire_timeouts.load(std::memory_order_relaxed)),
                 static_cast<unsigned long long>(fg_present_timeouts.load(std::memory_order_relaxed)),
                 static_cast<unsigned long long>(fg_drops.load(std::memory_order_relaxed)),
                 static_cast<unsigned long long>(fg_interp_skipped.load(std::memory_order_relaxed)),
                 static_cast<unsigned long long>(fg_bp_skipped.load(std::memory_order_relaxed)),
                 static_cast<unsigned long long>(perf_window.ema_skips));
            perf_window.reset();
        }

        prev_rgb_index = curr_rgb;
        prev_sequence = cur_sequence;
        fg_last_wait_ms.store(static_cast<int32_t>(std::clamp<int64_t>(total_wait_ms, 0, 60000)),
                              std::memory_order_release);
        publish_zerofg_stats();

        if (dynamic_hdr_format != DYNAMIC_HDR_FORMAT_NONE && !dynamic_hdr_logged) {
            LOGI("PyroWave dynamic HDR (ZeroFG) submitted: format=%d presentation=application-mapped output=%s target_peak=%.1f",
                 dynamic_hdr_format, hdr_mode == 2 ? "HLG" : "PQ", target_peak_nits);
            dynamic_hdr_logged = true;
        }
        const auto present_end = std::chrono::steady_clock::now();
        last_decode_time_us = static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::microseconds>(decode_end - decode_start).count());
        last_present_time_us = static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::microseconds>(present_end - present_start).count());
        last_submit_failure = nullptr;
        return 0;
    }

    int submit_locked(const std::uint8_t *data, std::size_t length,
                      const std::uint8_t* frame_metadata, std::size_t metadata_length) {
        // A failed submission may still own GPU resources (including the LUT).
        // Only teardown/reinitialization may make this handle reusable.
        if (submit_failed) return -1;
        // Wait for the previous frame's YUV->RGB conversion (planes[0..2]) before
        // checking config or writing new decoded YUV data. ZeroFG and present run async.
        wait_convert_fence_if_pending();
        sync_live_config_locked();
        const auto frame_number = ++submitted_frames;
        const auto decode_start = std::chrono::steady_clock::now();
        if (!ready_for_submit()) return submit_failure("decoder-not-ready");
        if (hdr_mode != 0 && !hdr_snapshot.enabled) return submit_failure("hdr-mode-disabled");
        if (data == nullptr || length == 0) return submit_failure("invalid-packet");
        if (api.push(decoder, data, length) != PYROWAVE_SUCCESS) {
            return submit_failure("push-packet", static_cast<int>(PYROWAVE_ERROR_GENERIC), length);
        }
        if (!api.ready(decoder, false)) {
            api.clear_decoder(decoder);
            return PYROWAVE_SUBMIT_FRAME_DROPPED;
        }
        pyrowave_color_metadata metadata {};
        if (!api.get_color_metadata(decoder, &metadata)) return submit_failure("color-metadata", 0, length);
        const bool expected_hdr = hdr_mode != 0;
        const auto expected_transfer = hdr_mode == 2 ? PYROWAVE_TRANSFER_HLG : PYROWAVE_TRANSFER_PQ;
        if ((expected_hdr && (metadata.primaries != PYROWAVE_COLOR_PRIMARIES_BT2020 ||
                              metadata.transfer != expected_transfer ||
                              metadata.transform != PYROWAVE_YCBCR_BT2020)) ||
            (!expected_hdr && (metadata.primaries != PYROWAVE_COLOR_PRIMARIES_BT709 ||
                               metadata.transfer != PYROWAVE_TRANSFER_BT709 ||
                               metadata.transform != PYROWAVE_YCBCR_BT709)) ||
            metadata.range != (full_range ? PYROWAVE_YCBCR_FULL : PYROWAVE_YCBCR_LIMITED)) {
            LOGW("PyroWave color metadata mismatch (frame=%llu, hdr=%d, range=%d, primaries=%d, transfer=%d, transform=%d)",
                 static_cast<unsigned long long>(frame_number), hdr_mode, metadata.range,
                 metadata.primaries, metadata.transfer, metadata.transform);
            return submit_failure("color-metadata-mismatch", 0, length);
        }
        moonlight::pyrowave::dynamic_hdr_payload vivid{};
        if (!update_dynamic_mapping(frame_metadata, metadata_length, vivid)) {
            return submit_failure("dynamic-hdr-metadata", 0, metadata_length);
        }
        // If native_vivid just resolved while ZeroFG was active, tear down ZeroFG
        // and fall back to direct output so dynamic metadata is preserved per frame.
        if (dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::native_vivid &&
            zerofg_active.load(std::memory_order_acquire)) {
            if (!recreate_swapchain_and_zerofg_locked("native-vivid-direct")) {
                return submit_failure("native-vivid-recreate", 0, metadata_length);
            }
        }
        pyrowave_gpu_buffers buffers{};
        for (std::size_t i = 0; i < 3; ++i) buffers.planes[i] = plane_views[i];
        pyrowave_gpu_sync_operation release_sync{
            .images = nullptr,
            .num_images = 0,
            .sync = { decode_complete_semaphore, 0 },
        };
        const auto decode_result = api.decode_gpu(decoder, nullptr, &release_sync, &buffers);
        if (decode_result != PYROWAVE_SUCCESS) {
            return submit_failure("decode-gpu", static_cast<int>(decode_result), length);
        }
        decode_signal_pending = true;
        // The GPU completion is handed to the conversion submission through
        // decode_complete_semaphore. Do not wait here: decode_end is the host
        // submission boundary, while the following interval includes the
        // semaphore wait, YUV conversion, and presentation submission.
        const auto decode_end = std::chrono::steady_clock::now();

        if (zerofg_active.load(std::memory_order_acquire)) {
            return submit_locked_zerofg(length, metadata_length, decode_start, decode_end);
        }

        const auto present_start = decode_end;
        std::uint32_t image_index = 0;
        VkResult acquire = vkAcquireNextImageKHR(device, swapchain, kAcquireTimeoutNs, acquire_semaphore, VK_NULL_HANDLE, &image_index);
        if (acquire == VK_ERROR_OUT_OF_DATE_KHR) {
            swapchain_needs_recreate.store(true, std::memory_order_release);
            (void)consume_pending_decode_signal();
            LOGW("PyroWave direct: vkAcquireNextImageKHR OUT_OF_DATE; scheduling recreate");
            return PYROWAVE_SUBMIT_FRAME_DROPPED;
        }
        if (acquire == VK_TIMEOUT || acquire == VK_NOT_READY) {
            const std::uint64_t t = fg_acquire_timeouts.fetch_add(1, std::memory_order_relaxed) + 1;
            (void)consume_pending_decode_signal();
            if (t == 1 || (t % 60) == 0) {
                LOGW("PyroWave direct: vkAcquireNextImageKHR timeout count=%llu res=%d imgs=%zu min=%u mode=%s",
                     static_cast<unsigned long long>(t),
                     static_cast<int>(acquire),
                     swapchain_images.size(),
                     raw_min_image_count,
                     present_mode_name(swapchain_present_mode));
            }
            return PYROWAVE_SUBMIT_FRAME_DROPPED;
        }
        if (acquire != VK_SUCCESS && acquire != VK_SUBOPTIMAL_KHR) {
            return submit_failure_after_decode("acquire-image", acquire, length);
        }
        if (image_index >= swapchain_images.size() || image_index >= descriptor_sets.size()) {
            return submit_failure_after_decode("acquire-image-index", 0, length);
        }
        VkCommandBufferBeginInfo begin_info{ .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
                                             .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT };
        const auto reset_command_result = vkResetCommandBuffer(command_buffer, 0);
        if (reset_command_result != VK_SUCCESS) {
            return submit_failure_after_decode("reset-command-buffer", reset_command_result, length);
        }
        const auto begin_result = vkBeginCommandBuffer(command_buffer, &begin_info);
        if (begin_result != VK_SUCCESS) {
            return submit_failure_after_decode("begin-command-buffer", begin_result, length);
        }
        const bool can_direct_sgsr =
            applied_upscale_mode == kUpscaleModeSgsr1 &&
            sgsr_pipeline != VK_NULL_HANDLE &&
            image_index < direct_sgsr_ds_sets.size();
        const bool can_direct_fsr =
            applied_upscale_mode == kUpscaleModeFsr1 &&
            fsr_easu_pipeline != VK_NULL_HANDLE &&
            fsr_rcas_pipeline != VK_NULL_HANDLE &&
            direct_easu_ds != VK_NULL_HANDLE &&
            image_index < fsr_rcas_ds_sets.size();
        const bool use_direct_upscale =
            want_direct_upscale() &&
            direct_stream_rgb.image != VK_NULL_HANDLE &&
            direct_convert_ds != VK_NULL_HANDLE &&
            (can_direct_sgsr || can_direct_fsr);
        const bool use_direct_query = use_direct_upscale && (convert_query_pool != VK_NULL_HANDLE);
        if (use_direct_query) {
            vkCmdResetQueryPool(command_buffer, convert_query_pool, 0, 2);
            vkCmdWriteTimestamp(command_buffer, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, convert_query_pool, 0);
        }
        if (dynamic_hdr_format != DYNAMIC_HDR_FORMAT_NONE &&
            dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::application_mapped) {
            VkMemoryBarrier metadata_visibility{.sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_HOST_WRITE_BIT, .dstAccessMask = VK_ACCESS_SHADER_READ_BIT};
            vkCmdPipelineBarrier(command_buffer, VK_PIPELINE_STAGE_HOST_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                 0, 1, &metadata_visibility, 0, nullptr, 0, nullptr);
        }
        std::array<VkImageMemoryBarrier, 4> barriers{};
        const VkAccessFlags plane_write_access = fragment_path
            ? VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
            : VK_ACCESS_SHADER_WRITE_BIT;
        const VkPipelineStageFlags plane_write_stage = fragment_path
            ? VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
            : VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        for (std::size_t i = 0; i < 3; ++i) {
            barriers[i] = { .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .srcAccessMask = plane_write_access,
                .dstAccessMask = VK_ACCESS_SHADER_READ_BIT, .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .image = planes[i].image,
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
        }
        const shader_constants constants{
            .scale_x = 1.0F,
            .scale_y = 1.0F,
            .full_range = full_range ? 1.0F : 0.0F,
            .reserved = dynamic_hdr_format != DYNAMIC_HDR_FORMAT_NONE &&
                dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::application_mapped ? 1.0F : 0.0F,
            .hdr_mode = static_cast<float>(hdr_mode),
            .source_peak_nits = hdr_mode == 2 ? dynamic_scene.hlg_nominal_peak_nits : 10000.0F,
            .target_peak_nits = target_peak_nits,
            .saturation = dynamic_scene.hdr10plus.saturation_weight,
            .padding = 0.0F,
        };
        if (use_direct_upscale) {
            // Fused 1x spatial upscale inside the same command buffer (single vkQueueSubmit):
            // YUV -> direct_stream_rgb (stream size) -> SGSR1 / FSR1 -> swapchain_images[image_index].
            barriers[3] = { .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .srcAccessMask = 0,
                .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT, .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                .newLayout = VK_IMAGE_LAYOUT_GENERAL, .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .image = direct_stream_rgb.image,
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
            vkCmdPipelineBarrier(command_buffer, plane_write_stage,
                                 VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 0, nullptr, 0, nullptr,
                                 static_cast<std::uint32_t>(barriers.size()), barriers.data());
            vkCmdBindPipeline(command_buffer, VK_PIPELINE_BIND_POINT_COMPUTE, conversion_pipeline);
            vkCmdBindDescriptorSets(command_buffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline_layout,
                                    0, 1, &direct_convert_ds, 0, nullptr);
            vkCmdPushConstants(command_buffer, pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT,
                               0, sizeof(constants), &constants);
            const std::uint32_t src_w = static_cast<std::uint32_t>(std::max(1, width));
            const std::uint32_t src_h = static_cast<std::uint32_t>(std::max(1, height));
            vkCmdDispatch(command_buffer, (src_w + 7u) / 8u, (src_h + 7u) / 8u, 1);

            // Restore YUV planes + prepare direct_stream_rgb & swapchain (+ fsr_mid for FSR1).
            std::array<VkImageMemoryBarrier, 6> mid_barriers{};
            for (std::size_t i = 0; i < 3; ++i) {
                mid_barriers[i] = { .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                    .srcAccessMask = VK_ACCESS_SHADER_READ_BIT, .dstAccessMask = plane_write_access,
                    .oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .image = planes[i].image, .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
            }
            mid_barriers[3] = { .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT, .dstAccessMask = VK_ACCESS_SHADER_READ_BIT,
                .oldLayout = VK_IMAGE_LAYOUT_GENERAL, .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = direct_stream_rgb.image, .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
            mid_barriers[4] = { .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = 0, .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED, .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = swapchain_images[image_index], .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
            std::uint32_t mid_count = 5u;
            if (can_direct_fsr) {
                mid_barriers[5] = { .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                    .srcAccessMask = 0, .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                    .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED, .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .image = fsr_mid.image, .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
                mid_count = 6u;
            }
            vkCmdPipelineBarrier(command_buffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                 plane_write_stage | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                                 0, nullptr, 0, nullptr, mid_count, mid_barriers.data());

            if (can_direct_sgsr) {
                const auto sgsr_pc = SgsrUpscaler::buildPushConstants(
                    src_w, src_h, swapchain_extent.width, swapchain_extent.height);
                vkCmdBindPipeline(command_buffer, VK_PIPELINE_BIND_POINT_COMPUTE, sgsr_pipeline);
                vkCmdBindDescriptorSets(command_buffer, VK_PIPELINE_BIND_POINT_COMPUTE,
                                        fsr_pipeline_layout, 0, 1,
                                        &direct_sgsr_ds_sets[image_index], 0, nullptr);
                vkCmdPushConstants(command_buffer, fsr_pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT,
                                   0, sizeof(sgsr_pc), &sgsr_pc);
                vkCmdDispatch(command_buffer,
                              SgsrUpscaler::dispatchGroupCount(swapchain_extent.width),
                              SgsrUpscaler::dispatchGroupCount(swapchain_extent.height), 1);
            } else {
                const auto easu_pc = FsrUpscaler::buildEasuConstants(
                    src_w, src_h, swapchain_extent.width, swapchain_extent.height);
                vkCmdBindPipeline(command_buffer, VK_PIPELINE_BIND_POINT_COMPUTE, fsr_easu_pipeline);
                vkCmdBindDescriptorSets(command_buffer, VK_PIPELINE_BIND_POINT_COMPUTE,
                                        fsr_pipeline_layout, 0, 1, &direct_easu_ds, 0, nullptr);
                vkCmdPushConstants(command_buffer, fsr_pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT,
                                   0, sizeof(easu_pc), &easu_pc);
                const std::uint32_t gx = FsrUpscaler::dispatchGroupCount(swapchain_extent.width);
                const std::uint32_t gy = FsrUpscaler::dispatchGroupCount(swapchain_extent.height);
                vkCmdDispatch(command_buffer, gx, gy, 1);

                VkImageMemoryBarrier rcas_barrier{
                    .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                    .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT,
                    .dstAccessMask = VK_ACCESS_SHADER_READ_BIT,
                    .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                    .newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                    .image = fsr_mid.image,
                    .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                };
                vkCmdPipelineBarrier(command_buffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                     VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                                     0, nullptr, 0, nullptr, 1, &rcas_barrier);

                const auto rcas_pc = FsrUpscaler::buildRcasConstants();
                vkCmdBindPipeline(command_buffer, VK_PIPELINE_BIND_POINT_COMPUTE, fsr_rcas_pipeline);
                vkCmdBindDescriptorSets(command_buffer, VK_PIPELINE_BIND_POINT_COMPUTE,
                                        fsr_pipeline_layout, 0, 1,
                                        &fsr_rcas_ds_sets[image_index], 0, nullptr);
                vkCmdPushConstants(command_buffer, fsr_pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT,
                                   0, sizeof(rcas_pc), &rcas_pc);
                vkCmdDispatch(command_buffer, gx, gy, 1);
            }

            VkImageMemoryBarrier output_barrier{ .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT, .dstAccessMask = 0,
                .oldLayout = VK_IMAGE_LAYOUT_GENERAL, .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = swapchain_images[image_index], .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
            vkCmdPipelineBarrier(command_buffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                 VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, nullptr, 0, nullptr, 1, &output_barrier);
            if (use_direct_query) {
                vkCmdWriteTimestamp(command_buffer, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, convert_query_pool, 1);
            }
        } else {
            barriers[3] = { .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .srcAccessMask = 0,
                .dstAccessMask = VK_ACCESS_SHADER_WRITE_BIT, .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,
                .newLayout = VK_IMAGE_LAYOUT_GENERAL, .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .image = swapchain_images[image_index],
                .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
            vkCmdPipelineBarrier(command_buffer, plane_write_stage,
                                 VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 0, nullptr, 0, nullptr,
                                 static_cast<std::uint32_t>(barriers.size()), barriers.data());
            vkCmdBindPipeline(command_buffer, VK_PIPELINE_BIND_POINT_COMPUTE, conversion_pipeline);
            vkCmdBindDescriptorSets(command_buffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline_layout, 0, 1, &descriptor_sets[image_index], 0, nullptr);
            vkCmdPushConstants(command_buffer, pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(constants), &constants);
            vkCmdDispatch(command_buffer, (swapchain_extent.width + 7) / 8, (swapchain_extent.height + 7) / 8, 1);
            VkImageMemoryBarrier output_barrier{ .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT, .dstAccessMask = 0,
                .oldLayout = VK_IMAGE_LAYOUT_GENERAL, .newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = swapchain_images[image_index], .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 } };
            vkCmdPipelineBarrier(command_buffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                 VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, 0, nullptr, 0, nullptr, 1, &output_barrier);
            for (std::size_t i = 0; i < 3; ++i) {
                barriers[i].srcAccessMask = VK_ACCESS_SHADER_READ_BIT;
                barriers[i].dstAccessMask = plane_write_access;
                barriers[i].oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                barriers[i].newLayout = VK_IMAGE_LAYOUT_GENERAL;
            }
            vkCmdPipelineBarrier(command_buffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                 plane_write_stage, 0, 0, nullptr, 0, nullptr, 3, barriers.data());
        }
        const auto end_result = vkEndCommandBuffer(command_buffer);
        if (end_result != VK_SUCCESS) {
            return submit_failure_after_decode("end-command-buffer", end_result, length);
        }
        std::array<VkSemaphore, 2> wait_semaphores{ decode_complete_semaphore, acquire_semaphore };
        std::array<VkPipelineStageFlags, 2> wait_stages{
            plane_write_stage | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            plane_write_stage | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
        };
        VkSubmitInfo submit{ .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
            .waitSemaphoreCount = static_cast<std::uint32_t>(wait_semaphores.size()),
            .pWaitSemaphores = wait_semaphores.data(), .pWaitDstStageMask = wait_stages.data(),
            .commandBufferCount = 1, .pCommandBuffers = &command_buffer };
        if (loader_result.source == VulkanDriverSource::kTurnip) {
            // Turnip's KGSL backend crashes inside kgsl_syncobj_merge when merging
            // decode_complete_semaphore with an acquire semaphore in a single vkQueueSubmit
            // (null queue dereference at syncobj+0x1a0). Drain decode first so the submit
            // waits on at most one semaphore.
            if (!consume_pending_decode_signal()) {
                return submit_failure("turnip-drain-decode-sem", 0, length);
            }
            submit.waitSemaphoreCount = 1;
            submit.pWaitSemaphores = &acquire_semaphore;
            submit.pWaitDstStageMask = &wait_stages[1];
        }
        const auto queue_result = [&]() {
            std::lock_guard<std::mutex> q_lock(queue_mutex);
            return vkQueueSubmit(queue, 1, &submit, submit_fence);
        }();
        if (queue_result != VK_SUCCESS) {
            return submit_failure_after_decode("queue-submit", queue_result, length);
        }
        // The conversion submission now owns the wait on the decode semaphore.
        decode_signal_pending = false;
        const auto fence_result = vkWaitForFences(device, 1, &submit_fence, VK_TRUE, kGpuWaitTimeoutNs);
        if (fence_result != VK_SUCCESS) return submit_failure("wait-submit-fence", fence_result, length);
        if (use_direct_upscale) {
            double frame_gpu_ms = -1.0;
            if (use_direct_query && timestamp_period_ns > 0.0F) {
                std::uint64_t ts[2]{0, 0};
                if (vkGetQueryPoolResults(device, convert_query_pool, 0, 2,
                                          sizeof(ts), ts, sizeof(std::uint64_t),
                                          VK_QUERY_RESULT_64_BIT) == VK_SUCCESS &&
                    ts[1] >= ts[0]) {
                    const double ms = static_cast<double>(ts[1] - ts[0]) *
                                      static_cast<double>(timestamp_period_ns) / 1'000'000.0;
                    if (ms >= 0.0 && ms < 500.0) {
                        frame_gpu_ms = ms;
                        direct_gpu_ms_sum += ms;
                        direct_gpu_ms_samples += 1u;
                    }
                }
            }
            direct_upscale_frames += 1u;
            if (direct_upscale_frames == 1u || (direct_upscale_frames % 60u) == 0u) {
                const double avg_gpu_ms = direct_gpu_ms_samples > 0u
                    ? (direct_gpu_ms_sum / static_cast<double>(direct_gpu_ms_samples))
                    : frame_gpu_ms;
                LOGI("PyroWave upscale1x: upscale=%s src=%dx%d dst=%ux%u fmt=%d mode=%s gpuMs=%.2f driver=%s",
                     can_direct_sgsr ? "sgsr1" : "fsr1",
                     width, height,
                     swapchain_extent.width, swapchain_extent.height,
                     static_cast<int>(swapchain_format),
                     present_mode_name(swapchain_present_mode),
                     avg_gpu_ms,
                     vulkanDriverSourceName(loader_result.source));
                direct_gpu_ms_sum = 0.0;
                direct_gpu_ms_samples = 0;
            }
        }
        const auto reset_fence_result = vkResetFences(device, 1, &submit_fence);
        if (reset_fence_result != VK_SUCCESS) {
            return submit_failure("reset-submit-fence", reset_fence_result, length);
        }
        if (dynamic_hdr_format != DYNAMIC_HDR_FORMAT_NONE && !apply_hdr_metadata(vivid)) {
            return submit_failure("dynamic-hdr-output-metadata", 0, metadata_length);
        }
        VkPresentInfoKHR present{ .sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR, .swapchainCount = 1,
                                  .pSwapchains = &swapchain, .pImageIndices = &image_index };
        VkResult result = VK_ERROR_DEVICE_LOST;
        {
            std::lock_guard<std::mutex> q_lock(queue_mutex);
            result = vkQueuePresentKHR(queue, &present);
        }
        if (result == VK_ERROR_OUT_OF_DATE_KHR) {
            swapchain_needs_recreate.store(true, std::memory_order_release);
            LOGW("PyroWave direct: vkQueuePresentKHR OUT_OF_DATE; scheduling recreate");
            return PYROWAVE_SUBMIT_FRAME_DROPPED;
        }
        if (result != VK_SUCCESS && result != VK_SUBOPTIMAL_KHR) {
            return submit_failure("present", result, length);
        }
        if (dynamic_hdr_format != DYNAMIC_HDR_FORMAT_NONE && !dynamic_hdr_logged) {
            LOGI("PyroWave dynamic HDR submitted: format=%d presentation=%s output=%s target_peak=%.1f",
                 dynamic_hdr_format,
                 dynamic_presentation == moonlight::pyrowave::dynamic_hdr_presentation::native_vivid
                    ? "native-vivid" : "application-mapped",
                 hdr_mode == 2 ? "HLG" : "PQ", target_peak_nits);
            dynamic_hdr_logged = true;
        }
        const auto present_end = std::chrono::steady_clock::now();
        last_decode_time_us = static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::microseconds>(decode_end - decode_start).count());
        last_present_time_us = static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::microseconds>(present_end - present_start).count());
        last_submit_failure = nullptr;
        return 0;
    }

    void release_locked() noexcept {
        active_swapchain_epoch.fetch_add(1, std::memory_order_acq_rel);
        stop_present_thread();
        if (device != VK_NULL_HANDLE) {
            std::lock_guard<std::mutex> q_lock(queue_mutex);
            vkDeviceWaitIdle(device);
        }
        destroy_zerofg_locked();
        if (api.destroy_decoder != nullptr && decoder != nullptr) {
            try {
                api.destroy_decoder(decoder);
            } catch (...) {
                LOGW("PyroWave decoder destruction raised an exception");
            }
        }
        decoder = nullptr;
        if (api.destroy_device != nullptr && pyrowave_device_handle != nullptr) {
            try {
                api.destroy_device(pyrowave_device_handle);
            } catch (...) {
                LOGW("PyroWave device destruction raised an exception");
            }
        }
        pyrowave_device_handle = nullptr;
        for (auto &plane : planes) destroy_image(device, plane);
        destroy_handle(device, sampler, vkDestroySampler);
        destroy_handle(device, descriptor_pool, vkDestroyDescriptorPool);
        descriptor_sets.clear();
        destroy_handle(device, conversion_pipeline, vkDestroyPipeline);
        destroy_handle(device, pipeline_layout, vkDestroyPipelineLayout);
        destroy_handle(device, descriptor_layout, vkDestroyDescriptorSetLayout);
        destroy_handle(device, conversion_shader, vkDestroyShaderModule);
        if (device != VK_NULL_HANDLE && mapping_data != nullptr) vkUnmapMemory(device, mapping_memory);
        mapping_data = nullptr;
        destroy_handle(device, mapping_buffer, vkDestroyBuffer);
        if (device != VK_NULL_HANDLE && mapping_memory != VK_NULL_HANDLE) vkFreeMemory(device, mapping_memory, nullptr);
        mapping_memory = VK_NULL_HANDLE;
        dynamic_scene = {};
        dynamic_frame_applied = false;
        dynamic_hdr_logged = false;
        destroy_handle(device, acquire_semaphore, vkDestroySemaphore);
        destroy_handle(device, decode_complete_semaphore, vkDestroySemaphore);
        destroy_handle(device, submit_fence, vkDestroyFence);
        destroy_handle(device, convert_query_pool, vkDestroyQueryPool);
        destroy_handle(device, frame_query_pool, vkDestroyQueryPool);
        convert_query_pending = false;
        timestamp_queries_supported = false;
        timestamp_period_ns = 0.0F;
        queue_timestamp_valid_bits = 0;
        destroy_handle(device, convert_done_fence, vkDestroyFence);
        destroy_handle(device, drain_fence, vkDestroyFence);
        convert_submitted = false;
        for (auto &slot : frame_slots) {
            destroy_handle(device, slot.acquire_sem, vkDestroySemaphore);
            destroy_handle(device, slot.render_done_sem, vkDestroySemaphore);
            destroy_handle(device, slot.fence, vkDestroyFence);
            if (device != VK_NULL_HANDLE && slot.cmd != VK_NULL_HANDLE && command_pool != VK_NULL_HANDLE) {
                vkFreeCommandBuffers(device, command_pool, 1, &slot.cmd);
            }
            slot = {};
        }
        if (device != VK_NULL_HANDLE && convert_cmd != VK_NULL_HANDLE && command_pool != VK_NULL_HANDLE) {
            vkFreeCommandBuffers(device, command_pool, 1, &convert_cmd);
            convert_cmd = VK_NULL_HANDLE;
        }
        if (device != VK_NULL_HANDLE && command_buffer != VK_NULL_HANDLE && command_pool != VK_NULL_HANDLE)
            vkFreeCommandBuffers(device, command_pool, 1, &command_buffer);
        destroy_handle(device, command_pool, vkDestroyCommandPool);
        for (auto &view : swapchain_views) destroy_handle(device, view, vkDestroyImageView);
        swapchain_views.clear();
        if (device != VK_NULL_HANDLE && swapchain != VK_NULL_HANDLE) vkDestroySwapchainKHR(device, swapchain, nullptr);
        swapchain = VK_NULL_HANDLE;
        swapchain_images.clear();
        if (device != VK_NULL_HANDLE) vkDestroyDevice(device, nullptr);
        device = VK_NULL_HANDLE;
        set_hdr_metadata = nullptr;
        vivid_native_supported = false;
        if (instance != VK_NULL_HANDLE && surface != VK_NULL_HANDLE) vkDestroySurfaceKHR(instance, surface, nullptr);
        surface = VK_NULL_HANDLE;
        if (instance != VK_NULL_HANDLE) vkDestroyInstance(instance, nullptr);
        instance = VK_NULL_HANDLE;
        physical_device = VK_NULL_HANDLE;
        queue = VK_NULL_HANDLE;
        queue_family = VK_QUEUE_FAMILY_IGNORED;
        last_submit_failure = nullptr;
        submit_failed = false;
        decode_signal_pending = false;
        submitted_frames = 0;
        last_decode_time_us = 0;
        last_present_time_us = 0;
        hdr_metadata_missing_logged = false;
        hdr_metadata_extension_missing_logged = false;
        if (window != nullptr) ANativeWindow_release(window);
        window = nullptr;
        vk_gipa = nullptr;
        device_table = {};
        if (active_registered) {
            adjustActivePyrowaveDecoders(-1);
            active_registered = false;
        }
        api.unload();
    }
};

PyrowaveVulkanDecoder::PyrowaveVulkanDecoder(): impl_(std::make_unique<impl>()) {}
PyrowaveVulkanDecoder::~PyrowaveVulkanDecoder() { destroy(); }

bool PyrowaveVulkanDecoder::available(int width, int height, int hdrMode) {
    if (!valid_dimensions(width, height) || (hdrMode < 0 || hdrMode > 2)) {
        LOGW("PyroWave Vulkan preflight rejected dimensions or HDR mode: %dx%d hdr=%d", width, height, hdrMode);
        return false;
    }
    api_t api;
    if (!api.load()) {
        LOGW("PyroWave Vulkan preflight failed: runtime library unavailable");
        return false;
    }
    pyrowave_device device = nullptr;
    pyrowave_decoder decoder = nullptr;
    VkInstance probeInstance = VK_NULL_HANDLE;
    VkDevice probeDevice = VK_NULL_HANDLE;
    bool available = false;
    std::lock_guard<std::recursive_mutex> loaderLock(vulkanLoaderMutex());
    try {
        const VulkanLoaderResult loader = acquireVulkanLoader(VulkanDriverRole::kPyroWave);
        if (loader.gipa == nullptr || !activateGlobalVolk(loader)) {
            LOGW("PyroWave Vulkan preflight failed: loader unavailable (%s)",
                 loader.fallbackReason.c_str());
            return false;
        }
        LOGI("PyroWave Vulkan preflight loader source=%s label=\"%s\" fallback=\"%s\" %dx%d hdr=%d",
             vulkanDriverSourceName(loader.source),
             loader.sourceLabel.c_str(),
             loader.fallbackReason.c_str(),
             width, height, hdrMode);

        // Always create the probe device explicitly through the selected loader so
        // Turnip bypasses older Vulkan 1.1 stock drivers (never call create_default_device()
        // which hardcodes system libvulkan.so via Granite Context::init_loader(nullptr)).
        VkApplicationInfo appInfo{
            .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
            .pNext = nullptr,
            .pApplicationName = "moonlight-pyrowave-preflight",
            .applicationVersion = 1,
            .pEngineName = "moonlight",
            .engineVersion = 1,
            .apiVersion = VK_API_VERSION_1_3,
        };
        VkInstanceCreateInfo instCi{
            .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
            .pNext = nullptr,
            .flags = 0,
            .pApplicationInfo = &appInfo,
            .enabledLayerCount = 0,
            .ppEnabledLayerNames = nullptr,
            .enabledExtensionCount = 0,
            .ppEnabledExtensionNames = nullptr,
        };
        auto createInst = reinterpret_cast<PFN_vkCreateInstance>(
            loader.gipa(nullptr, "vkCreateInstance"));
        if (createInst == nullptr || createInst(&instCi, nullptr, &probeInstance) != VK_SUCCESS ||
            probeInstance == VK_NULL_HANDLE) {
            LOGW("PyroWave Vulkan preflight failed: vkCreateInstance (source=%s)",
                 vulkanDriverSourceName(loader.source));
            return false;
        }
        volkLoadInstanceOnly(probeInstance);

        std::uint32_t gpuCount = 0;
        if (vkEnumeratePhysicalDevices(probeInstance, &gpuCount, nullptr) != VK_SUCCESS || gpuCount == 0) {
            LOGW("PyroWave Vulkan preflight failed: no physical devices (source=%s)",
                 vulkanDriverSourceName(loader.source));
            vkDestroyInstance(probeInstance, nullptr);
            return false;
        }
        std::vector<VkPhysicalDevice> gpus(gpuCount);
        vkEnumeratePhysicalDevices(probeInstance, &gpuCount, gpus.data());

        VkPhysicalDevice chosenGpu = VK_NULL_HANDLE;
        std::uint32_t chosenQf = 0;
        VkPhysicalDeviceFeatures2 enabledFeatures{
            .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2,
        };
        VkPhysicalDeviceVulkan12Features enabled12{
            .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES,
        };
        VkPhysicalDeviceVulkan13Features enabled13{
            .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES,
        };
        for (auto candidate : gpus) {
            VkPhysicalDeviceProperties props{};
            vkGetPhysicalDeviceProperties(candidate, &props);
            if (VK_VERSION_MAJOR(props.apiVersion) < 1 || VK_VERSION_MINOR(props.apiVersion) < 3) {
                continue;
            }
            std::uint32_t extCount = 0;
            vkEnumerateDeviceExtensionProperties(candidate, nullptr, &extCount, nullptr);
            std::vector<VkExtensionProperties> exts(extCount);
            if (extCount > 0) {
                vkEnumerateDeviceExtensionProperties(candidate, nullptr, &extCount, exts.data());
            }
            auto hasExt = [&](const char* name) {
                return std::any_of(exts.begin(), exts.end(), [name](const VkExtensionProperties& e) {
                    return std::strcmp(e.extensionName, name) == 0;
                });
            };
            if (!hasExt(VK_KHR_SWAPCHAIN_EXTENSION_NAME)) continue;
            if (hdrMode == 1 && !hasExt(VK_EXT_HDR_METADATA_EXTENSION_NAME)) continue;

            std::uint32_t qfCount = 0;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &qfCount, nullptr);
            std::vector<VkQueueFamilyProperties> qfs(qfCount);
            if (qfCount > 0) vkGetPhysicalDeviceQueueFamilyProperties(candidate, &qfCount, qfs.data());
            std::uint32_t qf = UINT32_MAX;
            for (std::uint32_t i = 0; i < qfCount; ++i) {
                if ((qfs[i].queueFlags & (VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT)) ==
                    (VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT)) {
                    qf = i;
                    break;
                }
            }
            if (qf == UINT32_MAX) continue;

            VkPhysicalDeviceVulkan13Features sup13{
                .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES,
            };
            VkPhysicalDeviceVulkan12Features sup12{
                .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES,
                .pNext = &sup13,
            };
            VkPhysicalDeviceFeatures2 sup{
                .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2,
                .pNext = &sup12,
            };
            vkGetPhysicalDeviceFeatures2(candidate, &sup);
            if (!sup13.subgroupSizeControl) continue;

            enabledFeatures = {};
            enabledFeatures.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
            enabledFeatures.features.shaderInt16 = sup.features.shaderInt16;
            enabledFeatures.features.shaderStorageImageWriteWithoutFormat =
                sup.features.shaderStorageImageWriteWithoutFormat;
            enabledFeatures.features.shaderStorageImageExtendedFormats =
                sup.features.shaderStorageImageExtendedFormats;
            enabled12 = {};
            enabled12.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;
            enabled12.storageBuffer8BitAccess = sup12.storageBuffer8BitAccess;
            enabled12.shaderFloat16 = sup12.shaderFloat16;
            enabled12.shaderInt8 = sup12.shaderInt8;
            enabled12.timelineSemaphore = sup12.timelineSemaphore;
            enabled13 = {};
            enabled13.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES;
            enabled13.subgroupSizeControl = VK_TRUE;
            enabled13.computeFullSubgroups = sup13.computeFullSubgroups;
            enabled13.synchronization2 = sup13.synchronization2;
            enabled13.maintenance4 = sup13.maintenance4;
            enabledFeatures.pNext = &enabled12;
            enabled12.pNext = &enabled13;
            chosenGpu = candidate;
            chosenQf = qf;
            break;
        }
        if (chosenGpu == VK_NULL_HANDLE) {
            LOGW("PyroWave Vulkan preflight failed: no Vulkan 1.3 GPU with required features (source=%s)",
                 vulkanDriverSourceName(loader.source));
            vkDestroyInstance(probeInstance, nullptr);
            return false;
        }

        const float qPrio = 1.0F;
        VkDeviceQueueCreateInfo qCi{
            .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
            .queueFamilyIndex = chosenQf,
            .queueCount = 1,
            .pQueuePriorities = &qPrio,
        };
        VkDeviceCreateInfo devCi{
            .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
            .pNext = &enabledFeatures,
            .queueCreateInfoCount = 1,
            .pQueueCreateInfos = &qCi,
        };
        if (vkCreateDevice(chosenGpu, &devCi, nullptr, &probeDevice) != VK_SUCCESS ||
            probeDevice == VK_NULL_HANDLE) {
            LOGW("PyroWave Vulkan preflight failed: vkCreateDevice (source=%s)",
                 vulkanDriverSourceName(loader.source));
            vkDestroyInstance(probeInstance, nullptr);
            return false;
        }
        volkLoadDevice(probeDevice);
        VkQueue probeQueue = VK_NULL_HANDLE;
        vkGetDeviceQueue(probeDevice, chosenQf, 0, &probeQueue);
        pyrowave_device_create_queue_info qInfo{probeQueue, chosenQf, 0};
        pyrowave_device_create_info devInfo{
            .GetInstanceProcAddr = loader.gipa,
            .instance = probeInstance,
            .physical_device = chosenGpu,
            .device = probeDevice,
            .instance_create_info = &instCi,
            .device_create_info = &devCi,
            .queue_info = &qInfo,
            .queue_info_count = 1,
        };
        const auto device_result = api.create_device(&devInfo, &device);
        if (device_result == PYROWAVE_SUCCESS && device != nullptr) {
            const auto queue_result = api.set_queue_type(device, VK_QUEUE_GRAPHICS_BIT);
            if (queue_result == PYROWAVE_SUCCESS) {
                const pyrowave_decoder_create_info info {
                    .device = device,
                    .width = width,
                    .height = height,
                    .chroma = PYROWAVE_CHROMA_SUBSAMPLING_420,
                    .fragment_path = api.prefers_fragment_path(device),
                };
                available = api.create_decoder(&info, &decoder) == PYROWAVE_SUCCESS && decoder != nullptr;
                if (!available) {
                    LOGW("PyroWave Vulkan preflight failed: decoder creation for %dx%d hdr=%d (source=%s)",
                         width, height, hdrMode, vulkanDriverSourceName(loader.source));
                } else {
                    LOGI("PyroWave Vulkan preflight PASSED %dx%d hdr=%d source=%s",
                         width, height, hdrMode, vulkanDriverSourceName(loader.source));
                }
            }
        } else {
            LOGW("PyroWave Vulkan preflight failed: create_device result=%d null=%d source=%s",
                 static_cast<int>(device_result), device == nullptr ? 1 : 0,
                 vulkanDriverSourceName(loader.source));
        }
    } catch (...) {
        LOGW("PyroWave Vulkan preflight failed: native exception");
        available = false;
    }
    if (decoder != nullptr) {
        try {
            api.destroy_decoder(decoder);
        } catch (...) {
            available = false;
        }
    }
    if (device != nullptr) {
        try {
            api.destroy_device(device);
        } catch (...) {
            available = false;
        }
    }
    if (probeDevice != VK_NULL_HANDLE) {
        vkDestroyDevice(probeDevice, nullptr);
    }
    if (probeInstance != VK_NULL_HANDLE) {
        vkDestroyInstance(probeInstance, nullptr);
    }
    return available;
}

bool PyrowaveVulkanDecoder::create(int width, int height, int hdrMode, bool fullRange, int dynamicHdrFormat) {
    if (!valid_dimensions(width, height) || (hdrMode < 0 || hdrMode > 2)) {
        LOGW("PyroWave Vulkan decoder rejected create request: %dx%d hdr=%d full_range=%d",
             width, height, hdrMode, fullRange ? 1 : 0);
        return false;
    }
    std::lock_guard<std::mutex> lock(impl_->mutex);
    ANativeWindow *previous_window = impl_->window;
    if (previous_window != nullptr) ANativeWindow_acquire(previous_window);
    impl_->release_locked();
    impl_->width = width;
    impl_->height = height;
    impl_->hdr_mode = hdrMode;
    impl_->full_range = fullRange;
    impl_->dynamic_hdr_format = dynamicHdrFormat;
    impl_->dynamic_presentation = moonlight::pyrowave::dynamic_hdr_presentation::pending;
    impl_->window = previous_window;
    if (!impl_->api.load()) {
        LOGW("PyroWave Vulkan decoder create failed: runtime library unavailable");
        impl_->release_locked();
        return false;
    }
    // Keep the negotiated dimensions until Java supplies the output Surface.
    if (impl_->window == nullptr) return true;
    const auto initialized = impl_->initialize_locked();
    if (!initialized) {
        LOGW("PyroWave Vulkan decoder create failed: initialization did not complete");
    }
    return initialized;
}

bool PyrowaveVulkanDecoder::setSurface(ANativeWindow* next) {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    const bool same_window = next == impl_->window;
    const bool same_geometry = same_window && next != nullptr &&
        impl_->swapchain_extent.width == static_cast<std::uint32_t>(std::max(0, ANativeWindow_getWidth(next))) &&
        impl_->swapchain_extent.height == static_cast<std::uint32_t>(std::max(0, ANativeWindow_getHeight(next)));
    if (same_window && same_geometry) return true;
    if (next != nullptr) ANativeWindow_acquire(next);
    impl_->release_locked();
    impl_->window = next;
    if (impl_->window == nullptr) return false;
    const auto initialized = impl_->initialize_locked();
    if (!initialized) {
        LOGW("PyroWave Vulkan decoder Surface bind failed: initialization did not complete");
    }
    return initialized;
}

bool PyrowaveVulkanDecoder::setHdrMetadata(bool enabled, const std::uint8_t* data, std::size_t length) {
    if (enabled && data == nullptr && length != 0) return false;
    std::lock_guard<std::mutex> lock(impl_->mutex);
    try {
        return impl_->set_hdr_metadata_snapshot(enabled, data, length);
    } catch (...) {
        LOGW("PyroWave Vulkan HDR metadata update raised an exception");
        return false;
    }
}

bool PyrowaveVulkanDecoder::setDynamicHdr(int format, float targetPeakNits) {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    const bool pq = format == DYNAMIC_HDR_FORMAT_HDR10_PLUS || format == DYNAMIC_HDR_FORMAT_VIVID_PQ ||
                    format == DYNAMIC_HDR_FORMAT_DOLBY_VISION_PROFILE_81;
    const bool hlg = format == DYNAMIC_HDR_FORMAT_VIVID_HLG || format == DYNAMIC_HDR_FORMAT_DOLBY_VISION_PROFILE_84;
    if ((format != DYNAMIC_HDR_FORMAT_NONE && !pq && !hlg) ||
        (pq && impl_->hdr_mode != 1) || (hlg && impl_->hdr_mode != 2) ||
        format != impl_->dynamic_hdr_format ||
        !std::isfinite(targetPeakNits) || targetPeakNits < 1 || targetPeakNits > 10000) return false;
    if (format != impl_->dynamic_hdr_format) {
        impl_->dynamic_presentation = moonlight::pyrowave::dynamic_hdr_presentation::pending;
    }
    impl_->dynamic_hdr_format = format;
    impl_->target_peak_nits = targetPeakNits;
    impl_->dynamic_scene = {};
    impl_->dynamic_frame_applied = false;
    impl_->dynamic_hdr_logged = false;
    return impl_->swapchain == VK_NULL_HANDLE || impl_->apply_hdr_metadata();
}

bool PyrowaveVulkanDecoder::setFramegenEnabled(bool enabled) {
    // Lock-free publish so toggling from the UI thread never blocks on GPU submit().
    const bool prev = impl_->framegen_requested.exchange(enabled, std::memory_order_acq_rel);
    bumpSharedConfigEpoch();
    if (prev != enabled) {
        LOGI("PyroWave setFramegenEnabled: %d -> %d", static_cast<int>(prev), static_cast<int>(enabled));
    }
    return true;
}

int PyrowaveVulkanDecoder::submit(const std::uint8_t* data, std::size_t length,
                                 const std::uint8_t* frameMetadata, std::size_t metadataLength) {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    try { return impl_->submit_locked(data, length, frameMetadata, metadataLength); }
    catch (...) {
        return impl_->submit_failure("native-exception", 0, length);
    }
}

std::uint64_t PyrowaveVulkanDecoder::getLastTimingsPacked() {
    std::lock_guard<std::mutex> lock(impl_->mutex);
    return ((impl_->last_decode_time_us & 0xffffffffULL) << 32) |
           (impl_->last_present_time_us & 0xffffffffULL);
}

void PyrowaveVulkanDecoder::destroy() noexcept {
    if (!impl_) return;
    std::lock_guard<std::mutex> lock(impl_->mutex);
    impl_->release_locked();
}

} // namespace FramegenPipeline
