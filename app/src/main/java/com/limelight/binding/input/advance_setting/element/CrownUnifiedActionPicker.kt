package com.limelight.binding.input.advance_setting.element

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.limelight.R
import com.limelight.binding.input.advance_setting.element.CrownUnifiedActionPickerData.Tab
import com.limelight.ui.UiDismissKeyHandler
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/**
 * §11 A unified action picker (View-based modal overlay).
 *
 * Usage:
 *   CrownUnifiedActionPicker.show(
 *       host = overlayHost,
 *       title = null,
 *       subtitle = "W · Dodge",
 *       initialTag = currentTag,
 *       onSelected = { tag, label -> elementController.applyQuickKeyToSelected(tag, label) },
 *       onDismiss = { ... },
 *       allowMacro = true,
 *       keyboardVisible = true,
 *       mouseVisible = true,
 *       gamepadVisible = true
 *   )
 *
 * Ordinary actions fire [onSelected] immediately with the original legacy tag and
 * label and close the picker. The macro page owns its own Bind button and emits a
 * validated CMAC tag. Direct-config ("DCS") selection is left to the host callback.
 */
object CrownUnifiedActionPicker {
    // Weak so the process-global handle never pins the host Activity. While open, the attached
    // overlay View and its listeners strongly retain the session.
    private var activeSession: WeakReference<PickerSession>? = null

    fun show(
        host: ViewGroup,
        title: String? = null,
        subtitle: String? = null,
        initialTag: String? = null,
        scrimDismiss: Boolean = true,
        onSelected: (tag: String, label: String) -> Unit,
        onDismiss: () -> Unit = {},
        allowMacro: Boolean = true,
        keyboardVisible: Boolean = true,
        mouseVisible: Boolean = true,
        gamepadVisible: Boolean = true,
        keyLayers: List<Pair<String, String>> = emptyList(),
        resolveKeyLabel: (String) -> String = { it }
    ) {
        activeSession?.get()?.cancel()
        lateinit var session: PickerSession
        session = PickerSession(
            context = host.context,
            host = host,
            title = title,
            subtitle = subtitle,
            initialTag = initialTag,
            allowMacro = allowMacro,
            keyboardVisible = keyboardVisible,
            mouseVisible = mouseVisible,
            gamepadVisible = gamepadVisible,
            keyLayers = keyLayers,
            resolveKeyLabel = resolveKeyLabel,
            scrimDismiss = scrimDismiss,
            onSelected = onSelected,
            onDismiss = onDismiss,
            onClosed = {
                if (activeSession?.get() === session) activeSession = null
            }
        )
        activeSession = WeakReference(session)
        session.attach()
    }

    fun dismiss() {
        activeSession?.get()?.cancel()
    }

    fun isShowing(): Boolean = activeSession?.get()?.isOpen == true
}

private class PickerSession(
    private val context: Context,
    private val host: ViewGroup,
    title: String?,
    subtitle: String?,
    private val initialTag: String?,
    private val allowMacro: Boolean,
    private val keyboardVisible: Boolean,
    private val mouseVisible: Boolean,
    private val gamepadVisible: Boolean,
    private val keyLayers: List<Pair<String, String>>,
    private val resolveKeyLabel: (String) -> String,
    private val scrimDismiss: Boolean,
    private val onSelected: (tag: String, label: String) -> Unit,
    private val onDismiss: () -> Unit,
    private val onClosed: () -> Unit
) {
    private val density = context.resources.displayMetrics.density
    private val titleText: String =
        title?.takeIf { it.isNotBlank() } ?: context.getString(R.string.crown_picker_title)
    private val subtitleText: String? = subtitle?.takeIf { it.isNotBlank() }

    private val tabs: List<Tab> = CrownUnifiedActionPickerData.displayTabs(
        allowMacro = allowMacro,
        keyboardVisible = keyboardVisible,
        mouseVisible = mouseVisible,
        gamepadVisible = gamepadVisible,
        layerVisible = keyLayers.isNotEmpty()
    )
    private val initial = CrownUnifiedActionPickerData.resolveInitialSelection(
        initialTag = initialTag,
        allowMacro = allowMacro,
        keyboardVisible = keyboardVisible,
        mouseVisible = mouseVisible,
        gamepadVisible = gamepadVisible,
        layerVisible = keyLayers.isNotEmpty()
    )
    private var currentTab: Tab = initial.tab
    private val initialSelectedTag: String? = initial.item.tag.takeIf { it.isNotEmpty() }

    private val metrics = context.resources.displayMetrics
    private var availableWidth = metrics.widthPixels
    private var availableHeight = metrics.heightPixels
    private var closed = false
    private var macroEditor: CrownMacroEditor? = null
    private var previousFocus: View? = null
    private val tabViews = LinkedHashMap<Tab, TextView>()
    private var attachBanner: LinearLayout? = null
    private val layerTab = CrownLayerActionPickerTab(
        context = context,
        initialTag = initialTag,
        availableTabs = tabs,
        keyLayers = keyLayers,
        resolveKeyLabel = resolveKeyLabel,
        submitSelection = { tag, label -> submitSelection(tag, label) },
        onRefreshContent = { renderContent() },
        onAttachPickingStarted = { target ->
            macroEditor = null
            currentTab = target
            updateTabViews()
            renderContent()
        },
        onAttachPickingExited = { completeAttachPickingExit() }
    )

    private val contentHost: FrameLayout = FrameLayout(context)
    private val panel: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.crown_picker_modal_bg)
        elevation = dp(16).toFloat()
        setPadding(dp(16), dp(12), dp(16), dp(12))
        isClickable = true
        setOnClickListener { }
    }

    private val layoutListener = View.OnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
        updatePanelSize(right - left, bottom - top)
    }

    private val overlayRoot: FrameLayout = object : FrameLayout(context) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (handleHardwareKey(event)) return true
            return super.dispatchKeyEvent(event)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            handleDetached()
        }
    }.apply {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = false
    }

    init {
        buildPanelContent()
        overlayRoot.addView(
            View(context).apply {
                setBackgroundColor(color(R.color.custom_key_editor_scrim))
                isClickable = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setOnClickListener { if (scrimDismiss) cancel() }
            },
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        overlayRoot.addView(
            panel,
            FrameLayout.LayoutParams(dp(640), dp(440), Gravity.CENTER)
        )
        overlayRoot.addOnLayoutChangeListener(layoutListener)
        updateTabViews()
        renderContent()
    }

    val isOpen: Boolean
        get() = !closed && overlayRoot.parent != null

    fun attach() {
        previousFocus = host.rootView.findFocus()
        host.addView(
            overlayRoot,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        updatePanelSize(host.width, host.height)
        overlayRoot.alpha = 0f
        overlayRoot.animate().alpha(1f).setDuration(140L).start()
        overlayRoot.post {
            if (!closed && overlayRoot.isAttachedToWindow) {
                overlayRoot.requestFocus()
            }
        }
    }

    private fun buildPanelContent() {
        // Header: title, optional subtitle, close.
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleColumn.addView(
            TextView(context).apply {
                text = titleText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(R.color.crown_text_primary))
                includeFontPadding = false
                isSingleLine = true
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        if (subtitleText != null) {
            titleColumn.addView(
                TextView(context).apply {
                    text = subtitleText
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setTextColor(color(R.color.crown_text_secondary))
                    includeFontPadding = false
                    isSingleLine = true
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            )
        }
        header.addView(
            titleColumn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val closeButton = ImageView(context).apply {
            setImageResource(R.drawable.crown_picker_ic_close)
            setColorFilter(color(R.color.crown_text_secondary))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(7), dp(7), dp(7), dp(7))
            setBackgroundResource(R.drawable.crown_action_icon_button_bg)
            contentDescription = context.getString(R.string.crown_picker_close)
            isClickable = true
            isFocusable = true
            setOnClickListener { cancel() }
        }
        header.addView(
            closeButton,
            LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginStart = dp(8) }
        )
        panel.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Segmented tabs in §11 order (filtered by visibility flags).
        val tabsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tabs.forEachIndexed { index, tab ->
            val tabView = TextView(context).apply {
                text = if (tab == Tab.LAYER) context.getString(R.string.crown_ctx_layer_kind) else context.getString(tab.titleRes)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTypeface(typeface, Typeface.BOLD)
                setBackgroundResource(R.drawable.crown_picker_segment_bg)
                minimumHeight = dp(32)
                setPadding(dp(2), 0, dp(2), 0)
                isSingleLine = true
                isClickable = true
                isFocusable = true
                setOnClickListener { selectTab(tab) }
            }
            tabViews[tab] = tabView
            tabsRow.addView(
                tabView,
                LinearLayout.LayoutParams(0, dp(32), 1f).apply {
                    if (index < tabs.lastIndex) marginEnd = dp(4)
                }
            )
        }
        panel.addView(
            tabsRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        )

        if (Tab.LAYER in tabs) {
            val banner = layerTab.buildAttachBanner()
            attachBanner = banner
            panel.addView(
                banner,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            )
        }

        panel.addView(
            contentHost,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = dp(6) }
        )
    }

    private fun selectTab(tab: Tab) {
        if (tab == currentTab) return
        currentTab = tab
        updateTabViews()
        renderContent()
    }

    private fun updateTabViews() {
        for ((tab, view) in tabViews) {
            val hidden = layerTab.isPickingAttachedKey && (tab == Tab.LAYER || tab == Tab.SYSTEM)
            view.visibility = if (hidden) View.GONE else View.VISIBLE
            val active = tab == currentTab
            view.isSelected = active
            view.setTextColor(
                color(if (active) R.color.ui_shell_accent else R.color.crown_text_secondary)
            )
        }
        updateAttachBanner()
    }

    private fun updateAttachBanner() {
        attachBanner?.visibility = if (layerTab.isPickingAttachedKey) View.VISIBLE else View.GONE
    }

    private fun completeAttachPickingExit() {
        macroEditor = null
        currentTab = Tab.LAYER
        updateTabViews()
        renderContent()
    }

    private fun renderContent() {
        contentHost.removeAllViews()
        when (currentTab) {
            Tab.KEYBOARD -> contentHost.addView(
                buildKeyboardPicker(),
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            Tab.MOUSE -> addScrollablePage(buildLegacyRegion(R.id.mouse_drawing))
            Tab.GAMEPAD -> addScrollablePage(buildLegacyRegion(R.id.gamepad_drawing))
            Tab.SYSTEM -> addScrollablePage(buildLegacyRegion(R.id.device_actions))
            Tab.MACRO -> showMacroEditor()
            Tab.LAYER -> addScrollablePage(layerTab.buildLayerPage())
        }
    }

    private fun addScrollablePage(content: View) {
        val height = content.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT
        val resolvedHeight = if (height > 0) height else ViewGroup.LayoutParams.WRAP_CONTENT
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                content,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, resolvedHeight)
            )
        }
        contentHost.addView(
            scroll,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun buildKeyboardPicker(): View {
        val panel = CrownMacroEditorKeycapPanel(
            context = context,
            onKeySelected = { tag, label -> submitSelection(tag, label) },
            selectedTag = { layerTab.activeSelectedTag(initialSelectedTag) },
            includeMouseWheel = false
        )
        return panel.view
    }

    /** Inflate the legacy page_device layout and bind its original region unchanged. */
    private fun buildLegacyRegion(id: Int): View {
        val legacy = LayoutInflater.from(context).inflate(R.layout.page_device, contentHost, false)
        val region = legacy.findViewById<View>(id)
        (region.parent as? ViewGroup)?.removeView(region)
        region.visibility = View.VISIBLE
        if (id == R.id.device_actions) {
            val cancel = region.findViewById<View>(R.id.device_cancel)
            (cancel?.parent as? ViewGroup)?.removeView(cancel)
        }
        region.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        visitTextViews(region) { view ->
            val tag = view.tag as? String ?: return@visitTextViews
            val label = view.text?.toString()?.trim().orEmpty().ifBlank { tag }
            view.setTextColor(color(R.color.crown_text_primary))
            view.isClickable = true
            view.isFocusable = true
            view.isSelected = isLegacyViewSelected(tag)
            view.setOnClickListener { submitSelection(tag, label) }
        }
        return region
    }

    private fun visitTextViews(view: View, block: (TextView) -> Unit) {
        if (view is TextView) block(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) visitTextViews(view.getChildAt(index), block)
        }
    }

    private fun isLegacyViewSelected(viewTag: String): Boolean {
        val selected = layerTab.activeSelectedTag(initialSelectedTag) ?: return false
        return selected == viewTag ||
            (viewTag == "DCS" && selected.startsWith("DCS:")) ||
            (viewTag == "LS" && selected == "g64") ||
            (viewTag == "RS" && selected == "g128")
    }

    private fun showMacroEditor() {
        val editorInitialTag = layerTab.macroInitialTag(initialTag)
        val editor = macroEditor ?: CrownMacroEditor(
            context = context,
            initialTag = editorInitialTag,
            landscape = availableWidth > availableHeight && availableWidth >= dp(480),
            onSave = { tag, label -> submitSelection(tag, label) }
        ).also { macroEditor = it }
        (editor.view.parent as? ViewGroup)?.removeView(editor.view)
        contentHost.addView(
            editor.view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    // --- Confirm / dismiss / lifecycle ---

    private fun submitSelection(tag: String, label: String) {
        if (closed) return
        if (layerTab.handleAttachedKeyPick(tag, label)) return
        if (!closeInternal()) return
        try {
            onSelected(tag, label)
        } finally {
            onDismiss()
        }
    }

    fun cancel() {
        if (!closeInternal()) return
        onDismiss()
    }

    private fun closeInternal(): Boolean {
        if (closed) return false
        closed = true
        overlayRoot.animate().cancel()
        overlayRoot.removeOnLayoutChangeListener(layoutListener)
        hideKeyboard()
        (overlayRoot.parent as? ViewGroup)?.removeView(overlayRoot)
        onClosed()
        val focusTarget = previousFocus
        if (focusTarget != null && focusTarget.isAttachedToWindow && focusTarget.isShown) {
            focusTarget.requestFocus()
        }
        return true
    }

    private fun handleDetached() {
        if (closed) return
        closed = true
        overlayRoot.animate().cancel()
        overlayRoot.removeOnLayoutChangeListener(layoutListener)
        onClosed()
        onDismiss()
    }

    private fun handleHardwareKey(event: KeyEvent): Boolean {
        if (closed) return false
        return UiDismissKeyHandler.handle(event.action, event.keyCode) {
            if (layerTab.isPickingAttachedKey) {
                if (layerTab.exitAttachPicking()) completeAttachPickingExit()
            } else {
                cancel()
            }
        }
    }

    private fun updatePanelSize(hostWidth: Int, hostHeight: Int) {
        val width = if (hostWidth > 0) hostWidth else metrics.widthPixels
        val height = if (hostHeight > 0) hostHeight else metrics.heightPixels
        if (width <= 0 || height <= 0) return
        availableWidth = width
        availableHeight = height
        val compact = width < dp(360) || height < dp(360)
        val marginH = if (width < dp(360)) dp(8) else dp(20)
        val marginV = if (compact) dp(8) else dp(16)
        val panelWidth = minOf(dp(660), (width - marginH).coerceAtLeast(1))
        val panelHeight = minOf(dp(540), (height - marginV).coerceAtLeast(1))
        val horizontalPadding = if (compact) dp(10) else dp(16)
        val verticalPadding = if (compact) dp(8) else dp(12)
        if (panel.paddingLeft != horizontalPadding || panel.paddingTop != verticalPadding) {
            panel.setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
        }
        val lp = panel.layoutParams as? FrameLayout.LayoutParams
        if (lp != null && lp.width == panelWidth && lp.height == panelHeight &&
            lp.gravity == Gravity.CENTER
        ) {
            return
        }
        panel.layoutParams = FrameLayout.LayoutParams(panelWidth, panelHeight, Gravity.CENTER)
    }

    private fun hideKeyboard() {
        val token = overlayRoot.windowToken ?: return
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(token, 0)
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun color(resId: Int): Int = ContextCompat.getColor(context, resId)
}
