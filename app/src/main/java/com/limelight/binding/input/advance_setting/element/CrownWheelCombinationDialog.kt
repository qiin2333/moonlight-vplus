package com.limelight.binding.input.advance_setting.element

import android.app.AlertDialog
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.limelight.R
import com.limelight.binding.input.advance_setting.PageDeviceController
import com.limelight.utils.AppDialogStyler

internal class CrownWheelCombinationDialog(
    private val context: Context,
    private val isPopupMode: () -> Boolean,
    private val elementController: ElementController,
    private val pageDeviceController: PageDeviceController,
    private val segmentValueAt: (Int) -> String,
    private val onCommitSegmentValue: (Int, String) -> Unit,
    private val isAttachedAndEdited: () -> Boolean
) {
    fun getDisplayStringForValue(value: String?): String {
        if (value == null || value.isEmpty() || value == "null") {
            return context.getString(R.string.empty_value)
        }

        if (value.startsWith("gb")) {
            try {
                val elementId = value.substring(2).toLong()
                val element = elementController.findElementById(elementId)
                if (element is GroupButton) {
                    return context.getString(R.string.wheel_value_group, element.getText())
                } else {
                    return context.getString(R.string.wheel_value_invalid_group)
                }
            } catch (e: NumberFormatException) {
                return context.getString(R.string.wheel_value_bad_group_id)
            }
        }

        if ('+' !in value) return pageDeviceController.getKeyNameByValue(value)
        val singleKeyValues = value.split("+")
        val keyNames = ArrayList<String>()
        for (singleKeyValue in singleKeyValues) {
            keyNames.add(pageDeviceController.getKeyNameByValue(singleKeyValue))
        }
        return keyNames.joinToString(" + ")
    }

    private fun canAdd(tag: String): Boolean {
        if (!isPopupMode() || !tag.startsWith(CrownBindingActions.MACRO_PREFIX)) return true
        val action = WheelPadBindings.popupAction(tag)
        if (action != tag) Toast.makeText(context, R.string.crown_popup_macro_hint, Toast.LENGTH_LONG).show()
        return action != null
    }

    private fun updateKeyCombinationDisplay(
        keysContainer: LinearLayout,
        currentKeys: MutableList<String>,
        addButton: Button,
        addGroupButton: Button,
        dialog: AlertDialog
    ) {
        keysContainer.removeAllViews()
        val context = keysContainer.context
        val isGroup = !currentKeys.isEmpty() && currentKeys[0].startsWith("gb")

        if (isGroup) {
            addButton.visibility = View.GONE
            addGroupButton.visibility = View.GONE
        } else {
            addButton.visibility = View.VISIBLE
            addGroupButton.visibility = View.VISIBLE
        }

        val primaryTextColor = context.resources.getColor(R.color.crown_text_primary)
        val secondaryTextColor = context.resources.getColor(R.color.crown_text_secondary)

        if (currentKeys.isEmpty()) {
            val emptyText = TextView(context)
            emptyText.setText(R.string.wheel_empty_keys)
            emptyText.setTextColor(secondaryTextColor)
            emptyText.setPadding(0, 10, 0, 10)
            keysContainer.addView(emptyText)
        } else if (isGroup) {
            try {
                val elementId = currentKeys[0].substring(2).toLong()
                val element = elementController.findElementById(elementId)
                if (element is GroupButton) {
                    val groupButton = element as GroupButton
                    val groupBtnDisplay = Button(context)
                    groupBtnDisplay.text = context.getString(
                        R.string.wheel_group_button_action,
                        context.getString(R.string.wheel_value_group, groupButton.getText())
                    )
                    groupBtnDisplay.setTextColor(primaryTextColor)
                    groupBtnDisplay.isAllCaps = false

                    groupBtnDisplay.setOnClickListener {
                        dialog.dismiss()
                        elementController.openWheelGroupInspector(groupButton)
                    }

                    groupBtnDisplay.setOnLongClickListener {
                        currentKeys.clear()
                        updateKeyCombinationDisplay(keysContainer, currentKeys, addButton, addGroupButton, dialog)
                        Toast.makeText(context, R.string.wheel_group_removed, Toast.LENGTH_SHORT).show()
                        true
                    }
                    keysContainer.addView(groupBtnDisplay)
                } else {
                    currentKeys.clear()
                    addButton.visibility = View.VISIBLE
                    addGroupButton.visibility = View.VISIBLE
                    val errorText = TextView(context)
                    errorText.text = context.getString(R.string.wheel_group_wrong_type, elementId)
                    errorText.setTextColor(secondaryTextColor)
                    keysContainer.addView(errorText)
                }
            } catch (e: Exception) {
                currentKeys.clear()
                addButton.visibility = View.VISIBLE
                addGroupButton.visibility = View.VISIBLE
                val errorText = TextView(context)
                errorText.setText(R.string.wheel_group_missing)
                errorText.setTextColor(secondaryTextColor)
                keysContainer.addView(errorText)
            }
        } else {
            for (i in currentKeys.indices) {
                val keyIndex = i
                val currentKey = currentKeys[keyIndex]
                val keyView = TextView(context)
                keyView.text = context.getString(
                    R.string.wheel_key_tap_remove,
                    pageDeviceController.getKeyNameByValue(currentKey)
                )
                keyView.textSize = 16f
                keyView.setTextColor(primaryTextColor)
                keyView.setBackgroundResource(R.drawable.enabled_square)
                keyView.setPadding(20, 15, 20, 15)
                keyView.gravity = Gravity.CENTER

                val params = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
                params.setMargins(0, 5, 0, 5)
                keyView.layoutParams = params

                keyView.setOnClickListener {
                    currentKeys.removeAt(keyIndex)
                    updateKeyCombinationDisplay(keysContainer, currentKeys, addButton, addGroupButton, dialog)
                }

                if (currentKey.startsWith(CrownBindingActions.MACRO_PREFIX)) {
                    val keyRow = LinearLayout(context)
                    keyRow.orientation = LinearLayout.HORIZONTAL
                    keyRow.gravity = Gravity.CENTER_VERTICAL
                    val rowParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    rowParams.setMargins(0, 5, 0, 5)
                    keyRow.layoutParams = rowParams
                    keyView.layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    )
                    val editMacroButton = Button(context)
                    editMacroButton.setText(R.string.crown_wheel_edit_macro)
                    editMacroButton.setTextColor(primaryTextColor)
                    val editParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    editParams.marginStart = 8
                    editMacroButton.layoutParams = editParams
                    editMacroButton.setOnClickListener {
                        val initialTag = currentKeys[keyIndex]
                        dialog.hide()
                        val editCallBack = PageDeviceController.DeviceCallBack { key ->
                            if (!canAdd(key.tag.toString())) return@DeviceCallBack
                            currentKeys[keyIndex] = key.tag.toString()
                            updateKeyCombinationDisplay(
                                keysContainer, currentKeys, addButton, addGroupButton, dialog
                            )
                        }
                        pageDeviceController.open(
                            editCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE,
                            initialTag = initialTag,
                            allowMacro = true,
                            onDismiss = { if (isAttachedAndEdited()) dialog.show() },
                            allowLayerActions = false
                        )
                    }
                    keyRow.addView(keyView)
                    keyRow.addView(editMacroButton)
                    keysContainer.addView(keyRow)
                } else {
                    keysContainer.addView(keyView)
                }
            }
        }
    }

    fun show(index: Int, valueText: TextView) {
        val builder = AlertDialog.Builder(context, R.style.AppDialogStyle)
        builder.setTitle(context.getString(R.string.wheel_edit_keys_title, index + 1))

        val dialogLayout = LinearLayout(context)
        dialogLayout.orientation = LinearLayout.VERTICAL
        dialogLayout.setPadding(30, 20, 30, 20)

        val keysContainer = LinearLayout(context)
        keysContainer.orientation = LinearLayout.VERTICAL

        val scrollView = ScrollView(context)
        val scrollParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1.0f
        )
        scrollParams.setMargins(0, 0, 0, 20)
        scrollView.layoutParams = scrollParams
        scrollView.addView(keysContainer)

        val currentValue = segmentValueAt(index)
        if (isPopupMode() && WheelPadBindings.popupAction(currentValue) != currentValue) {
            dialogLayout.addView(TextView(context).apply {
                setText(R.string.crown_popup_macro_hint)
                setTextColor(context.resources.getColor(R.color.crown_text_secondary))
            })
        }
        val currentKeys = ArrayList<String>()
        if (currentValue.isNotEmpty() && currentValue != "null") {
            if (currentValue.startsWith("gb")) {
                currentKeys.add(currentValue)
            } else {
                currentKeys.addAll(currentValue.split("+"))
            }
        }

        val buttonContainer = LinearLayout(context)
        buttonContainer.orientation = LinearLayout.HORIZONTAL
        buttonContainer.gravity = Gravity.CENTER

        val addButton = Button(context)
        addButton.setText(R.string.wheel_add_key)
        val buttonParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f)
        buttonParams.marginEnd = 10
        addButton.layoutParams = buttonParams

        val addGroupButton = Button(context)
        addGroupButton.setText(R.string.wheel_add_group_key)
        val groupButtonParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f)
        groupButtonParams.marginStart = 10
        addGroupButton.layoutParams = groupButtonParams

        buttonContainer.addView(addButton)
        buttonContainer.addView(addGroupButton)

        dialogLayout.addView(scrollView)
        dialogLayout.addView(buttonContainer)

        val dialog = builder.create()

        updateKeyCombinationDisplay(keysContainer, currentKeys, addButton, addGroupButton, dialog)
        dialog.setView(dialogLayout)

        dialog.setButton(AlertDialog.BUTTON_POSITIVE, context.getString(R.string.dialog_button_ok)) { d, which ->
            val finalValue: String
            if (currentKeys.isEmpty()) {
                finalValue = "null"
            } else if (currentKeys[0].startsWith("gb")) {
                finalValue = currentKeys[0]
            } else {
                finalValue = currentKeys.joinToString("+")
            }
            onCommitSegmentValue(index, finalValue)
            valueText.text = getDisplayStringForValue(finalValue)
        }
        dialog.setButton(AlertDialog.BUTTON_NEGATIVE, context.getString(R.string.dialog_button_cancel)) { d, which -> d.dismiss() }

        addGroupButton.setOnClickListener {
            val groupButtons = ArrayList<GroupButton>()
            for (el in elementController.elements) {
                if (el is GroupButton) {
                    groupButtons.add(el as GroupButton)
                }
            }

            val options = ArrayList<String>()
            for (gb in groupButtons) {
                options.add("${gb.getText()} (ID: ${gb.elementId})")
            }
            options.add(context.getString(R.string.wheel_create_new_group))

            val groupSelectionDialog = AlertDialog.Builder(context, R.style.AppDialogStyle)
                .setTitle(R.string.wheel_select_group_title)
                .setItems(options.toTypedArray()) { selectionDialog, which ->

                    var selectedValue: String? = null
                    var newGroupToEdit: GroupButton? = null

                    if (which == options.size - 1) {
                        val cv = GroupButton.getInitialInfo()
                        val newElement = elementController.addElement(cv)
                        selectedValue = "gb" + newElement.elementId
                        newGroupToEdit = newElement as? GroupButton
                    } else {
                        val selectedGb = groupButtons[which]
                        selectedValue = "gb" + selectedGb.elementId
                    }

                    if (selectedValue != null) {
                        onCommitSegmentValue(index, selectedValue)
                        valueText.text = getDisplayStringForValue(selectedValue)
                        dialog.dismiss()

                        if (newGroupToEdit != null) {
                            Toast.makeText(context, R.string.wheel_new_group_created, Toast.LENGTH_LONG).show()
                            elementController.openWheelGroupInspector(newGroupToEdit)
                        }
                    }
                }
                .show()
            AppDialogStyler.applySystemChoiceList(groupSelectionDialog, context)
        }

        addButton.setOnClickListener {
            dialog.hide()
            val deviceCallBack = PageDeviceController.DeviceCallBack { key ->
                if (!canAdd(key.tag.toString())) return@DeviceCallBack
                currentKeys.add(key.tag.toString())
                updateKeyCombinationDisplay(keysContainer, currentKeys, addButton, addGroupButton, dialog)
            }
            pageDeviceController.open(
                deviceCallBack, View.VISIBLE, View.VISIBLE, View.VISIBLE,
                onDismiss = { if (isAttachedAndEdited()) dialog.show() }
            )
        }

        dialog.show()
        AppDialogStyler.apply(dialog, context)
    }
}
