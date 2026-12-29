#include <jni.h>
#include <android/native_window_jni.h>
#include "PhoneView.h"
#include <android/log.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <openxr/openxr_platform.h>
#include "Controls.h"
#include "Beam.h"
#include "DepthPolicy.h"
#include "FrameMetrics.h"
#include "StereoShaders.h"
#include "LightShaders.h"
#include <ctime>
#include <android/bitmap.h>
#include <array>
#include <algorithm>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
#define CHECK_XR(call)                                                                                     \
    do {                                                                                                   \
        XrResult r = (call);                                                                               \
        if (XR_FAILED(r))                                                                                  \
            throw std::runtime_error(std::string(#call) + ": " + std::to_string(r));                       \
    } while (0)

void require(bool ok, const char *message) {
    if (!ok)
        throw std::runtime_error(message);
}

template <typename T> T proc(XrInstance instance, const char *name) {
    PFN_xrVoidFunction fn = nullptr;
    CHECK_XR(xrGetInstanceProcAddr(instance, name, &fn));
    require(fn, name);
    return reinterpret_cast<T>(fn);
}

GLuint shader(GLenum type, const char *source) {
    GLuint id = glCreateShader(type);
    glShaderSource(id, 1, &source, nullptr);
    glCompileShader(id);
    GLint ok = 0;
    glGetShaderiv(id, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[512]{};
        glGetShaderInfoLog(id, sizeof(log), nullptr, log);
        throw std::runtime_error(log);
    }
    return id;
}

#include "PhoneDisplay.h"
#include "Actions.h"
#include "Extensions.h"
#include "ImageTarget.h"
#include "Overlay.h"
#include "GpuTimer.h"
#include "Stereo.h"
#include "Backlight.h"
#include "SideLayer.h"

// All methods, including destruction, run on the thread owning the GL context.
struct Screen {
    JNIEnv *env;
    jobject activity;
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLSurface pbuffer = EGL_NO_SURFACE;
    EGLContext context = EGL_NO_CONTEXT;
    XrInstance instance{};
    XrSession session{};
    XrSpace local{}, view{};
    XrSwapchain chain{};
    ImageTarget images;
    XrCompositionLayerQuad quad{XR_TYPE_COMPOSITION_LAYER_QUAD};
    GLuint texture{}, program{}, framebuffer{};
    bool running{}, centered{}, dirty{}, presented{}, recenter{true};
    XrSessionState state = XR_SESSION_STATE_UNKNOWN;
    XrTime resetAt{};
    GLfloat matrix[16]{};
    XrPosef origin{};
    PhoneDisplay phone;
    Actions actions;
    HandTracking gestures;
    RoomView room;
    vplus::HeadMotion motion;
    jmethodID relative{};
    bool handMenu[2]{};
    Stereo stereo;
    Backlight light;
    int64_t videoFormat{};
    vplus::Controls ui;
    Overlay sky, bar, reticle, laser, hud;
    vplus::FrameMetrics metrics;
    vplus::RenderBudget budget;
    GLsync monoFence{};
    GLint transformLocation{};
    int drawnWidth{}, drawnHeight{};
    jmethodID latch{};
    bool allowScale = true;
    XrVector3f controller{};
    jmethodID draw{}, mouse{};
    SideLayer side{env, activity, ui};
    int lastX = -1, lastY = -1, lastButtons = 0;

    Screen(JNIEnv *e, jobject owner) : env(e), activity(e->NewGlobalRef(owner)) {}

    ~Screen() {
        if (stereo.ready())
            stereo.stop(0);
        if (monoFence)
            glDeleteSync(monoFence);
        stereo.timer.stop();
        side.destroy();
        hud.destroy();
        light.destroy();
        laser.destroy();
        sky.destroy();
        bar.destroy();
        reticle.destroy();
        room.stop();
        gestures.destroy();
        actions.destroySpaces();
        images.destroy(chain);
        if (view)
            xrDestroySpace(view);
        if (local)
            xrDestroySpace(local);
        if (session)
            xrDestroySession(session);
        if (actions.set)
            xrDestroyActionSet(actions.set);
        if (instance)
            xrDestroyInstance(instance);
        if (display != EGL_NO_DISPLAY) {
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            if (context)
                eglDestroyContext(display, context);
            if (pbuffer)
                eglDestroySurface(display, pbuffer);
            eglTerminate(display);
            eglReleaseThread();
        }
        if (phone.window)
            ANativeWindow_release(phone.window);
        env->DeleteGlobalRef(activity);
    }

    EGLConfig initEgl() {
        EGLConfig config{};
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        require(eglInitialize(display, nullptr, nullptr), "eglInitialize");
        const EGLint attrs[] = {EGL_SURFACE_TYPE,
                                EGL_PBUFFER_BIT | EGL_WINDOW_BIT,
                                EGL_RENDERABLE_TYPE,
                                EGL_OPENGL_ES3_BIT,
                                EGL_RED_SIZE,
                                8,
                                EGL_GREEN_SIZE,
                                8,
                                EGL_BLUE_SIZE,
                                8,
                                EGL_ALPHA_SIZE,
                                8,
                                EGL_SAMPLES,
                                0,
                                EGL_NONE};

        EGLint count{};
        require(eglChooseConfig(display, attrs, &config, 1, &count) && count, "No GLES3 EGLConfig");
        const EGLint ctx[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
        const EGLint surface[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, ctx);
        pbuffer = phone.window ? eglCreateWindowSurface(display, config, phone.window, nullptr)
                               : eglCreatePbufferSurface(display, config, surface);
        require(context && pbuffer && eglMakeCurrent(display, pbuffer, pbuffer, context), "EGL context");
        return config;
    }
    void init(int width, int height, jobject output) {
        auto cls = env->GetObjectClass(activity);
        stereo.env = env;
        stereo.activity = activity;
        stereo.exchange = env->GetMethodID(cls, "depthExchange", "(Ljava/nio/ByteBuffer;J)J");
        require(stereo.exchange, "Depth callback");
        side.frame = env->GetMethodID(cls, "sideFrame", "(II)[F");
        require(side.frame, "Side stream callback");
        latch = env->GetMethodID(cls, "latchVideo", "()[F");
        draw = env->GetMethodID(cls, "drawSpatialLayer", "([I)Landroid/graphics/Bitmap;");
        mouse = env->GetMethodID(cls, "spatialMouse", "(III)V");
        relative = env->GetMethodID(cls, "headMotion", "(II)V");
        if (output)
            phone.init(env, output, cls);
        env->DeleteLocalRef(cls);
        require(latch && draw && mouse && relative, "Spatial UI callbacks");
        ui.desktop.pixels = width;
        ui.desktop.rows = height;
        if (phone.window) {
            initEgl();
            eglSwapInterval(display, 1);
            ui.preview = true;
            phone.build();
            setupVideo(width, height);
            state = XR_SESSION_STATE_FOCUSED;
            running = centered = true;
            recenter = false;
            origin = {{0, 0, 0, 1}, {0, 0, -2}};
            return;
        }

        JavaVM *vm{};
        require(activity && env->GetJavaVM(&vm) == JNI_OK, "No Android VM");
        XrLoaderInitInfoAndroidKHR loader{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR};
        loader.applicationVM = vm;
        loader.applicationContext = activity;
        auto initialize = proc<PFN_xrInitializeLoaderKHR>(XR_NULL_HANDLE, "xrInitializeLoaderKHR");
        CHECK_XR(initialize(reinterpret_cast<XrLoaderInitInfoBaseHeaderKHR *>(&loader)));

        XrInstanceCreateInfoAndroidKHR android{XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR};
        android.applicationVM = vm;
        android.applicationActivity = activity;
        uint32_t extCount{};
        CHECK_XR(xrEnumerateInstanceExtensionProperties(nullptr, 0, &extCount, nullptr));
        std::vector<XrExtensionProperties> props(extCount, {XR_TYPE_EXTENSION_PROPERTIES});
        CHECK_XR(xrEnumerateInstanceExtensionProperties(nullptr, extCount, &extCount, props.data()));
        bool pico = std::any_of(props.begin(), props.end(), [](auto &p) {
            return std::strcmp(p.extensionName, XR_BD_CONTROLLER_INTERACTION_EXTENSION_NAME) == 0;
        });
        std::vector<const char *> extensions{XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME,
                                             XR_KHR_OPENGL_ES_ENABLE_EXTENSION_NAME};
        if (pico)
            extensions.push_back(XR_BD_CONTROLLER_INTERACTION_EXTENSION_NAME);
        const auto baseCount = extensions.size();
        auto optional = [&](const char *name) {
            for (auto &prop : props)
                if (!std::strcmp(prop.extensionName, name)) {
                    extensions.push_back(name);
                    return true;
                }
            return false;
        };
        gestures.enabled = optional(XR_EXT_HAND_TRACKING_EXTENSION_NAME);
        gestures.aim = gestures.enabled && optional(XR_FB_HAND_TRACKING_AIM_EXTENSION_NAME);
        room.fb = optional(XR_FB_PASSTHROUGH_EXTENSION_NAME);
        XrInstanceCreateInfo info{XR_TYPE_INSTANCE_CREATE_INFO};
        info.next = &android;
        std::strcpy(info.applicationInfo.applicationName, "Moonlight V+");
        info.applicationInfo.apiVersion = XR_MAKE_VERSION(1, 0, 0);
        info.enabledExtensionCount = extensions.size();
        info.enabledExtensionNames = extensions.data();
        auto created = xrCreateInstance(&info, &instance);
        if (XR_FAILED(created) && extensions.size() > baseCount) {
            __android_log_print(ANDROID_LOG_WARN, "VPlusXR", "Retry without hand and room extensions: %d",
                                created);
            instance = XR_NULL_HANDLE;
            gestures.enabled = gestures.aim = room.fb = false;
            info.enabledExtensionCount = baseCount;
            created = xrCreateInstance(&info, &instance);
        }
        CHECK_XR(created);
        XrSystemGetInfo systemInfo{XR_TYPE_SYSTEM_GET_INFO};
        systemInfo.formFactor = XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
        XrSystemId system{};
        CHECK_XR(xrGetSystem(instance, &systemInfo, &system));

        auto requirements = proc<PFN_xrGetOpenGLESGraphicsRequirementsKHR>(
            instance, "xrGetOpenGLESGraphicsRequirementsKHR");
        XrGraphicsRequirementsOpenGLESKHR limits{XR_TYPE_GRAPHICS_REQUIREMENTS_OPENGL_ES_KHR};
        CHECK_XR(requirements(instance, system, &limits));
        auto config = initEgl();
        GLint major{}, minor{};
        glGetIntegerv(GL_MAJOR_VERSION, &major);
        glGetIntegerv(GL_MINOR_VERSION, &minor);
        require(XR_MAKE_VERSION(major, minor, 0) >= limits.minApiVersionSupported, "GLES version");

        XrGraphicsBindingOpenGLESAndroidKHR binding{XR_TYPE_GRAPHICS_BINDING_OPENGL_ES_ANDROID_KHR};
        binding.display = display;
        binding.config = config;
        binding.context = context;
        XrSessionCreateInfo create{XR_TYPE_SESSION_CREATE_INFO};
        create.next = &binding;
        create.systemId = system;
        CHECK_XR(xrCreateSession(instance, &create, &session));
        XrReferenceSpaceCreateInfo space{XR_TYPE_REFERENCE_SPACE_CREATE_INFO};
        space.poseInReferenceSpace.orientation.w = 1;
        space.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_LOCAL;
        CHECK_XR(xrCreateReferenceSpace(session, &space, &local));
        space.referenceSpaceType = XR_REFERENCE_SPACE_TYPE_VIEW;
        CHECK_XR(xrCreateReferenceSpace(session, &space, &view));
        actions.init(instance, session, pico);
        gestures.init(instance, system, session);
        ui.canHands = gestures.tracker[0] || gestures.tracker[1];
        room.probe(instance, system);
        ui.canRoom = room.fb || room.alpha;
        setupVideo(width, height);
    }

    void setupVideo(int width, int height) {
        std::vector<int64_t> formats{GL_SRGB8_ALPHA8};
        if (session) {
            uint32_t count{};
            CHECK_XR(xrEnumerateSwapchainFormats(session, 0, &count, nullptr));
            formats.resize(count);
            CHECK_XR(xrEnumerateSwapchainFormats(session, count, &count, formats.data()));
        }
        auto supports = [&](int64_t f) {
            return std::find(formats.begin(), formats.end(), f) != formats.end();
        };
        XrSwapchainCreateInfo ci{XR_TYPE_SWAPCHAIN_CREATE_INFO};
        ci.format = supports(GL_SRGB8_ALPHA8) ? GL_SRGB8_ALPHA8 : GL_RGBA8;
        videoFormat = ci.format;
        require(supports(ci.format), "No RGBA swapchain");
        ci.usageFlags = XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT | XR_SWAPCHAIN_USAGE_SAMPLED_BIT;
        ci.width = width;
        ci.height = height;
        ci.mipCount = ci.faceCount = ci.arraySize = ci.sampleCount = 1;
        CHECK_XR(images.create(session, ci, chain));
        quad.space = local;
        quad.eyeVisibility = XR_EYE_VISIBILITY_BOTH;
        quad.subImage.swapchain = chain;
        quad.subImage.imageRect.extent = {width, height};
        quad.size = {2.6f, 2.6f * height / width};

        sky.init(session, local, ci.format, 1536, 1024);
        bar.init(session, local, ci.format, 1200, 720);
        reticle.init(session, local, ci.format, 96, 96);
        laser.init(session, local, ci.format, 16, 128);
        glGenTextures(1, &texture);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glGenFramebuffers(1, &framebuffer);
        program = glCreateProgram();
        glAttachShader(program, shader(GL_VERTEX_SHADER, R"(#version 300 es
            uniform mat4 transform;
            out vec2 uv;
            void main() {
                vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(p * 2.0 - 1.0, 0., 1.);
                uv = (transform * vec4(p, 0., 1.)).xy;
            })"));
        glAttachShader(program, shader(GL_FRAGMENT_SHADER, R"(#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            uniform samplerExternalOES video;
            in vec2 uv;
            out vec4 color;
            void main() {
                vec3 v = texture(video, uv).rgb;
                // Both OpenXR formats represent linear light on sampling. An sRGB
                // framebuffer performs its own encoding after this shader.
                vec3 linearRGB = mix(v / 12.92, pow((v + 0.055) / 1.055, vec3(2.4)),
                                     greaterThan(v, vec3(0.04045)));
                color = vec4(linearRGB, 1.);
            })"));
        glLinkProgram(program);
        GLint linked = 0;
        glGetProgramiv(program, GL_LINK_STATUS, &linked);
        require(linked && glGetError() == GL_NO_ERROR, "Video shader setup");
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program, "video"), 0);
        transformLocation = glGetUniformLocation(program, "transform");
    }

    void latchVideo() {
        auto next = static_cast<jfloatArray>(env->CallObjectMethod(activity, latch));
        require(!env->ExceptionCheck(), "SurfaceTexture latch");
        if (!next)
            return;
        env->GetFloatArrayRegion(next, 0, 16, matrix);
        env->DeleteLocalRef(next);
        dirty = true;
    }

    void blit() {
        auto index = images.begin(chain);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, images.at(index), 0);
        require(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE, "Video framebuffer");
        const auto &extent = quad.subImage.imageRect.extent;
        drawnWidth = budget.size(extent.width);
        drawnHeight = budget.size(extent.height);
        glViewport(0, 0, drawnWidth, drawnHeight);
        glUseProgram(program);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture);
        glUniformMatrix4fv(transformLocation, 1, GL_FALSE, matrix);
        stereo.timer.draw();
        if (allowScale && !monoFence)
            monoFence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        images.release(chain);
        require(glGetError() == GL_NO_ERROR, "Video draw");
        if (!presented)
            __android_log_print(ANDROID_LOG_INFO, "VPlusXR", "First decoded image submitted");
        presented = true;
        dirty = false;
    }

    bool runtimeLost{};
    bool poll() {
        for (;;) {
            XrEventDataBuffer event{XR_TYPE_EVENT_DATA_BUFFER};
            XrResult result = xrPollEvent(instance, &event);
            if (result == XR_EVENT_UNAVAILABLE)
                return true;
            CHECK_XR(result);
            if (event.type == XR_TYPE_EVENT_DATA_PASSTHROUGH_STATE_CHANGED_FB) {
                auto flags = reinterpret_cast<XrEventDataPassthroughStateChangedFB &>(event).flags;
                if (flags & (XR_PASSTHROUGH_STATE_CHANGED_REINIT_REQUIRED_BIT_FB |
                             XR_PASSTHROUGH_STATE_CHANGED_NON_RECOVERABLE_ERROR_BIT_FB |
                             XR_PASSTHROUGH_STATE_CHANGED_RECOVERABLE_ERROR_BIT_FB)) {
                    room.stop();
                    ui.room = false;
                    if (flags & XR_PASSTHROUGH_STATE_CHANGED_NON_RECOVERABLE_ERROR_BIT_FB)
                        ui.canRoom = false;
                }
            }
            if (event.type == XR_TYPE_EVENT_DATA_INSTANCE_LOSS_PENDING) {
                runtimeLost = true;
                return false;
            }
            if (event.type == XR_TYPE_EVENT_DATA_REFERENCE_SPACE_CHANGE_PENDING) {
                auto &change = reinterpret_cast<XrEventDataReferenceSpaceChangePending &>(event);
                if (change.referenceSpaceType == XR_REFERENCE_SPACE_TYPE_LOCAL)
                    resetAt = change.changeTime;
            }
            if (event.type != XR_TYPE_EVENT_DATA_SESSION_STATE_CHANGED)
                continue;
            state = reinterpret_cast<XrEventDataSessionStateChanged &>(event).state;
            __android_log_print(ANDROID_LOG_INFO, "VPlusXR", "Session state %d", state);
            if (state == XR_SESSION_STATE_READY && !running) {
                XrSessionBeginInfo begin{XR_TYPE_SESSION_BEGIN_INFO};
                begin.primaryViewConfigurationType = XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO;
                CHECK_XR(xrBeginSession(session, &begin));
                running = true;
            } else if (state == XR_SESSION_STATE_STOPPING) {
                if (running)
                    CHECK_XR(xrEndSession(session));
                running = false;
                // STOPPING can be followed by READY after the headset is worn again.
                ui.suspend();
                syncMouse();
                recenter = true;
            } else if (state == XR_SESSION_STATE_EXITING || state == XR_SESSION_STATE_LOSS_PENDING) {
                runtimeLost = state == XR_SESSION_STATE_LOSS_PENDING;
                return false;
            }
        }
    }

    void interact(XrTime time, bool render) {
        if (render && state == XR_SESSION_STATE_FOCUSED && centered) {
            vplus::Hand hands[2]{};
            bool wasLocked = ui.locked();
            if (phone.window)
                phone.poll(env, activity, ui, hands[1], time, presented, stereo.showing);
            else
                actions.sample(session, local, time, hands);
            bool useHands = false;
            vplus::Hand tracked[2]{};
            if (ui.canHands && (ui.preferHands || (!hands[0].valid && !hands[1].valid))) {
                for (int i = 0; i < 2; ++i)
                    tracked[i] = gestures.sample(i, local, time);
                useHands = tracked[0].valid || tracked[1].valid;
            } else
                gestures.ready[0] = gestures.ready[1] = false;
            if (useHands != ui.tracking)
                ui.suspend();
            ui.tracking = useHands;
            for (int i = 0; i < 2; ++i) {
                if (handMenu[i] && !tracked[i].valid)
                    ui.suspend();
                handMenu[i] = tracked[i].menu;
                if (useHands) {
                    tracked[i].menu |= hands[i].menu;
                    hands[i] = tracked[i];
                }
            }
            ui.update(hands, time, vplus::offset(origin, 0, 0, 2 - ui.depth()), presented);
            if (phone.window)
                phone.view(ui);
            if (wasLocked && !ui.locked())
                recenter = true;
            if (ui.locked() && !ui.menuHeld && presented && !recenter) {
                XrSpaceLocation head{XR_TYPE_SPACE_LOCATION};
                constexpr auto flags =
                    XR_SPACE_LOCATION_ORIENTATION_TRACKED_BIT | XR_SPACE_LOCATION_ORIENTATION_VALID_BIT;
                if (phone.window || (XR_SUCCEEDED(xrLocateSpace(view, local, time, &head)) &&
                                     (head.locationFlags & flags) == flags)) {
                    if (phone.window)
                        head.pose.orientation = phone.head();
                    int dx, dy;
                    if (motion.sample(head.pose.orientation, time, ui.gain, dx, dy)) {
                        env->CallVoidMethod(activity, relative, dx, dy);
                        require(!env->ExceptionCheck(), "Head motion");
                    }
                } else {
                    motion = {};
                    ui.suspend();
                }
            } else
                motion = {};
            if (ui.cursor)
                controller = phone.window ? XrVector3f{.19f, -.22f, -.2f} : hands[ui.hand].aim.position;
            if (ui.reset) {
                recenter = true;
                ui.reset = false;
            }
        } else {
            if (ui.locked() && (!render || state != XR_SESSION_STATE_FOCUSED)) {
                ui.visible = true;
                recenter = true;
            }
            gestures.ready[0] = gestures.ready[1] = false;
            motion = {};
            ui.suspend();
        }
        syncMouse();
    }

    void syncMouse() {
        if (lastX != ui.mx || lastY != ui.my || lastButtons != ui.remote) {
            env->CallVoidMethod(activity, mouse, ui.mx, ui.my, ui.remote);
            require(!env->ExceptionCheck(), "Spatial mouse");
            lastX = ui.mx;
            lastY = ui.my;
            lastButtons = ui.remote;
        }
    }

    int frame(bool resumed) {
        if (phone.window && !resumed)
            return 0;
        if (!phone.window && !poll())
            return runtimeLost ? -2 : -1;
        if (!running)
            return 0;
        XrFrameWaitInfo wait{XR_TYPE_FRAME_WAIT_INFO};
        XrFrameState timing{XR_TYPE_FRAME_STATE};
        if (phone.window) {
            phone.resize(display, pbuffer);
            timing.predictedDisplayTime = Stereo::now();
            timing.predictedDisplayPeriod = phone.period;
            timing.shouldRender = XR_TRUE;
        } else
            CHECK_XR(xrWaitFrame(session, &wait, &timing));
        XrFrameBeginInfo begin{XR_TYPE_FRAME_BEGIN_INFO};
        if (!phone.window)
            CHECK_XR(xrBeginFrame(session, &begin));
        XrFrameEndInfo end{XR_TYPE_FRAME_END_INFO};
        end.displayTime = timing.predictedDisplayTime;
        end.environmentBlendMode = XR_ENVIRONMENT_BLEND_MODE_OPAQUE;
        const XrCompositionLayerBaseHeader *layers[10]{};
        bool hudSubmitted = false;
        auto frameStart = Stereo::now();
        XrCompositionLayerQuad tiles[3]{};
        auto add = [&](const auto &q, GLuint textureName = 0, XrExtent2Di extent = {}) {
            if (phone.window) {
                phone.names[end.layerCount] = textureName;
                phone.dimensions[end.layerCount] = extent;
            }
            layers[end.layerCount++] = reinterpret_cast<const XrCompositionLayerBaseHeader *>(&q);
        };
        end.layers = layers;
        if (resetAt && end.displayTime >= resetAt) {
            ui.center();
            ui.reset = false;
            recenter = true;
            resetAt = 0;
        }
        interact(end.displayTime, timing.shouldRender && resumed);
        if (!ui.room || !resumed || state != XR_SESSION_STATE_FOCUSED)
            room.stop();
        bool focused = resumed && state == XR_SESSION_STATE_FOCUSED && timing.shouldRender;
        bool measure = ui.monitor && focused && !ui.tab;
        if (!measure)
            metrics.reset();
        if (!focused || ui.stereo)
            budget = {};
        if (timing.shouldRender) {
            if (phone.window)
                recenter = false;
            if (recenter) {
                XrSpaceLocation location{XR_TYPE_SPACE_LOCATION};
                CHECK_XR(xrLocateSpace(view, local, end.displayTime, &location));
                constexpr auto valid =
                    XR_SPACE_LOCATION_ORIENTATION_VALID_BIT | XR_SPACE_LOCATION_POSITION_VALID_BIT;
                if ((location.locationFlags & valid) == valid && vplus::anchor(location.pose, origin)) {
                    centered = true;
                    recenter = false;
                    __android_log_print(ANDROID_LOG_INFO, "VPlusXR", "Screen centered");
                }
            }
            // Acquire the latest buffer after the compositor wait and input sampling.
            latchVideo();
            stereo.timer.prepare(measure, metrics.gpu);
            bool busy = monoFence && !Stereo::signalled(monoFence);
            if (focused && !ui.stereo && dirty) {
                if (ui.desktop.side > 0)
                    side.budget.observe(frameStart, busy);
                // Reduce auxiliary presentation first, then fall back to primary scaling.
                if (allowScale)
                    budget.observe(frameStart, busy && (ui.desktop.side <= 0 || side.budget.reduced));
            }
            const bool newVideo = dirty;
            const bool wasStereo = stereo.showing;
            if (presented || dirty) {
                const bool refresh = dirty || (ui.stereo && !stereo.ready());
                stereo.update(ui.stereo, ui.strength, refresh, texture, matrix, session, videoFormat,
                              timing.predictedDisplayPeriod);
            }
            if (!stereo.showing && (dirty || wasStereo))
                blit();
            if (stereo.showing)
                dirty = false;
            side.update(session, local, videoFormat, framebuffer, program, transformLocation, busy, focused);
            if (centered) {
                const float d = ui.depth();
                auto plane = vplus::offset(origin, 0, 0, 2 - d);
                quad.pose = vplus::offset(plane, ui.x, ui.y, 0);
                quad.size = {ui.videoWidth(), ui.videoHeight()};
                quad.space = ui.locked() ? view : local;
                if (ui.locked())
                    quad.pose = {{0, 0, 0, 1}, {0, 0, -d}};
                bool passthrough = ui.room && resumed && state == XR_SESSION_STATE_FOCUSED;
                if (passthrough && !room.start(instance, session))
                    passthrough = ui.room = ui.canRoom = false;
                if (passthrough) {
                    if (room.layer.layerHandle)
                        add(room.layer);
                    else
                        end.environmentBlendMode = XR_ENVIRONMENT_BLEND_MODE_ALPHA_BLEND;
                } else if (!ui.locked() && ui.scene) {
                    sky.refresh(env, activity, draw, {1, ui.scene});
                    sky.quad.pose = vplus::offset(plane, ui.x, ui.y, -.1f);
                    sky.quad.size = {6 * d, 4 * d};
                    add(sky.quad, sky.images.texture, sky.quad.subImage.imageRect.extent);
                }
                auto beforeLight = light.next;
                if (presented && resumed && state == XR_SESSION_STATE_FOCUSED && ui.desktop.side != 2) {
                    light.update(ui, end.displayTime, newVideo, texture, matrix, session, local,
                                 videoFormat, budget.reduced ? 3 : stereo.status);
                    if (light.shown) {
                        light.layer.quad.pose = quad.pose;
                        add(light.layer.quad, light.layer.images.texture,
                            light.layer.quad.subImage.imageRect.extent);
                    }
                } else
                    light.shown = false;
                if (stereo.showing) {
                    for (auto &eye : stereo.eyes) {
                        eye.space = quad.space;
                        eye.pose = quad.pose;
                        eye.size = quad.size;
                        add(eye, stereo.images.texture, stereo.images.extent);
                    }
                } else if (presented) {
                    for (int i = 0; i < ui.desktop.count(); ++i) {
                        auto p = ui.desktop.panel(i, ui.videoWidth());
                        auto &tile = tiles[i];
                        tile = quad;
                        tile.pose = vplus::offset(quad.pose, p.center, 0, 0);
                        tile.size = {p.width, p.height};
                        if (p.start == vplus::Desktop::sideTag) {
                            tile.subImage = side.layer.quad.subImage;
                            add(tile, side.layer.images.texture, side.layer.images.extent);
                            continue;
                        }
                        int left = vplus::RenderBudget::boundary(p.start, ui.desktop.pixels, drawnWidth);
                        int right = vplus::RenderBudget::boundary(p.start + p.pixels, ui.desktop.pixels,
                                                                  drawnWidth);
                        tile.subImage.imageRect = {{left, 0}, {right - left, drawnHeight}};
                        add(tile, images.texture, images.extent);
                    }
                }
                if (ui.visible) {
                    ui.layout();
                    bar.refresh(env, activity, draw,
                                {2,
                                 ui.tab,
                                 ui.hover,
                                 ui.capture,
                                 ui.width,
                                 ui.distance,
                                 ui.lightAvailable ? ui.glow : -1,
                                 ui.scene,
                                 ui.mouse,
                                 presented,
                                 ui.stereo,
                                 ui.strength,
                                 stereo.status,
                                 ui.desktop.cols,
                                 ui.desktop.focus,
                                 ui.room,
                                 ui.canRoom,
                                 ui.canHands ? int(ui.preferHands) : -1,
                                 ui.tracking,
                                 ui.aim,
                                 ui.gain,
                                 ui.monitorFailed ? -1 : int(ui.monitor),
                                 ui.desktop.side, ui.desktop.owner,
                                 ui.desktop.sideRate(side.budget.reduced)},
                                ui.buttons);
                    bar.quad.pose = vplus::offset(plane, ui.barX(), ui.uiY(), 0);
                    bar.quad.size = {ui.barWidth(), .6f * ui.barWidth()};
                    add(bar.quad, bar.images.texture, bar.quad.subImage.imageRect.extent);
                }
                if (measure) {
                    int age = stereo.depthTime ? int((Stereo::now() - stereo.depthTime) / 1000000) : -1;
                    metrics.sideFrames += side.drawn;
                    metrics.record(frameStart, timing.predictedDisplayPeriod, newVideo,
                                   light.shown && light.next != beforeLight, stereo.status,
                                   stereo.showing ? stereo.policy.height() : drawnHeight, age);
                    try {
                        if (!hud.quad.subImage.swapchain && !hud.images.texture)
                            hud.init(session, local, videoFormat, 864, 456);
                        if (metrics.key[0] != 5) {
                            metrics.key.fill(-1);
                            metrics.key[0] = 5;
                        }
                        metrics.key[23] = ui.desktop.side == 2 ? ui.desktop.sideRate(side.budget.reduced) : 0;
                        if (hud.refresh(env, activity, draw, metrics.key, {}, true)) {
                            hud.quad.space = quad.space;
                            hud.quad.pose =
                                vplus::offset(phone.window ? plane : quad.pose, ui.hudX(), ui.hudY(), 0);
                            hud.quad.size = {ui.hudWidth(), ui.hudHeight()};
                            add(hud.quad, hud.images.texture, hud.quad.subImage.imageRect.extent);
                            hudSubmitted = true;
                        }
                    } catch (const std::exception &error) {
                        __android_log_print(ANDROID_LOG_WARN, "VPlusXR", "HUD: %s", error.what());
                        if (env->ExceptionCheck())
                            env->ExceptionClear();
                        hud.destroy();
                        hud = {};
                        ui.monitor = false;
                        ui.monitorFailed = true;
                    }
                }
                if (ui.cursor) {
                    reticle.refresh(env, activity, draw, {3, ui.previousDown});
                    reticle.quad.pose = vplus::offset(plane, ui.pointer.x, ui.pointer.y, 0);
                    reticle.quad.size = {.023f * d, .023f * d};
                    if (ui.visible) {
                        XrSpaceLocation head{XR_TYPE_SPACE_LOCATION};
                        if (phone.window)
                            head.locationFlags = XR_SPACE_LOCATION_POSITION_VALID_BIT;
                        else
                            CHECK_XR(xrLocateSpace(view, local, end.displayTime, &head));
                        if ((head.locationFlags & XR_SPACE_LOCATION_POSITION_VALID_BIT) &&
                            vplus::beam(controller, reticle.quad.pose.position, head.pose.position,
                                        laser.quad.pose, laser.quad.size)) {
                            laser.refresh(env, activity, draw, {4});
                            add(laser.quad, laser.images.texture, laser.quad.subImage.imageRect.extent);
                        }
                    }
                    add(reticle.quad, reticle.images.texture, reticle.quad.subImage.imageRect.extent);
                }
            }
        }
        if (measure)
            metrics.work.add(Stereo::now() - frameStart);
        XrResult submitted = XR_SUCCESS;
        if (phone.window)
            phone.present(display, pbuffer, end);
        else
            submitted = xrEndFrame(session, &end);
        if ((hudSubmitted || budget.reduced || light.shown || stereo.showing || ui.desktop.cols > 1 ||
             ui.room) &&
            (submitted == XR_ERROR_LAYER_INVALID || submitted == XR_ERROR_LAYER_LIMIT_EXCEEDED ||
             submitted == XR_ERROR_ENVIRONMENT_BLEND_MODE_UNSUPPORTED ||
             submitted == XR_ERROR_SWAPCHAIN_RECT_INVALID)) {
            __android_log_print(ANDROID_LOG_WARN, "VPlusXR", "Runtime rejected optional layers: %d",
                                submitted);
            if (budget.reduced && submitted == XR_ERROR_SWAPCHAIN_RECT_INVALID) {
                allowScale = false;
                budget = {};
            } else if (hudSubmitted) {
                ui.monitor = false;
                ui.monitorFailed = true;
            } else if (light.shown) {
                ui.lightAvailable = false;
                light.destroy();
            } else if (ui.room) {
                ui.room = ui.canRoom = false;
                room.stop();
            } else if (ui.desktop.cols > 1) {
                ui.activate(vplus::One);
                ui.suspend();
            } else {
                ui.stereo = false;
                stereo.stop(6);
            }
            dirty = true;
        } else {
            CHECK_XR(submitted);
        }
        if (ui.quit)
            return -1;
        return centered && (state == XR_SESSION_STATE_VISIBLE || state == XR_SESSION_STATE_FOCUSED) ? 1 : 2;
    }
};

void raise(JNIEnv *env, const std::exception &error) {
    if (!env->ExceptionCheck())
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
}
} // namespace

extern "C" JNIEXPORT jlong JNICALL Java_com_limelight_SpatialGame_createScreen(
    JNIEnv *env, jobject activity, jint width, jint height, jintArray options, jobject output) {
    try {
        auto screen = std::make_unique<Screen>(env, activity);
        jint values[9]{};
        env->GetIntArrayRegion(options, 0, 9, values);
        screen->ui.width = std::clamp(values[0], 65, 135);
        screen->ui.distance = std::clamp(values[1], 15, 30);
        screen->ui.glow = std::clamp(values[2], 0, 100);
        screen->ui.scene = std::clamp(values[3], 0, 4);
        screen->ui.mouse = values[4];
        screen->ui.strength = std::clamp(values[5], 5, 100);
        screen->ui.desktop.cols = std::clamp(values[6], 1, 3);
        screen->ui.gain = std::clamp(values[7], 2, 20);
        screen->ui.preferHands = values[8];
        screen->init(width, height, output);
        return reinterpret_cast<jlong>(screen.release());
    } catch (const std::exception &e) {
        raise(env, e);
        return 0;
    }
}

extern "C" JNIEXPORT jint JNICALL Java_com_limelight_SpatialGame_textureName(JNIEnv *, jobject,
                                                                             jlong handle) {
    return reinterpret_cast<Screen *>(handle)->texture;
}

extern "C" JNIEXPORT jint JNICALL Java_com_limelight_SpatialGame_submit(JNIEnv *env, jobject, jlong handle,
                                                                        jboolean resumed) {
    auto &screen = *reinterpret_cast<Screen *>(handle);
    try {
        return screen.frame(resumed);
    } catch (const std::exception &e) {
        raise(env, e);
        return -1;
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_limelight_SpatialGame_destroyScreen(JNIEnv *env, jobject,
                                                                               jlong handle,
                                                                               jintArray options) {
    std::unique_ptr<Screen> screen(reinterpret_cast<Screen *>(handle));
    auto &ui = screen->ui;
    const jint values[] = {ui.width,    ui.distance,     ui.glow, ui.scene,      ui.mouse,
                           ui.strength, ui.desktop.side > 0 ? 1 : ui.desktop.cols, ui.gain, ui.preferHands};
    env->SetIntArrayRegion(options, 0, 9, values);
}
