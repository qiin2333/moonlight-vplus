package com.limelight.utils

import android.app.Dialog
import android.animation.AnimatorInflater
import android.content.Context
import android.content.DialogInterface
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.limelight.R
import com.limelight.ui.UiDismissKeyHandler

object AppDialogStyler {
    /** Install only on user-dismissible UI. Loading and splash surfaces opt out. */
    fun installDismissKeys(
        dialog: Dialog,
        onDismiss: () -> Unit = dialog::cancel,
        dismissOnBack: Boolean = false
    ) {
        dialog.setOnKeyListener { _, keyCode, event ->
            UiDismissKeyHandler.handle(event.action, keyCode, onDismiss, dismissOnBack)
        }
    }

    /** Waiting for a PIN or a network operation must not make Cancel
     * the default action when the user presses a second confirmation. */
    fun focusWaitingMessage(dialog: android.app.AlertDialog, message: View?) {
        val cancel = dialog.getButton(DialogInterface.BUTTON_NEGATIVE)
        if (message == null || cancel == null) return
        message.isFocusableInTouchMode = true
        message.isFocusable = true
        message.requestFocus()
        dialog.setOnKeyListener { _, key, event ->
            if (UiDismissKeyHandler.handle(event.action, key, dialog::cancel)) return@setOnKeyListener true
            val action = when {
                key == KeyEvent.KEYCODE_DPAD_UP -> message
                key == KeyEvent.KEYCODE_DPAD_DOWN -> cancel
                dialog.currentFocus !== cancel && com.limelight.ui.isMenuConfirmKey(key) -> return@setOnKeyListener true
                else -> return@setOnKeyListener false
            }
            if (event.action == KeyEvent.ACTION_DOWN) action.requestFocus()
            true
        }
    }

    fun apply(dialog: Dialog, context: Context) {
        installDismissKeys(dialog)
        dialog.window?.setBackgroundDrawableResource(R.drawable.app_dialog_bg_cute)
        applyChrome(dialog, context)
    }

    fun applySystemChoiceList(dialog: Dialog, context: Context) {
        apply(dialog, context)
        styleSystemChoiceList(findAlertListView(dialog), context)
    }

    fun applyCustomContent(dialog: Dialog, context: Context) {
        installDismissKeys(dialog)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        applyChrome(dialog, context)
    }

    fun applyChrome(dialog: Dialog, context: Context) {
        tintTitle(dialog, context)
        tintButtons(dialog, context)
        clearTextShadows(dialog.window?.decorView)
    }

    fun styleAlertDialog(dialog: Dialog, context: Context) {
        apply(dialog, context)
    }

    fun tintTitle(dialog: Dialog, context: Context) {
        val titleColor = ContextCompat.getColor(context, R.color.app_dialog_title_color)
        listOf(
            context.resources.getIdentifier("alertTitle", "id", context.packageName),
            context.resources.getIdentifier("alertTitle", "id", "android")
        ).filter { it != 0 }
            .distinct()
            .forEach { titleId ->
                dialog.findViewById<TextView>(titleId)?.let { titleView ->
                    titleView.setTextColor(titleColor)
                    titleView.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
                }
            }
    }

    fun tintButtons(dialog: Dialog, context: Context) {
        val buttonTextColors = ContextCompat.getColorStateList(context, R.color.app_dialog_button_text)
        listOf(
            DialogInterface.BUTTON_POSITIVE,
            DialogInterface.BUTTON_NEGATIVE,
            DialogInterface.BUTTON_NEUTRAL
        ).forEach { buttonId ->
            findButton(dialog, buttonId)?.let { button ->
                buttonTextColors?.let(button::setTextColor)
                installItemFeedback(button, context)
            }
        }
    }

    fun tintChoiceText(textView: TextView, context: Context) {
        textView.setTextColor(ContextCompat.getColor(context, R.color.app_dialog_text_primary))
        textView.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
    }

    /** Rounded input box shared by text-entry dialogs. */
    fun styleTextInput(editText: EditText) {
        val context = editText.context
        val density = context.resources.displayMetrics.density
        val padding = (12 * density + 0.5f).toInt()
        editText.setTextColor(ContextCompat.getColor(context, R.color.app_dialog_text_primary))
        editText.setHintTextColor(ContextCompat.getColor(context, R.color.app_dialog_text_secondary))
        editText.setBackgroundResource(R.drawable.custom_resolution_input_bg)
        editText.setPadding(padding, padding, padding, padding)
        editText.minHeight = (48 * density + 0.5f).toInt()
        editText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    }

    fun clearTextShadows(view: View?) {
        when (view) {
            is TextView -> view.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            is ViewGroup -> {
                for (index in 0 until view.childCount) {
                    clearTextShadows(view.getChildAt(index))
                }
            }
        }
    }

    fun styleChoiceListContainer(listView: ListView?, context: Context) {
        listView ?: return
        listView.setBackgroundColor(Color.TRANSPARENT)
        listView.cacheColorHint = Color.TRANSPARENT
        listView.divider = ColorDrawable(Color.TRANSPARENT)
        listView.dividerHeight = dpToPx(context, 4)
        listView.selector = ColorDrawable(Color.TRANSPARENT)
        listView.setPadding(dpToPx(context, 10), dpToPx(context, 2), dpToPx(context, 10), dpToPx(context, 8))
        listView.clipToPadding = false
        listView.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
    }

    fun styleSystemChoiceList(listView: ListView?, context: Context) {
        listView ?: return
        styleChoiceListContainer(listView, context)
        listView.isFocusable = true
        listView.isFocusableInTouchMode = true
        listView.setOnKeyListener { _, keyCode, event ->
            if (keyCode != KeyEvent.KEYCODE_BUTTON_A) {
                false
            } else {
                if (event.action == KeyEvent.ACTION_UP) {
                    val position = listView.selectedItemPosition
                        .takeIf { it != ListView.INVALID_POSITION }
                        ?: listView.checkedItemPosition
                    if (position != ListView.INVALID_POSITION) {
                        val child = listView.getChildAt(position - listView.firstVisiblePosition)
                        listView.performItemClick(
                            child,
                            position,
                            listView.adapter.getItemId(position)
                        )
                    }
                }
                true
            }
        }
        listView.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                child?.let { styleListRow(it, context) }
            }

            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
        listView.post {
            for (index in 0 until listView.childCount) {
                styleListRow(listView.getChildAt(index), context)
            }
            clearTextShadows(listView)
            listView.requestFocusFromTouch()
            val checkedPosition = listView.checkedItemPosition
            if (checkedPosition != ListView.INVALID_POSITION) {
                listView.setSelection(checkedPosition)
            }
        }
    }

    private fun findButton(dialog: Dialog, buttonId: Int): TextView? {
        return when (dialog) {
            is android.app.AlertDialog -> dialog.getButton(buttonId)
            is androidx.appcompat.app.AlertDialog -> dialog.getButton(buttonId)
            else -> null
        }
    }

    private fun findAlertListView(dialog: Dialog): ListView? {
        return dialog.findViewById(android.R.id.list) ?: findListView(dialog.window?.decorView)
    }

    private fun findListView(view: View?): ListView? {
        return when (view) {
            is ListView -> view
            is ViewGroup -> {
                for (index in 0 until view.childCount) {
                    findListView(view.getChildAt(index))?.let { return it }
                }
                null
            }
            else -> null
        }
    }

    private fun styleListRow(row: View, context: Context) {
        row.setBackgroundResource(R.drawable.app_dialog_list_item_bg)
        installItemFeedback(row, context)
        val textView = when (row) {
            is TextView -> row
            else -> row.findViewById<TextView>(android.R.id.text1)
        } ?: return

        tintChoiceText(textView, context)
        textView.minHeight = dpToPx(context, 46)
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        textView.setPaddingRelative(
            dpToPx(context, 18),
            dpToPx(context, 9),
            dpToPx(context, 14),
            dpToPx(context, 9)
        )
    }

    private fun dpToPx(context: Context, value: Int): Int {
        val density = context.resources.displayMetrics.density
        return (value * density + 0.5f).toInt()
    }

    private fun installItemFeedback(view: View, context: Context) {
        if (view.getTag(R.id.expressive_item_feedback) == true) return
        view.setTag(R.id.expressive_item_feedback, true)
        view.stateListAnimator = AnimatorInflater.loadStateListAnimator(context, R.animator.expressive_item_state)
    }
}
