package com.limelight

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.wol.WolMac
import com.limelight.nvstream.wol.WolMacStore
import com.limelight.utils.AppDialogStyler

internal fun Activity.showWolMacEditor(computer: ComputerDetails, onSaved: (() -> Unit)? = null) {
    val uuid = computer.uuid ?: return
    val manual = WolMacStore.manual(this, uuid)
    val reported = WolMac.normalize(computer.macAddress)
    val builder = AlertDialog.Builder(this, R.style.AppDialogStyle)
    val input = EditText(builder.context).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setSingleLine()
        hint = "02:11:22:33:44:55"
        setText(manual ?: reported)
        selectAll()
        AppDialogStyler.styleTextInput(this)
    }
    val container = FrameLayout(builder.context).apply {
        val inset = (24 * resources.displayMetrics.density).toInt()
        setPadding(inset, 0, inset, 0)
        addView(input, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
    }
    builder.setTitle(R.string.wol_edit_mac)
        .setView(container)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.dialog_button_save, null)
    if (reported != null) builder.setMessage(getString(R.string.wol_mac_reported, reported))
    if (manual != null) {
        builder.setNeutralButton(R.string.wol_mac_auto) { _, _ ->
            WolMacStore.set(this, uuid, null)
        }
    }
    val dialog = builder.create()
    dialog.window?.setSoftInputMode(
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
    )
    dialog.show()
    AppDialogStyler.apply(dialog, this)
    input.requestFocus()
    val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    confirm.setOnClickListener {
        val mac = WolMac.normalize(input.text.toString())
        if (mac == null) {
            input.error = getString(R.string.wol_mac_invalid)
            input.requestFocus()
        } else {
            WolMacStore.set(this, uuid, WolMac.overrideFor(mac, reported))
            dialog.dismiss()
            onSaved?.invoke()
        }
    }
    input.setOnEditorActionListener { _, action, _ ->
        action == EditorInfo.IME_ACTION_DONE && confirm.performClick()
    }
}
