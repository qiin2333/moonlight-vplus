package com.limelight

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.wol.WolMac
import com.limelight.nvstream.wol.WolMacStore

internal fun Activity.showWolMacEditor(computer: ComputerDetails) {
    val uuid = computer.uuid ?: return
    val manual = WolMacStore.manual(this, uuid)
    val reported = WolMac.normalize(computer.macAddress)
    val builder = AlertDialog.Builder(this, R.style.AppDialogStyle)
    val input = EditText(builder.context).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine()
        hint = "02:11:22:33:44:55"
        setText(manual ?: reported)
        selectAll()
    }
    val container = FrameLayout(builder.context).apply {
        val inset = (24 * resources.displayMetrics.density).toInt()
        setPadding(inset, 0, inset, 0)
        addView(input, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
    }
    builder.setTitle(R.string.wol_edit_mac)
        .setMessage(getString(R.string.wol_mac_reported, reported ?: "—"))
        .setView(container)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.dialog_button_save, null)
    if (manual != null) {
        builder.setNeutralButton(R.string.wol_mac_auto) { _, _ ->
            WolMacStore.set(this, uuid, null)
        }
    }
    val dialog = builder.show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val mac = WolMac.normalize(input.text.toString())
        if (mac == null) {
            input.error = getString(R.string.wol_mac_invalid)
            input.requestFocus()
        } else {
            WolMacStore.set(this, uuid, mac)
            dialog.dismiss()
        }
    }
}
