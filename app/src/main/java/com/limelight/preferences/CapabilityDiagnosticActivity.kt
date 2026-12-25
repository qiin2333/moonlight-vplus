@file:Suppress("DEPRECATION")
package com.limelight.preferences

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.annotation.StringRes
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import com.limelight.ui.ThemedComponentActivity
import com.limelight.R
import com.limelight.TargetDisplayResolver
import com.limelight.binding.input.ControllerHandler
import com.limelight.binding.input.ControllerPageScrollState
import com.limelight.binding.input.resolveControllerPageRightStickYAxis
import com.limelight.ui.UiDialogKeyHandler
import com.limelight.ui.theme.AppShapes
import com.limelight.utils.HdrBrightness
import com.limelight.utils.HdrCapabilityHelper
import com.limelight.utils.UiHelper
import kotlinx.coroutines.launch
import com.limelight.utils.appAccentColor
import java.util.Locale

/**
 * 编解码与屏幕能力检测页面。
 *
 * 检测逻辑生成结构化数据，Compose 只负责渲染，方便后续继续统一页面风格。
 */
class CapabilityDiagnosticActivity : ThemedComponentActivity() {

    companion object {
        const val EXTRA_PYROWAVE_REPORT = "pyrowave_report"
    }

    private lateinit var plainTextReport: StringBuilder
    @StringRes private var reportLabel = R.string.diag_report_clip_label
    private var reportCards by mutableStateOf<List<DiagnosticCard>>(emptyList())
    private val controllerPageScrollState = ControllerPageScrollState()
    private var controllerScrollSequence by mutableIntStateOf(0)
    private var controllerScrollDirection by mutableIntStateOf(0)
    private var controllerScrollDeviceId: Int? = null

    private fun tr(@StringRes id: Int, vararg args: Any): String {
        return if (args.isEmpty()) getString(id) else getString(id, *args)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val systemBarColor = 0xFF16162A.toInt()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val window: Window = window
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.statusBarColor = systemBarColor
            window.navigationBarColor = systemBarColor
        }

        UiHelper.setLocale(this)

        val pyrowaveReport = intent.getBooleanExtra(EXTRA_PYROWAVE_REPORT, false)
        val title = if (pyrowaveReport) R.string.title_pyrowave_capability_diagnostic
            else R.string.layout_capability_diagnostic_text_a5e80
        val subtitle = if (pyrowaveReport) R.string.pyrowave_diag_subtitle
            else R.string.layout_capability_diagnostic_text_41b60
        reportLabel = if (pyrowaveReport) title else R.string.diag_report_clip_label
        plainTextReport = StringBuilder()
        if (pyrowaveReport) {
            plainTextReport.append(tr(R.string.pyrowave_diag_loading))
            reportCards = listOf(DiagnosticCard("GPU", tr(title)).apply {
                badge(tr(R.string.pyrowave_diag_loading), DiagnosticTone.Info)
            })
        } else {
            reportCards = generateReport()
        }

        setContent {
            val direction = if (LocalConfiguration.current.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                CapabilityDiagnosticScreen(
                        cards = reportCards,
                        title = title,
                        subtitle = subtitle,
                        controllerScrollSequence = controllerScrollSequence,
                        controllerScrollDirection = controllerScrollDirection,
                        onBack = { finish() },
                        onCopy = ::copyReport
                )
            }
        }

        UiHelper.notifyNewRootView(this)
        if (pyrowaveReport) {
            lifecycleScope.launch {
                val capabilities = PyrowaveCapabilityProbe.collect()
                if (!isFinishing) reportCards = generatePyrowaveReport(capabilities)
            }
        }
    }

    private fun copyReport() {
        val copied = try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (clipboard == null) false else {
                clipboard.setPrimaryClip(ClipData.newPlainText(tr(reportLabel), plainTextReport.toString()))
                true
            }
        } catch (_: RuntimeException) {
            false
        }
        Toast.makeText(this, if (copied) R.string.pyrowave_diag_copy_success else R.string.pyrowave_diag_copy_failed,
            Toast.LENGTH_SHORT).show()
    }

    private fun generatePyrowaveReport(capabilities: PyrowaveCapabilities): List<DiagnosticCard> {
        val cards = mutableListOf<DiagnosticCard>()
        val summary = DiagnosticCard("GPU", tr(R.string.title_pyrowave_capability_diagnostic))
        cards += summary
        when (capabilities.failure) {
            PyrowaveProbeFailure.LOADER_UNAVAILABLE -> summary.badge(tr(R.string.pyrowave_diag_loader_missing), DiagnosticTone.Warning)
            PyrowaveProbeFailure.NO_DEVICES -> summary.badge(tr(R.string.pyrowave_diag_no_devices), DiagnosticTone.Warning)
            PyrowaveProbeFailure.QUERY_FAILED -> summary.badge(tr(R.string.pyrowave_diag_query_failed), DiagnosticTone.Error)
            null -> summary.badge(
                tr(if (capabilities.hasAnyPrerequisites) R.string.pyrowave_diag_ready else R.string.pyrowave_diag_missing),
                if (capabilities.hasAnyPrerequisites) DiagnosticTone.Success else DiagnosticTone.Warning
            )
        }
        summary.status(tr(R.string.pyrowave_diag_runtime), capabilities.runtimeAvailable)
        summary.status(tr(R.string.pyrowave_diag_gpu_frontend), capabilities.gpuFrontendAvailable)
        summary.keyValue("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        summary.keyValue(tr(R.string.pyrowave_diag_vulkan_loader), if (capabilities.loaderVersion == 0) tr(R.string.pyrowave_diag_unavailable)
            else vulkanVersionString(capabilities.loaderVersion))
        capabilities.vkResult?.let { summary.keyValue("VkResult", it.toString()) }
        summary.badge(tr(R.string.pyrowave_diag_gpu_gate), DiagnosticTone.Info)
        summary.badge(tr(R.string.pyrowave_diag_scope), DiagnosticTone.Info)

        capabilities.devices.forEachIndexed { index, gpu ->
            val card = DiagnosticCard("VK", tr(R.string.pyrowave_diag_gpu_title, index + 1))
            cards += card
            card.keyValue("GPU", gpu.name)
            card.keyValue("Vulkan", vulkanVersionString(gpu.apiVersion))
            card.status(tr(R.string.pyrowave_diag_gpu_backend), capabilities.hasSurfacePrerequisites(gpu))
            card.status(tr(R.string.pyrowave_diag_staging_backend), capabilities.hasStagingPrerequisites(gpu))
            card.divider()
            card.status("${tr(R.string.pyrowave_diag_required_subgroup)} (BASIC / VOTE / ARITHMETIC / BALLOT / SHUFFLE / SHUFFLE_RELATIVE)", gpu.hasSubgroupOperations)
            card.keyValue(tr(R.string.pyrowave_diag_subgroup_ops), "0x${gpu.subgroupOperations.toString(16)}")
            card.status("subgroupSizeControl", gpu.subgroupSizeControl)
            card.status("computeFullSubgroups", gpu.computeFullSubgroups)
            card.status(tr(R.string.pyrowave_diag_subgroup_range), gpu.hasSubgroupSizeRange)
            card.keyValue(tr(R.string.pyrowave_diag_subgroup_size), if (gpu.subgroupSize == 0) tr(R.string.pyrowave_diag_unavailable) else gpu.subgroupSize.toString())
            card.keyValue(tr(R.string.pyrowave_diag_subgroup_limits), if (gpu.minSubgroupSize == 0) tr(R.string.pyrowave_diag_unavailable)
                else "${gpu.minSubgroupSize} / ${gpu.maxSubgroupSize}")
            card.divider()
            card.status(tr(R.string.pyrowave_diag_storage_path), gpu.hasStoragePath)
            card.status("storageBuffer8BitAccess", gpu.storageBuffer8BitAccess)
            card.keyValue(tr(R.string.pyrowave_diag_texel_limit), gpu.maxTexelBufferElements.toString())
            card.status(tr(R.string.pyrowave_diag_queue), gpu.graphicsComputeQueue)
            card.keyValue(tr(R.string.pyrowave_diag_max_workgroup), gpu.maxComputeWorkGroupInvocations.toString())
            card.keyValue(tr(R.string.pyrowave_diag_shared_memory), "${gpu.maxComputeSharedMemorySize / 1024} KiB")
            card.divider()
            card.status(tr(R.string.pyrowave_diag_android_surface), capabilities.androidSurface)
            card.status("VK_KHR_swapchain", gpu.swapchain)
            card.status("VK_EXT_swapchain_colorspace", capabilities.swapchainColorspace)
            card.status("VK_EXT_hdr_metadata", gpu.hdrMetadata)
            card.status("VK_HUAWEI_hdr_vivid / hdrVivid", gpu.nativeVivid)
        }

        plainTextReport = StringBuilder(tr(R.string.title_pyrowave_capability_diagnostic)).append("\n\n")
        cards.forEach { card ->
            plainTextReport.append(card.title).append('\n')
            card.rows.forEach { row ->
                when (row) {
                    is DiagnosticRow.KeyValue -> plainTextReport.append(row.key).append(": ").append(row.value).append('\n')
                    is DiagnosticRow.Badge -> plainTextReport.append(row.message).append('\n')
                    is DiagnosticRow.Status -> plainTextReport.append(row.label).append(": ")
                        .append(tr(if (row.ok) R.string.pyrowave_diag_present else R.string.pyrowave_diag_absent)).append('\n')
                    else -> Unit
                }
            }
            plainTextReport.append('\n')
        }
        return cards
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_MOVE &&
                event.source and InputDevice.SOURCE_CLASS_JOYSTICK != 0) {
            val verticalAxes = collectControllerVerticalAxes(event)
            if (verticalAxes.isNotEmpty()) {
                if (controllerScrollDeviceId != event.deviceId) {
                    controllerPageScrollState.reset()
                    controllerScrollDeviceId = event.deviceId
                }
                val update = controllerPageScrollState.update(verticalAxes, event.eventTime)
                if (update.shouldScroll) {
                    controllerScrollDirection = update.direction
                    controllerScrollSequence++
                }
                if (update.consumed) return true
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) resetControllerScroll()
    }

    override fun onStop() {
        resetControllerScroll()
        super.onStop()
    }

    private fun collectControllerVerticalAxes(event: MotionEvent): List<Float> {
        val device = event.device ?: return emptyList()
        if (!ControllerHandler.isGameControllerDevice(device)) return emptyList()

        val axes = ArrayList<Float>(3)
        if (ControllerHandler.getMotionRangeForJoystickAxis(device, MotionEvent.AXIS_HAT_Y) != null) {
            axes += event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        }

        val hasRxRy =
                ControllerHandler.getMotionRangeForJoystickAxis(device, MotionEvent.AXIS_RX) != null &&
                ControllerHandler.getMotionRangeForJoystickAxis(device, MotionEvent.AXIS_RY) != null
        val hasZRz =
                ControllerHandler.getMotionRangeForJoystickAxis(device, MotionEvent.AXIS_Z) != null &&
                ControllerHandler.getMotionRangeForJoystickAxis(device, MotionEvent.AXIS_RZ) != null
        val rightStickYAxis = resolveControllerPageRightStickYAxis(
                hasRxRy = hasRxRy,
                hasZRz = hasZRz,
                isLegacyDualShockMapping = device.vendorId == 0x054c &&
                        device.hasKeys(KeyEvent.KEYCODE_BUTTON_C)[0]
        )
        if (rightStickYAxis != null) axes += event.getAxisValue(rightStickYAxis)

        if (ControllerHandler.getMotionRangeForJoystickAxis(device, MotionEvent.AXIS_X) != null &&
                ControllerHandler.getMotionRangeForJoystickAxis(device, MotionEvent.AXIS_Y) != null) {
            axes += event.getAxisValue(MotionEvent.AXIS_Y)
        }
        return axes
    }

    private fun resetControllerScroll() {
        controllerPageScrollState.reset()
        controllerScrollDeviceId = null
    }

    private fun generateReport(): List<DiagnosticCard> {
        val cards = mutableListOf<DiagnosticCard>()
        plainTextReport.append("═══════════════════════════════════\n")
        plainTextReport.append("  ").append(tr(R.string.diag_report_title)).append("\n")
        plainTextReport.append("═══════════════════════════════════\n\n")

        cards += buildDeviceCard()
        cards += buildDisplayCard()
        cards += buildHdrCard()
        cards += buildDecoderCards()

        plainTextReport.append("\n═══════════════════════════════════\n")
        plainTextReport.append("  ").append(tr(R.string.diag_report_complete)).append("\n")
        plainTextReport.append("═══════════════════════════════════\n")
        return cards
    }

    private fun buildDeviceCard(): DiagnosticCard {
        val card = DiagnosticCard(tr(R.string.diag_device_card_icon), tr(R.string.diag_device_card_title))
        plainTextReport.append("【").append(tr(R.string.diag_device_card_title)).append("】\n")

        card.keyValue(tr(R.string.diag_brand), Build.BRAND)
        card.keyValue(tr(R.string.diag_model), Build.MODEL)
        card.keyValue(tr(R.string.diag_chip), Build.HARDWARE)
        card.keyValue("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")

        plainTextReport.append("  ").append(tr(R.string.diag_brand)).append(": ").append(Build.BRAND).append("\n")
        plainTextReport.append("  ").append(tr(R.string.diag_model)).append(": ").append(Build.MODEL).append("\n")
        plainTextReport.append("  ").append(tr(R.string.diag_chip)).append(": ").append(Build.HARDWARE).append("\n")
        plainTextReport.append("  Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            card.keyValue("SOC", "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}")
            plainTextReport.append("  SOC: ").append(Build.SOC_MANUFACTURER)
                    .append(" ").append(Build.SOC_MODEL).append("\n")
        }

        plainTextReport.append("\n")
        return card
    }

    @SuppressLint("NewApi")
    private fun buildDisplayCard(): DiagnosticCard {
        val card = DiagnosticCard(tr(R.string.diag_display_card_icon), tr(R.string.diag_display_card_title))
        plainTextReport.append("【").append(tr(R.string.diag_display_card_title)).append("】\n")

        try {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            if (display == null) {
                card.badge(tr(R.string.diag_display_info_unavailable), DiagnosticTone.Error)
                plainTextReport.append("  ").append(tr(R.string.diag_unavailable)).append("\n\n")
                return card
            }

            val metrics = DisplayMetrics()
            display.getRealMetrics(metrics)
            val res = "${metrics.widthPixels} × ${metrics.heightPixels}"
            card.keyValue(tr(R.string.diag_resolution), res)
            card.keyValue(tr(R.string.diag_density), "${metrics.densityDpi} dpi")
            plainTextReport.append("  ").append(tr(R.string.diag_resolution)).append(": ").append(res).append("\n")
            plainTextReport.append("  ").append(tr(R.string.diag_density)).append(": ").append(metrics.densityDpi).append(" dpi\n")

            val rr = display.refreshRate
            card.keyValue(tr(R.string.diag_refresh_rate), String.format("%.1f Hz", rr))
            plainTextReport.append("  ").append(tr(R.string.diag_refresh_rate)).append(": ")
                    .append(String.format("%.1f Hz", rr)).append("\n")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val modes = display.supportedModes
                if (modes.size > 1) {
                    card.divider()
                    card.section(tr(R.string.diag_display_modes))
                    card.tags(modes.map {
                        "${it.physicalWidth}×${it.physicalHeight} ${String.format("%.0fHz", it.refreshRate)}"
                    })
                }
            }
        } catch (e: Exception) {
            card.badge(tr(R.string.diag_fetch_failed, e.message ?: ""), DiagnosticTone.Error)
        }

        plainTextReport.append("\n")
        return card
    }

    @SuppressLint("NewApi")
    private fun buildHdrCard(): DiagnosticCard {
        val card = DiagnosticCard("HDR", tr(R.string.diag_hdr_card_title))
        plainTextReport.append("【").append(tr(R.string.diag_hdr_card_title)).append("】\n")

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            card.badge(tr(R.string.diag_requires_android_7), DiagnosticTone.Warning)
            plainTextReport.append("  ").append(tr(R.string.diag_requires_android_7)).append("\n\n")
            return card
        }

        val outputDisplay = TargetDisplayResolver(this).resolve(
            PreferenceConfiguration.isExternalDisplayEnabled(this)
        )
        val prefConfig = PreferenceConfiguration.readPreferences(this, outputDisplay)
        val capInfo = HdrCapabilityHelper.getFullCapabilityInfo(this, outputDisplay)
        val brightness = capInfo.brightness
        val ts = capInfo.typeSupport

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            card.status(tr(R.string.diag_screen_hdr), capInfo.isScreenHdr, "isScreenHdr()")
            card.status(tr(R.string.diag_wide_color_gamut), capInfo.isWideColorGamut)
            plainTextReport.append("  isScreenHdr: ").append(capInfo.isScreenHdr).append("\n")
            plainTextReport.append("  ").append(tr(R.string.diag_wide_color_gamut)).append(": ")
                    .append(capInfo.isWideColorGamut).append("\n")
        }

        card.divider()
        card.section(tr(R.string.diag_hdr_types))

        if (ts.rawTypes.isEmpty()) {
            card.badge(tr(R.string.diag_no_hdr_types), DiagnosticTone.Warning)
            plainTextReport.append("  ❌ ").append(tr(R.string.diag_no_hdr_types)).append("\n")
        } else {
            card.status("Dolby Vision", ts.hasDolbyVision)
            card.status("HDR10 / PQ", ts.hasHdr10)
            card.status("HLG", ts.hasHlg)
            card.status("HDR10+", ts.hasHdr10Plus)

            plainTextReport.append("  DV: ").append(if (ts.hasDolbyVision) "✅" else "❌")
                    .append("  HDR10: ").append(if (ts.hasHdr10) "✅" else "❌")
                    .append("  HLG: ").append(if (ts.hasHlg) "✅" else "❌")
                    .append("  HDR10+: ").append(if (ts.hasHdr10Plus) "✅" else "❌").append("\n")

            card.divider()
            card.section(tr(R.string.diag_stream_compatibility))
            card.compat(
                    tr(R.string.diag_hlg_passthrough),
                    ts.hasHlg,
                    tr(R.string.diag_device_supported),
                    tr(R.string.diag_device_not_declared)
            )
            card.compat(
                    tr(R.string.diag_hdr10_pq_passthrough),
                    ts.hasHdr10,
                    tr(R.string.diag_device_supported),
                    tr(R.string.diag_device_not_declared)
            )
        }

        card.divider()
        card.section(tr(R.string.diag_screen_brightness))

        fun luminance(value: Float): String = if (value.isFinite()) "$value nits" else "—"
        val claimedPeak = brightness.edidPeakNits
        var maxDesc = luminance(claimedPeak ?: brightness.maxLuminance)
        if (claimedPeak != null) maxDesc += " (EDID)"
        card.keyValue(tr(R.string.diag_peak_brightness), maxDesc)
        card.keyValue(tr(R.string.diag_min_brightness), luminance(brightness.minLuminance))
        card.keyValue(tr(R.string.diag_avg_brightness), luminance(brightness.maxAvgLuminance))

        plainTextReport.append("  ").append(tr(R.string.diag_peak_brightness)).append(": ").append(maxDesc).append("\n")
        plainTextReport.append("  ").append(tr(R.string.diag_min_brightness)).append(": ")
                .append(luminance(brightness.minLuminance)).append("\n")
        plainTextReport.append("  ").append(tr(R.string.diag_avg_brightness)).append(": ")
                .append(luminance(brightness.maxAvgLuminance)).append("\n")

        when {
            brightness.report == null && brightness.edidPeakNits != null ->
                card.badge(tr(R.string.diag_edid_brightness_incomplete), DiagnosticTone.Warning)
            brightness.isDefault -> card.badge(tr(R.string.diag_edid_brightness_missing), DiagnosticTone.Warning)
            brightness.maxLuminance >= 1000 -> card.badge(tr(R.string.diag_hdr_panel_high), DiagnosticTone.Success)
            brightness.maxLuminance >= 600 -> card.badge(tr(R.string.diag_hdr_panel_mid), DiagnosticTone.Success)
            brightness.maxLuminance < 400 -> card.badge(tr(R.string.diag_peak_low), DiagnosticTone.Warning)
        }

        val edidPeak = brightness.edidPeakNits
        val bestRatio = brightness.bestHdrSdrRatio
        if (edidPeak != null && bestRatio != null) {
            val impliedSdr = HdrBrightness.impliedSdrWhiteIfPeakUnderreported(edidPeak, bestRatio)
            if (impliedSdr != null) {
                val hint = tr(
                    R.string.diag_edid_ratio_conflict,
                    luminance(edidPeak),
                    String.format(Locale.ROOT, "%.2f", bestRatio),
                    luminance(impliedSdr),
                )
                card.badge(hint, DiagnosticTone.Warning)
                plainTextReport.append("  ").append(hint).append("\n")
            }
        }

        card.divider()
        card.section(tr(R.string.diag_hdr_sdr_ratio))

        if (Build.VERSION.SDK_INT < 34) {
            card.badge(tr(R.string.diag_requires_android_14), DiagnosticTone.Muted)
            plainTextReport.append("  HDR/SDR Ratio: ").append(tr(R.string.diag_requires_android_14)).append("\n")
        } else if (!brightness.isHdrSdrRatioAvailable) {
            card.badge(tr(R.string.diag_ratio_unsupported), DiagnosticTone.Warning)
            plainTextReport.append("  HDR/SDR Ratio: ").append(tr(R.string.diag_ratio_unsupported)).append("\n")
        } else {
            card.keyValue(tr(R.string.diag_current_ratio), String.format("%.2f×", brightness.hdrSdrRatio))
            card.keyValue(
                    tr(R.string.diag_highest_ratio),
                    String.format("%.2f×", brightness.highestHdrSdrRatio) +
                            if (Build.VERSION.SDK_INT >= 36) "" else " (${tr(R.string.diag_approx_current)})"
            )
            plainTextReport.append("  ").append(tr(R.string.diag_current_ratio)).append(": ")
                    .append(String.format("%.2f", brightness.hdrSdrRatio)).append("\n")
            plainTextReport.append("  ").append(tr(R.string.diag_highest_ratio)).append(": ")
                    .append(String.format("%.2f", brightness.highestHdrSdrRatio)).append("\n")

            card.badge(tr(R.string.diag_sdr_nits_limited), DiagnosticTone.Info)
        }

        card.divider()
        card.section(tr(R.string.diag_report_to_host))

        val report = HdrCapabilityHelper.getBrightnessReport(
            outputDisplay,
            prefConfig.hdrPeakBrightnessNits.takeIf { prefConfig.enableHdr && prefConfig.hdrBrightnessOverride },
        )
        if (report == null) {
            val fallback = tr(R.string.diag_hdr_brightness_host_fallback)
            card.badge(fallback, DiagnosticTone.Warning)
            plainTextReport.append("  ").append(fallback).append("\n")
        } else {
            if (report.isEstimatedFromRatio) {
                val estimated = tr(R.string.diag_hdr_brightness_estimated)
                card.badge(estimated, DiagnosticTone.Warning)
                plainTextReport.append("  ").append(estimated).append("\n")
            }
            card.keyValue("minBrightness", luminance(report.minNits))
            card.keyValue("maxBrightness", luminance(report.maxNits))
            card.keyValue("maxAverageBrightness", luminance(report.maxFullFrameNits))
            plainTextReport.append("  ").append(tr(R.string.diag_report_to_host)).append(": min=").append(report.minNits)
                    .append(" max=").append(report.maxNits).append(" avg=").append(report.maxFullFrameNits).append("\n")
        }

        card.divider()
        card.section(tr(R.string.diag_system_brightness))

        val sysBr = HdrCapabilityHelper.getSystemBrightness(this)
        if (sysBr >= 0) {
            val maxSysBr = HdrCapabilityHelper.getSystemBrightnessMaximum()
            card.keyValue(
                    tr(R.string.diag_current_brightness),
                    "$sysBr/$maxSysBr (${String.format("%.0f%%", sysBr / maxSysBr.toFloat() * 100)})"
            )
            plainTextReport.append("  ").append(tr(R.string.diag_system_brightness)).append(": ")
                    .append(sysBr).append("/").append(maxSysBr).append("\n")
        }
        val autoBr = HdrCapabilityHelper.isAutoBrightnessEnabled(this)
        card.keyValue(tr(R.string.diag_auto_brightness), tr(if (autoBr) R.string.diag_enabled else R.string.diag_disabled))
        plainTextReport.append("  ").append(tr(R.string.diag_auto_brightness)).append(": ").append(autoBr).append("\n\n")

        return card
    }

    @SuppressLint("NewApi")
    private fun buildDecoderCards(): List<DiagnosticCard> {
        plainTextReport.append("【").append(tr(R.string.diag_video_decoders)).append("】\n")

        val codecInfos = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
        val hevc = mutableListOf<MediaCodecInfo>()
        val avc = mutableListOf<MediaCodecInfo>()
        val av1 = mutableListOf<MediaCodecInfo>()

        for (info in codecInfos) {
            if (info.isEncoder) continue
            for (type in info.supportedTypes) {
                when {
                    type.equals("video/hevc", ignoreCase = true) -> hevc.add(info)
                    type.equals("video/avc", ignoreCase = true) -> avc.add(info)
                    type.equals("video/av01", ignoreCase = true) -> av1.add(info)
                }
            }
        }

        return listOf(
                buildOneCodecCard("HEVC", "HEVC (H.265)", hevc, "video/hevc"),
                buildOneCodecCard("AVC", "AVC (H.264)", avc, "video/avc"),
                buildOneCodecCard("AV1", "AV1", av1, "video/av01")
        )
    }

    @SuppressLint("NewApi", "InlinedApi")
    private fun buildOneCodecCard(
            icon: String,
            codecName: String,
            decoders: List<MediaCodecInfo>,
            mime: String
    ): DiagnosticCard {
        val card = DiagnosticCard(icon, "$codecName  (${decoders.size})")
        plainTextReport.append("\n  ").append(codecName).append(" (").append(decoders.size).append("):\n")

        if (decoders.isEmpty()) {
            card.badge(tr(R.string.diag_no_decoder), DiagnosticTone.Error)
            plainTextReport.append("    ❌ ").append(tr(R.string.diag_no_decoder)).append("\n")
            return card
        }

        decoders.forEachIndexed { index, info ->
            if (index > 0) card.divider()

            val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isHardwareAccelerated
            } else {
                val n = info.name.lowercase()
                !n.contains("omx.google") && !n.contains("c2.android")
            }

            card.decoderName(info.name, isHw)
            plainTextReport.append("    ").append(info.name)
                    .append(if (isHw) " [${tr(R.string.diag_hardware)}]" else " [${tr(R.string.diag_software)}]").append("\n")

            try {
                val caps = info.getCapabilitiesForType(mime)
                var main10 = false
                var hdr10 = false
                var hdr10p = false
                val tags = mutableListOf<String>()

                for (pl in caps.profileLevels) {
                    val pn = getProfileName(mime, pl.profile)
                    if (pn != null && isInterestingProfile(mime, pl.profile)) {
                        tags += pn
                        plainTextReport.append("      ").append(pn).append("\n")
                    }
                    if (mime == "video/hevc") {
                        if (pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                                pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                                pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus) main10 = true
                        if (pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10) hdr10 = true
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                                pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus) {
                            hdr10p = true
                            hdr10 = true
                        }
                    } else if (mime == "video/av01") {
                        if (pl.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10 ||
                                pl.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10 ||
                                pl.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10Plus) main10 = true
                        if (pl.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10) hdr10 = true
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                                pl.profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10Plus) {
                            hdr10p = true
                            hdr10 = true
                        }
                    }
                }
                if (tags.isNotEmpty()) card.tags(tags)

                if (mime == "video/hevc" || mime == "video/av01") {
                    card.miniStatus(
                            listOf(
                                    MiniStatus("10bit", main10),
                                    MiniStatus("HDR10", hdr10),
                                    MiniStatus("HDR10+", hdr10p),
                                    MiniStatus("HLG", main10)
                            )
                    )
                    plainTextReport.append("      10bit=").append(if (main10) "✅" else "❌")
                            .append(" HDR10=").append(if (hdr10) "✅" else "❌")
                            .append(" HDR10+=").append(if (hdr10p) "✅" else "❌")
                            .append(" HLG=").append(if (main10) "✅" else "❌").append("\n")
                }

                var p010 = false
                for (cf in caps.colorFormats) {
                    if (cf == 54) p010 = true
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    val vc = caps.videoCapabilities
                    if (vc != null) {
                        val mw = vc.supportedWidths.upper
                        val mh = vc.supportedHeights.upper
                        val is4k = try {
                            vc.isSizeSupported(3840, 2160)
                        } catch (_: Exception) {
                            false
                        }

                        val items = mutableListOf(MiniStatus("4K", is4k))
                        if (mime == "video/hevc" || mime == "video/av01") {
                            items += MiniStatus("P010", p010)
                        }
                        card.miniStatus(items, "Max ${mw}×${mh}")

                        plainTextReport.append("      4K=").append(if (is4k) "✅" else "❌")
                                .append(" P010=").append(if (p010) "✅" else "❌")
                                .append(" Max=").append(mw).append("×").append(mh).append("\n")
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        mime == "video/hevc" && isHw && main10) {
                    buildTransferRequestCheck(card, info, mime)
                }
            } catch (e: Exception) {
                card.badge(tr(R.string.diag_capability_query_failed), DiagnosticTone.Error)
                plainTextReport.append("      ").append(tr(R.string.diag_capability_query_failed)).append(": ")
                        .append(e.message).append("\n")
            }
        }

        return card
    }

    @SuppressLint("NewApi")
    private fun buildTransferRequestCheck(card: DiagnosticCard, info: MediaCodecInfo, mime: String) {
        try {
            val codec = android.media.MediaCodec.createByCodecName(info.name)
            try {
                val f1 = MediaFormat.createVideoFormat(mime, 1920, 1080).apply {
                    setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                    setInteger("color-transfer-request", MediaFormat.COLOR_TRANSFER_HLG)
                }
                codec.configure(f1, null, null, 0)
                val hlgOk = codec.inputFormat
                        .getInteger("color-transfer-request", 0) == MediaFormat.COLOR_TRANSFER_HLG
                codec.stop()
                codec.reset()

                val f2 = MediaFormat.createVideoFormat(mime, 1920, 1080).apply {
                    setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_ST2084)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                    setInteger("color-transfer-request", MediaFormat.COLOR_TRANSFER_ST2084)
                }
                codec.configure(f2, null, null, 0)
                val pqOk = codec.inputFormat
                        .getInteger("color-transfer-request", 0) == MediaFormat.COLOR_TRANSFER_ST2084
                codec.stop()

                card.miniStatus(listOf(
                        MiniStatus(tr(R.string.diag_hlg_transfer), hlgOk),
                        MiniStatus(tr(R.string.diag_pq_transfer), pqOk)
                ))
                plainTextReport.append("      ").append(tr(R.string.diag_hlg_transfer)).append("=")
                        .append(if (hlgOk) "✅" else "❌")
                        .append(" ").append(tr(R.string.diag_pq_transfer)).append("=")
                        .append(if (pqOk) "✅" else "❌").append("\n")
            } finally {
                codec.release()
            }
        } catch (_: Exception) {
            card.badge(tr(R.string.diag_transfer_check_failed), DiagnosticTone.Warning)
            plainTextReport.append("      ").append(tr(R.string.diag_transfer_check_failed)).append("\n")
        }
    }

    @SuppressLint("InlinedApi")
    private fun getProfileName(mime: String, profile: Int): String? {
        if (mime == "video/hevc") {
            return when (profile) {
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain -> "Main"
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 -> "Main10"
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMainStill -> "Still"
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 -> "HDR10"
                else -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                            profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus) {
                        "HDR10+"
                    } else {
                        null
                    }
                }
            }
        } else if (mime == "video/avc") {
            return when (profile) {
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline -> "Baseline"
                MediaCodecInfo.CodecProfileLevel.AVCProfileMain -> "Main"
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh -> "High"
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10 -> "High10"
                else -> null
            }
        } else if (mime == "video/av01") {
            return when (profile) {
                MediaCodecInfo.CodecProfileLevel.AV1ProfileMain8 -> "Main8"
                MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10 -> "Main10"
                MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10 -> "HDR10"
                else -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                            profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10Plus) {
                        "HDR10+"
                    } else {
                        null
                    }
                }
            }
        }
        return null
    }

    @SuppressLint("InlinedApi")
    private fun isInterestingProfile(mime: String, profile: Int): Boolean {
        if (mime == "video/hevc") {
            return profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain ||
                    profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                    profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                            profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus)
        } else if (mime == "video/avc") {
            return profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline ||
                    profile == MediaCodecInfo.CodecProfileLevel.AVCProfileMain ||
                    profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh ||
                    profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10
        } else if (mime == "video/av01") {
            return profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain8 ||
                    profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10 ||
                    profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10 ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                            profile == MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10Plus)
        }
        return true
    }

    @Composable
    private fun CapabilityDiagnosticScreen(
            cards: List<DiagnosticCard>,
            @StringRes title: Int,
            @StringRes subtitle: Int,
            controllerScrollSequence: Int,
            controllerScrollDirection: Int,
            onBack: () -> Unit,
            onCopy: () -> Unit
    ) {
        val background = Color(0xFF16162A)
        val panel = Color(0xE6101020)
        val primary = Color(0xFFEEEEEE)
        val secondary = Color(0xAAFFFFFF)
        val accent = appAccentColor()
        val reportFocusRequester = remember { FocusRequester() }
        val backFocusRequester = remember { FocusRequester() }
        val copyFocusRequester = remember { FocusRequester() }
        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val scrollStep = with(LocalDensity.current) { 88.dp.toPx() }
        val configuration = LocalConfiguration.current
        val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val layoutDirection = LocalLayoutDirection.current
        val isRtl = layoutDirection == LayoutDirection.Rtl
        val leftFocusRequester = if (isRtl) copyFocusRequester else backFocusRequester
        val rightFocusRequester = if (isRtl) backFocusRequester else copyFocusRequester
        val safeArea = WindowInsets.systemBars
                .union(WindowInsets.displayCutout)
                .asPaddingValues()
        val safeRight = if (isLandscape) safeArea.calculateRightPadding(layoutDirection) else 0.dp
        val safeBottom = safeArea.calculateBottomPadding()
        fun requestFocus(target: CapabilityDiagnosticFocusTarget) {
            when (target) {
                CapabilityDiagnosticFocusTarget.REPORT -> reportFocusRequester.requestFocus()
                CapabilityDiagnosticFocusTarget.BACK -> backFocusRequester.requestFocus()
                CapabilityDiagnosticFocusTarget.COPY -> copyFocusRequester.requestFocus()
            }
        }
        LaunchedEffect(Unit) { reportFocusRequester.requestFocus() }
        LaunchedEffect(controllerScrollSequence) {
            if (controllerScrollSequence > 0 && controllerScrollDirection != 0) {
                listState.scrollBy(scrollStep * controllerScrollDirection)
            }
        }

        MaterialTheme(
                colorScheme = darkColorScheme(
                        primary = accent,
                        surface = Color(0xFF202033),
                        onSurface = primary,
                        onSurfaceVariant = secondary
                )
        ) {
            Box(
                    modifier = Modifier
                            .fillMaxSize()
                            .background(background)
            ) {
                Column(
                        modifier = Modifier
                                .fillMaxSize()
                                .absolutePadding(right = safeRight, bottom = safeBottom)
                ) {
                    DiagnosticTopBar(
                            title = title,
                            subtitle = subtitle,
                            panel = panel,
                            primary = primary,
                            secondary = secondary,
                            accent = accent,
                            reportFocusRequester = reportFocusRequester,
                            backFocusRequester = backFocusRequester,
                            copyFocusRequester = copyFocusRequester,
                            onFocusTargetRequested = ::requestFocus,
                            onBack = onBack,
                            onCopy = onCopy
                    )

                    Box(
                            modifier = Modifier
                                    .fillMaxSize()
                                    .focusRequester(reportFocusRequester)
                                    .focusProperties {
                                        up = reportFocusRequester
                                        down = reportFocusRequester
                                        left = leftFocusRequester
                                        right = rightFocusRequester
                                    }
                                    .onPreviewKeyEvent { event ->
                                        val nativeEvent = event.nativeKeyEvent
                                        when (nativeEvent.keyCode) {
                                            KeyEvent.KEYCODE_DPAD_UP,
                                            KeyEvent.KEYCODE_PAGE_UP -> {
                                                if (nativeEvent.action == KeyEvent.ACTION_DOWN) {
                                                    scope.launch { listState.scrollBy(-scrollStep) }
                                                }
                                                true
                                            }
                                            KeyEvent.KEYCODE_DPAD_DOWN,
                                            KeyEvent.KEYCODE_PAGE_DOWN -> {
                                                if (nativeEvent.action == KeyEvent.ACTION_DOWN) {
                                                    scope.launch { listState.scrollBy(scrollStep) }
                                                }
                                                true
                                            }
                                            KeyEvent.KEYCODE_DPAD_LEFT -> {
                                                if (nativeEvent.action == KeyEvent.ACTION_DOWN) {
                                                    requestFocus(if (isRtl) CapabilityDiagnosticFocusTarget.COPY else CapabilityDiagnosticFocusTarget.BACK)
                                                }
                                                true
                                            }
                                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                                if (nativeEvent.action == KeyEvent.ACTION_DOWN) {
                                                    requestFocus(if (isRtl) CapabilityDiagnosticFocusTarget.BACK else CapabilityDiagnosticFocusTarget.COPY)
                                                }
                                                true
                                            }
                                            else -> UiDialogKeyHandler.handle(
                                                    action = nativeEvent.action,
                                                    keyCode = nativeEvent.keyCode,
                                                    onDismiss = onBack,
                                                    onConfirm = {}
                                            )
                                        }
                                    }
                                    .focusable()
                                    .testTag(CapabilityDiagnosticTags.REPORT)
                    ) {
                        LazyColumn(
                                state = listState,
                                modifier = Modifier
                                        .fillMaxSize()
                                        .testTag(CapabilityDiagnosticTags.LIST),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                        start = 16.dp,
                                        end = 16.dp,
                                        top = 12.dp,
                                        bottom = 80.dp
                                ),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(cards) { card ->
                                DiagnosticCardView(card)
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun DiagnosticTopBar(
            @StringRes title: Int,
            @StringRes subtitle: Int,
            panel: Color,
            primary: Color,
            secondary: Color,
            accent: Color,
            reportFocusRequester: FocusRequester,
            backFocusRequester: FocusRequester,
            copyFocusRequester: FocusRequester,
            onFocusTargetRequested: (CapabilityDiagnosticFocusTarget) -> Unit,
            onBack: () -> Unit,
            onCopy: () -> Unit
    ) {
        var backFocused by remember { mutableStateOf(false) }
        var copyFocused by remember { mutableStateOf(false) }
        val backShape = CircleShape
        val copyShape = RoundedCornerShape(999.dp)
        val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val leftFocusRequester = if (isRtl) copyFocusRequester else backFocusRequester
        val rightFocusRequester = if (isRtl) backFocusRequester else copyFocusRequester

        Surface(
                color = panel,
                tonalElevation = 0.dp,
                shadowElevation = 6.dp
        ) {
            Row(
                    modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .heightIn(min = 60.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                        onClick = onBack,
                        modifier = Modifier
                                .size(40.dp)
                                .focusRequester(backFocusRequester)
                                .focusProperties {
                                    up = backFocusRequester
                                    down = reportFocusRequester
                                    left = leftFocusRequester
                                    right = rightFocusRequester
                                }
                                .onFocusChanged {
                                    backFocused = it.isFocused
                                }
                                .then(
                                        if (backFocused) Modifier.border(2.dp, accent, backShape)
                                        else Modifier
                                )
                                .onPreviewKeyEvent { event ->
                                    handleCapabilityTopBarKey(
                                            event = event.nativeKeyEvent,
                                            horizontalKeyCode = if (isRtl) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT,
                                            horizontalTarget = CapabilityDiagnosticFocusTarget.COPY,
                                            onFocusTargetRequested = onFocusTargetRequested,
                                            onDismiss = onBack,
                                            onConfirm = onBack
                                    )
                                }
                                .testTag(CapabilityDiagnosticTags.BACK)
                ) {
                    Icon(
                            painter = painterResource(R.drawable.ic_arrow_right),
                            contentDescription = stringResource(R.string.pyrowave_diag_back),
                            tint = primary,
                            modifier = Modifier
                                    .size(20.dp)
                                    .rotate(if (isRtl) 0f else 180f)
                    )
                }

                Column(
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                            text = stringResource(title),
                            color = primary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                    )
                    Text(
                            text = stringResource(subtitle),
                            color = secondary,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 1.dp)
                    )
                }

                TextButton(
                        onClick = onCopy,
                        colors = ButtonDefaults.textButtonColors(
                                containerColor = accent.copy(alpha = 0.18f),
                                contentColor = primary
                        ),
                        shape = copyShape,
                        modifier = Modifier
                                .focusRequester(copyFocusRequester)
                                .focusProperties {
                                    up = copyFocusRequester
                                    down = reportFocusRequester
                                    left = leftFocusRequester
                                    right = rightFocusRequester
                                }
                                .onFocusChanged {
                                    copyFocused = it.isFocused
                                }
                                .then(
                                        if (copyFocused) Modifier.border(2.dp, accent, copyShape)
                                        else Modifier
                                )
                                .onPreviewKeyEvent { event ->
                                    handleCapabilityTopBarKey(
                                            event = event.nativeKeyEvent,
                                            horizontalKeyCode = if (isRtl) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT,
                                            horizontalTarget = CapabilityDiagnosticFocusTarget.BACK,
                                            onFocusTargetRequested = onFocusTargetRequested,
                                            onDismiss = onBack,
                                            onConfirm = onCopy
                                    )
                                }
                                .testTag(CapabilityDiagnosticTags.COPY)
                ) {
                    Text(
                            text = stringResource(R.string.pyrowave_diag_copy),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    @Composable
    private fun DiagnosticCardView(card: DiagnosticCard) {
        Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF242436)),
                shape = AppShapes.medium,
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(bottom = 4.dp)
                ) {
                    Text(
                            text = card.icon,
                            color = appAccentColor(),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                    .clip(AppShapes.small)
                                    .background(appAccentColor().copy(alpha = 0.18f))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                            text = card.title,
                            color = Color(0xFFEEEEEE),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                    )
                }

                card.rows.forEach { row ->
                    DiagnosticRowView(row)
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun DiagnosticRowView(row: DiagnosticRow) {
        when (row) {
            is DiagnosticRow.KeyValue -> {
                Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                ) {
                    Text(
                            text = row.key,
                            color = Color(0xAAFFFFFF),
                            fontSize = 13.sp,
                            modifier = Modifier.width(110.dp)
                    )
                    Text(
                            text = row.value,
                            color = Color(0xFFEEEEEE),
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                    )
                }
            }

            is DiagnosticRow.Badge -> {
                Text(
                        text = row.message,
                        color = row.tone.foreground,
                        fontSize = 12.sp,
                        modifier = Modifier
                                .fillMaxWidth()
                                .clip(AppShapes.small)
                                .background(row.tone.background)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }

            DiagnosticRow.Divider -> {
                Box(
                        modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(Color(0x1AFFFFFF))
                )
            }

            is DiagnosticRow.Section -> {
                Text(
                        text = row.title,
                        color = appAccentColor(),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 2.dp)
                )
            }

            is DiagnosticRow.Status -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(row.ok)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                            text = if (row.note != null) "${row.label}  ${row.note}" else row.label,
                            color = if (row.ok) Color(0xFFEEEEEE) else Color(0xAAFFFFFF),
                            fontSize = 13.sp
                    )
                }
            }

            is DiagnosticRow.Compat -> {
                Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                ) {
                    Text(
                            text = row.feature,
                            color = Color(0xAAFFFFFF),
                            fontSize = 12.sp,
                            modifier = Modifier.width(100.dp)
                    )
                    Text(
                            text = if (row.ok) "✓ ${row.okMessage}" else "⚠ ${row.failMessage}",
                            color = if (row.ok) DiagnosticTone.Success.foreground else DiagnosticTone.Warning.foreground,
                            fontSize = 12.sp
                    )
                }
            }

            is DiagnosticRow.Tags -> {
                FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    row.tags.forEach { tag ->
                        Text(
                                text = tag,
                                color = Color(0xAAFFFFFF),
                                fontSize = 10.sp,
                                modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(Color(0x14FFFFFF))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            is DiagnosticRow.DecoderName -> {
                Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                            text = row.name,
                            color = Color(0xFFEEEEEE),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                    )
                    Text(
                            text = stringResource(if (row.hardware) R.string.diag_hardware else R.string.diag_software),
                            color = if (row.hardware) DiagnosticTone.Success.foreground else Color(0xAAFFFFFF),
                            fontSize = 11.sp,
                            modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color(0x14FFFFFF))
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }

            is DiagnosticRow.MiniStatusList -> {
                Row(
                        modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    row.items.forEach { item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(item.ok, small = true)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                    text = item.label,
                                    color = if (item.ok) Color(0xFFEEEEEE) else Color(0x66FFFFFF),
                                    fontSize = 11.sp
                            )
                        }
                    }
                    row.trailingText?.let {
                        Text(text = it, color = Color(0x66FFFFFF), fontSize = 10.sp)
                    }
                }
            }
        }
    }

    @Composable
    private fun StatusDot(ok: Boolean, small: Boolean = false) {
        Box(
                modifier = Modifier
                        .size(if (small) 7.dp else 9.dp)
                        .clip(CircleShape)
                        .background(if (ok) DiagnosticTone.Success.foreground else Color(0x44FFFFFF))
        )
    }

    private data class DiagnosticCard(
            val icon: String,
            val title: String,
            val rows: MutableList<DiagnosticRow> = mutableListOf()
    ) {
        fun keyValue(key: String, value: String) {
            rows += DiagnosticRow.KeyValue(key, value)
        }

        fun badge(message: String, tone: DiagnosticTone) {
            rows += DiagnosticRow.Badge(message, tone)
        }

        fun divider() {
            rows += DiagnosticRow.Divider
        }

        fun section(title: String) {
            rows += DiagnosticRow.Section(title)
        }

        fun status(label: String, ok: Boolean, note: String? = null) {
            rows += DiagnosticRow.Status(label, ok, note)
        }

        fun compat(feature: String, ok: Boolean, okMessage: String, failMessage: String) {
            rows += DiagnosticRow.Compat(feature, ok, okMessage, failMessage)
        }

        fun tags(tags: List<String>) {
            rows += DiagnosticRow.Tags(tags)
        }

        fun decoderName(name: String, hardware: Boolean) {
            rows += DiagnosticRow.DecoderName(name, hardware)
        }

        fun miniStatus(items: List<MiniStatus>, trailingText: String? = null) {
            rows += DiagnosticRow.MiniStatusList(items, trailingText)
        }
    }

    private sealed class DiagnosticRow {
        data class KeyValue(val key: String, val value: String) : DiagnosticRow()
        data class Badge(val message: String, val tone: DiagnosticTone) : DiagnosticRow()
        data object Divider : DiagnosticRow()
        data class Section(val title: String) : DiagnosticRow()
        data class Status(val label: String, val ok: Boolean, val note: String? = null) : DiagnosticRow()
        data class Compat(
                val feature: String,
                val ok: Boolean,
                val okMessage: String,
                val failMessage: String
        ) : DiagnosticRow()
        data class Tags(val tags: List<String>) : DiagnosticRow()
        data class DecoderName(val name: String, val hardware: Boolean) : DiagnosticRow()
        data class MiniStatusList(val items: List<MiniStatus>, val trailingText: String? = null) : DiagnosticRow()
    }

    private data class MiniStatus(val label: String, val ok: Boolean)

    private enum class DiagnosticTone(
            val foreground: Color,
            val background: Color
    ) {
        Success(Color(0xFF4CAF50), Color(0x1A4CAF50)),
        Warning(Color(0xFFFF9800), Color(0x1AFF9800)),
        Error(Color(0xFFE53935), Color(0x1AE53935)),
        Info(Color(0xFF42A5F5), Color(0x1A42A5F5)),
        Muted(Color(0x66FFFFFF), Color(0x10FFFFFF))
    }
}

internal object CapabilityDiagnosticTags {
    const val REPORT = "capability_diagnostic_report"
    const val LIST = "capability_diagnostic_list"
    const val BACK = "capability_diagnostic_back"
    const val COPY = "capability_diagnostic_copy"
}

internal enum class CapabilityDiagnosticFocusTarget {
    REPORT,
    BACK,
    COPY
}

private fun handleCapabilityTopBarKey(
    event: KeyEvent,
    horizontalKeyCode: Int,
    horizontalTarget: CapabilityDiagnosticFocusTarget,
    onFocusTargetRequested: (CapabilityDiagnosticFocusTarget) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
): Boolean = when (event.keyCode) {
    horizontalKeyCode -> {
        if (event.action == KeyEvent.ACTION_DOWN) {
            onFocusTargetRequested(horizontalTarget)
        }
        true
    }
    KeyEvent.KEYCODE_DPAD_DOWN -> {
        if (event.action == KeyEvent.ACTION_DOWN) {
            onFocusTargetRequested(CapabilityDiagnosticFocusTarget.REPORT)
        }
        true
    }
    else -> UiDialogKeyHandler.handle(
        action = event.action,
        keyCode = event.keyCode,
        onDismiss = onDismiss,
        onConfirm = onConfirm
    )
}
