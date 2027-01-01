package com.limelight.binding.input.advance_setting.element

import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputFilter
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.limelight.R
import kotlin.math.roundToInt

/**
 * Shared dark "actions & layers" visual kit: high-contrast rounded controls on a
 * fixed dark surface so the panel does not depend on the activity day/night theme.
 */
internal data class CrownContextPanelPalette(
    val panelBg: Int,
    val cardBg: Int,
    val cardBgAlt: Int,
    val cardPressed: Int,
    val border: Int,
    val borderStrong: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val textMuted: Int,
    val danger: Int,
    val dangerSoft: Int,
    val onAccent: Int,
    val layerNamePressed: Int,
    val dangerPressed: Int
)

/**
 * Dialog that lets the panel append a dismiss observer without overwriting the
 * listener already installed by the dialog builder.
 */
internal class CrownContextDialog(context: Context) : Dialog(context) {
    private val dismissListeners = ArrayList<DialogInterface.OnDismissListener>()
    private val dispatcher = DialogInterface.OnDismissListener { dialog ->
        for (listener in dismissListeners.toList()) listener.onDismiss(dialog)
    }

    override fun setOnDismissListener(listener: DialogInterface.OnDismissListener?) {
        dismissListeners.clear()
        if (listener != null) dismissListeners.add(listener)
        super.setOnDismissListener(if (dismissListeners.isEmpty()) null else dispatcher)
    }

    fun addOnDismissListener(listener: DialogInterface.OnDismissListener) {
        dismissListeners.add(listener)
        super.setOnDismissListener(dispatcher)
    }
}

/**
 * Shared dark "actions & layers" visual kit: high-contrast rounded controls on a
 * fixed dark surface so the panel does not depend on the activity day/night theme.
 */
internal object CrownContextPanelUi {
    enum class ButtonStyle { NORMAL, OUTLINE, ACCENT, DANGER }

    fun palette(context: Context): CrownContextPanelPalette = CrownContextPanelPalette(
        panelBg = ContextCompat.getColor(context, R.color.crown_context_panel_bg),
        cardBg = ContextCompat.getColor(context, R.color.crown_context_card_bg),
        cardBgAlt = ContextCompat.getColor(context, R.color.crown_context_card_bg_alt),
        cardPressed = ContextCompat.getColor(context, R.color.crown_context_card_pressed),
        border = ContextCompat.getColor(context, R.color.crown_context_border),
        borderStrong = ContextCompat.getColor(context, R.color.crown_context_border_strong),
        textPrimary = ContextCompat.getColor(context, R.color.crown_context_text_primary),
        textSecondary = ContextCompat.getColor(context, R.color.crown_context_text_secondary),
        textMuted = ContextCompat.getColor(context, R.color.crown_context_text_muted),
        danger = ContextCompat.getColor(context, R.color.crown_context_danger),
        dangerSoft = ContextCompat.getColor(context, R.color.crown_context_danger_soft),
        onAccent = ContextCompat.getColor(context, R.color.crown_context_on_accent),
        layerNamePressed = ContextCompat.getColor(context, R.color.crown_context_layer_name_pressed),
        dangerPressed = ContextCompat.getColor(context, R.color.crown_context_danger_pressed)
    )

    fun accent(context: Context): Int = ContextCompat.getColor(context, R.color.ui_shell_accent)

    fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    fun accentSoft(context: Context): Int = withAlpha(accent(context), 0x38)

    fun accentBorder(context: Context): Int = withAlpha(accent(context), 0xCC)

    fun lighten(color: Int, amount: Int): Int = Color.rgb(
        (Color.red(color) + amount).coerceAtMost(255),
        (Color.green(color) + amount).coerceAtMost(255),
        (Color.blue(color) + amount).coerceAtMost(255)
    )

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()

    fun dpF(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    fun rounded(
        context: Context,
        fill: Int,
        stroke: Int? = null,
        radiusDp: Int = 12,
        strokeDp: Int = 1
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(context, radiusDp.toFloat())
            setColor(fill)
            if (stroke != null) setStroke(dp(context, strokeDp).coerceAtLeast(1), stroke)
        }
    }

    fun stateful(
        context: Context,
        normalFill: Int,
        pressedFill: Int,
        stroke: Int?,
        radiusDp: Int = 12,
        focusStroke: Int? = null
    ): StateListDrawable {
        val drawable = StateListDrawable()
        drawable.addState(
            intArrayOf(android.R.attr.state_pressed),
            rounded(context, pressedFill, focusStroke ?: stroke, radiusDp, 1)
        )
        drawable.addState(
            intArrayOf(android.R.attr.state_focused),
            rounded(context, pressedFill, focusStroke ?: accent(context), radiusDp, 2)
        )
        drawable.addState(intArrayOf(), rounded(context, normalFill, stroke, radiusDp, 1))
        return drawable
    }

    fun selectedBackground(context: Context): StateListDrawable = stateful(
        context,
        accentSoft(context),
        withAlpha(accent(context), 0x60),
        accentBorder(context),
        12,
        accent(context)
    )

    fun normalBackground(context: Context): StateListDrawable {
        val palette = palette(context)
        return stateful(
            context,
            palette.cardBg,
            palette.cardBgAlt,
            palette.border,
            12,
            accent(context)
        )
    }

    fun text(
        context: Context,
        value: String,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false
    ): TextView {
        return TextView(context).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(color)
            if (bold) setTypeface(Typeface.DEFAULT_BOLD)
            includeFontPadding = false
        }
    }

    fun button(
        context: Context,
        label: String,
        style: ButtonStyle = ButtonStyle.NORMAL,
        description: String? = null,
        heightDp: Int = 40,
        textSizeSp: Float = 12f,
        horizontalPaddingDp: Int = 6
    ): TextView {
        val palette = palette(context)
        val accentColor = accent(context)
        val fill: Int
        val pressed: Int
        val stroke: Int?
        val textColor: Int
        val focusStroke: Int?
        when (style) {
            ButtonStyle.NORMAL -> {
                fill = palette.cardBgAlt
                pressed = palette.cardPressed
                stroke = palette.border
                textColor = palette.textPrimary
                focusStroke = null
            }
            ButtonStyle.OUTLINE -> {
                fill = accentSoft(context)
                pressed = withAlpha(accentColor, 0x58)
                stroke = accentBorder(context)
                textColor = palette.textPrimary
                focusStroke = accentColor
            }
            ButtonStyle.ACCENT -> {
                fill = accentColor
                pressed = lighten(accentColor, 34)
                stroke = null
                textColor = palette.onAccent
                focusStroke = palette.textPrimary
            }
            ButtonStyle.DANGER -> {
                fill = palette.dangerSoft
                pressed = palette.dangerPressed
                stroke = withAlpha(palette.danger, 0x80)
                textColor = palette.danger
                focusStroke = palette.danger
            }
        }
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(textColor)
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            background = stateful(context, fill, pressed, stroke, 11, focusStroke)
            setPadding(dp(context, horizontalPaddingDp), 0, dp(context, horizontalPaddingDp), 0)
            minimumHeight = dp(context, heightDp)
            isClickable = true
            isFocusable = true
            if (description != null) contentDescription = description
        }
    }

    fun createDialog(context: Context): Dialog {
        return CrownContextDialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
    }

    fun positionPopup(dialog: Dialog, context: Context, maxWidthDp: Int = 360) {
        val metrics = context.resources.displayMetrics
        val width = minOf(
            dp(context, maxWidthDp),
            (metrics.widthPixels - dp(context, 32)).coerceAtLeast(dp(context, 200))
        )
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setGravity(Gravity.CENTER)
        dialog.window?.setDimAmount(0.45f)
    }

    fun showMessageDialog(
        context: Context,
        title: String,
        message: String,
        buttonLabel: String = context.getString(R.string.crown_ctx_dialog_got_it),
        onClosed: (() -> Unit)? = null
    ): Dialog {
        val palette = palette(context)
        val dialog = createDialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
            background = rounded(context, palette.panelBg, palette.borderStrong, 16)
        }
        root.addView(text(context, title, 15f, palette.textPrimary, true))
        root.addView(
            text(context, message, 12.5f, palette.textSecondary).apply {
                setLineSpacing(0f, 1.15f)
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 8) }
        )
        val ok = button(context, buttonLabel, ButtonStyle.ACCENT, buttonLabel, 40, 12f)
        ok.setOnClickListener { dialog.dismiss() }
        root.addView(
            ok,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 14) }
        )
        dialog.setContentView(root)
        dialog.setOnDismissListener { onClosed?.invoke() }
        dialog.show()
        positionPopup(dialog, context)
        return dialog
    }

    fun showConfirmDialog(
        context: Context,
        title: String,
        message: String,
        confirmLabel: String,
        danger: Boolean = true,
        onConfirm: () -> Unit
    ): Dialog {
        val palette = palette(context)
        val dialog = createDialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
            background = rounded(context, palette.panelBg, palette.borderStrong, 16)
        }
        root.addView(text(context, title, 15f, palette.textPrimary, true))
        root.addView(
            text(context, message, 12.5f, palette.textSecondary).apply {
                setLineSpacing(0f, 1.15f)
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 8) }
        )
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cancelLabel = context.getString(R.string.crown_ctx_dialog_cancel)
        val cancel = button(context, cancelLabel, ButtonStyle.NORMAL, cancelLabel, 42, 12f)
        cancel.setOnClickListener { dialog.dismiss() }
        val confirm = button(
            context,
            confirmLabel,
            if (danger) ButtonStyle.DANGER else ButtonStyle.ACCENT,
            confirmLabel,
            42,
            12f
        )
        confirm.setOnClickListener {
            dialog.dismiss()
            onConfirm()
        }
        buttons.addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(
            confirm,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(context, 8)
            }
        )
        root.addView(
            buttons,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 14) }
        )
        dialog.setContentView(root)
        dialog.show()
        positionPopup(dialog, context, 380)
        return dialog
    }

    /**
     * Dark text-entry dialog. [onConfirm] returns null when saved, or a Chinese error
     * message that is shown inside the dialog (and as a toast) without closing it.
     */
    fun showInputDialog(
        context: Context,
        title: String,
        message: String?,
        hint: String,
        initial: String,
        maxLength: Int = 16,
        confirmLabel: String = context.getString(R.string.crown_ctx_dialog_save),
        extraView: View? = null,
        onConfirm: (String) -> String?
    ): Dialog {
        val palette = palette(context)
        val dialog = createDialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14))
            background = rounded(context, palette.panelBg, palette.borderStrong, 16)
        }
        root.addView(text(context, title, 15f, palette.textPrimary, true))
        if (!message.isNullOrBlank()) {
            root.addView(
                text(context, message, 11.5f, palette.textSecondary).apply {
                    setLineSpacing(0f, 1.12f)
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 6) }
            )
        }
        val input = EditText(context).apply {
            setText(initial)
            setSelection(text.length)
            this.hint = hint
            filters = arrayOf(InputFilter.LengthFilter(maxLength))
            isSingleLine = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textMuted)
            background = rounded(context, palette.cardBgAlt, palette.borderStrong, 10)
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
            minHeight = dp(context, 46)
            contentDescription = title
        }
        root.addView(
            input,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 10) }
        )
        if (extraView != null) {
            root.addView(
                extraView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(context, 10) }
            )
        }
        val errorView = text(context, "", 11.5f, palette.danger, true).apply {
            visibility = View.GONE
        }
        root.addView(
            errorView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 6) }
        )
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val cancelLabel = context.getString(R.string.crown_ctx_dialog_cancel)
        val cancel = button(context, cancelLabel, ButtonStyle.NORMAL, cancelLabel, 42, 12f)
        cancel.setOnClickListener { dialog.dismiss() }
        val confirm = button(context, confirmLabel, ButtonStyle.ACCENT, confirmLabel, 42, 12f)
        confirm.setOnClickListener {
            val error = onConfirm(input.text?.toString().orEmpty())
            if (error == null) {
                dialog.dismiss()
            } else {
                errorView.text = error
                errorView.visibility = View.VISIBLE
                input.requestFocus()
                Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
            }
        }
        buttons.addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(
            confirm,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(context, 8)
            }
        )
        root.addView(
            buttons,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 14) }
        )
        dialog.setContentView(root)
        dialog.setOnShowListener { input.requestFocus() }
        dialog.show()
        positionPopup(dialog, context, 380)
        return dialog
    }
}
