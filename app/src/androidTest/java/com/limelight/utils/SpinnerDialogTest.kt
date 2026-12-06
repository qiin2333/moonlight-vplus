package com.limelight.utils

import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.limelight.R
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpinnerDialogTest {
    @get:Rule val activityRule = ActivityScenarioRule(ComponentActivity::class.java)

    @Test fun connectionMessageUsesTheAppDialogColor() {
        var expectedColor = 0
        lateinit var dialog: SpinnerDialog
        activityRule.scenario.onActivity { activity ->
            expectedColor = ContextCompat.getColor(activity, R.color.app_dialog_text_secondary)
            dialog = SpinnerDialog.displayDialog(activity, activity.getString(R.string.lan_direct_connect_title),
                activity.getString(R.string.lan_direct_connect_message), finish = false)
        }
        try {
            onView(allOf(withId(android.R.id.message), isDisplayed())).inRoot(isDialog()).check { view, error ->
                error?.let { throw it }
                assertEquals(expectedColor, (view as TextView).currentTextColor)
            }
        } finally {
            dialog.dismiss()
        }
    }
}
