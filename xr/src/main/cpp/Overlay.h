#pragma once
#include <android/bitmap.h>
#include <array>

// CPU-drawn, infrequently changing UI. No video pixels are read back. Each
// layer retains its last released swapchain image between visual changes.
struct Overlay {
    XrCompositionLayerQuad quad{XR_TYPE_COMPOSITION_LAYER_QUAD};
    ImageTarget images;
    std::array<int, 25> last{};
    bool linear{};

    void init(XrSession session, XrSpace local, int64_t format, int w, int h, bool renderTarget = false) {
        linear = format == GL_RGBA8;
        XrSwapchainCreateInfo ci{XR_TYPE_SWAPCHAIN_CREATE_INFO};
        ci.format = format;
        ci.width = w;
        ci.height = h;
        ci.usageFlags =
            (renderTarget ? XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT : XR_SWAPCHAIN_USAGE_TRANSFER_DST_BIT) |
            XR_SWAPCHAIN_USAGE_SAMPLED_BIT;
        ci.faceCount = ci.arraySize = ci.sampleCount = ci.mipCount = 1;
        auto &chain = quad.subImage.swapchain;
        CHECK_XR(images.create(session, ci, chain));
        quad.subImage.imageRect.extent = {w, h};
        quad.space = local;
        quad.eyeVisibility = XR_EYE_VISIBILITY_BOTH;
        quad.layerFlags = XR_COMPOSITION_LAYER_BLEND_TEXTURE_SOURCE_ALPHA_BIT;
    }
    void destroy() { images.destroy(quad.subImage.swapchain); }

    bool pending{};
    uint32_t index{};
    bool refresh(JNIEnv *env, jobject activity, jmethodID draw, std::array<int, 25> key,
                 const std::vector<vplus::Rect> &buttons = {}, bool nonblocking = false) {
        if (last == key && !pending)
            return true;
        auto chain = quad.subImage.swapchain;
        if (!images.acquire(chain, index, pending, nonblocking))
            return last[0] != 0;
        std::vector<jint> data(key.begin(), key.end());
        for (auto b : buttons)
            data.insert(data.end(), {b.id, b.x, b.y, b.w, b.h});
        auto args = env->NewIntArray(data.size());
        require(args, "Overlay arguments");
        env->SetIntArrayRegion(args, 0, data.size(), data.data());
        auto bitmap = env->CallObjectMethod(activity, draw, args);
        env->DeleteLocalRef(args);
        require(bitmap && !env->ExceptionCheck(), "Overlay canvas");
        const auto extent = quad.subImage.imageRect.extent;
        AndroidBitmapInfo info{};
        require(AndroidBitmap_getInfo(env, bitmap, &info) == 0 &&
                    info.format == ANDROID_BITMAP_FORMAT_RGBA_8888 && int(info.width) == extent.width &&
                    int(info.height) == extent.height && info.stride == 4 * info.width,
                "Overlay bitmap format");
        void *pixels{};
        require(AndroidBitmap_lockPixels(env, bitmap, &pixels) == 0, "Overlay bitmap lock");
        if (linear) {
            static const auto lut = [] {
                std::array<uint8_t, 256> table{};
                for (int i = 0; i < 256; ++i) {
                    float v = i / 255.f;
                    table[i] = std::lround(
                        255 * (v <= .04045f ? v / 12.92f : std::pow((v + .055f) / 1.055f, 2.4f)));
                }
                return table;
            }();
            auto p = static_cast<uint8_t *>(pixels);
            for (size_t j = 0; j < info.height * info.stride; j += 4)
                for (int k = 0; k < 3; ++k)
                    p[j + k] = lut[p[j + k]];
        }
        glBindTexture(GL_TEXTURE_2D, images.at(index));
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, info.width, info.height, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        glBindTexture(GL_TEXTURE_2D, 0);
        AndroidBitmap_unlockPixels(env, bitmap);
        env->DeleteLocalRef(bitmap);
        images.release(chain);
        require(glGetError() == GL_NO_ERROR, "Overlay upload");
        last = key;
        return true;
    }
};
