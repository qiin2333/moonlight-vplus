#pragma once

#include <vulkan/vulkan_core.h>

#include <cstddef>
#include <cstdint>

namespace FramegenPipeline::SgsrUpscaler {

constexpr uint32_t kWorkGroupDim = 8;
constexpr float kDefaultEdgeThreshold = 8.0F / 255.0F;
constexpr float kDefaultEdgeSharpness = 2.0F;

struct ShaderBlob {
    const uint32_t* code{nullptr};
    size_t size{0};
    const char* name{nullptr};
};

struct PushConstants {
    float viewportInfo[4]{}; // { 1/srcW, 1/srcH, srcW, srcH }
    uint32_t dstSize[2]{};   // { dstW, dstH }
    float edgeThreshold{kDefaultEdgeThreshold};
    float edgeSharpness{kDefaultEdgeSharpness};
};

static_assert(sizeof(PushConstants) == 32);

ShaderBlob shaderForOutputFormat(VkFormat format);

PushConstants buildPushConstants(uint32_t srcWidth,
                                 uint32_t srcHeight,
                                 uint32_t dstWidth,
                                 uint32_t dstHeight,
                                 float edgeThreshold = kDefaultEdgeThreshold,
                                 float edgeSharpness = kDefaultEdgeSharpness);

uint32_t dispatchGroupCount(uint32_t pixels);

} // namespace FramegenPipeline::SgsrUpscaler
