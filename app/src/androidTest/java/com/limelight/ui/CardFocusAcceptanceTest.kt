package com.limelight.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.limelight.grid.GenericGridAdapter
import com.limelight.grid.PcCardDecor
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Temporary visual acceptance fixture; intentionally excluded from the product PR. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
class CardFocusAcceptanceTest {
    @get:Rule val activityRule = ActivityScenarioRule(ComponentActivity::class.java)
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var activity: ComponentActivity
    private lateinit var context: ContextThemeWrapper
    private lateinit var root: FrameLayout
    private lateinit var heading: TextView
    private var bridge: AdapterRecyclerBridge? = null
    private var confirmDownTime: Long? = null
    private val outputDir by lazy {
        File(instrumentation.targetContext.getExternalFilesDir(null), "card-focus-acceptance").apply {
            check(isDirectory || mkdirs()) { "Cannot create $absolutePath" }
        }
    }

    @Before fun prepare() {
        activityRule.scenario.onActivity {
            activity = it
            context = ContextThemeWrapper(it, resource("AppTheme", "style"))
        }
        instrumentation.setInTouchMode(false)
    }

    @After fun cleanup() {
        try {
            confirmDownTime?.let { injectConfirm(KeyEvent.ACTION_UP, it, KeyEvent.FLAG_CANCELED) }
        } finally {
            onMain { bridge?.cleanup() }
        }
    }

    @Test fun appCardsRetainRoundedFocusAndRealPressFeedback() {
        for (small in listOf(false, true)) {
            val label = if (small) "app-small" else "app-large"
            lateinit var recycler: RecyclerView
            lateinit var indicator: View
            lateinit var animator: SelectionIndicatorAnimator
            onMain {
                newRoot()
                val adapter = object : GenericGridAdapter<String>(context,
                    resource(if (small) "app_grid_item_small" else "app_grid_item", "layout")) {
                    override fun populateView(parentView: View, imgView: ImageView?, spinnerView: View?,
                        txtView: TextView?, overlayView: ImageView?, obj: String) {
                        imgView?.setImageDrawable(GradientDrawable(GradientDrawable.Orientation.TL_BR,
                            intArrayOf(Color.rgb(30, 75, 99), Color.rgb(81, 44, 94))))
                        txtView?.apply { text = "Sample App"; setTextColor(Color.WHITE) }
                        overlayView?.visibility = View.GONE
                    }
                }.apply { itemList.add("Sample App") }
                recycler = inflate("app_grid_view", root) as RecyclerView
                recycler.layoutManager = GridLayoutManager(context, 1)
                recycler.setPadding(dp(32), dp(16), dp(32), dp(16))
                bridge = AdapterRecyclerBridge(context, adapter).apply {
                    setOnItemKeyListener { _, _, _, _ -> false }
                }
                recycler.adapter = bridge
                root.addView(recycler, bodyParams())
                indicator = View(context).apply {
                    background = context.getDrawable(resource("selection_indicator", "drawable"))
                    visibility = View.INVISIBLE
                    elevation = dp(8).toFloat()
                }
                root.addView(indicator, FrameLayout.LayoutParams(0, 0))
                animator = SelectionIndicatorAnimator(indicator, recycler, adapter, root)
                activity.setContentView(root)
            }
            await("APP holder was not laid out") { recycler.findViewHolderForAdapterPosition(0) != null }
            val card = onMain { requireNotNull(recycler.findViewHolderForAdapterPosition(0)).itemView }
            onMain {
                assertTrue(card.requestFocus())
                animator.moveToPosition(0, true)
            }
            await("APP must have real controller focus") { card.isFocused && !card.isInTouchMode && indicator.isShown }
            awaitScale(card, 1f)
            capture("$label-fixed-focus", card)

            // Restore only the removed platform decoration on this disposable view.
            onMain {
                heading.requestFocus()
                card.defaultFocusHighlightEnabled = true
                if (!small) {
                    val attrs = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                    try { card.background = attrs.getDrawable(0) } finally { attrs.recycle() }
                }
                assertTrue(card.requestFocus())
            }
            capture("$label-legacy-system-highlight", card)
            onMain {
                heading.requestFocus()
                card.background = null
                card.defaultFocusHighlightEnabled = false
                assertTrue(card.requestFocus())
            }
            pressAndCapture("$label-fixed-pressed", card, releasedScale = 1f)
            onMain { bridge?.cleanup(); bridge = null }
        }
    }

    @Test fun pcGridKeepsNormalAndMultiAddressSelectionWithoutExtraOutline() {
        lateinit var grid: GridView
        onMain {
            newRoot()
            grid = (inflate("pc_grid_view", root) as GridView).apply {
                numColumns = 1
                columnWidth = dp(300)
                adapter = object : BaseAdapter() {
                    override fun getCount() = 2
                    override fun getItem(position: Int) = position
                    override fun getItemId(position: Int) = position.toLong()
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                        val card = convertView ?: inflate("pc_grid_item", parent)
                        card.background = if (position == 0) PcCardDecor.selector(context, -1)
                            else PcCardDecor.multiSelector(context, -1)
                        card.findViewById<TextView>(resource("grid_text", "id")).text =
                            if (position == 0) "Normal host" else "Multiple addresses"
                        card.findViewById<ImageView>(resource("grid_image", "id"))
                            .setImageResource(resource("ic_computer", "drawable"))
                        card.findViewById<View>(resource("grid_overlay", "id")).visibility = View.GONE
                        card.findViewById<View>(resource("grid_spinner", "id")).visibility = View.GONE
                        card.findViewById<View>(resource("pcIconGlow", "id")).background = PcCardDecor.glow(context, -1)
                        card.findViewById<View>(resource("pcIconBg", "id")).background = PcCardDecor.iconBg(context, -1)
                        return card
                    }
                }
            }
            root.addView(grid, bodyParams())
            activity.setContentView(root)
            assertTrue(grid.requestFocus())
            grid.setSelection(0)
        }
        await("PC grid must own focus and select the normal host") {
            grid.isFocused && !grid.isInTouchMode && grid.selectedItemPosition == 0 && grid.selectedView?.isSelected == true
        }
        var card = onMain { requireNotNull(grid.selectedView) }
        awaitScale(card, 1.02f)
        capture("pc-normal-fixed-focus", card, grid)

        onMain { grid.setSelection(1) }
        await("PC grid must select the multiple-address host") {
            grid.isFocused && grid.selectedItemPosition == 1 && grid.selectedView?.isSelected == true
        }
        card = onMain { requireNotNull(grid.selectedView) }
        awaitScale(card, 1.02f)
        capture("pc-multi-fixed-focus", card, grid)
        pressAndCapture("pc-multi-fixed-pressed", card, releasedScale = 1.02f, focusOwner = grid)

        onMain {
            val layers = card.background.current as LayerDrawable
            (layers.getDrawable(layers.numberOfLayers - 1) as GradientDrawable).setStroke(dp(2),
                context.getColor(resource("pc_item_outline_focused", "color")))
            card.invalidate()
        }
        capture("pc-multi-legacy-outline", card, grid)
    }

    private fun newRoot() {
        root = FrameLayout(context).apply {
            setBackgroundColor(context.getColor(resource("advance_setting_background", "color")))
        }
        heading = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), 0, dp(24), 0)
            isFocusableInTouchMode = true
        }
        root.addView(heading, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)))
    }

    private fun bodyParams() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = dp(72) }

    private fun pressAndCapture(name: String, card: View, releasedScale: Float, focusOwner: View = card) {
        val downTime = SystemClock.uptimeMillis()
        confirmDownTime = downTime
        injectConfirm(KeyEvent.ACTION_DOWN, downTime)
        await("Confirm DOWN must press the selected card") { card.isPressed }
        awaitScale(card, .97f)
        capture(name, card, focusOwner)
        injectConfirm(KeyEvent.ACTION_UP, downTime)
        confirmDownTime = null
        await("Confirm UP must release the card without losing focus") { !card.isPressed && focusOwner.isFocused }
        awaitScale(card, releasedScale)
    }

    private fun injectConfirm(action: Int, downTime: Long, flags: Int = 0) {
        assertTrue(instrumentation.uiAutomation.injectInputEvent(KeyEvent(downTime,
            SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_DPAD_CENTER, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_GAMEPAD), true))
    }

    private fun awaitScale(view: View, scale: Float) {
        await("Card scale did not settle at $scale") { abs(view.scaleX - scale) < .005f && abs(view.scaleY - scale) < .005f }
    }

    private fun capture(name: String, card: View, focusOwner: View = card) {
        val stamp = onMain {
            heading.text = name.replace('-', ' ')
            assertTrue("Screenshot must show actual focus", focusOwner.isFocused)
            assertTrue("Screenshot must use controller focus mode", !focusOwner.isInTouchMode)
            "$name focused=${focusOwner.isFocused} selected=${card.isSelected} pressed=${card.isPressed} " +
                "scale=${card.scaleX},${card.scaleY} bounds=${card.width}x${card.height}\n"
        }
        instrumentation.waitForIdleSync()
        SystemClock.sleep(150)
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(outputDir, "$name.png").outputStream().use { stream ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
        } finally { bitmap.recycle() }
        File(outputDir, "states.txt").appendText(stamp)
    }

    private fun inflate(name: String, parent: ViewGroup?): View =
        LayoutInflater.from(context).inflate(resource(name, "layout"), parent, false)

    private fun resource(name: String, type: String): Int = instrumentation.targetContext.let {
        it.resources.getIdentifier(name, type, it.packageName).also { id -> check(id != 0) { "$type/$name" } }
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(16)
        }
        fail(message)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
}
