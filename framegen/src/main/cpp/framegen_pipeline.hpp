#pragma once

#include <android/hardware_buffer.h>
#include <android/native_window.h>

#include <cstddef>
#include <cstdint>
#include <string>

namespace FramegenPipeline {

enum class Backend : int32_t {
    kLsfg = 0,
    kZeroFg = 1,
};

enum class MultiplierMode : int32_t {
    k2x = 0,
    k3x = 1,
    k4x = 2,
    kAdaptive = 3,
    k1x = 4,
};

struct StatsSnapshot {
    uint64_t realFrames{0};
    uint64_t interpolatedFrames{0};
    uint64_t bypassFrames{0};
    uint64_t realOnlyFrames{0};
    uint64_t presenterDrops{0};
    uint64_t fallbackFrames{0};
    int32_t queueDepth{0};
    int32_t outputFrameRate{0};
    int32_t inputFpsTenths{0};
    int32_t mode{0};
    int32_t lastLsfgWaitMs{0};
    int32_t lastBlitMs{0};
};

constexpr int64_t kFrameResultFallbackDirect = -100;

bool ensureVulkanAhbReady(AHardwareBuffer* ahb, int width, int height, int format);
bool ensureContextBootstrapped(AHardwareBuffer* decoderAhb, int width, int height, int format);
bool isYcbcrImportUnavailable();
bool probeImportDecoderAhb(AHardwareBuffer* decoderAhb,
                           int64_t timestampNs,
                           float observedInputFps,
                           int64_t sourceIntervalNs = 0);
bool prewarmContext(int width, int height);
void adjustActivePyrowaveDecoders(int delta);
bool hasActivePyrowaveDecoders();
StatsSnapshot getStatsSnapshot();
std::string probeZeroFgSelfTest();

void reset();
void setBackend(int32_t backend);
int32_t getBackend();
void setMultiplierMode(int32_t mode);
void setZeroPacerEnabled(bool enabled);
void setSwapchainPresentModes(int32_t sdrMode, int32_t hdrMode);
void setUpscaleMode(int32_t mode);
void setPureUpscaleOnly(bool enabled);
void setGlobalUpscaleEnabled(bool enabled);
void setHdrMode(int32_t mode, bool fullRange);
void setHdrMetadata(const uint8_t* bytes, size_t size);
void setOutputFrameRate(int32_t fps);
void setTuningConfig(int32_t internalWidth,
                     int32_t presentMode,
                     int32_t slowLsfgThresholdMs,
                     int32_t presentQueueMax,
                     bool allowHighInputBypass);
void setOutputWindow(ANativeWindow* nativeWindow);

} // namespace FramegenPipeline
