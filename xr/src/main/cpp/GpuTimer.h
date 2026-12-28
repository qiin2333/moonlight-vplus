#pragma once
// Measure only the video draw. One outstanding query, polled without waiting.
// A disjoint clock invalidates the sample. Optional diagnostics must never abort streaming.
struct GpuTimer {
    PFNGLGETQUERYOBJECTUI64VEXTPROC result{};
    GLuint query{};
    bool checked{}, active{}, pending{}, enabled{};
    vplus::Samples *samples{};
    void stop() {
        if (query)
            glDeleteQueries(1, &query);
        query = 0;
        active = pending = enabled = false;
    }
    void prepare(bool monitor, vplus::Samples &out) {
        if (!monitor) {
            if (query)
                stop();
            return;
        }
        samples = &out;
        if (!checked) {
            checked = true;
            GLint n = 0;
            glGetIntegerv(GL_NUM_EXTENSIONS, &n);
            for (GLint i = 0; i < n; ++i) {
                auto ext = reinterpret_cast<const char *>(glGetStringi(GL_EXTENSIONS, i));
                if (ext && !std::strcmp(ext, "GL_EXT_disjoint_timer_query")) {
                    result = reinterpret_cast<PFNGLGETQUERYOBJECTUI64VEXTPROC>(
                        eglGetProcAddress("glGetQueryObjectui64vEXT"));
                    break;
                }
            }
        }
        if (!result)
            return;
        if (!query)
            glGenQueries(1, &query);
        enabled = query != 0;
        GLint invalid = 0;
        glGetIntegerv(GL_GPU_DISJOINT_EXT, &invalid);
        if (invalid) {
            stop();
            return;
        }
        if (pending) {
            GLuint available = 0;
            glGetQueryObjectuiv(query, GL_QUERY_RESULT_AVAILABLE, &available);
            if (available) {
                GLuint64 ns{};
                result(query, GL_QUERY_RESULT, &ns);
                if (ns && ns < 1000000000ULL)
                    out.add(ns);
                pending = false;
            }
        }
        if (glGetError() != GL_NO_ERROR) {
            stop();
            result = nullptr;
        }
    }
    void draw() {
        if (enabled && !pending) {
            glBeginQuery(GL_TIME_ELAPSED_EXT, query);
            if (glGetError() == GL_NO_ERROR)
                active = true;
            else {
                stop();
                result = nullptr;
            }
        }
        glDrawArrays(GL_TRIANGLES, 0, 3);
        if (active) {
            glEndQuery(GL_TIME_ELAPSED_EXT);
            active = false;
            pending = true;
            if (glGetError() != GL_NO_ERROR) {
                stop();
                result = nullptr;
            }
        }
    }
};
