package com.limelight.preferences

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.KeyEvent
import android.widget.Toast
import com.limelight.R
import com.limelight.utils.AppDialogStyler

internal object PartnershipDialog {
    private const val EMAIL = "alkaidlab@sky-hua.xyz"

    fun show(context: Context): AlertDialog {
        val dialog = AlertDialog.Builder(context, R.style.AppDialogStyle)
            .setTitle(R.string.partnership_title)
            .setMessage(context.getString(R.string.partnership_message, EMAIL))
            .setNegativeButton(R.string.dialog_button_close, null)
            .setPositiveButton(R.string.partnership_copy, null)
            .show()
        AppDialogStyler.apply(dialog, context)
        val copy = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        copy.setOnClickListener {
            val feedback = try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("AlkaidLab", EMAIL))
                R.string.copy_success
            } catch (_: RuntimeException) {
                R.string.partnership_copy_error
            }
            Toast.makeText(context, feedback, Toast.LENGTH_SHORT).show()
        }
        for (button in listOf(copy, dialog.getButton(AlertDialog.BUTTON_NEGATIVE))) {
            button.setOnKeyListener { view, key, event ->
                if (key != KeyEvent.KEYCODE_BUTTON_A) return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) view.performClick()
                true
            }
        }
        return dialog
    }
}
