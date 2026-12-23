package com.limelight.binding.input.capture

import android.app.Activity
import android.view.View
import com.limelight.BuildConfig
import com.limelight.LimeLog
import com.limelight.R
import com.limelight.binding.input.MouseAxisCorrection
import com.limelight.binding.input.evdev.EvdevCaptureProviderShim
import com.limelight.binding.input.evdev.EvdevListener
import com.limelight.preferences.PreferenceConfiguration

object InputCaptureManager {
    fun getInputCaptureProvider(
        activity: Activity,
        rootListener: EvdevListener,
        targetView: View = activity.findViewById(R.id.surfaceView),
        useAbsoluteTouchpadInput: () -> Boolean = { false }
    ): InputCaptureProvider {
        return when {
            EvdevCaptureProviderShim.isCaptureProviderSupported() -> {
                LimeLog.info("Using Evdev mouse capture")
                createEvdevCaptureProvider(activity, rootListener)
            }
            AndroidNativePointerCaptureProvider.isCaptureProviderSupported() -> {
                LimeLog.info("Using Android O+ native mouse capture")
                AndroidNativePointerCaptureProvider(activity, targetView, useAbsoluteTouchpadInput)
            }
            // LineageOS implemented broken NVIDIA capture extensions, so avoid using them on root builds.
            !BuildConfig.ROOT_BUILD && ShieldCaptureProvider.isCaptureProviderSupported() -> {
                LimeLog.info("Using NVIDIA mouse capture extension")
                ShieldCaptureProvider(activity)
            }
            AndroidPointerIconCaptureProvider.isCaptureProviderSupported() -> {
                // Android N's native capture can't capture over system UI elements
                // so we want to only use it if there's no other option.
                LimeLog.info("Using Android N+ pointer hiding")
                AndroidPointerIconCaptureProvider(activity, targetView)
            }
            else -> {
                LimeLog.info("Mouse capture not available")
                NullCaptureProvider()
            }
        }
    }

    /**
     * 获取支持外接显示器的输入捕获提供者
     * 外接显示器模式下，使用更兼容的捕获方式
     */
    fun getInputCaptureProviderForExternalDisplay(
        activity: Activity,
        rootListener: EvdevListener,
        captureHostView: View,
        externalStreamView: View? = null,
        useAbsoluteTouchpadInput: () -> Boolean = { false }
    ): InputCaptureProvider {
        // 外接显示器模式下，优先使用Evdev捕获，因为它对多显示器支持更好
        return if (EvdevCaptureProviderShim.isCaptureProviderSupported()) {
            LimeLog.info("Using Evdev mouse capture for external display")
            createEvdevCaptureProvider(activity, rootListener)
        } else {
            // 如果Evdev不可用，回退到标准方式
            LimeLog.info("Falling back to standard capture provider for external display")
            if (!AndroidNativePointerCaptureProvider.isCaptureProviderSupported()) {
                getInputCaptureProvider(activity, rootListener, captureHostView, useAbsoluteTouchpadInput)
            } else if (externalStreamView != null) {
                AndroidExternalPointerCaptureProvider(
                    activity, captureHostView, externalStreamView, useAbsoluteTouchpadInput
                )
            } else {
                AndroidNativePointerCaptureProvider(activity, captureHostView, useAbsoluteTouchpadInput)
            }
        }
    }

    private fun createEvdevCaptureProvider(activity: Activity, rootListener: EvdevListener): InputCaptureProvider {
        val preferences = PreferenceConfiguration.readPreferences(activity)
        val correctingListener = CorrectingEvdevListener(
            rootListener,
            preferences.mouseAxisCorrection
        )
        return EvdevCaptureProviderShim.createEvdevCaptureProvider(
            activity,
            correctingListener,
            preferences.optimizeHardwareTouchpad
        )
    }

    private class CorrectingEvdevListener(
        private val delegate: EvdevListener,
        private val correction: MouseAxisCorrection
    ) : EvdevListener by delegate {
        override fun mouseMove(deltaX: Int, deltaY: Int) {
            val (correctedX, correctedY) = correction.apply(deltaX.toFloat(), deltaY.toFloat())
            delegate.mouseMove(correctedX.toInt(), correctedY.toInt())
        }
    }
}
