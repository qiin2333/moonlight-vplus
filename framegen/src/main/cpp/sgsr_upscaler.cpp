#include "sgsr_upscaler.hpp"

#include "sgsr1_rgba8.comp.spv.h"
#include "sgsr1_rgb10a2.comp.spv.h"
#include "sgsr1_rgba16f.comp.spv.h"

#include <algorithm>

namespace FramegenPipeline::SgsrUpscaler {

ShaderBlob shaderForOutputFormat(VkFormat format) {
    if (format == VK_FORMAT_A2B10G10R10_UNORM_PACK32) {
        return { k_sgsr1_rgb10a2_spv, k_sgsr1_rgb10a2_spv_size, "sgsr1_rgb10a2" };
    }
    if (format == VK_FORMAT_R16G16B16A16_SFLOAT) {
        return { k_sgsr1_rgba16f_spv, k_sgsr1_rgba16f_spv_size, "sgsr1_rgba16f" };
    }
    return { k_sgsr1_rgba8_spv, k_sgsr1_rgba8_spv_size, "sgsr1_rgba8" };
}

PushConstants buildPushConstants(uint32_t srcWidth,
                                 uint32_t srcHeight,
                                 uint32_t dstWidth,
                                 uint32_t dstHeight,
                                 float edgeThreshold,
                                 float edgeSharpness) {
    const float safeSrcW = static_cast<float>(std::max(srcWidth, 1U));
    const float safeSrcH = static_cast<float>(std::max(srcHeight, 1U));
    PushConstants pc{};
    pc.viewportInfo[0] = 1.0F / safeSrcW;
    pc.viewportInfo[1] = 1.0F / safeSrcH;
    pc.viewportInfo[2] = safeSrcW;
    pc.viewportInfo[3] = safeSrcH;
    pc.dstSize[0] = std::max(dstWidth, 1U);
    pc.dstSize[1] = std::max(dstHeight, 1U);
    pc.edgeThreshold = std::max(edgeThreshold, 0.0F);
    pc.edgeSharpness = std::clamp(edgeSharpness, 0.0F, 4.0F);
    return pc;
}

uint32_t dispatchGroupCount(uint32_t pixels) {
    return (pixels + (kWorkGroupDim - 1U)) / kWorkGroupDim;
}

} // namespace FramegenPipeline::SgsrUpscaler
