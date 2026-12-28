#pragma once
#include "Controls.h"
#include <cstdio>

// Runtime paths shared by Touch, PICO 4 and the basic OpenXR controller.
struct Actions {
    XrActionSet set{};
    XrAction pose{}, trigger{}, squeeze{}, menu{};
    XrPath paths[2]{};
    XrSpace aims[2]{};
    XrInstance instance{};

    void destroySpaces() {
        for (auto space : aims)
            if (space)
                xrDestroySpace(space);
    }
    XrPath path(const char *name) {
        XrPath p{};
        CHECK_XR(xrStringToPath(instance, name, &p));
        return p;
    }
    void suggest(const char *profile, bool simple) {
        std::vector<XrActionSuggestedBinding> bindings;
        for (int i = 0; i < 2; ++i) {
            auto bind = [&](XrAction action, const char *component) {
                std::string base = i ? "/user/hand/right/input/" : "/user/hand/left/input/";
                bindings.push_back({action, path((base + component).c_str())});
            };
            bind(pose, "aim/pose");
            bind(trigger, simple ? "select/click" : "trigger/value");
            if (simple)
                bind(menu, "menu/click");
            else {
                bind(squeeze, "squeeze/value");
                bind(menu, i ? "a/click" : "x/click");
                if (!i)
                    bind(menu, "menu/click");
            }
        }
        XrInteractionProfileSuggestedBinding info{XR_TYPE_INTERACTION_PROFILE_SUGGESTED_BINDING};
        info.interactionProfile = path(profile);
        info.countSuggestedBindings = bindings.size();
        info.suggestedBindings = bindings.data();
        auto result = xrSuggestInteractionProfileBindings(instance, &info);
        if (result == XR_ERROR_PATH_UNSUPPORTED) {
            __android_log_print(ANDROID_LOG_WARN, "VPlusXR", "Unsupported controller profile %s", profile);
        } else
            CHECK_XR(result);
    }
    void init(XrInstance xr, XrSession session, bool pico) {
        instance = xr;
        paths[0] = path("/user/hand/left");
        paths[1] = path("/user/hand/right");
        XrActionSetCreateInfo ci{XR_TYPE_ACTION_SET_CREATE_INFO};
        std::strcpy(ci.actionSetName, "spatial");
        std::strcpy(ci.localizedActionSetName, "Spatial controls");
        CHECK_XR(xrCreateActionSet(instance, &ci, &set));
        auto create = [&](XrAction &action, const char *name, XrActionType type) {
            XrActionCreateInfo ac{XR_TYPE_ACTION_CREATE_INFO};
            std::strcpy(ac.actionName, name);
            std::strcpy(ac.localizedActionName, name);
            ac.actionType = type;
            ac.countSubactionPaths = 2;
            ac.subactionPaths = paths;
            CHECK_XR(xrCreateAction(set, &ac, &action));
        };
        create(pose, "aim", XR_ACTION_TYPE_POSE_INPUT);
        create(trigger, "select", XR_ACTION_TYPE_BOOLEAN_INPUT);
        create(squeeze, "secondary", XR_ACTION_TYPE_BOOLEAN_INPUT);
        create(menu, "toolbar", XR_ACTION_TYPE_BOOLEAN_INPUT);
        suggest("/interaction_profiles/khr/simple_controller", true);
        suggest("/interaction_profiles/oculus/touch_controller", false);
        if (pico)
            suggest("/interaction_profiles/bytedance/pico4_controller", false);
        XrSessionActionSetsAttachInfo attach{XR_TYPE_SESSION_ACTION_SETS_ATTACH_INFO};
        attach.countActionSets = 1;
        attach.actionSets = &set;
        CHECK_XR(xrAttachSessionActionSets(session, &attach));
        for (int i = 0; i < 2; ++i) {
            XrActionSpaceCreateInfo sc{XR_TYPE_ACTION_SPACE_CREATE_INFO};
            sc.action = pose;
            sc.subactionPath = paths[i];
            sc.poseInActionSpace.orientation.w = 1;
            CHECK_XR(xrCreateActionSpace(session, &sc, &aims[i]));
        }
    }
    void sample(XrSession session, XrSpace local, XrTime time, vplus::Hand (&hands)[2]) {
        XrActiveActionSet active{set, XR_NULL_PATH};
        XrActionsSyncInfo sync{XR_TYPE_ACTIONS_SYNC_INFO};
        sync.countActiveActionSets = 1;
        sync.activeActionSets = &active;
        XrResult result = xrSyncActions(session, &sync);
        if (result == XR_SESSION_NOT_FOCUSED)
            return;
        CHECK_XR(result);
        for (int i = 0; i < 2; ++i) {
            auto &h = hands[i];
            XrActionStateGetInfo get{XR_TYPE_ACTION_STATE_GET_INFO};
            get.subactionPath = paths[i];
            auto pressed = [&](XrAction action) {
                get.action = action;
                XrActionStateBoolean state{XR_TYPE_ACTION_STATE_BOOLEAN};
                CHECK_XR(xrGetActionStateBoolean(session, &get, &state));
                return state.isActive && state.currentState;
            };
            h.menu = pressed(menu);
            get.action = pose;
            XrActionStatePose state{XR_TYPE_ACTION_STATE_POSE};
            CHECK_XR(xrGetActionStatePose(session, &get, &state));
            if (!state.isActive)
                continue;
            XrSpaceLocation loc{XR_TYPE_SPACE_LOCATION};
            CHECK_XR(xrLocateSpace(aims[i], local, time, &loc));
            constexpr auto flags = XR_SPACE_LOCATION_POSITION_VALID_BIT |
                                   XR_SPACE_LOCATION_ORIENTATION_VALID_BIT |
                                   XR_SPACE_LOCATION_ORIENTATION_TRACKED_BIT;
            if ((loc.locationFlags & flags) != flags)
                continue;
            h.valid = true;
            h.aim = loc.pose;
            h.trigger = pressed(trigger);
            h.grip = pressed(squeeze);
        }
    }
};
