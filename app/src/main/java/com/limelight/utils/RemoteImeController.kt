package com.limelight.utils

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.limelight.LimeLog
import com.limelight.binding.input.advance_setting.KeyboardUIController
import com.limelight.nvstream.ImeAvoidanceSession
import com.limelight.nvstream.RemoteTextContext
import com.limelight.nvstream.RemoteTextContextPolicy
import com.limelight.ui.StreamView

/**
 * Keeps the host's focused field clear of the local IME or V+ keyboard. On API 30+ a trusted host
 * activation may also open the keyboard; API 33+ additionally uses the view's
 * auto-handwriting shield so stylus strokes stay on the video remote.
 */
class RemoteImeController(
    private val activity: Activity,
    private val streamView: StreamView,
    private val panZoomHandler: PanZoomHandler,
    // Defaults to false so direct constructions keep the advisory-only contract.
    private val autoShowEnabled: Boolean = false,
    private val getVirtualKeyboard: () -> KeyboardUIController? = { null },
) : ViewTreeObserver.OnGlobalLayoutListener {
    private val inputManager = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    private var latestContext: RemoteTextContext? = null
    private var latestRevision = -1L
    private var latestInsets: WindowInsetsCompat? = null
    private var pendingImeShow: Runnable? = null
    private var virtualKeyboard: KeyboardUIController? = null
    private var dock: View? = null
    private var switchingToIme = false
    // A switch made while editing applies to this stream only.
    private var preferVirtual = false
    private val location = IntArray(2)
    @Volatile private var disposed = false
    private var generation = 0L
    // Unlike generation, this remains stable across revisions of the same active field.
    private var activationGeneration = 0L
    private val avoidanceSession = ImeAvoidanceSession()
    private val canAutoShow = RemoteImeAutoShowPolicy.isSupported(Build.VERSION.SDK_INT)
    // Records the activation that already received its automatic show chance, so
    // later revisions of the same activation never re-open against a dismissal.
    private var autoShownActivationId = 0L
    // Ownership follows an automatic opening across keyboard switches.
    private var autoOwned = false

    init {
        // Freeze the temporary offset on a real pan/scale, without changing the
        // rendered position. Dismissal still removes only this temporary offset.
        panZoomHandler.onUserTransform = { avoidanceSession.takeControl() }
        streamView.rootView.viewTreeObserver.addOnGlobalLayoutListener(this)
        ViewCompat.setOnApplyWindowInsetsListener(streamView) { _, insets ->
            latestInsets = insets
            updateAvoidance(insets)
            insets
        }
    }

    fun handle(context: RemoteTextContext) {
        if (disposed) return
        activity.runOnUiThread {
            if (disposed) return@runOnUiThread
            LimeLog.info(
                "RemoteIme: context rev=${context.revision} act=${context.activationId} " +
                    "source=${context.source} cause=${context.cause} flags=0x" +
                    Integer.toHexString(context.flags)
            )
            val revision = context.revision.toLong() and 0xffff_ffffL
            if (latestRevision >= 0 && !RemoteTextContextPolicy.isNewerRevision(revision, latestRevision)) return@runOnUiThread
            val activeActivationId = latestContext?.activationId ?: 0L
            if (RemoteTextContextPolicy.isTrustedDeactivation(context, activeActivationId)) {
                latestRevision = revision
                generation++
                latestContext = null
                avoidanceSession.invalidateTarget()
                if (autoOwned) {
                    dismissKeyboard()
                } else if (!avoidanceSession.userControlled) {
                    panZoomHandler.setImeOffsetY(0f)
                }
                return@runOnUiThread
            }
            if (!RemoteTextContextPolicy.isTrustedActivation(context)) return@runOnUiThread
            if (latestContext?.activationId != context.activationId) {
                activationGeneration++
            }
            latestRevision = revision
            generation++
            val acceptedGeneration = generation
            latestContext = context
            avoidanceSession.offer(context, SystemClock.elapsedRealtime())
            streamView.setRemoteTextInputOptions(
                context.hasFlag(RemoteTextContext.FLAG_PASSWORD),
                context.hasFlag(RemoteTextContext.FLAG_MULTILINE),
            )
            // Geometry stays advisory: never restart an in-flight manual IME
            // composition. Auto-show binds to a fresh trusted activation.
            if (canAutoShow && autoShowEnabled) {
                maybeShow(context)
            }
            ViewCompat.requestApplyInsets(streamView)
            streamView.post {
                if (!disposed && generation == acceptedGeneration) {
                    onGlobalLayout()
                }
            }
        }
    }

    private fun maybeShow(context: RemoteTextContext) {
        if (autoShownActivationId == context.activationId) return
        if (virtualKeyboard != null || pendingImeShow != null || isImeVisible()) {
            // A manually opened keyboard covers this activation too, without granting
            // the host permission to close it or reopen it after a manual dismissal.
            autoShownActivationId = context.activationId
            return
        }
        // Android needs both window and view focus for showSoftInput; without
        // window focus the request is doomed, so retry on a later revision.
        if (!streamView.hasWindowFocus()) return
        autoShownActivationId = context.activationId
        autoOwned = true
        if (preferVirtual && showVirtualKeyboard()) {
            return
        }
        showLocalKeyboard()
    }

    private fun isImeVisible(): Boolean =
        (ViewCompat.getRootWindowInsets(streamView) ?: latestInsets)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true

    /** A focusable menu can dismiss the IME before its keyboard shortcut is selected. */
    internal fun virtualKeyboardMenuAction(): () -> Unit {
        val activationAtOpen = activationGeneration
        val field = avoidanceSession.imeField
        val restorePosition = !avoidanceSession.userControlled
        val wasAutomatic = autoOwned
        return {
            val current = latestContext
            val sameEdit = field != null && current != null && activationGeneration == activationAtOpen &&
                current.activationId == field.activationId
            if (!disposed && sameEdit && !avoidanceSession.visible) {
                // A manual pan opts out of repositioning, not the user's keyboard choice.
                if (restorePosition) {
                    avoidanceSession.offer(current, SystemClock.elapsedRealtime())
                } else {
                    avoidanceSession.invalidateTarget()
                }
                autoOwned = wasAutomatic
            }
            toggleVirtualKeyboard(resumingEdit = sameEdit)
            // The menu can end the IME cycle. Restore manual control once the dock is visible.
            if (sameEdit && !restorePosition && virtualKeyboard != null) {
                avoidanceSession.takeControl()
            }
        }
    }

    fun toggleVirtualKeyboard(resumingEdit: Boolean = false) {
        if (disposed) return
        if (virtualKeyboard != null) {
            dismissKeyboard()
        } else if (showVirtualKeyboard() && (resumingEdit || avoidanceSession.target != null)) {
            preferVirtual = true
        }
    }

    private fun showVirtualKeyboard(): Boolean {
        val keyboard = getVirtualKeyboard() ?: return false
        cancelPendingImeShow()
        virtualKeyboard = keyboard
        // Register the new surface before Android can deliver the old IME's hidden inset.
        keyboard.show { view ->
            dock = view
            if (view != null) {
                onGlobalLayout()
            } else if (virtualKeyboard === keyboard) {
                // The user pressed the dock's own hide button, possibly during a handoff.
                virtualKeyboard = null
                dismissKeyboard()
            }
        }
        inputManager?.hideSoftInputFromWindow(streamView.windowToken, 0)
        return true
    }

    fun toggleLocalKeyboard() {
        if (disposed) return
        if (virtualKeyboard != null) {
            // Keep the dock and its offset until Android actually supplies IME insets.
            switchingToIme = true
        } else if (isImeVisible() || pendingImeShow != null) {
            dismissKeyboard()
            return
        } else {
            preferVirtual = false
        }
        showLocalKeyboard()
    }

    private fun showLocalKeyboard() {
        pendingImeShow?.let { streamView.removeCallbacks(it) }
        streamView.setTextInputEnabled(true)
        streamView.isFocusableInTouchMode = true
        streamView.requestFocus()
        val request = Runnable {
            pendingImeShow = null
            if (disposed || activity.isFinishing || activity.isDestroyed) return@Runnable
            val shown = inputManager?.showSoftInput(streamView, InputMethodManager.SHOW_IMPLICIT) == true
            if (!shown) {
                switchingToIme = false
                if (virtualKeyboard == null && !isImeVisible()) {
                    if (autoOwned) {
                        autoShownActivationId = 0L
                    }
                    // No keyboard opened. Leave the fresh field available for a manual V+ opening.
                    autoOwned = false
                    streamView.setTextInputEnabled(false)
                }
            } else {
                onGlobalLayout()
            }
        }
        pendingImeShow = request
        streamView.post(request)
    }

    private fun cancelPendingImeShow() {
        pendingImeShow?.let { streamView.removeCallbacks(it) }
        pendingImeShow = null
        switchingToIme = false
    }

    private fun hideVirtualKeyboard() {
        val keyboard = virtualKeyboard ?: return
        virtualKeyboard = null
        keyboard.hide()
    }

    private fun dismissKeyboard() {
        cancelPendingImeShow()
        hideVirtualKeyboard()
        inputManager?.hideSoftInputFromWindow(streamView.windowToken, 0)
        finishEditing()
    }

    private fun finishEditing() {
        autoOwned = false
        avoidanceSession.reset()
        streamView.setTextInputEnabled(false)
        panZoomHandler.setImeOffsetY(0f)
    }

    override fun onGlobalLayout() {
        if (disposed) return
        updateAvoidance(ViewCompat.getRootWindowInsets(streamView) ?: latestInsets)
    }

    private fun updateAvoidance(insets: WindowInsetsCompat?) {
        if (disposed) return
        val root = streamView.rootView
        root.getLocationOnScreen(location)
        val rootTop = location[1].toFloat()
        val imeVisible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
        val imeBottomInset = insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        val visibleBottom = if (imeVisible) {
            // Floating IMEs commonly report visible with a zero bottom inset. In
            // that case there is no trustworthy occlusion rectangle to avoid.
            RemoteTextContextPolicy.imeVisibleBottom(rootTop, root.height, imeBottomInset)
        } else if (insets == null) {
            val visible = Rect()
            root.getWindowVisibleDisplayFrame(visible)
            RemoteTextContextPolicy.legacyVisibleBottom(rootTop, root.height, visible.bottom)
        } else null
        val inputMethodVisible = if (insets != null) imeVisible else visibleBottom != null
        if (switchingToIme && pendingImeShow == null && inputMethodVisible) {
            switchingToIme = false
            hideVirtualKeyboard()
            preferVirtual = false
        }
        val keyboard = dock
        if (keyboard == null && !inputMethodVisible && avoidanceSession.visible) {
            finishEditing()
            return
        }
        avoidanceSession.updateVisibility(inputMethodVisible, SystemClock.elapsedRealtime(), keyboard != null)
        if (avoidanceSession.userControlled) return
        val context = avoidanceSession.target
        val focus = context?.let(RemoteTextContextPolicy::focus)
        if (context == null || focus == null) {
            panZoomHandler.setImeOffsetY(0f)
            return
        }
        val parent = streamView.parent as? View ?: return
        parent.getLocationOnScreen(location)
        val focusY = location[1] + panZoomHandler.captureYToParent(focus.y, context.captureHeight)
        val margin = 24 * streamView.resources.displayMetrics.density
        val imeOffset = visibleBottom?.let {
            RemoteTextContextPolicy.viewportOffset(focusY, it, margin)
        } ?: 0f
        val offset = if (keyboard != null) {
            // Preserve the previous offset while the new surface is being measured.
            if (keyboard.width == 0 || keyboard.height == 0) return
            val focusX = location[0] + streamView.x +
                streamView.width * streamView.scaleX * focus.x / context.captureWidth
            keyboard.getLocationOnScreen(location)
            RemoteTextContextPolicy.virtualKeyboardOffset(
                focusX, focusY, rootTop, margin,
                location[0], location[1], location[0] + keyboard.width, location[1] + keyboard.height,
                imeOffset = imeOffset,
            )
        } else imeOffset
        panZoomHandler.setImeOffsetY(offset)
    }

    fun dispose() {
        disposed = true
        clearSession()
        panZoomHandler.onUserTransform = null
        val observer = streamView.rootView.viewTreeObserver
        if (observer.isAlive) observer.removeOnGlobalLayoutListener(this)
        ViewCompat.setOnApplyWindowInsetsListener(streamView, null)
    }

    fun resetSession() {
        if (disposed) return
        activity.runOnUiThread {
            if (disposed) return@runOnUiThread
            clearSession()
        }
    }

    private fun clearSession() {
        generation++
        latestContext = null
        latestRevision = -1L
        latestInsets = null
        autoShownActivationId = 0L
        preferVirtual = false
        if (autoOwned || virtualKeyboard != null) {
            dismissKeyboard()
        } else {
            cancelPendingImeShow()
            finishEditing()
        }
    }
}
