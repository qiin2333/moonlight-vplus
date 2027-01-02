package com.limelight.preferences

import android.content.res.Configuration
import android.view.KeyEvent
import android.view.View
import android.view.Window
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.limelight.R

internal fun bindAddComputerPage(window: Window, page: View) {
    val light = page.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK !=
        Configuration.UI_MODE_NIGHT_YES
    WindowCompat.setDecorFitsSystemWindows(window, false)
    WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = light
        isAppearanceLightNavigationBars = light
    }
    val horizontal = page.paddingLeft
    val top = page.paddingTop
    val bottom = page.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(page) { view, insets ->
        val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
            WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        view.setPadding(horizontal + safe.left, maxOf(top, safe.top), horizontal + safe.right, bottom + safe.bottom)
        insets
    }
    page.findViewById<View>(R.id.partnershipButton).apply {
        setOnClickListener { PartnershipDialog.show(it.context) }
        setOnKeyListener { view, key, event ->
            if (key != KeyEvent.KEYCODE_BUTTON_A) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) view.performClick()
            true
        }
    }
}
