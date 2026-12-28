#include "../main/cpp/Controls.h"
#include <cassert>
#include <iostream>
#include <stdexcept>
#include <type_traits>

// Exercise extension dispatch and lifetime without linking a headset runtime.
constexpr int ANDROID_LOG_WARN = 0;
void __android_log_print(int, const char *, const char *, const char *) {}
#define CHECK_XR(call)                                                                                     \
    do {                                                                                                   \
        if (XR_FAILED(call))                                                                               \
            throw std::runtime_error(#call);                                                               \
    } while (false)
static bool rejectLayer;
static int created, destroyed, layers;
template <class T> T proc(XrInstance, const char *) {
    if constexpr (std::is_same_v<T, PFN_xrCreatePassthroughFB>)
        return [](XrSession, const XrPassthroughCreateInfoFB *ci, XrPassthroughFB *handle) {
            assert(ci->flags & XR_PASSTHROUGH_IS_RUNNING_AT_CREATION_BIT_FB);
            ++created;
            *handle = reinterpret_cast<XrPassthroughFB>(1);
            return XR_SUCCESS;
        };
    else if constexpr (std::is_same_v<T, PFN_xrCreatePassthroughLayerFB>)
        return [](XrSession, const XrPassthroughLayerCreateInfoFB *ci, XrPassthroughLayerFB *handle) {
            assert(ci->passthrough && ci->purpose == XR_PASSTHROUGH_LAYER_PURPOSE_RECONSTRUCTION_FB);
            if (rejectLayer)
                return XR_ERROR_RUNTIME_FAILURE;
            ++layers;
            *handle = reinterpret_cast<XrPassthroughLayerFB>(2);
            return XR_SUCCESS;
        };
    else if constexpr (std::is_same_v<T, PFN_xrDestroyPassthroughFB>)
        return [](XrPassthroughFB) {
            assert(!layers);
            ++destroyed;
            return XR_SUCCESS;
        };
    else if constexpr (std::is_same_v<T, PFN_xrDestroyPassthroughLayerFB>)
        return [](XrPassthroughLayerFB) {
            assert(layers == 1);
            --layers;
            return XR_SUCCESS;
        };
    else
        return nullptr;
}
#include "../main/cpp/Extensions.h"

int main() {
    RoomView room;
    assert(!room.start({}, {}));
    room.fb = true;
    assert(room.start({}, {}) && room.start({}, {}));
    assert(created == 1 && layers == 1);
    room.stop();
    room.stop();
    assert(destroyed == 1 && layers == 0);
    rejectLayer = true;
    assert(!room.start({}, {}));
    assert(!room.fb && !room.pass && !room.layer.layerHandle && destroyed == 2);
    room.alpha = room.fb = true;
    assert(room.start({}, {}) && room.start({}, {}));
    assert(!room.fb && !room.pass && created == 3 && destroyed == 3);

    HandTracking hands;
    hands.aim = true;
    hands.tracker[0] = reinterpret_cast<XrHandTrackerEXT>(1);
    static bool active = true;
    static XrHandTrackingAimFlagsFB flags;
    hands.locate = [](XrHandTrackerEXT, const XrHandJointsLocateInfoEXT *, XrHandJointLocationsEXT *data) {
        data->isActive = active;
        if (data->next)
            static_cast<XrHandTrackingAimStateFB *>(data->next)->status =
                XR_HAND_TRACKING_AIM_VALID_BIT_FB | flags;
        else {
            for (unsigned i = 0; i < data->jointCount; ++i)
                data->jointLocations[i].locationFlags =
                    XR_SPACE_LOCATION_POSITION_VALID_BIT | XR_SPACE_LOCATION_POSITION_TRACKED_BIT;
            data->jointLocations[XR_HAND_JOINT_INDEX_PROXIMAL_EXT].pose.position.z = -.1f;
            data->jointLocations[XR_HAND_JOINT_MIDDLE_TIP_EXT].pose.position.x = .08f;
            data->jointLocations[XR_HAND_JOINT_INDEX_TIP_EXT].pose.position.x = flags ? .01f : .06f;
        }
        return XR_SUCCESS;
    };
    auto sample = [&]() { return hands.sample(0, {}, 1); };
    for (bool aim : {true, false}) {
        hands.aim = aim;
        flags = XR_HAND_TRACKING_AIM_INDEX_PINCHING_BIT_FB;
        assert(!sample().trigger);
        flags = 0;
        assert(sample().valid);
        flags = XR_HAND_TRACKING_AIM_INDEX_PINCHING_BIT_FB;
        assert(sample().trigger);
        active = false;
        assert(!sample().valid);
        active = true;
        assert(!sample().trigger);
        flags = 0;
        assert(sample().valid);
        if (aim) {
            flags = XR_HAND_TRACKING_AIM_MIDDLE_PINCHING_BIT_FB;
            assert(sample().menu && !sample().trigger);
            flags = XR_HAND_TRACKING_AIM_SYSTEM_GESTURE_BIT_FB;
            assert(!sample().valid);
        }
    }
    std::cout << "Hand tracking and passthrough fallback tests passed\n";
}
