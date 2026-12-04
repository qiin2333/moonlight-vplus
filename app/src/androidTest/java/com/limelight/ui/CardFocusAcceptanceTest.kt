package com.limelight.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
import com.limelight.PcView
import com.limelight.grid.GenericGridAdapter
import com.limelight.grid.PcGridAdapter
import com.limelight.networkquality.StreamNetworkQualityStore
import com.limelight.networkquality.StreamNetworkTestResult
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.HostRoute
import com.limelight.nvstream.http.PairingManager
import com.limelight.nvstream.http.RouteEndpoint
import com.limelight.preferences.PreferenceConfiguration
import org.junit.After
import org.junit.Assert.*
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
    private var savedThemeMode: String? = null
    private val outputDir by lazy {
        File(instrumentation.targetContext.filesDir, "card-focus-acceptance").apply {
            check(isDirectory || mkdirs()) { "Cannot create $absolutePath" }
        }
    }

    @Before fun prepare() {
        activityRule.scenario.onActivity {
            activity = it
            val preferences = it.getSharedPreferences("AppTheme", Context.MODE_PRIVATE)
            savedThemeMode = preferences.getString("theme_mode", null)
            configureTheme(night = false)
        }
        instrumentation.setInTouchMode(false)
    }

    @After fun cleanup() {
        try {
            confirmDownTime?.let { injectConfirm(KeyEvent.ACTION_UP, it, KeyEvent.FLAG_CANCELED) }
        } finally {
            onMain {
                bridge?.cleanup()
                activity.getSharedPreferences("AppTheme", Context.MODE_PRIVATE).edit()
                    .putString("theme_mode", savedThemeMode).commit()
            }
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

    @Test fun pcCardsUseOneShapeWithSmallStableRouteIcons() {
        val single = host("single", "客厅电脑", multi = false)
        val measured = host("measured", "放在书房里的那台专门用来串流的工作站主机", multi = true)
        val unmeasured = host("unmeasured", "尚未测速的主机", multi = true)
        val offline = host("offline", "暂时离线的主机", multi = true).apply {
            state = ComputerDetails.State.OFFLINE
            availableAddresses.clear()
        }
        val add = ComputerDetails().apply { uuid = PcGridAdapter.ADD_COMPUTER_UUID }
        lateinit var grid: GridView
        onMain {
            saveSpeed(measured)
            grid = hostGrid(listOf(single, measured, unmeasured, offline, add))
        }

        var card = select(grid, 0)
        onMain { assertFooter(card, routes = false, speed = false) }
        capture("pc-single-focus", card, grid)

        card = select(grid, 1)
        onMain {
            assertEquals(2, measured.knownRoutes().size)
            assertEquals(1, measured.availableAddresses.size)
            assertFooter(card, routes = true, speed = true)
            assertEquals("Long host name must retain its two lines", 2,
                card.findViewById<TextView>(resource("grid_text", "id")).lineCount)
            assertTrue(card.contentDescription.toString().contains(measured.name!!))
        }
        capture("pc-multi-speed-focus", card, grid)
        pressAndCapture("pc-multi-speed-pressed", card, releasedScale = 1.02f, focusOwner = grid)

        card = select(grid, 2)
        onMain { assertFooter(card, routes = true, speed = false) }
        capture("pc-multi-no-speed-focus", card, grid)

        card = select(grid, 3)
        onMain { assertFooter(card, routes = true, speed = false) }
        capture("pc-multi-offline-focus", card, grid)

        onMain {
            configureTheme(night = true)
            grid = hostGrid(listOf(single, measured, unmeasured, offline, add))
        }
        card = select(grid, 1)
        onMain { assertFooter(card, routes = true, speed = true) }
        capture("pc-multi-dark-focus", card, grid)
    }

    @Test fun recycledHostCardsClearRouteAndSpeedState() {
        onMain {
            newRoot()
            val details = host("recycled", "可复用主机卡片", multi = true)
            saveSpeed(details)
            val item = PcView.ComputerObject(details)
            val adapter = PcGridAdapter(context, PreferenceConfiguration()).apply { itemList.add(item) }
            var card: View? = null
            fun bind(): View = adapter.getView(0, card, root).also {
                card = it
                it.measure(View.MeasureSpec.makeMeasureSpec(dp(300), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dp(104), View.MeasureSpec.EXACTLY))
                it.layout(0, 0, dp(300), dp(104))
            }

            assertFooter(bind(), routes = true, speed = true)
            val multiDescription = card!!.contentDescription
            details.availableAddresses.clear()
            assertFooter(bind(), routes = true, speed = true)
            assertEquals("Quick polling must not change route semantics", multiDescription, card!!.contentDescription)

            details.savedRoutes = details.savedRoutes.take(1)
            assertFooter(bind(), routes = false, speed = true)
            assertNotEquals(multiDescription, card!!.contentDescription)
            val singleDescription = card!!.contentDescription

            details.state = ComputerDetails.State.OFFLINE
            assertFooter(bind(), routes = false, speed = false)
            assertNotEquals("Hidden speed must not remain in the card description", singleDescription,
                card!!.contentDescription)

            details.savedRoutes = host("routes-only", "", multi = true).savedRoutes
            assertFooter(bind(), routes = true, speed = false)
            item.details = ComputerDetails().apply { uuid = PcGridAdapter.ADD_COMPUTER_UUID }
            assertFooter(bind(), routes = false, speed = false)
            assertNull("Add-host card must clear the recycled host description", card!!.contentDescription)
        }
    }

    private fun host(key: String, title: String, multi: Boolean) = ComputerDetails().apply {
        uuid = "route-icon-acceptance-$key"
        name = title
        state = ComputerDetails.State.ONLINE
        pairState = PairingManager.PairState.PAIRED
        sunshineVersion = "2026.1204 杂鱼"
        activeAddress = ComputerDetails.AddressTuple("192.0.2.10", 47989)
        availableAddresses.add(activeAddress!!)
        savedRoutes = listOf(HostRoute(RouteEndpoint("192.0.2.10", 47989))) +
            if (multi) listOf(HostRoute(RouteEndpoint("host.example", 47989))) else emptyList()
    }

    private fun saveSpeed(details: ComputerDetails) {
        val address = requireNotNull(details.activeAddress)
        StreamNetworkQualityStore.save(context, details.uuid, "${address.address}:${address.port}",
            StreamNetworkTestResult(62.0, 8.0, 0.6))
    }

    private fun hostGrid(hosts: List<ComputerDetails>): GridView {
        newRoot()
        val hostAdapter = PcGridAdapter(context, PreferenceConfiguration()).apply {
            itemList.addAll(hosts.map { PcView.ComputerObject(it) })
        }
        val grid = (inflate("pc_grid_view", root) as GridView).apply {
            numColumns = 2
            columnWidth = dp(300)
            stretchMode = GridView.NO_STRETCH
            adapter = hostAdapter
        }
        root.addView(grid, bodyParams().apply {
            width = dp(665)
            gravity = Gravity.CENTER_HORIZONTAL
        })
        activity.setContentView(root)
        assertTrue(grid.requestFocus())
        grid.setSelection(0)
        return grid
    }

    private fun select(grid: GridView, position: Int): View {
        onMain { grid.setSelection(position) }
        await("PC grid must own controller focus and select host $position") {
            grid.isFocused && !grid.isInTouchMode && grid.selectedItemPosition == position &&
                grid.selectedView?.isSelected == true
        }
        return onMain { requireNotNull(grid.selectedView) }.also { awaitScale(it, 1.02f) }
    }

    private fun assertFooter(card: View, routes: Boolean, speed: Boolean) {
        val route = card.findViewById<View>(resource("grid_route_icon", "id"))
        val footer = card.findViewById<View>(resource("grid_card_footer", "id"))
        val quality = card.findViewById<View>(resource("grid_network_quality", "id"))
        val description = card.contentDescription?.toString().orEmpty()
        val routeLabel = context.getString(resource("pc_multiple_addresses_description", "string"))
        assertEquals("Route information must be announced by the card", routes, description.contains(routeLabel))
        val speedLabel = card.findViewById<TextView>(resource("grid_network_quality_text", "id")).text.toString()
        if (speedLabel.isNotEmpty()) {
            assertEquals("Announce only a measurement that is currently displayed", speed, description.contains(speedLabel))
        }
        assertEquals(if (routes) View.VISIBLE else View.GONE, route.visibility)
        assertEquals(if (speed) View.VISIBLE else View.GONE, quality.visibility)
        assertEquals(if (routes || speed) View.VISIBLE else View.GONE, footer.visibility)
        assertTrue("Every host must use the ordinary single-gradient surface",
            card.background.current is GradientDrawable)
        assertFalse("Route indicator must not become a gamepad target", route.isFocusable)
        assertFalse("Route indicator is informational", route.isClickable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, route.importantForAccessibility)
        if (routes) {
            assertEquals(dp(13), route.width)
            assertEquals(dp(13), route.height)
            assertEquals(dp(14), boundsInCard(card, route).left)
        }
        if (speed) {
            val speedBounds = boundsInCard(card, quality)
            if (routes) {
                assertEquals("Keep the approved gap before the speed summary", dp(8),
                    speedBounds.left - boundsInCard(card, route).right)
            } else {
                assertEquals("Gone route icon must leave no blank slot", dp(14), speedBounds.left)
            }
        }
        if (routes || speed) {
            val title = card.findViewById<TextView>(resource("grid_text", "id"))
            val titleBounds = boundsInCard(card, title)
            val textBottom = titleBounds.top + title.totalPaddingTop +
                title.layout.getLineBottom(title.lineCount - 1)
            assertTrue("Two-line title must remain above the footer", textBottom <= boundsInCard(card, footer).top)
        }
    }

    private fun boundsInCard(card: View, child: View) = Rect(0, 0, child.width, child.height).also {
        (card as ViewGroup).offsetDescendantRectToMyCoords(child, it)
    }

    private fun configureTheme(night: Boolean) {
        activity.getSharedPreferences("AppTheme", Context.MODE_PRIVATE).edit()
            .putString("theme_mode", if (night) "dark" else "light").commit()
        val configuration = Configuration(activity.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        context = ContextThemeWrapper(activity.createConfigurationContext(configuration),
            resource("AppTheme", "style"))
    }

    private fun newRoot() {
        root = FrameLayout(context).apply {
            setBackgroundColor(context.getColor(resource("advance_setting_background", "color")))
        }
        heading = TextView(context).apply {
            setTextColor(context.getColor(resource("pc_item_text_primary", "color")))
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
