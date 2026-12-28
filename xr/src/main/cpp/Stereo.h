#pragma once
// Included after the shared GLES / OpenXR error helpers in Screen.cpp.
struct Stereo {
    GpuTimer timer;
    static constexpr int side = 256, bytes = side * side * 4;
    JNIEnv *env{};
    jobject activity{}, resultBuffer{};
    jmethodID exchange{};
    XrSwapchain chain{};
    XrCompositionLayerQuad eyes[2]{};
    ImageTarget images;
    bool ready() const { return chain || images.texture; }
    GLuint thumb{}, warp{}, small{}, map{}, pbo{}, fbo{};
    GLsync readFence{}, drawFence{};
    std::vector<uint8_t> result;
    vplus::DepthPolicy policy;
    int64_t sampleTime{}, depthTime{}, startTime{}, lastVideo{}, nextSample{};
    int status{};
    bool showing{};
    int lastStrength{};

    static int64_t now() {
        timespec ts{};
        clock_gettime(CLOCK_MONOTONIC, &ts);
        return ts.tv_sec * 1000000000LL + ts.tv_nsec;
    }
    static GLuint build(const char *fragment) {
        GLuint p = glCreateProgram();
        GLuint vs = shader(GL_VERTEX_SHADER, vplus::fullscreen);
        glAttachShader(p, vs);
        glDeleteShader(vs);
        GLuint fs = shader(GL_FRAGMENT_SHADER, fragment);
        glAttachShader(p, fs);
        glDeleteShader(fs);
        glLinkProgram(p);
        GLint ok{};
        glGetProgramiv(p, GL_LINK_STATUS, &ok);
        if (!ok) {
            glDeleteProgram(p);
            throw std::runtime_error("Stereo shader link");
        }
        glUseProgram(p);
        glUniform1i(glGetUniformLocation(p, "video"), 0);
        return p;
    }
    static void texture(GLuint &id, GLenum format) {
        glGenTextures(1, &id);
        glBindTexture(GL_TEXTURE_2D, id);
        glTexStorage2D(GL_TEXTURE_2D, 1, format, side, side);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    }

    void init(XrSession session, int64_t format) {
        policy = {};
        thumb = build(vplus::thumbnail);
        warp = build(vplus::warp);
        glUniform1i(glGetUniformLocation(warp, "distances"), 1);
        glActiveTexture(GL_TEXTURE0);
        texture(small, GL_RGBA8);
        texture(map, GL_RG8);
        glGenFramebuffers(1, &fbo);
        glGenBuffers(1, &pbo);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
        glBufferData(GL_PIXEL_PACK_BUFFER, bytes, nullptr, GL_STREAM_READ);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        require(glGetError() == GL_NO_ERROR, "Depth buffers");
        result.resize(side * side * 2);
        jobject local = env->NewDirectByteBuffer(result.data(), result.size());
        require(local, "Depth output buffer");
        resultBuffer = env->NewGlobalRef(local);
        env->DeleteLocalRef(local);
        require(resultBuffer, "Depth output reference");
        XrSwapchainCreateInfo ci{XR_TYPE_SWAPCHAIN_CREATE_INFO};
        ci.format = format;
        ci.width = policy.width() * 2;
        ci.height = policy.height();
        ci.usageFlags = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT | XR_SWAPCHAIN_USAGE_SAMPLED_BIT;
        ci.mipCount = ci.faceCount = ci.arraySize = ci.sampleCount = 1;
        auto created = images.create(session, ci, chain);
        if (created == XR_ERROR_LIMIT_REACHED || created == XR_ERROR_OUT_OF_MEMORY ||
            created == XR_ERROR_VALIDATION_FAILURE) {
            policy.tier = 2;
            ci.width = policy.width() * 2;
            ci.height = policy.height();
            CHECK_XR(images.create(session, ci, chain));
        } else {
            CHECK_XR(created);
        }
        startTime = now();
        status = 1;
    }

    int64_t transfer(void *address, int size, int64_t stamp) {
        auto buffer = address ? env->NewDirectByteBuffer(address, size) : nullptr;
        if (address && !buffer)
            return -1;
        auto value = env->CallLongMethod(activity, exchange, buffer, jlong(stamp));
        if (buffer)
            env->DeleteLocalRef(buffer);
        return env->ExceptionCheck() ? -1 : value;
    }

    void stop(int reason) {
        if (env->ExceptionCheck())
            env->ExceptionClear();
        transfer(nullptr, 0, -1);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        if (resultBuffer)
            env->DeleteGlobalRef(resultBuffer);
        resultBuffer = nullptr;
        if (readFence)
            glDeleteSync(readFence);
        if (drawFence)
            glDeleteSync(drawFence);
        readFence = drawFence = nullptr;
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glActiveTexture(GL_TEXTURE0);
        glUseProgram(0);
        if (thumb)
            glDeleteProgram(thumb);
        if (warp)
            glDeleteProgram(warp);
        glDeleteBuffers(1, &pbo);
        glDeleteFramebuffers(1, &fbo);
        glDeleteTextures(1, &small);
        glDeleteTextures(1, &map);
        images.destroy(chain);
        thumb = warp = pbo = fbo = small = map = 0;
        nextSample = sampleTime = depthTime = lastVideo = 0;
        showing = false;
        status = reason;
        glGetError(); // isolate optional path failures from the mono renderer
    }

    static bool signalled(GLsync &fence) {
        GLenum s = glClientWaitSync(fence, 0, 0);
        if (s == GL_TIMEOUT_EXPIRED)
            return false;
        require(s != GL_WAIT_FAILED, "Depth fence");
        glDeleteSync(fence);
        fence = nullptr;
        return true;
    }
    void poll(int64_t time) {
        if (readFence && signalled(readFence)) {
            if (time - sampleTime < 100 * vplus::DepthPolicy::ms) {
                glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
                void *data = glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, bytes, GL_MAP_READ_BIT);
                require(data, "Map depth thumbnail");
                int64_t accepted = transfer(data, bytes, sampleTime);
                bool ok = glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
                glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
                require(accepted >= 0 && ok, "Depth worker failed");
            }
        }
        auto stamp = env->CallLongMethod(activity, exchange, resultBuffer, jlong(0));
        require(!env->ExceptionCheck() && stamp >= 0, "Model inference failed");
        if (stamp > depthTime) {
            depthTime = stamp;
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D, map);
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, side, side, GL_RG, GL_UNSIGNED_BYTE, result.data());
            glActiveTexture(GL_TEXTURE0);
        }
    }

    void target(GLuint image, int width, int height, GLuint program, GLuint video, const GLfloat *matrix) {
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, image, 0);
        require(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE, "Stereo framebuffer");
        glViewport(0, 0, width, height);
        glUseProgram(program);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, video);
        glUniformMatrix4fv(glGetUniformLocation(program, "transform"), 1, GL_FALSE, matrix);
    }

    // Never map a buffer on the frame that issued the readback.
    void sample(int64_t time, GLuint video, const GLfloat *matrix) {
        if (readFence || time < nextSample)
            return;
        target(small, side, side, thumb, video, matrix);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo);
        glReadPixels(0, 0, side, side, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        readFence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        glFlush();
        require(readFence && glGetError() == GL_NO_ERROR, "Thumbnail capture");
        sampleTime = time;
        nextSample = time + 1000000000 / policy.hz() - 2000000;
    }

    void draw(GLuint video, const GLfloat *matrix, float amount) {
        auto index = images.begin(chain);
        const int w = policy.width(), h = policy.height();
        target(images.at(index), w * 2, h, warp, video, matrix);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, map);
        glActiveTexture(GL_TEXTURE0);
        glUniform1f(glGetUniformLocation(warp, "amount"), amount);
        timer.draw();
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        if (!drawFence)
            drawFence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        images.release(chain);
        require(glGetError() == GL_NO_ERROR, "Video draw");

        for (int i = 0; i < 2; ++i) {
            auto &eye = eyes[i];
            eye.type = XR_TYPE_COMPOSITION_LAYER_QUAD;
            eye.eyeVisibility = i ? XR_EYE_VISIBILITY_RIGHT : XR_EYE_VISIBILITY_LEFT;
            eye.subImage.swapchain = chain;
            eye.subImage.imageRect = {{w * i, 0}, {w, h}};
        }
    }

    void update(bool &requested, int strength, bool fresh, GLuint video, const GLfloat *matrix,
                XrSession session, int64_t format, XrDuration period) {
        if (!requested) {
            if (ready())
                stop(0);
            return;
        }
        try {
            if (!ready())
                init(session, format);
            auto time = now();
            if (fresh)
                lastVideo = time;
            if (!lastVideo)
                return;
            bool gpuLate = drawFence && !signalled(drawFence);
            poll(time);
            const auto age = time - (depthTime ? depthTime : startTime);
            if (!depthTime && age > 3000 * vplus::DepthPolicy::ms)
                throw std::runtime_error("Depth startup timeout");
            if (fresh || time - lastVideo < 100 * vplus::DepthPolicy::ms) {
                if (policy.observe(time, period, gpuLate, age >= 200 * vplus::DepthPolicy::ms)) {
                    __android_log_print(ANDROID_LOG_WARN, "VPlusXR", "Stereo tier %d", policy.tier);
                    if (!policy.hz()) {
                        requested = false;
                        stop(5);
                        return;
                    }
                }
            } else {
                policy.window = policy.lastFrame = 0;
                policy.frames = policy.missed = 0;
            }
            // A still stream can safely retain its last map until the next video frame.
            float confidence =
                !fresh && lastVideo == depthTime ? 1.f : vplus::DepthPolicy::confidence(time, depthTime);
            if (confidence > 0 && (fresh || !showing || strength != lastStrength)) {
                draw(video, matrix, .00012f * strength * confidence);
                showing = true;
                status = 2 + policy.tier;
                lastStrength = strength;
            } else if (!confidence && fresh) {
                showing = false;
                status = 1;
            }
            if (fresh)
                sample(time, video, matrix);
        } catch (const std::exception &e) {
            __android_log_print(ANDROID_LOG_ERROR, "VPlusXR", "Stereo fallback: %s", e.what());
            requested = false;
            stop(6);
        }
    }
};
