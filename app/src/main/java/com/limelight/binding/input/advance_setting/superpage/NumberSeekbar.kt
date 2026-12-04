package com.limelight.binding.input.advance_setting.superpage

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.text.InputType
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

import com.limelight.Game
import com.limelight.R
import com.limelight.utils.AppDialogStyler

class NumberSeekbar : LinearLayout {

    // Progress callbacks and value expose logical values; the child SeekBar is zero-based.
    interface OnNumberSeekbarChangeListener {
        fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean)
        fun onStartTrackingTouch(seekBar: SeekBar)
        fun onStopTrackingTouch(seekBar: SeekBar)
    }

    private lateinit var numberSeekbarTitle: TextView
    private lateinit var numberSeekbarMinus: android.view.View
    private lateinit var numberSeekbarNumber: TextView
    private lateinit var numberSeekbarAdd: android.view.View
    private lateinit var numberSeekbarSeekbar: SeekBar
    private lateinit var numberSeekbarRangeEnds: android.view.View
    private lateinit var numberSeekbarRangeMin: TextView
    private lateinit var numberSeekbarRangeMax: TextView
    private var minimumValue = 0
    private var onNumberSeekbarChangeListener: OnNumberSeekbarChangeListener? = null

    constructor(context: Context) : super(context) {
        init(context, null)
    }

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs) {
        init(context, attrs)
    }

    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(context, attrs, defStyleAttr) {
        init(context, attrs)
    }

    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int, defStyleRes: Int) : super(context, attrs, defStyleAttr, defStyleRes) {
        init(context, attrs)
    }

    private fun init(context: Context, attrs: AttributeSet?) {
        LayoutInflater.from(context).inflate(R.layout.number_seekbar, this, true)

        numberSeekbarTitle = findViewById(R.id.number_seekbar_title)
        numberSeekbarMinus = findViewById(R.id.number_seekbar_minus)
        numberSeekbarNumber = findViewById(R.id.number_seekbar_number)
        numberSeekbarAdd = findViewById(R.id.number_seekbar_add)
        numberSeekbarSeekbar = findViewById(R.id.number_seekbar_seekbar)
        numberSeekbarRangeEnds = findViewById(R.id.number_seekbar_range_ends)
        numberSeekbarRangeMin = findViewById(R.id.number_seekbar_range_min)
        numberSeekbarRangeMax = findViewById(R.id.number_seekbar_range_max)
        updateDisplayedValue()

        if (attrs != null) {
            val a = context.theme.obtainStyledAttributes(attrs, R.styleable.NumberSeekbar, 0, 0)
            try {
                val maxValue = a.getInt(R.styleable.NumberSeekbar_max, 100)
                val minValue = a.getInt(R.styleable.NumberSeekbar_min, 0)
                val progressValue = a.getInt(R.styleable.NumberSeekbar_progress, 0)
                minimumValue = minValue.coerceIn(0, maxValue.coerceAtLeast(0))
                numberSeekbarSeekbar.max = maxValue.coerceAtLeast(0) - minimumValue
                updateRangeEndLabels()
                setValueWithNoCallBack(progressValue)

                val title = a.getString(R.styleable.NumberSeekbar_text)
                numberSeekbarTitle.text = title
                updateDisplayedValue()
            } finally {
                a.recycle()
            }
        }

        numberSeekbarSeekbar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                val logicalValue = minimumValue + progress
                updateDisplayedValue()
                onNumberSeekbarChangeListener?.onProgressChanged(seekBar, logicalValue, fromUser)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                onNumberSeekbarChangeListener?.onStartTrackingTouch(seekBar)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                onNumberSeekbarChangeListener?.onStopTrackingTouch(seekBar)
            }
        })

        // Keyboard edits share the touch and +/- controls' save lifecycle.
        var changingWithKeys = false
        fun finishKeyChange() {
            if (changingWithKeys) {
                changingWithKeys = false
                onNumberSeekbarChangeListener?.onStopTrackingTouch(numberSeekbarSeekbar)
            }
        }
        numberSeekbarSeekbar.setOnKeyListener { _, code, event ->
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (event.action == KeyEvent.ACTION_DOWN && numberSeekbarSeekbar.isEnabled && !changingWithKeys) {
                    changingWithKeys = true
                    onNumberSeekbarChangeListener?.onStartTrackingTouch(numberSeekbarSeekbar)
                } else if (event.action == KeyEvent.ACTION_UP) {
                    finishKeyChange()
                }
            }
            false // Keep native stepping, bounds and key-repeat handling.
        }
        numberSeekbarSeekbar.setOnFocusChangeListener { _, focused -> if (!focused) finishKeyChange() }

        numberSeekbarMinus.setOnClickListener { changeBy(-1) }
        numberSeekbarAdd.setOnClickListener { changeBy(1) }
        numberSeekbarNumber.isFocusable = true
        numberSeekbarNumber.setOnClickListener { showValueInput() }
    }

    private fun changeBy(delta: Int) {
        changeTo((value.toLong() + delta).coerceIn(
            minimumValue.toLong(), (minimumValue + numberSeekbarSeekbar.max).toLong()).toInt())
    }

    private fun changeTo(logicalValue: Int) {
        if (!numberSeekbarSeekbar.isEnabled || logicalValue == value) return
        onNumberSeekbarChangeListener?.onStartTrackingTouch(numberSeekbarSeekbar)
        numberSeekbarSeekbar.progress = logicalValue - minimumValue
        onNumberSeekbarChangeListener?.onStopTrackingTouch(numberSeekbarSeekbar)
    }

    private fun updateDisplayedValue() {
        numberSeekbarNumber.text = value.toString()
        numberSeekbarNumber.contentDescription = "${numberSeekbarTitle.text}: $value"
    }

    private fun showValueInput() {
        if (!numberSeekbarSeekbar.isEnabled) return
        var owner = context
        while (owner is ContextWrapper && owner !is Activity) owner = owner.baseContext
        if (owner !is Activity || owner.isFinishing || owner.isDestroyed) return

        val boundListener = onNumberSeekbarChangeListener
        val builder = AlertDialog.Builder(owner, R.style.AppDialogStyle)
        val input = EditText(builder.context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine(true)
            setText(value.toString())
            selectAll()
            AppDialogStyler.styleTextInput(this)
        }
        fun rangeText() = "$minimumValue – ${minimumValue + numberSeekbarSeekbar.max}"
        val inset = (24 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(builder.context).apply {
            orientation = VERTICAL
            setPadding(inset, 0, inset, 0)
            addView(input, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val dialog = builder.setTitle(numberSeekbarTitle.text)
            .setMessage(rangeText())
            .setView(content)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.setOnShowListener {
            AppDialogStyler.apply(dialog, owner)
            input.requestFocus()
            val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            confirm.setOnClickListener {
                // The inspector may be rebound while this dialog is open.
                if (!isAttachedToWindow || !isShown || !numberSeekbarSeekbar.isEnabled ||
                    onNumberSeekbarChangeListener !== boundListener) {
                    dialog.dismiss()
                    return@setOnClickListener
                }
                val requested = input.text.toString().trim().toIntOrNull()
                if (requested == null || requested !in minimumValue..(minimumValue + numberSeekbarSeekbar.max)) {
                    input.error = rangeText()
                    return@setOnClickListener
                }
                changeTo(requested)
                dialog.dismiss()
            }
            input.setOnEditorActionListener { _, action, _ ->
                action == EditorInfo.IME_ACTION_DONE && confirm.performClick()
            }
        }
        if (owner is Game) owner.showCrownInputDialog(dialog) else dialog.show()
    }

    val value: Int
        get() = minimumValue + numberSeekbarSeekbar.progress

    fun setValueWithNoCallBack(value: Int) {
        val temp = onNumberSeekbarChangeListener
        onNumberSeekbarChangeListener = null
        numberSeekbarSeekbar.progress = (value - minimumValue).coerceIn(0, numberSeekbarSeekbar.max)
        updateDisplayedValue()
        onNumberSeekbarChangeListener = temp
    }

    fun setTitle(title: String) {
        numberSeekbarTitle.text = title
        updateDisplayedValue()
    }

    fun setControlsEnabled(enabled: Boolean) {
        listOf(numberSeekbarSeekbar, numberSeekbarMinus, numberSeekbarAdd, numberSeekbarNumber).forEach {
            it.isEnabled = enabled
            it.isFocusable = enabled
        }
        alpha = if (enabled) 1f else 0.5f
    }

    /**
     * Inspector rows use the design's value pill + track treatment. The +/-
     * affordances remain available on the full configuration pages, but take
     * too much horizontal space when two sliders share a row.
     */
    fun setCompactMode(compact: Boolean) {
        val visibility = if (compact) GONE else VISIBLE
        numberSeekbarMinus.visibility = visibility
        numberSeekbarAdd.visibility = visibility
        // Full sliders carry the design's min/max endpoint row; the compact
        // two-column inspector grid is too short for it.
        numberSeekbarRangeEnds.visibility = if (compact) GONE else VISIBLE
        if (compact) {
            val params = numberSeekbarNumber.layoutParams
            params.width = (44 * resources.displayMetrics.density).toInt()
            params.height = (24 * resources.displayMetrics.density).toInt()
            numberSeekbarNumber.layoutParams = params
            numberSeekbarNumber.setPadding(0, 0, 0, 0)
        }
    }

    fun setProgressMax(max: Int) {
        updateRange(minimumValue, max.coerceAtLeast(minimumValue))
    }

    fun setProgressMin(min: Int) {
        updateRange(min.coerceIn(0, minimumValue + numberSeekbarSeekbar.max),
            minimumValue + numberSeekbarSeekbar.max)
    }

    /** Use the same offset on every API level; native min was only added in API 26. */
    private fun updateRange(min: Int, max: Int) {
        if (min == minimumValue && max == minimumValue + numberSeekbarSeekbar.max) return
        val previousValue = value
        val listener = onNumberSeekbarChangeListener
        onNumberSeekbarChangeListener = null
        minimumValue = min
        numberSeekbarSeekbar.max = max - min
        updateRangeEndLabels()
        setValueWithNoCallBack(previousValue)
        onNumberSeekbarChangeListener = listener
        if (value != previousValue) listener?.onProgressChanged(numberSeekbarSeekbar, value, false)
    }

    /** Design L2: the full slider shows its range; compact inspector rows omit it. */
    private fun updateRangeEndLabels() {
        if (!::numberSeekbarRangeMin.isInitialized) return
        numberSeekbarRangeMin.text = minimumValue.toString()
        numberSeekbarRangeMax.text = (minimumValue + numberSeekbarSeekbar.max).toString()
    }

    fun setOnNumberSeekbarChangeListener(listener: OnNumberSeekbarChangeListener?) {
        this.onNumberSeekbarChangeListener = listener
    }
}
