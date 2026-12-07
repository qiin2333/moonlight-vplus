package com.limelight.grid

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import android.widget.GridView
import com.limelight.R
import com.limelight.ui.isMenuConfirmKey

/** Keeps GridView's row selection and adds a second action inside each host card. */
class PcGridView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.gridViewStyle
) : GridView(context, attrs, defStyleAttr) {
    // Focusable descendants would disable GridView's own item click and long-click handling.
    private var avatarRowId: Long? = null
    private var highlightedAvatar: View? = null
    private var avatarConfirm: KeyPress? = null
    private var confirmRowId: Long? = null
    private var avatarDirection: KeyPress? = null

    private data class KeyPress(val deviceId: Int, val keyCode: Int, val downTime: Long) {
        constructor(event: KeyEvent) : this(event.deviceId, event.keyCode, event.downTime)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return super.dispatchKeyEvent(event)
        }
        val press = KeyPress(event)
        if (avatarDirection == press) {
            if (action == KeyEvent.ACTION_UP) avatarDirection = null
            return true
        }
        if (avatarConfirm == press) {
            if (action == KeyEvent.ACTION_UP) {
                val row = confirmRowId
                avatarConfirm = null
                confirmRowId = null
                updateHighlight()
                // Revalidate after refresh or a focus change while confirm was held.
                if (!event.isCanceled && row != null && row == avatarRowId && row == selectedItemId) {
                    selectedAvatar()?.performClick()
                }
            }
            return true
        }

        if (event.hasNoModifiers()) {
            val towardsAvatar = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                KeyEvent.KEYCODE_DPAD_LEFT
            } else {
                KeyEvent.KEYCODE_DPAD_RIGHT
            }
            val towardsCard = if (towardsAvatar == KeyEvent.KEYCODE_DPAD_RIGHT) {
                KeyEvent.KEYCODE_DPAD_LEFT
            } else {
                KeyEvent.KEYCODE_DPAD_RIGHT
            }
            val avatar = selectedAvatar()
            if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !isPressed && avatar != null &&
                ((avatarRowId == null && event.keyCode == towardsAvatar) ||
                    (avatarRowId != null && event.keyCode == towardsCard))) {
                avatarDirection = press
                selectAvatar(if (avatarRowId == null) selectedItemId else null)
                playSoundEffect(if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    SoundEffectConstants.NAVIGATION_RIGHT
                } else {
                    SoundEffectConstants.NAVIGATION_LEFT
                })
                return true
            }

            if (isMenuConfirmKey(event.keyCode)) {
                if (avatarRowId != null) {
                    if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && avatar != null) {
                        avatarConfirm = press
                        confirmRowId = avatarRowId
                        updateHighlight()
                    }
                    return true
                }
                if (event.keyCode == KeyEvent.KEYCODE_BUTTON_A || event.keyCode == KeyEvent.KEYCODE_SPACE) {
                    // Keep the same card click and long-press behavior as the remote's confirm key.
                    return super.dispatchKeyEvent(KeyEvent(
                        event.downTime, event.eventTime, action, KeyEvent.KEYCODE_DPAD_CENTER,
                        event.repeatCount, event.metaState, event.deviceId, event.scanCode,
                        event.flags, event.source
                    ))
                }
            }
        }
        // A diagonal digital pad still moves along just one axis.
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP_LEFT, KeyEvent.KEYCODE_DPAD_UP_RIGHT -> KeyEvent.KEYCODE_DPAD_UP
            KeyEvent.KEYCODE_DPAD_DOWN_LEFT, KeyEvent.KEYCODE_DPAD_DOWN_RIGHT -> KeyEvent.KEYCODE_DPAD_DOWN
            else -> return super.dispatchKeyEvent(event)
        }
        return super.dispatchKeyEvent(KeyEvent(
            event.downTime, event.eventTime, action, direction, event.repeatCount,
            event.metaState, event.deviceId, event.scanCode, event.flags, event.source
        ))
    }

    override fun layoutChildren() {
        super.layoutChildren()
        if (avatarRowId != null && avatarRowId != selectedItemId) selectAvatar(null)
        else updateHighlight()
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) selectAvatar(null)
        else updateHighlight()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            avatarConfirm = null
            confirmRowId = null
            avatarDirection = null
        }
        updateHighlight()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) selectAvatar(null)
        return super.dispatchTouchEvent(event)
    }

    private fun selectAvatar(rowId: Long?) {
        avatarRowId = rowId
        confirmRowId = null
        updateHighlight()
    }

    private fun selectedAvatar(): View? {
        if (!isFocused || isInTouchMode) return null
        val row = selectedView ?: return null
        if (row.getTag(R.id.grid_avatar_highlight) != selectedItemId) return null
        // The model can already be sorted while the old set of views is still on screen.
        if (adapter?.getItemId(selectedItemPosition) != selectedItemId) return null
        return row.findViewById<View>(R.id.grid_image)?.takeIf { it.isClickable }
    }

    private fun updateHighlight() {
        val highlight = if (hasWindowFocus() && avatarRowId != null && avatarRowId == selectedItemId &&
            selectedAvatar() != null) selectedView?.findViewById<View>(R.id.grid_avatar_highlight) else null
        if (highlightedAvatar !== highlight) {
            highlightedAvatar?.isActivated = false
            highlightedAvatar?.isPressed = false
            highlightedAvatar = highlight
        }
        highlight?.isActivated = true
        highlight?.isPressed = confirmRowId != null
    }
}
