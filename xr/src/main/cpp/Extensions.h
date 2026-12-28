// Optional capabilities. Failed probes leave the normal controller / opaque path intact.
struct HandTracking {
    bool enabled{}, aim{};
    XrHandTrackerEXT tracker[2]{};
    PFN_xrLocateHandJointsEXT locate{};
    PFN_xrDestroyHandTrackerEXT release{};
    bool ready[2]{}, index[2]{}, middle[2]{};
    void init(XrInstance instance, XrSystemId system, XrSession session) {
        if (!enabled)
            return;
        XrSystemHandTrackingPropertiesEXT hand{XR_TYPE_SYSTEM_HAND_TRACKING_PROPERTIES_EXT};
        XrSystemProperties properties{XR_TYPE_SYSTEM_PROPERTIES, &hand};
        if (XR_FAILED(xrGetSystemProperties(instance, system, &properties)) || !hand.supportsHandTracking)
            return;
        try {
            auto create = proc<PFN_xrCreateHandTrackerEXT>(instance, "xrCreateHandTrackerEXT");
            release = proc<PFN_xrDestroyHandTrackerEXT>(instance, "xrDestroyHandTrackerEXT");
            locate = proc<PFN_xrLocateHandJointsEXT>(instance, "xrLocateHandJointsEXT");
            for (int i = 0; i < 2; ++i) {
                XrHandTrackerCreateInfoEXT ci{XR_TYPE_HAND_TRACKER_CREATE_INFO_EXT};
                ci.hand = i ? XR_HAND_RIGHT_EXT : XR_HAND_LEFT_EXT;
                ci.handJointSet = XR_HAND_JOINT_SET_DEFAULT_EXT;
                if (XR_FAILED(create(session, &ci, &tracker[i])))
                    tracker[i] = {};
            }
        } catch (const std::runtime_error &e) {
            __android_log_print(ANDROID_LOG_WARN, "VPlusXR", "Hands: %s", e.what());
        }
    }
    void destroy() {
        for (auto t : tracker)
            if (t)
                release(t);
    }
    vplus::Hand sample(int i, XrSpace local, XrTime time) {
        vplus::Hand h{};
        bool armed = ready[i];
        ready[i] = false;
        if (!tracker[i])
            return h;
        XrHandJointsLocateInfoEXT info{XR_TYPE_HAND_JOINTS_LOCATE_INFO_EXT};
        info.baseSpace = local;
        info.time = time;
        XrHandJointLocationEXT joints[XR_HAND_JOINT_COUNT_EXT]{};
        XrHandTrackingAimStateFB state{XR_TYPE_HAND_TRACKING_AIM_STATE_FB};
        XrHandJointLocationsEXT data{XR_TYPE_HAND_JOINT_LOCATIONS_EXT};
        data.jointCount = XR_HAND_JOINT_COUNT_EXT;
        data.jointLocations = joints;
        if (aim)
            data.next = &state;
        if (XR_FAILED(locate(tracker[i], &info, &data)) || !data.isActive ||
            (state.status & XR_HAND_TRACKING_AIM_SYSTEM_GESTURE_BIT_FB))
            return h;
        if (state.status & XR_HAND_TRACKING_AIM_VALID_BIT_FB) {
            h.aim = state.aimPose;
            index[i] = state.status & XR_HAND_TRACKING_AIM_INDEX_PINCHING_BIT_FB;
            middle[i] = state.status & XR_HAND_TRACKING_AIM_MIDDLE_PINCHING_BIT_FB;
        } else {
            constexpr auto flags =
                XR_SPACE_LOCATION_POSITION_VALID_BIT | XR_SPACE_LOCATION_POSITION_TRACKED_BIT;
            for (auto joint :
                 {XR_HAND_JOINT_WRIST_EXT, XR_HAND_JOINT_INDEX_PROXIMAL_EXT, XR_HAND_JOINT_THUMB_TIP_EXT,
                  XR_HAND_JOINT_INDEX_TIP_EXT, XR_HAND_JOINT_MIDDLE_TIP_EXT})
                if ((joints[joint].locationFlags & flags) != flags)
                    return h;
            if (!vplus::jointRay(joints[XR_HAND_JOINT_WRIST_EXT].pose.position,
                                 joints[XR_HAND_JOINT_INDEX_PROXIMAL_EXT].pose.position, h.aim))
                return h;
            auto distance = [&](int j) {
                auto a = joints[XR_HAND_JOINT_THUMB_TIP_EXT].pose.position, b = joints[j].pose.position;
                return std::sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y) +
                                 (a.z - b.z) * (a.z - b.z));
            };
            index[i] = vplus::pinch(distance(XR_HAND_JOINT_INDEX_TIP_EXT), index[i]);
            middle[i] = vplus::pinch(distance(XR_HAND_JOINT_MIDDLE_TIP_EXT), middle[i]);
        }
        ready[i] = armed || (!index[i] && !middle[i]);
        h.valid = true;
        h.menu = ready[i] && middle[i];
        h.trigger = ready[i] && index[i] && !h.menu;
        return h;
    }
};

struct RoomView {
    bool fb{}, alpha{};
    XrPassthroughFB pass{};
    XrCompositionLayerPassthroughFB layer{XR_TYPE_COMPOSITION_LAYER_PASSTHROUGH_FB};
    PFN_xrDestroyPassthroughFB release{};
    PFN_xrDestroyPassthroughLayerFB releaseLayer{};
    void probe(XrInstance instance, XrSystemId system) {
        uint32_t n = 0;
        auto modes = [&](uint32_t count, XrEnvironmentBlendMode *dst) {
            return xrEnumerateEnvironmentBlendModes(
                instance, system, XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO, count, &n, dst);
        };
        if (XR_SUCCEEDED(modes(0, nullptr)) && n) {
            std::vector<XrEnvironmentBlendMode> list(n);
            if (XR_SUCCEEDED(modes(n, list.data())))
                alpha = std::find(list.begin(), list.end(), XR_ENVIRONMENT_BLEND_MODE_ALPHA_BLEND) !=
                        list.end();
        }
        if (fb) {
            XrSystemPassthroughPropertiesFB props{XR_TYPE_SYSTEM_PASSTHROUGH_PROPERTIES_FB};
            XrSystemProperties systemProps{XR_TYPE_SYSTEM_PROPERTIES, &props};
            fb = XR_SUCCEEDED(xrGetSystemProperties(instance, system, &systemProps)) &&
                 props.supportsPassthrough;
        }
    }
    void stop() {
        if (layer.layerHandle)
            releaseLayer(layer.layerHandle);
        if (pass)
            release(pass);
        pass = {};
        layer.layerHandle = {};
    }
    bool start(XrInstance instance, XrSession session) {
        if (!fb)
            return alpha;
        if (layer.layerHandle)
            return true;
        try {
            release = proc<PFN_xrDestroyPassthroughFB>(instance, "xrDestroyPassthroughFB");
            releaseLayer = proc<PFN_xrDestroyPassthroughLayerFB>(instance, "xrDestroyPassthroughLayerFB");
            auto create = proc<PFN_xrCreatePassthroughFB>(instance, "xrCreatePassthroughFB");
            auto createLayer = proc<PFN_xrCreatePassthroughLayerFB>(instance, "xrCreatePassthroughLayerFB");
            XrPassthroughCreateInfoFB ci{XR_TYPE_PASSTHROUGH_CREATE_INFO_FB};
            ci.flags = XR_PASSTHROUGH_IS_RUNNING_AT_CREATION_BIT_FB;
            XrPassthroughFB handle{};
            CHECK_XR(create(session, &ci, &handle));
            pass = handle;
            XrPassthroughLayerCreateInfoFB li{XR_TYPE_PASSTHROUGH_LAYER_CREATE_INFO_FB};
            li.passthrough = pass;
            li.flags = ci.flags;
            li.purpose = XR_PASSTHROUGH_LAYER_PURPOSE_RECONSTRUCTION_FB;
            XrPassthroughLayerFB result{};
            CHECK_XR(createLayer(session, &li, &result));
            layer.layerHandle = result;
            return true;
        } catch (const std::runtime_error &e) {
            __android_log_print(ANDROID_LOG_WARN, "VPlusXR", "Room: %s", e.what());
            stop();
            fb = false;
            return alpha;
        }
    }
};
