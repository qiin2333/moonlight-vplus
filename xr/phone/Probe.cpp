#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <jni.h>
#include <cstring>
#include "FrameMetrics.h"
#include "GpuTimer.h"
#include "VideoSource.h"

static GLuint program, fbo, target;
static GLint transform;
static GpuTimer timer;
static vplus::Samples gpu;

extern "C" JNIEXPORT jboolean JNICALL Java_com_vplus_xrprobe_p5_Probe_setup(JNIEnv *, jobject) {
    program = glCreateProgram();
    auto attach = [](GLenum type, const char *src) {
        GLuint s = glCreateShader(type);
        glShaderSource(s, 1, &src, nullptr);
        glCompileShader(s);
        glAttachShader(program, s);
        glDeleteShader(s);
    };
    attach(GL_VERTEX_SHADER, vertex);
    attach(GL_FRAGMENT_SHADER, fragment);
    glLinkProgram(program);
    GLint linked{};
    glGetProgramiv(program, GL_LINK_STATUS, &linked);
    if (!linked)
        return false;
    glUseProgram(program);
    transform = glGetUniformLocation(program, "transform");
    glUniform1i(glGetUniformLocation(program, "video"), 0);
    glGenTextures(1, &target);
    glBindTexture(GL_TEXTURE_2D, target);
    glTexStorage2D(GL_TEXTURE_2D, 1, GL_SRGB8_ALPHA8, 1920, 1080);
    glGenFramebuffers(1, &fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target, 0);
    return glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE &&
           glGetError() == GL_NO_ERROR;
}

extern "C" JNIEXPORT jint JNICALL Java_com_vplus_xrprobe_p5_Probe_draw(JNIEnv *env, jobject, jint tex,
                                                                       jfloatArray array, jboolean reduced,
                                                                       jboolean reset) {
    vplus::RenderBudget budget;
    budget.reduced = reduced;
    GLfloat matrix[16];
    env->GetFloatArrayRegion(array, 0, 16, matrix);
    glViewport(0, 0, budget.size(1920), budget.size(1080));
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, tex);
    glUniformMatrix4fv(transform, 1, GL_FALSE, matrix);
    timer.prepare(true, gpu);
    if (reset)
        gpu.count = 0;
    timer.draw();
    glFlush();
    return glGetError() == GL_NO_ERROR ? gpu.count : -1;
}
extern "C" JNIEXPORT jint JNICALL Java_com_vplus_xrprobe_p5_Probe_percentile(JNIEnv *, jobject) {
    return gpu.p95();
}
