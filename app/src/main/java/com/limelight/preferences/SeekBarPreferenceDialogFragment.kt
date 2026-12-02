package com.limelight.preferences

import android.annotation.SuppressLint
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceDialogFragmentCompat
import androidx.preference.PreferenceManager
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged

import com.limelight.R
import com.limelight.binding.input.isZeroControllerDeadzone
import com.limelight.gamemenu.BitrateCardController
import com.limelight.utils.AppDialogStyler
import com.limelight.utils.AppSwitchStyle
import com.limelight.utils.AppSwitchView
import kotlin.math.roundToInt
import kotlin.math.abs
import java.util.Locale
import com.limelight.utils.UiHelper

class SeekBarPreferenceDialogFragment : PreferenceDialogFragmentCompat() {

    private var seekBar: SeekBar? = null
    private lateinit var valueText: TextView
    private var numberInput: EditText? = null
    private var meteredSeekBar: SeekBar? = null
    private var meteredNumberInput: EditText? = null
    private var syncingNumber = false
    private var enteredValue: Int? = null
    private var meteredEnteredValue: Int? = null
    private var dualBitrateEnabled = false
    private var dualBitrateSwitch: AppSwitchView? = null
    private var normalBitrateLabel: TextView? = null
    private var meteredBitrateGroup: View? = null
    private var useRecommendedBitrate = false

    private data class BitrateControl(
        val seekBar: SeekBar,
        val valueText: TextView,
        val numberInput: EditText,
        var syncingNumber: Boolean = false
    )

    private val pref: SeekBarPreference
        get() = preference as SeekBarPreference

    private val isBitratePreference: Boolean
        get() = pref.key == PreferenceConfiguration.BITRATE_PREF_STRING

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.AppDialogStyle)
    }

    override fun onPrepareDialogBuilder(builder: AlertDialog.Builder) {
        super.onPrepareDialogBuilder(builder)
        if (pref.isLogarithmic) {
            builder.setNeutralButton(R.string.title_restore_recommended_bitrate, null)
        }
        if (isBitratePreference) {
            builder.setCustomTitle(bindDualBitrateTitle())
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setBackgroundDrawableResource(R.drawable.app_dialog_bg_cute)
        tintDialogButtons()
        val alert = dialog as? AlertDialog ?: return
        if (pref.isLogarithmic) {
            alert.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val recommended = PreferenceConfiguration.getDefaultBitrate(requireContext())
                syncingNumber = true
                seekBar?.progress = pref.logToLinear(recommended)
                syncingNumber = false
                updateValueText(recommended)
                numberInput?.error = null
                useRecommendedBitrate = true
            }
        }
        numberInput?.let { input ->
            alert.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = readNumber()
                if (value == null) {
                    input.error = getString(R.string.numeric_parameter_range,
                        pref.formatDisplayValue(pref.minValue), pref.formatDisplayValue(pref.maxValue),
                        pref.suffix.orEmpty())
                    input.requestFocus()
                } else if (isBitratePreference && dualBitrateEnabled && readMeteredNumber() == null) {
                    meteredNumberInput?.error = getString(R.string.numeric_parameter_range,
                        pref.formatDisplayValue(pref.minValue), pref.formatDisplayValue(pref.maxValue),
                        pref.suffix.orEmpty())
                    meteredNumberInput?.requestFocus()
                } else {
                    enteredValue = value
                    if (isBitratePreference && dualBitrateEnabled) {
                        meteredEnteredValue = readMeteredNumber()
                    }
                    onClick(alert, AlertDialog.BUTTON_POSITIVE)
                    dismiss()
                }
            }
        }
    }

    @SuppressLint("UseCompatLoadingForDrawables")
    override fun onBindDialogView(layout: View) {
        super.onBindDialogView(layout)

        val pref = pref
        // 确保从持久化存储加载最新值
        pref.refreshCurrentValue()
        if (pref.isLogarithmic) {
            useRecommendedBitrate = PreferenceManager.getDefaultSharedPreferences(requireContext())
                .getBoolean(PreferenceConfiguration.AUTO_ADJUST_BITRATE_PREF_STRING, true)
        }

        if (isBitratePreference) {
            bindDualBitrateView(layout)
            return
        }

        // Message text
        val messageView = layout.findViewById<TextView>(R.id.pref_seekbar_message)
        if (pref.dialogMessageText != null) {
            messageView.text = pref.dialogMessageText
            if (pref.isLogarithmic) {
                messageView.append("\n" + getString(R.string.summary_recommended_bitrate,
                    pref.formatDisplayValue(PreferenceConfiguration.getDefaultBitrate(requireContext()))))
            }
            messageView.visibility = View.VISIBLE
        }

        // Value display
        valueText = layout.findViewById(R.id.pref_seekbar_value)
        val numeric = pref.isLogarithmic || pref.key == "seekbar_fec_percentage"
        numberInput = layout.findViewById<EditText>(R.id.pref_seekbar_input).takeIf { numeric }
        if (numeric) {
            valueText.visibility = View.GONE
            numberInput?.apply {
                visibility = View.VISIBLE
                contentDescription = pref.title
                inputType = InputType.TYPE_CLASS_NUMBER or
                    (if (pref.divisor == 1) 0 else InputType.TYPE_NUMBER_FLAG_DECIMAL)
            }
            layout.findViewById<TextView>(R.id.pref_seekbar_unit).apply {
                visibility = View.VISIBLE
                text = pref.suffix
            }
        }

        // +/- buttons (logarithmic mode only)
        val btnMinus = layout.findViewById<ImageView>(R.id.pref_seekbar_btn_minus)
        val btnPlus = layout.findViewById<ImageView>(R.id.pref_seekbar_btn_plus)
        if (numeric) {
            btnMinus.setImageResource(R.drawable.ic_pref_minus)
            btnPlus.setImageResource(R.drawable.ic_pref_plus)
            btnMinus.visibility = View.VISIBLE
            btnPlus.visibility = View.VISIBLE
            setupLongPressView(btnMinus, -1)
            setupLongPressView(btnPlus, 1)
        }

        // SeekBar
        // 当最小值为负数（如 -20dB）时使用偏移映射：progress 范围 0..(max-min)，
        // 显示值 = min + progress，保证 0 值位于滑块正中且负值可调。
        val usesOffsetRange = !pref.isLogarithmic && pref.minValue < 0
        seekBar = layout.findViewById(R.id.pref_seekbar)
        seekBar!!.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) useRecommendedBitrate = false
                if (pref.isLogarithmic) {
                    if (!syncingNumber) updateValueText(pref.linearToLog(value))
                    return
                }
                // 将 progress 换算为显示值
                val displayValue = if (usesOffsetRange) value + pref.minValue else value

                if (displayValue < pref.minValue) {
                    seekBar.progress = if (usesOffsetRange) 0 else pref.minValue
                    return
                }
                if (displayValue > pref.maxValue) {
                    seekBar.progress = if (usesOffsetRange) pref.maxValue - pref.minValue else pref.maxValue
                    return
                }

                if (!pref.isLogarithmic) {
                    val roundedValue = maxOf(pref.minValue, (displayValue.toFloat() / pref.stepSize).roundToInt() * pref.stepSize)
                    val snappedProgress = if (usesOffsetRange) roundedValue - pref.minValue else roundedValue
                    if (snappedProgress != value) {
                        seekBar.progress = snappedProgress
                        return
                    }
                }

                if (!syncingNumber) {
                    updateValueText(if (pref.isLogarithmic) pref.linearToLog(displayValue) else displayValue)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })

        // Tick marks
        if (pref.showTickMarks && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val tickDrawable: Drawable? = requireContext().getDrawable(R.drawable.pref_seekbar_tick)
            seekBar!!.tickMark = tickDrawable
        }

        // Range labels
        val minLabel = layout.findViewById<TextView>(R.id.pref_seekbar_min_label)
        val maxLabel = layout.findViewById<TextView>(R.id.pref_seekbar_max_label)
        minLabel.text = pref.formatDisplayValue(pref.minValue)
        maxLabel.text = pref.formatDisplayValue(pref.maxValue)

        // Initialize seekbar
        // 负值域时 seekbar 最大进度为 (max-min)，进度 = 当前值 - min
        seekBar!!.max = when {
            pref.isLogarithmic -> BitrateCardController.bitrateToProgress(pref.maxValue, pref.maxValue)
            usesOffsetRange -> pref.maxValue - pref.minValue
            else -> pref.maxValue
        }
        if (pref.keyStepSize != 0) {
            seekBar!!.keyProgressIncrement = pref.keyStepSize
        }
        seekBar!!.progress = if (pref.isLogarithmic && pref.currentValue > 0) {
            pref.logToLinear(pref.currentValue)
        } else if (usesOffsetRange) {
            (pref.currentValue - pref.minValue).coerceIn(0, pref.maxValue - pref.minValue)
        } else {
            pref.currentValue
        }

        seekBar!!.post { seekBar!!.requestFocus() }
        updateValueText(pref.currentValue)
        numberInput?.doAfterTextChanged {
            if (!syncingNumber) {
                useRecommendedBitrate = false
                readNumber()?.let { value ->
                    syncingNumber = true
                    seekBar?.progress = if (pref.isLogarithmic) pref.logToLinear(value) else value
                    syncingNumber = false
                }
            }
        }
    }

    private fun bindDualBitrateView(layout: View) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val messageView = layout.findViewById<TextView>(R.id.pref_seekbar_message)
        if (pref.dialogMessageText != null) {
            messageView.text = pref.dialogMessageText
            messageView.append("\n" + getString(
                R.string.summary_recommended_bitrate,
                pref.formatDisplayValue(PreferenceConfiguration.getDefaultBitrate(requireContext()))
            ))
            messageView.visibility = View.VISIBLE
        }

        enteredValue = null
        meteredEnteredValue = null

        // The custom title is bound before the dialog body. Re-read the persisted switch here
        // so a restored/opened dialog can never keep the closed-state body controls.
        dualBitrateEnabled = prefs.getBoolean(
            PreferenceConfiguration.ENABLE_METERED_BITRATE_PREF_STRING,
            false
        )

        normalBitrateLabel = layout.findViewById(R.id.pref_seekbar_normal_label)
        meteredBitrateGroup = layout.findViewById(R.id.pref_seekbar_metered_group)
        updateDualBitrateVisibility(dualBitrateEnabled)
        dualBitrateSwitch?.isChecked = dualBitrateEnabled

        valueText = layout.findViewById(R.id.pref_seekbar_value)
        numberInput = layout.findViewById(R.id.pref_seekbar_input)
        val primaryControl = configureBitrateControl(
            layout = layout,
            seekBarId = R.id.pref_seekbar,
            valueTextId = R.id.pref_seekbar_value,
            numberInputId = R.id.pref_seekbar_input,
            unitId = R.id.pref_seekbar_unit,
            minusId = R.id.pref_seekbar_btn_minus,
            plusId = R.id.pref_seekbar_btn_plus,
            minLabelId = R.id.pref_seekbar_min_label,
            maxLabelId = R.id.pref_seekbar_max_label,
            initialValue = pref.currentValue,
            contentDescription = pref.title.toString(),
            onUserChanged = { useRecommendedBitrate = false }
        )
        seekBar = primaryControl.seekBar
        valueText = primaryControl.valueText
        numberInput = primaryControl.numberInput

        val initialMeteredBitrate = prefs.getInt(
            PreferenceConfiguration.METERED_BITRATE_PREF_STRING,
            PreferenceConfiguration.getDefaultMeteredBitrate(pref.currentValue)
        ).coerceIn(pref.minValue, pref.maxValue)
        val meteredControl = configureBitrateControl(
            layout = layout,
            seekBarId = R.id.pref_seekbar_metered,
            valueTextId = R.id.pref_seekbar_metered_value,
            numberInputId = R.id.pref_seekbar_metered_input,
            unitId = R.id.pref_seekbar_metered_unit,
            minusId = R.id.pref_seekbar_metered_btn_minus,
            plusId = R.id.pref_seekbar_metered_btn_plus,
            minLabelId = R.id.pref_seekbar_metered_min_label,
            maxLabelId = R.id.pref_seekbar_metered_max_label,
            initialValue = initialMeteredBitrate,
            contentDescription = getString(R.string.title_metered_bitrate),
            onUserChanged = {}
        )
        meteredSeekBar = meteredControl.seekBar
        meteredNumberInput = meteredControl.numberInput

        // Keep the primary slider as the initial controller focus. The switch only changes the
        // active profile selection and does not become a destructive default action.
        seekBar?.post { seekBar?.requestFocus() }
    }

    private fun bindDualBitrateTitle(): View {
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        dualBitrateEnabled = prefs.getBoolean(
            PreferenceConfiguration.ENABLE_METERED_BITRATE_PREF_STRING,
            false
        )

        val title = layoutInflater.inflate(R.layout.pref_seekbar_title, null, false)
        title.findViewById<TextView>(R.id.pref_seekbar_title).text = pref.title
        val switch = title.findViewById<AppSwitchView>(R.id.pref_seekbar_dual_bitrate_switch)
        dualBitrateSwitch = switch
        AppSwitchStyle.apply(switch)
        switch.isClickable = false
        switch.isFocusable = false
        switch.isChecked = dualBitrateEnabled
        switch.setOnCheckedChangeListener { _, enabled ->
            dualBitrateEnabled = enabled
            updateDualBitrateVisibility(enabled)
        }
        switch.setOnKeyListener { _, keyCode, event ->
            if (keyCode != KeyEvent.KEYCODE_BUTTON_A) return@setOnKeyListener false
            when (event.action) {
                KeyEvent.ACTION_DOWN -> true
                KeyEvent.ACTION_UP -> {
                    switch.performClick()
                    true
                }
                else -> false
            }
        }
        val titleGroup = title.findViewById<View>(R.id.pref_seekbar_dual_bitrate_title_group)
        titleGroup.isClickable = true
        titleGroup.isFocusable = true
        titleGroup.setOnClickListener { switch.toggle() }
        titleGroup.setOnKeyListener { _, keyCode, event ->
            if (keyCode != KeyEvent.KEYCODE_BUTTON_A) return@setOnKeyListener false
            when (event.action) {
                KeyEvent.ACTION_DOWN -> true
                KeyEvent.ACTION_UP -> {
                    titleGroup.performClick()
                    true
                }
                else -> false
            }
        }
        return title
    }

    private fun updateDualBitrateVisibility(enabled: Boolean) {
        normalBitrateLabel?.visibility = if (enabled) View.VISIBLE else View.GONE
        meteredBitrateGroup?.visibility = if (enabled) View.VISIBLE else View.GONE
    }

    @SuppressLint("UseCompatLoadingForDrawables")
    private fun configureBitrateControl(
        layout: View,
        seekBarId: Int,
        valueTextId: Int,
        numberInputId: Int,
        unitId: Int,
        minusId: Int,
        plusId: Int,
        minLabelId: Int,
        maxLabelId: Int,
        initialValue: Int,
        contentDescription: String,
        onUserChanged: () -> Unit
    ): BitrateControl {
        val control = BitrateControl(
            seekBar = layout.findViewById(seekBarId),
            valueText = layout.findViewById(valueTextId),
            numberInput = layout.findViewById(numberInputId)
        )
        control.valueText.visibility = View.GONE
        control.numberInput.apply {
            visibility = View.VISIBLE
            this.contentDescription = contentDescription
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        layout.findViewById<TextView>(unitId).apply {
            visibility = View.VISIBLE
            text = pref.suffix
        }

        val minus = layout.findViewById<ImageView>(minusId)
        val plus = layout.findViewById<ImageView>(plusId)
        minus.setImageResource(R.drawable.ic_pref_minus)
        plus.setImageResource(R.drawable.ic_pref_plus)
        minus.visibility = View.VISIBLE
        plus.visibility = View.VISIBLE
        setupLongPressBitrateView(minus, control, -1, onUserChanged)
        setupLongPressBitrateView(plus, control, 1, onUserChanged)

        control.seekBar.max = BitrateCardController.bitrateToProgress(pref.maxValue, pref.maxValue)
        if (pref.keyStepSize != 0) control.seekBar.keyProgressIncrement = pref.keyStepSize
        control.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) onUserChanged()
                if (!syncingNumber && !control.syncingNumber) {
                    updateBitrateValueText(control, pref.linearToLog(value))
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })
        if (pref.showTickMarks && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val tickDrawable: Drawable? = requireContext().getDrawable(R.drawable.pref_seekbar_tick)
            control.seekBar.tickMark = tickDrawable
        }
        layout.findViewById<TextView>(minLabelId).text = pref.formatDisplayValue(pref.minValue)
        layout.findViewById<TextView>(maxLabelId).text = pref.formatDisplayValue(pref.maxValue)
        control.seekBar.progress = pref.logToLinear(initialValue.coerceIn(pref.minValue, pref.maxValue))
        updateBitrateValueText(control, initialValue)
        control.numberInput.doAfterTextChanged {
            if (!syncingNumber && !control.syncingNumber) {
                onUserChanged()
                readBitrateNumber(control.numberInput)?.let { value ->
                    control.syncingNumber = true
                    control.seekBar.progress = pref.logToLinear(value)
                    control.syncingNumber = false
                }
            }
        }
        return control
    }

    private fun updateBitrateValueText(control: BitrateControl, displayValue: Int) {
        var text = pref.formatDisplayValue(displayValue)
        val suffix = pref.suffix
        if (suffix != null) {
            text += if (suffix.length > 1) " $suffix" else suffix
        }
        control.valueText.text = text
        control.syncingNumber = true
        val raw = if (pref.divisor == 1) displayValue.toString()
                  else String.format(Locale.ROOT, "%.3f", displayValue / pref.divisor.toDouble())
                      .trimEnd('0').trimEnd('.')
        control.numberInput.setText(raw)
        control.syncingNumber = false
    }

    private fun updateValueText(displayValue: Int) {
        val pref = pref
        var text = pref.formatDisplayValue(displayValue)
        if (pref.suffix != null) {
            text += if (pref.suffix.length > 1) " ${pref.suffix}" else pref.suffix
        }
        valueText.text = text
        numberInput?.let { input ->
            syncingNumber = true
            val raw = if (pref.divisor == 1) displayValue.toString()
                      else String.format(Locale.ROOT, "%.3f", displayValue / pref.divisor.toDouble())
                          .trimEnd('0').trimEnd('.')
            input.setText(raw)
            syncingNumber = false
        }
    }

    private fun readNumber(): Int? {
        return readBitrateNumber(numberInput)
    }

    private fun readMeteredNumber(): Int? {
        return readBitrateNumber(meteredNumberInput)
    }

    private fun readBitrateNumber(input: EditText?): Int? {
        val raw = input?.text?.toString()?.trim()?.replace(',', '.')?.toDoubleOrNull() ?: return null
        val scaled = raw * pref.divisor
        if (!scaled.isFinite() || scaled < pref.minValue || scaled > pref.maxValue) return null
        val value = scaled.roundToInt()
        return value.takeIf { abs(scaled - value) < 0.001 }
    }

    private fun adjustValue(direction: Int) {
        val seekBar = seekBar ?: return
        val pref = pref
        useRecommendedBitrate = false

        val currentProgress = seekBar.progress
        val newProgress: Int

        if (pref.isLogarithmic) {
            newProgress = (currentProgress + direction).coerceIn(0, seekBar.max)
        } else {
            newProgress = maxOf(pref.minValue, minOf(pref.maxValue, currentProgress + direction * pref.stepSize))
        }

        seekBar.progress = newProgress
    }

    private fun adjustBitrateValue(control: BitrateControl, direction: Int) {
        val newProgress = (control.seekBar.progress + direction).coerceIn(0, control.seekBar.max)
        control.seekBar.progress = newProgress
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupLongPressView(view: View, direction: Int) {
        val handler = Handler(Looper.getMainLooper())
        val isLongPressing = booleanArrayOf(false)

        val repeatRunnable = object : Runnable {
            override fun run() {
                if (isLongPressing[0]) {
                    adjustValue(direction)
                    handler.postDelayed(this, LONG_PRESS_INTERVAL.toLong())
                }
            }
        }

        view.setOnClickListener {
            if (!isLongPressing[0]) {
                adjustValue(direction)
            }
        }

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    isLongPressing[0] = false
                    handler.postDelayed({
                        isLongPressing[0] = true
                        adjustValue(direction)
                        handler.postDelayed(repeatRunnable, LONG_PRESS_INTERVAL.toLong())
                    }, LONG_PRESS_DELAY.toLong())
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacksAndMessages(null)
                    isLongPressing[0] = false
                }
            }
            false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupLongPressBitrateView(
        view: View,
        control: BitrateControl,
        direction: Int,
        onUserChanged: () -> Unit
    ) {
        val handler = Handler(Looper.getMainLooper())
        val isLongPressing = booleanArrayOf(false)

        val repeatRunnable = object : Runnable {
            override fun run() {
                if (isLongPressing[0]) {
                    adjustBitrateValue(control, direction)
                    handler.postDelayed(this, LONG_PRESS_INTERVAL.toLong())
                }
            }
        }

        view.setOnClickListener {
            if (!isLongPressing[0]) {
                onUserChanged()
                adjustBitrateValue(control, direction)
            }
        }

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    isLongPressing[0] = false
                    handler.postDelayed({
                        isLongPressing[0] = true
                        onUserChanged()
                        adjustBitrateValue(control, direction)
                        handler.postDelayed(repeatRunnable, LONG_PRESS_INTERVAL.toLong())
                    }, LONG_PRESS_DELAY.toLong())
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacksAndMessages(null)
                    isLongPressing[0] = false
                }
            }
            false
        }
    }

    private fun tintDialogButtons() {
        val alert = dialog as? AlertDialog ?: return
        AppDialogStyler.tintTitle(alert, requireContext())
        AppDialogStyler.installDismissKeys(alert)
        val accentColor = UiHelper.accentColor(requireContext())
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)
            .forEach { buttonId ->
                alert.getButton(buttonId)?.setTextColor(accentColor)
            }
    }

    override fun onDialogClosed(positiveResult: Boolean) {
        if (positiveResult && seekBar != null) {
            val pref = pref
            if (isBitratePreference) {
                persistBitrateValues(pref)
                return
            }
            val valueToSave = when {
                enteredValue != null -> enteredValue!!
                pref.isLogarithmic -> pref.linearToLog(seekBar!!.progress)
                !pref.isLogarithmic && pref.minValue < 0 -> seekBar!!.progress + pref.minValue
                else -> seekBar!!.progress
            }
            if (persistValue(pref, valueToSave) &&
                isZeroControllerDeadzone(pref.key, valueToSave)
            ) {
                Toast.makeText(
                    requireContext(),
                    R.string.toast_zero_deadzone_warning,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun persistBitrateValues(pref: SeekBarPreference) {
        val normalValue = enteredValue ?: pref.linearToLog(seekBar!!.progress)
        val storedPreferences = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val meteredValue = if (dualBitrateEnabled) {
            meteredEnteredValue
                ?: readMeteredNumber()
                ?: meteredSeekBar?.let { pref.linearToLog(it.progress) }
                ?: return
        } else {
            storedPreferences.getInt(
                PreferenceConfiguration.METERED_BITRATE_PREF_STRING,
                PreferenceConfiguration.getDefaultMeteredBitrate(normalValue),
            )
        }
        if (!pref.callChangeListener(normalValue)) return

        pref.setProgress(normalValue)
        storedPreferences.edit {
            putBoolean(PreferenceConfiguration.ENABLE_METERED_BITRATE_PREF_STRING, dualBitrateEnabled)
            putInt(PreferenceConfiguration.METERED_BITRATE_PREF_STRING, meteredValue)
            putBoolean(PreferenceConfiguration.AUTO_ADJUST_BITRATE_PREF_STRING, useRecommendedBitrate)
        }
    }

    private fun persistValue(pref: SeekBarPreference, value: Int): Boolean {
        if (!pref.callChangeListener(value)) return false
        if (pref.isLogarithmic) {
            PreferenceManager.getDefaultSharedPreferences(requireContext()).edit {
                putBoolean(PreferenceConfiguration.AUTO_ADJUST_BITRATE_PREF_STRING, useRecommendedBitrate)
            }
        }
        pref.setProgress(value)
        return true
    }

    companion object {
        private const val LONG_PRESS_DELAY = 400
        private const val LONG_PRESS_INTERVAL = 80

        fun newInstance(key: String): SeekBarPreferenceDialogFragment {
            return SeekBarPreferenceDialogFragment().apply {
                arguments = Bundle(1).apply {
                    putString(ARG_KEY, key)
                }
            }
        }
    }
}
