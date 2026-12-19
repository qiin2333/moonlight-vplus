#include <android/choreographer.h>
#include <dlfcn.h>
#include <jni.h>
#include <new>

namespace {
// moonlight-core also loads on API 21. Resolve the API 33 entry points only
// when a stream first requests frame timelines.
struct Api {
    void* lib = dlopen("libandroid.so", RTLD_NOW | RTLD_LOCAL);

    template<typename T> T resolve(const char* name) {
        return lib ? reinterpret_cast<T>(dlsym(lib, name)) : nullptr;
    }

    using Data = AChoreographerFrameCallbackData;
    using Getter = int64_t (*)(const Data*, size_t);
    using Post = void (*)(AChoreographer*, AChoreographer_vsyncCallback, void*);
    using Instance = AChoreographer* (*)();
    using Count = size_t (*)(const Data*);
    Instance instance = resolve<Instance>("AChoreographer_getInstance");
    Post post = resolve<Post>("AChoreographer_postVsyncCallback");
    Count count = resolve<Count>("AChoreographerFrameCallbackData_getFrameTimelinesLength");
    Getter deadline = resolve<Getter>("AChoreographerFrameCallbackData_getFrameTimelineDeadlineNanos");
    Getter presentation = resolve<Getter>("AChoreographerFrameCallbackData_getFrameTimelineExpectedPresentationTimeNanos");
};

struct Observer {
    const Api& api;
    AChoreographer* choreographer;
    // Registration and all callbacks run on the same main Looper.
    JNIEnv* env;
    jmethodID publish;
    jobject listener;
    jlongArray buffer;

    ~Observer() {
        env->DeleteGlobalRef(listener);
        env->DeleteGlobalRef(buffer);
    }

    static void frame(const Api::Data* data, void* context) {
        auto* self = static_cast<Observer*>(context);
        auto* env = self->env;
        const auto& api = self->api;
        size_t count = api.count(data);
        jlong times[128];
        if (count > sizeof(times) / sizeof(times[0]) / 2) {
            // Let Java handle unusually large lists without truncating them.
            count = 0;
        }
        for (size_t i = 0; i < count; ++i) {
            times[2 * i] = api.deadline(data, i);
            times[2 * i + 1] = api.presentation(data, i);
        }
        if (count) env->SetLongArrayRegion(self->buffer, 0, 2 * count, times);
        if (!env->ExceptionCheck()) {
            jboolean again = env->CallBooleanMethod(self->listener, self->publish, static_cast<jint>(count));
            if (!env->ExceptionCheck() && again) {
                api.post(self->choreographer, frame, self);
                return;
            }
        }
        delete self;
    }
};
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_limelight_binding_video_NativeVsync_start(JNIEnv* env, jobject listener, jlongArray buffer) {
    static const Api api;
    if (!api.instance || !api.post || !api.count || !api.deadline || !api.presentation ||
        env->GetArrayLength(buffer) < 128) return JNI_FALSE;

    auto* choreographer = api.instance();
    if (!choreographer) return JNI_FALSE;
    jclass type = env->GetObjectClass(listener);
    if (!type) return JNI_FALSE;
    jmethodID publish = env->GetMethodID(type, "publish", "(I)Z");
    if (!publish) return JNI_FALSE;
    auto* observer = new (std::nothrow) Observer{api, choreographer, env, publish, nullptr, nullptr};
    if (!observer) return JNI_FALSE;
    observer->listener = env->NewGlobalRef(listener);
    if (observer->listener) observer->buffer = static_cast<jlongArray>(env->NewGlobalRef(buffer));
    if (!observer->buffer) {
        delete observer;
        return JNI_FALSE;
    }
    api.post(choreographer, Observer::frame, observer);
    return JNI_TRUE;
}
