#pragma once

// Render-thread state for the optional independent feed. Reuse the primary shader
// and framebuffer. Never wait for the auxiliary swapchain during a primary frame.
struct SideLayer {
    JNIEnv *env;
    jobject activity;
    vplus::Controls &ui;
    jmethodID frame{};
    Overlay layer;
    vplus::RenderBudget budget;
    GLuint texture{};
    bool dirty{}, drawn{};
    float matrix[16]{};

    void destroy() {
        if (texture)
            glDeleteTextures(1, &texture);
        texture = 0;
        layer.destroy();
        layer = {};
        dirty = drawn = false;
        budget = {};
    }

    void stop(int reason) {
        if (texture) {
            env->CallObjectMethod(activity, frame, 0, 0);
        }
        destroy();
        if (reason) {
            ui.cancel();
            ui.desktop.local();
            ui.desktop.side = reason;
        }
    }

    void update(XrSession session, XrSpace local, int64_t videoFormat, GLuint framebuffer, GLuint program,
                GLint transformLocation, bool busy, bool focused) {
        drawn = false;
        auto &d = ui.desktop;
        if (d.side <= 0) {
            if (texture)
                stop(0);
            return;
        }
        try {
            if (!texture) {
                glGenTextures(1, &texture);
                glActiveTexture(GL_TEXTURE0);
                glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture);
                glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                layer.init(session, local, videoFormat, 1280, 720, true);
            }
            auto data = static_cast<jfloatArray>(env->CallObjectMethod(
                activity, frame, jint(texture), d.sideRate(!focused || budget.reduced)));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                stop(-1);
                return;
            }
            if (data) {
                if (env->GetArrayLength(data) != 16) {
                    float reason = -1;
                    if (env->GetArrayLength(data) == 1)
                        env->GetFloatArrayRegion(data, 0, 1, &reason);
                    env->DeleteLocalRef(data);
                    stop(int(reason));
                    return;
                }
                env->GetFloatArrayRegion(data, 0, 16, matrix);
                env->DeleteLocalRef(data);
                dirty = true;
            }
            if (!dirty || busy || !focused || d.focus == 1)
                return;
            auto target = layer.quad.subImage.swapchain;
            if (!layer.images.acquire(target, layer.index, layer.pending, true))
                return;
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D,
                                   layer.images.at(layer.index), 0);
            glViewport(0, 0, 1280, 720);
            glUseProgram(program);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture);
            glUniformMatrix4fv(transformLocation, 1, GL_FALSE, matrix);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            layer.images.release(target);
            require(glGetError() == GL_NO_ERROR, "Secondary image");
            dirty = false;
            drawn = true;
            if (d.side == 1 && !ui.remote) {
                d.side = 2;
                d.cols = 2;
            }
        } catch (const std::exception &error) {
            __android_log_print(ANDROID_LOG_WARN, "VPlusXR", "Secondary stopped: %s", error.what());
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            stop(-1);
        }
    }
};
