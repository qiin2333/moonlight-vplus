package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.limelight.R
import com.limelight.binding.input.advance_setting.element.CrownBindingActions.Error
import com.limelight.binding.input.advance_setting.element.CrownBindingActions.Step
import com.limelight.binding.input.advance_setting.element.CrownMacroEditorModel.InsertMode
import kotlin.math.roundToInt

/**
 * §11 A macro page: an editable step timeline paired with the original keycap
 * panel. Tapping a key inserts a complete click by default; press-only and
 * release-only modes are available for chords. The page owns its Bind button
 * and only emits fully valid legacy CMAC tags.
 */
internal class CrownMacroEditor(
    private val context: Context,
    initialTag: String?,
    private val landscape: Boolean,
    private val onSave: (tag: String, label: String) -> Unit
) {
    private val density = context.resources.displayMetrics.density
    private var steps: List<Step>
    private var parseError: Error?
    private var playbackMode = PlaybackMode.ONCE
    private var rejection: Error? = null
    private var mode = InsertMode.CLICK
    private val keyLabels = LinkedHashMap<String, String>()
    private val modeButtons = LinkedHashMap<InsertMode, TextView>()

    private lateinit var statusText: TextView
    private lateinit var validationText: TextView
    private lateinit var holdInfoText: TextView
    private lateinit var modeButton: TextView
    private lateinit var clearButton: TextView
    private lateinit var saveButton: TextView
    private lateinit var waitInput: EditText
    private lateinit var timelineContainer: LinearLayout
    private lateinit var timelineScroll: ScrollView

    val view: View

    init {
        val draft = CrownMacroEditorModel.draftFromTag(initialTag)
        steps = draft.steps
        parseError = draft.parseError
        playbackMode = when {
            draft.hold -> PlaybackMode.HOLD
            draft.repeat -> PlaybackMode.LOOP
            else -> PlaybackMode.ONCE
        }
        view = buildView()
        updateModeButtons()
        updateModeButton()
        renderTimeline()
    }

    private fun buildView(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val summary = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.crown_text_primary))
            includeFontPadding = false
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        summary.addView(
            statusText,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        modeButton = textButton(
            R.string.crown_picker_macro_mode_once,
            R.drawable.crown_picker_segment_bg,
            R.color.crown_text_secondary
        ) {
            cyclePlaybackMode()
        }
        summary.addView(
            modeButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)).apply {
                marginEnd = dp(6)
            }
        )
        clearButton = textButton(
            R.string.crown_binding_clear,
            R.drawable.crown_picker_ghost_button_bg,
            R.color.crown_text_primary
        ) { clearSteps() }
        summary.addView(
            clearButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)).apply {
                marginEnd = dp(6)
            }
        )
        saveButton = textButton(
            R.string.crown_picker_bind,
            R.drawable.crown_picker_primary_button_bg,
            R.color.crown_on_accent
        ) { saveMacro() }.apply {
            contentDescription = context.getString(R.string.crown_picker_macro_bind_desc)
        }
        summary.addView(
            saveButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30))
        )
        root.addView(
            summary,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        validationText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(color(R.color.crown_text_secondary))
            includeFontPadding = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        root.addView(
            validationText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        holdInfoText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(color(R.color.ui_shell_accent))
            includeFontPadding = false
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, 0)
            visibility = View.GONE
        }
        root.addView(
            holdInfoText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        if (!landscape) {
            val helper = TextView(context).apply {
                text = context.getString(R.string.crown_picker_macro_helper)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setTextColor(color(R.color.crown_text_secondary))
                includeFontPadding = false
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(1), 0, dp(3))
            }
            root.addView(
                helper,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        } else {
            validationText.contentDescription = context.getString(R.string.crown_picker_macro_helper)
        }

        root.addView(
            buildBody(),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        return root
    }

    private fun buildBody(): View {
        val body = LinearLayout(context).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        val timelineColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        timelineColumn.addView(
            buildToolbar(),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(5) }
        )
        timelineContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        timelineScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                timelineContainer,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        timelineColumn.addView(
            timelineScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        if (landscape) {
            body.addView(
                timelineColumn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = dp(6)
                }
            )
            body.addView(
                View(context).apply { setBackgroundColor(color(R.color.crown_section_border)) },
                LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT)
            )
            body.addView(
                buildKeyColumn(),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginStart = dp(6)
                }
            )
        } else {
            body.addView(
                timelineColumn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            )
            body.addView(
                buildKeyColumn(),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(196)).apply {
                    topMargin = dp(6)
                }
            )
        }
        return body
    }

    private fun buildKeyColumn(): View {
        val panel = CrownMacroEditorKeycapPanel(
            context = context,
            onKeySelected = ::insertKey,
            includeMouseWheel = true
        )
        keyLabels.putAll(panel.keyLabels)
        panel.view.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        column.addView(
            panel.view,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        return column
    }

    private fun buildToolbar(): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val modes = listOf(
            InsertMode.CLICK to R.string.crown_picker_macro_click,
            InsertMode.PRESS to R.string.crown_picker_macro_press,
            InsertMode.RELEASE to R.string.crown_picker_macro_release
        )
        modes.forEachIndexed { index, (insertMode, titleRes) ->
            val button = TextView(context).apply {
                text = context.getString(titleRes)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTypeface(typeface, Typeface.BOLD)
                setBackgroundResource(R.drawable.crown_picker_segment_bg)
                minimumHeight = dp(32)
                setPadding(dp(2), 0, dp(2), 0)
                isSingleLine = true
                isClickable = true
                isFocusable = true
                setOnClickListener { setMode(insertMode) }
            }
            modeButtons[insertMode] = button
            row.addView(
                button,
                LinearLayout.LayoutParams(0, dp(32), 1f).apply {
                    if (index < modes.lastIndex) marginEnd = dp(4)
                }
            )
        }
        waitInput = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            isSingleLine = true
            hint = context.getString(R.string.crown_binding_wait_ms)
            contentDescription = context.getString(R.string.crown_picker_macro_wait_edit)
            setTextColor(color(R.color.crown_text_primary))
            setHintTextColor(color(R.color.crown_text_secondary))
            setBackgroundResource(R.drawable.crown_config_input_bg)
            setText("100")
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(5), 0, dp(5), 0)
            gravity = Gravity.CENTER
        }
        row.addView(
            waitInput,
            LinearLayout.LayoutParams(dp(62), dp(32)).apply { marginStart = dp(4) }
        )
        val addWait = textButton(
            R.string.crown_binding_add,
            R.drawable.crown_picker_ghost_button_bg,
            R.color.crown_text_primary
        ) { addWaitFromInput() }.apply {
            contentDescription = context.getString(R.string.crown_picker_macro_add_wait)
            minimumHeight = dp(32)
            setPadding(dp(8), 0, dp(8), 0)
        }
        row.addView(
            addWait,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply {
                marginStart = dp(4)
            }
        )
        return row
    }

    private fun textButton(
        textRes: Int,
        backgroundRes: Int,
        textColorRes: Int,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = context.getString(textRes)
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(color(textColorRes))
        setBackgroundResource(backgroundRes)
        minimumWidth = 0
        minimumHeight = dp(30)
        setPadding(dp(10), 0, dp(10), 0)
        isSingleLine = true
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun updateModeButtons() {
        for ((insertMode, button) in modeButtons) {
            val active = insertMode == mode
            button.isSelected = active
            button.setTextColor(color(if (active) R.color.ui_shell_accent else R.color.crown_text_secondary))
        }
    }

    private fun setMode(newMode: InsertMode) {
        if (mode == newMode) return
        mode = newMode
        rejection = null
        updateModeButtons()
        refreshStatus()
    }

    private fun insertKey(tag: String, label: String) {
        keyLabels[tag] = label
        val error = CrownMacroEditorModel.insertionError(steps, tag, mode)
        if (error != null) {
            rejection = error
            refreshStatus()
            return
        }
        val next = CrownMacroEditorModel.insertInput(steps, tag, mode) ?: return
        steps = next
        parseError = null
        rejection = null
        renderTimeline()
        scrollTimelineToEnd()
    }

    private fun addWaitFromInput() {
        val waitMs = waitInput.text?.toString()?.trim()?.toIntOrNull() ?: 0
        val error = CrownMacroEditorModel.waitInsertionError(steps, waitMs)
        if (error != null) {
            rejection = error
            refreshStatus()
            return
        }
        val next = CrownMacroEditorModel.insertWait(steps, waitMs) ?: return
        steps = next
        parseError = null
        rejection = null
        renderTimeline()
        scrollTimelineToEnd()
    }

    private fun moveStep(index: Int, delta: Int) {
        val moved = CrownMacroEditorModel.moveStep(steps, index, delta) ?: return
        steps = moved
        parseError = null
        rejection = null
        renderTimeline()
    }

    private fun deleteStep(index: Int) {
        steps = CrownMacroEditorModel.deleteStep(steps, index)
        parseError = null
        rejection = null
        renderTimeline()
    }

    private fun clearSteps() {
        steps = emptyList()
        parseError = null
        rejection = null
        renderTimeline()
    }

    private fun updateModeButton() {
        modeButton.setText(
            when (playbackMode) {
                PlaybackMode.ONCE -> R.string.crown_picker_macro_mode_once
                PlaybackMode.LOOP -> R.string.crown_picker_macro_mode_loop
                PlaybackMode.HOLD -> R.string.crown_hold_macro_mode
            }
        )
        val active = playbackMode != PlaybackMode.ONCE
        modeButton.isSelected = active
        modeButton.setTextColor(
            color(if (active) R.color.ui_shell_accent else R.color.crown_text_secondary)
        )
    }

    private fun cyclePlaybackMode() {
        playbackMode = when (playbackMode) {
            PlaybackMode.ONCE -> PlaybackMode.LOOP
            PlaybackMode.LOOP -> PlaybackMode.HOLD
            PlaybackMode.HOLD -> PlaybackMode.ONCE
        }
        rejection = null
        updateModeButton()
        refreshStatus()
    }

    private fun updateHoldInfo() {
        val hold = playbackMode == PlaybackMode.HOLD
        holdInfoText.visibility = if (hold) View.VISIBLE else View.GONE
        if (!hold) return
        val held = CrownMacroEditorModel.heldTags(steps)
        val heldLabels = if (held.isEmpty()) {
            context.getString(R.string.crown_hold_macro_none_held)
        } else {
            held.joinToString(" + ") { tag -> resolveKeyLabel(tag) }
        }
        holdInfoText.text = context.getString(R.string.crown_hold_macro_summary, heldLabels)
    }

    private fun saveMacro() {
        val validation = actualValidation()
        if (!validation.isValid) return
        val tag = CrownMacroEditorModel.encodeIfValid(
            steps,
            repeat = playbackMode == PlaybackMode.LOOP,
            hold = playbackMode == PlaybackMode.HOLD
        ) ?: return
        val label = context.getString(R.string.crown_binding_macro_label, steps.size)
        onSave(tag, label)
    }

    private fun actualValidation(): CrownBindingActions.Validation =
        parseError?.let { CrownBindingActions.Validation(it) }
            ?: CrownBindingActions.validateMacro(steps, hold = playbackMode == PlaybackMode.HOLD)

    private fun renderTimeline() {
        timelineContainer.removeAllViews()
        if (steps.isEmpty() && parseError == null) {
            timelineContainer.addView(
                TextView(context).apply {
                    text = context.getString(R.string.crown_picker_macro_empty_timeline)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                    setTextColor(color(R.color.crown_text_secondary))
                    includeFontPadding = false
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        steps.forEachIndexed { index, step ->
            timelineContainer.addView(
                buildStepRow(index, step),
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(3) }
            )
        }
        refreshStatus()
    }

    private fun buildStepRow(index: Int, step: Step): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(30)
            setBackgroundResource(R.drawable.crown_picker_v4_step_row_bg)
            setPadding(dp(5), dp(2), dp(3), dp(2))
        }
        val number = TextView(context).apply {
            text = context.getString(R.string.crown_picker_macro_step_index, index + 1)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextColor(color(R.color.crown_text_secondary))
            includeFontPadding = false
            isSingleLine = true
        }
        row.addView(
            number,
            LinearLayout.LayoutParams(dp(20), ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        when (step) {
            is Step.Wait -> {
                val waitLabel = TextView(context).apply {
                    text = context.getString(R.string.crown_binding_wait)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(color(R.color.crown_text_primary))
                    includeFontPadding = false
                    isSingleLine = true
                }
                row.addView(
                    waitLabel,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
                val edit = EditText(context).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    isSingleLine = true
                    setTextColor(color(R.color.crown_text_primary))
                    setHintTextColor(color(R.color.crown_text_secondary))
                    setBackgroundResource(R.drawable.crown_config_input_bg)
                    setText(step.waitMs.toString())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setPadding(dp(4), 0, dp(4), 0)
                    gravity = Gravity.CENTER
                    contentDescription = context.getString(R.string.crown_picker_macro_wait_edit)
                }
                edit.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                        val waitMs = s?.toString()?.toIntOrNull() ?: 0
                        steps = CrownMacroEditorModel.updateWait(steps, index, waitMs)
                        parseError = null
                        rejection = null
                        refreshStatus()
                    }
                    override fun afterTextChanged(s: Editable?) = Unit
                })
                row.addView(
                    edit,
                    LinearLayout.LayoutParams(dp(50), dp(26)).apply {
                        marginStart = dp(4)
                        marginEnd = dp(2)
                    }
                )
                val unit = TextView(context).apply {
                    text = "ms"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                    setTextColor(color(R.color.crown_text_secondary))
                    includeFontPadding = false
                    isSingleLine = true
                }
                row.addView(
                    unit,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
                row.addView(
                    View(context),
                    LinearLayout.LayoutParams(0, 1, 1f)
                )
            }
            is Step.Input -> {
                val keyLabel = resolveKeyLabel(step.tag)
                val action = context.getString(
                    if (step.down) R.string.crown_picker_macro_press
                    else R.string.crown_picker_macro_release
                )
                val description = TextView(context).apply {
                    text = "$keyLabel  $action"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(
                        color(
                            if (step.down) R.color.crown_text_primary
                            else R.color.crown_text_secondary
                        )
                    )
                    includeFontPadding = false
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    contentDescription = "$keyLabel $action"
                }
                row.addView(
                    description,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
            }
        }
        row.addView(
            iconButton("↑", R.string.crown_binding_move_up, index > 0) {
                moveStep(index, -1)
            },
            LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(2) }
        )
        row.addView(
            iconButton("↓", R.string.crown_binding_move_down, index < steps.lastIndex) {
                moveStep(index, 1)
            },
            LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(2) }
        )
        row.addView(
            iconButton("×", R.string.crown_binding_delete, true) {
                deleteStep(index)
            },
            LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(2) }
        )
        return row
    }

    private fun iconButton(
        symbol: String,
        descriptionRes: Int,
        enabled: Boolean,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = symbol
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(
            color(if (enabled) R.color.crown_text_primary else R.color.crown_text_secondary)
        )
        setBackgroundResource(R.drawable.crown_picker_v4_icon_button_bg)
        minimumWidth = 0
        minimumHeight = 0
        includeFontPadding = false
        isSingleLine = true
        contentDescription = context.getString(descriptionRes)
        isEnabled = enabled
        isClickable = true
        isFocusable = true
        alpha = if (enabled) 1f else 0.35f
        setOnClickListener { onClick() }
    }

    private fun resolveKeyLabel(tag: String): String =
        keyLabels[tag]
            ?: CrownUnifiedActionPickerData.findByTag(tag)?.let { item ->
                item.labelRes?.let { context.getString(it) } ?: item.fallbackLabel
            }
            ?: tag

    private fun refreshStatus() {
        updateHoldInfo()
        val total = CrownMacroEditorModel.totalMs(steps)
        statusText.text = context.getString(R.string.crown_binding_total, steps.size, total)
        val validation = actualValidation()
        val valid = validation.isValid
        saveButton.isEnabled = valid
        saveButton.alpha = if (valid) 1f else 0.45f
        val clearEnabled = steps.isNotEmpty() || parseError != null
        clearButton.isEnabled = clearEnabled
        clearButton.alpha = if (clearEnabled) 1f else 0.45f

        val displayError = rejection ?: validation.error
        if (displayError == null) {
            validationText.text = context.getString(R.string.crown_binding_valid)
            validationText.setTextColor(color(R.color.ui_shell_accent))
        } else {
            val message = errorMessage(displayError)
            validationText.text = if (rejection == null && validation.stepIndex != null) {
                context.getString(R.string.crown_binding_step_error, validation.stepIndex + 1, message)
            } else {
                message
            }
            validationText.setTextColor(color(R.color.crown_text_danger))
        }
    }

    private fun errorMessage(error: Error): String {
        val resId = when (error) {
            Error.INVALID_JSON -> R.string.crown_binding_invalid_json
            Error.EMPTY -> R.string.crown_binding_empty_macro
            Error.TOO_MANY_STEPS -> R.string.crown_binding_too_many
            Error.INVALID_INPUT -> R.string.crown_binding_invalid_input
            Error.INVALID_WAIT -> R.string.crown_binding_invalid_wait
            Error.TOO_LONG -> R.string.crown_binding_too_long
            Error.DUPLICATE_PRESS -> R.string.crown_binding_duplicate_press
            Error.RELEASE_WITHOUT_PRESS -> R.string.crown_binding_unmatched_release
            Error.UNRELEASED_INPUT -> R.string.crown_binding_unreleased
            Error.NO_INPUT -> R.string.crown_binding_no_input
            Error.NOTHING_HELD -> R.string.crown_hold_macro_nothing_held
        }
        return context.getString(resId)
    }

    private fun scrollTimelineToEnd() {
        timelineScroll.post { timelineScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun color(resId: Int): Int = ContextCompat.getColor(context, resId)

    private enum class PlaybackMode { ONCE, LOOP, HOLD }
}
