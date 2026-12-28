#pragma once
// Local GLES compositor. Only instantiated with an Android window, never on headset sessions.
struct PhoneDisplay {
    ANativeWindow *window{};
    jmethodID sample{};
    GLuint program{};
    GLint originLoc{}, basisXLoc{}, basisYLoc{}, basisZLoc{}, rotationLoc{}, sizeLoc{}, cropLoc{};
    GLuint names[10]{};
    vplus::PhoneView camera;
    int width{}, height{}, mode{};
    float yaw{}, pitch{}, originYaw{}, originPitch{};
    int64_t period = 16666667;
    bool touching{};
    void init(JNIEnv *env, jobject surface, jclass cls) {
        window = ANativeWindow_fromSurface(env, surface);
        sample = env->GetMethodID(cls, "previewInput", "()[F");
        require(window && sample, "Phone preview output");
    }
    void build() {
        program = glCreateProgram();
        auto compile = [&](GLenum type, const char *source) {
            auto id = shader(type, source);
            glAttachShader(program, id);
            glDeleteShader(id);
        };
        compile(GL_VERTEX_SHADER, R"(#version 300 es
uniform vec3 origin, basisX, basisY, basisZ;
uniform vec4 rotation, crop;
uniform vec2 size;
out vec2 uv;
void main(){
    vec2 p=vec2(gl_VertexID&1,gl_VertexID>>1);
    vec3 v=vec3((p-.5)*size,0.);
    vec3 pos=origin+v+2.*cross(rotation.xyz,cross(rotation.xyz,v)+rotation.w*v);
    float z=dot(pos,basisZ);
    gl_Position=vec4(dot(pos,basisX),dot(pos,basisY),z-.02,z);
    uv=crop.xy+p*crop.zw;
})");
        compile(GL_FRAGMENT_SHADER, R"(#version 300 es
precision highp float;
uniform sampler2D image;
in vec2 uv;
out vec4 color;
void main(){
    vec4 p=texture(image,uv);
    vec3 rgb=mix(p.rgb*12.92,1.055*pow(max(p.rgb,vec3(0.)),vec3(1./2.4))-.055,greaterThan(p.rgb,vec3(.0031308)));
    color=vec4(rgb,p.a);
})");
        glLinkProgram(program);
        GLint ok = 0;
        glGetProgramiv(program, GL_LINK_STATUS, &ok);
        require(ok, "Phone compositor");
        auto loc = [&](const char *name) { return glGetUniformLocation(program, name); };
        originLoc = loc("origin");
        basisXLoc = loc("basisX");
        basisYLoc = loc("basisY");
        basisZLoc = loc("basisZ");
        rotationLoc = loc("rotation");
        sizeLoc = loc("size");
        cropLoc = loc("crop");
    }
    void resize(EGLDisplay display, EGLSurface surface) {
        eglQuerySurface(display, surface, EGL_WIDTH, &width);
        eglQuerySurface(display, surface, EGL_HEIGHT, &height);
        require(width > 0 && height > 0, "Phone preview extent");
    }
    void poll(JNIEnv *env, jobject activity, vplus::Controls &ui, vplus::Hand &hand, XrTime time,
              bool video, bool stereo) {
        auto data = static_cast<jfloatArray>(env->CallObjectMethod(activity, sample));
        require(data && !env->ExceptionCheck(), "Phone input");
        float f[9]{};
        env->GetFloatArrayRegion(data, 0, 9, f);
        env->DeleteLocalRef(data);
        period = 1000000000LL / std::clamp(int(f[8] + .5f), 30, 165);
        mode = int(f[7]);
        if (f[4] || f[5]) {
            ui.suspend();
            touching = false;
            if (f[5])
                ui.center();
            else if (ui.tab)
                ui.tab = 0;
            else
                ui.visible = !ui.visible;
            originYaw = f[2];
            originPitch = f[3];
        }
        if (!touching || ui.locked()) {
            yaw = f[2] - originYaw;
            pitch = f[3] - originPitch;
        }
        view(ui);
        ui.pair = stereo && mode == 0;
        int action = int(f[6]);
        if (action < 0) {
            ui.suspend();
            touching = false;
            return;
        }
        touching = action == 1 || action == 2;
        hand.valid = action != 0;
        if (!hand.valid)
            return;
        hand.aim = camera.ray(f[0], f[1]);
        if (touching && ui.hand < 0) {
            // Prime a new finger with a neutral sample. Never transfer a pressed gesture.
            vplus::Hand neutral[2]{{}, hand};
            ui.update(neutral, time, {{0, 0, 0, 1}, {0, 0, -ui.depth()}}, video);
        }
        hand.trigger = action == 1;
        hand.grip = action == 2;
    }
    void view(const vplus::Controls &ui) {
        if (ui.reset) {
            originYaw += yaw;
            originPitch += pitch;
            yaw = pitch = 0;
        }
        float limit = ui.visible ? .019f : .66f;
        camera.set(ui.locked() ? 0 : std::clamp(yaw, -limit, limit),
                   ui.locked() ? 0 : std::clamp(pitch, -limit, limit), float(width) / height);
    }
    XrQuaternionf head() const {
        vplus::PhoneView pose;
        pose.set(yaw, pitch, 1);
        return pose.orientation;
    }
    void present(EGLDisplay display, EGLSurface surface, const XrFrameEndInfo &end) {
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(0, 0, width, height);
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        glUseProgram(program);
        glActiveTexture(GL_TEXTURE0);
        glEnable(GL_BLEND);
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        auto vec = [](GLint location, XrVector3f v, float scale) {
            glUniform3f(location, v.x / scale, v.y / scale, v.z / scale);
        };
        vec(basisXLoc, camera.right, camera.halfX);
        vec(basisYLoc, camera.up, camera.halfY);
        vec(basisZLoc, camera.forward, 1);
        for (uint32_t i = 0; i < end.layerCount; ++i) {
            if (!names[i])
                continue;
            auto q = *reinterpret_cast<const XrCompositionLayerQuad *>(end.layers[i]);
            if (q.eyeVisibility != XR_EYE_VISIBILITY_BOTH) {
                bool left = q.eyeVisibility == XR_EYE_VISIBILITY_LEFT;
                if (mode && mode != (left ? 1 : 2))
                    continue;
                if (!mode) {
                    q.pose.position.x += (left ? -.25f : .25f) * q.size.width;
                    q.size.width *= .5f;
                    q.size.height *= .5f;
                }
            }
            vec(originLoc, q.pose.position, 1);
            auto r = q.pose.orientation;
            glUniform4f(rotationLoc, r.x, r.y, r.z, r.w);
            glUniform2f(sizeLoc, q.size.width, q.size.height);
            glBindTexture(GL_TEXTURE_2D, names[i]);
            auto rect = q.subImage.imageRect;
            auto tex = dimensions[i];
            glUniform4f(cropLoc, (rect.offset.x + .5f) / tex.width, (rect.offset.y + .5f) / tex.height,
                        (rect.extent.width - 1.f) / tex.width, (rect.extent.height - 1.f) / tex.height);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        }
        glDisable(GL_BLEND);
        glBindTexture(GL_TEXTURE_2D, 0);
        require(glGetError() == GL_NO_ERROR, "Phone composite");
        require(eglSwapBuffers(display, surface), "Phone presentation");
    }
    XrExtent2Di dimensions[10]{};
};
