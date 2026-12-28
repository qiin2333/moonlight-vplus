#pragma once
// An XR runtime owns swapchain images. A phone owns one reusable GLES texture
// per layer on the same context, so it needs no acquire/wait/release calls.
struct ImageTarget {
    GLuint texture{};
    XrExtent2Di extent{};
    std::vector<XrSwapchainImageOpenGLESKHR> images;
    GLuint at(uint32_t index = 0) const { return texture ? texture : images[index].image; }
    XrResult create(XrSession session, const XrSwapchainCreateInfo &ci, XrSwapchain &chain) {
        extent = {int(ci.width), int(ci.height)};
        if (!session) {
            glActiveTexture(GL_TEXTURE0);
            glGenTextures(1, &texture);
            glBindTexture(GL_TEXTURE_2D, texture);
            glTexStorage2D(GL_TEXTURE_2D, 1, ci.format, ci.width, ci.height);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glBindTexture(GL_TEXTURE_2D, 0);
            if (glGetError() == GL_NO_ERROR)
                return XR_SUCCESS;
            glDeleteTextures(1, &texture);
            texture = 0;
            return XR_ERROR_OUT_OF_MEMORY;
        }
        auto result = xrCreateSwapchain(session, &ci, &chain);
        if (XR_FAILED(result))
            return result;
        uint32_t count{};
        CHECK_XR(xrEnumerateSwapchainImages(chain, 0, &count, nullptr));
        images.assign(count, {XR_TYPE_SWAPCHAIN_IMAGE_OPENGL_ES_KHR});
        CHECK_XR(xrEnumerateSwapchainImages(chain, count, &count,
                                            reinterpret_cast<XrSwapchainImageBaseHeader *>(images.data())));
        return XR_SUCCESS;
    }
    bool acquire(XrSwapchain chain, uint32_t &index, bool &pending, bool nonblocking = false) {
        if (texture)
            return true;
        if (!pending) {
            XrSwapchainImageAcquireInfo acquireInfo{XR_TYPE_SWAPCHAIN_IMAGE_ACQUIRE_INFO};
            CHECK_XR(xrAcquireSwapchainImage(chain, &acquireInfo, &index));
            pending = true;
        }
        XrSwapchainImageWaitInfo wait{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};
        wait.timeout = nonblocking ? 0 : XR_INFINITE_DURATION;
        auto ready = xrWaitSwapchainImage(chain, &wait);
        if (ready == XR_TIMEOUT_EXPIRED)
            return false;
        CHECK_XR(ready);
        pending = false;
        return true;
    }
    uint32_t begin(XrSwapchain chain) {
        uint32_t index{};
        bool pending = false;
        require(acquire(chain, index, pending), "Image unavailable");
        return index;
    }
    void release(XrSwapchain chain) {
        if (texture)
            return;
        glFlush();
        XrSwapchainImageReleaseInfo info{XR_TYPE_SWAPCHAIN_IMAGE_RELEASE_INFO};
        CHECK_XR(xrReleaseSwapchainImage(chain, &info));
    }
    void destroy(XrSwapchain &chain) {
        if (texture)
            glDeleteTextures(1, &texture);
        if (chain)
            xrDestroySwapchain(chain);
        chain = {};
        texture = 0;
        images.clear();
    }
};
