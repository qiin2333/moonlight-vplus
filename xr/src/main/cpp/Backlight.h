#pragma once
// A tiny persistent 12x4 palette filters flashes before the soft scene layer.
// Never acquire an image on the video swapchain or read back pixels.
struct Backlight {
    Overlay layer;
    GLuint collect{}, spread{}, palette{}, fbo{};
    uint32_t index{};
    bool pending{}, shown{}, fresh{};
    XrTime next{};
    int start = -1, pixels{}, strength{};
    float width{}, height{};

    void init(XrSession session, XrSpace local, int64_t format) {
        collect = Stereo::build(vplus::collectLight);
        spread = Stereo::build(vplus::spreadLight);
        glGenFramebuffers(1, &fbo);
        glActiveTexture(GL_TEXTURE0);
        glGenTextures(1, &palette);
        glBindTexture(GL_TEXTURE_2D, palette);
        glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, 12, 4);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glBindTexture(GL_TEXTURE_2D, 0);
        layer.init(session, local, format, 192, 108, true);
        require(glGetError() == GL_NO_ERROR, "Backlight setup");
    }
    void destroy() {
        layer.destroy();
        layer = {};
        if (palette)
            glDeleteTextures(1, &palette);
        if (fbo)
            glDeleteFramebuffers(1, &fbo);
        if (collect)
            glDeleteProgram(collect);
        if (spread)
            glDeleteProgram(spread);
        palette = fbo = collect = spread = 0;
        pending = shown = false;
    }
    void attach(GLuint target, int w, int h) {
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target, 0);
        require(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE, "Backlight target");
        glViewport(0, 0, w, h);
    }
    void render(GLuint video, const GLfloat *matrix, int sourceWidth, float pad, bool reset) {
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glActiveTexture(GL_TEXTURE0);
        attach(palette, 12, 4);
        glUseProgram(collect);
        glUniformMatrix4fv(glGetUniformLocation(collect, "transform"), 1, GL_FALSE, matrix);
        glUniform2f(glGetUniformLocation(collect, "crop"), float(start) / sourceWidth,
                    float(pixels) / sourceWidth);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, video);
        if (!reset) {
            glEnable(GL_BLEND);
            glBlendColor(0, 0, 0, .28f);
            glBlendFunc(GL_CONSTANT_ALPHA, GL_ONE_MINUS_CONSTANT_ALPHA);
        }
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glDisable(GL_BLEND);
        attach(layer.images.at(index), 192, 108);
        glUseProgram(spread);
        glBindTexture(GL_TEXTURE_2D, palette);
        glUniform2f(glGetUniformLocation(spread, "border"), pad / (width + 2 * pad),
                    pad / (height + 2 * pad));
        glUniform1f(glGetUniformLocation(spread, "intensity"), strength * .01f);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glBindTexture(GL_TEXTURE_2D, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);

        require(glGetError() == GL_NO_ERROR, "Backlight drawing");
    }
    void update(vplus::Controls &ui, XrTime time, bool changed, GLuint video, const GLfloat *matrix,
                XrSession session, XrSpace local, int64_t format, int tier) {
        if (!ui.lit()) {
            shown = false;
            return;
        }
        const auto &d = ui.desktop;
        auto first = d.panel(0, ui.videoWidth()), last = d.panel(d.count() - 1, ui.videoWidth());
        const int n = last.start + last.pixels - first.start;
        const float span = last.center - first.center + (first.width + last.width) * .5f;
        const bool reset = !shown || first.start != start || pixels != n;
        fresh |= changed;
        if (!reset && span == width && first.height == height && strength == ui.glow &&
            (!fresh || time < next))
            return;
        try {
            if (!layer.quad.subImage.swapchain && !layer.images.texture)
                init(session, local, format);
            auto chain = layer.quad.subImage.swapchain;
            if (!layer.images.acquire(chain, index, pending, true))
                return;
            width = span;
            height = first.height;
            start = first.start;
            pixels = n;
            strength = ui.glow;
            const float pad = std::min(width, height) * .42f;
            render(video, matrix, d.pixels, pad, reset);
            layer.images.release(chain);
            pending = false;
            layer.quad.size = {width + 2 * pad, height + 2 * pad};
            next = time + (tier >= 3 ? 125000000 : 66666667);
            shown = true;
            fresh = false;
        } catch (const std::exception &error) {
            __android_log_print(ANDROID_LOG_WARN, "VPlusXR", "Backlight disabled: %s", error.what());
            glDisable(GL_BLEND);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            destroy();
            ui.lightAvailable = false;
        }
    }
};
