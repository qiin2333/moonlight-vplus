package com.limelight.ui

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limelight.R
import com.limelight.preferences.PreferenceConfiguration.AnalogStickForScrolling

internal class ControllerMouseHud(context: Context, parent: FrameLayout) {
    private data class Hint(
        val fromWheel: Boolean,
        val scrolling: AnalogStickForScrolling,
        val flipFaceButtons: Boolean,
    )

    private val hint = mutableStateOf<Hint?>(null)
    private var pending: Hint? = null
    private var seenGuide = false
    private val dismiss = Runnable { fadeOut() }
    private val view = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        isFocusable = false
        isClickable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        visibility = View.GONE
        setContent { hint.value?.let { Content(it) } }
    }

    init {
        parent.addView(view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
        ))
    }

    fun showFirstUseGuide(fromWheel: Boolean, scrolling: AnalogStickForScrolling, flipFaceButtons: Boolean): Boolean {
        if (seenGuide) return false
        pending = Hint(fromWheel, scrolling, flipFaceButtons)
        if (view.hasWindowFocus()) showPending()
        return true
    }

    fun onWindowFocusChanged(focused: Boolean) {
        if (focused) showPending() else hide()
    }

    fun takePendingGuide(): Boolean {
        if (pending == null) return false
        pending = null
        return true
    }

    fun resetForNewStream() {
        clear()
        seenGuide = false
    }

    fun clear() {
        pending = null
        hide()
    }

    private fun showPending() {
        val next = pending ?: return
        pending = null
        seenGuide = true
        view.removeCallbacks(dismiss)
        view.animate().cancel()
        view.alpha = 1f
        hint.value = next
        view.visibility = View.VISIBLE
        view.bringToFront()
        view.postDelayed(dismiss, 6000L)
    }

    private fun fadeOut() {
        view.animate().alpha(0f).setDuration(220).withEndAction { hide() }.start()
    }

    private fun hide() {
        view.removeCallbacks(dismiss)
        view.animate().cancel()
        view.visibility = View.GONE
        hint.value = null
    }

    @Composable
    private fun Content(hint: Hint) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
            Column(
                modifier = Modifier
                    .background(Brush.horizontalGradient(listOf(Color(0x7A14111D), Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(start = 14.dp, end = 24.dp, top = 14.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                val pointer = when (hint.scrolling) {
                    AnalogStickForScrolling.LEFT -> "R"
                    AnalogStickForScrolling.RIGHT -> "L"
                    AnalogStickForScrolling.NONE -> "L/R"
                }
                KeyHint(pointer, R.string.controller_mouse_hud_move, outlined = true)
                if (hint.scrolling != AnalogStickForScrolling.NONE) {
                    KeyHint(if (hint.scrolling == AnalogStickForScrolling.LEFT) "L" else "R",
                        R.string.controller_mouse_hud_scroll, outlined = true)
                }
                KeyHint(if (hint.flipFaceButtons) "B" else "A", R.string.controller_mouse_hud_left, face = true)
                KeyHint(if (hint.flipFaceButtons) "A" else "B", R.string.controller_mouse_hud_right, face = true)
                KeyHint("RT", R.string.controller_mouse_hud_drag)
                KeyHint("LT", R.string.controller_mouse_hud_precision)
                HudText(
                    if (hint.fromWheel) R.string.controller_mouse_hud_exit_wheel else R.string.controller_mouse_hud_exit_menu,
                    modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                    small = true,
                )
            }
        }
    }

    @Composable
    private fun KeyHint(key: String, @StringRes action: Int, outlined: Boolean = false, face: Boolean = false) {
        val shape = if (outlined || face) CircleShape else RoundedCornerShape(4.dp, 4.dp, 9.dp, 4.dp)
        val width = when {
            face || outlined && key.length == 1 -> 22.dp
            else -> 30.dp
        }
        val keyColor = Color(0xFFFFF8EE)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) {
                val keySize = Modifier.width(width).height(22.dp)
                Box(
                    if (outlined) keySize.border(1.5.dp, keyColor, shape) else keySize.background(keyColor, shape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(key, color = if (outlined) keyColor else Color(0xFF322B35),
                        fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
                }
            }
            HudText(action)
        }
    }

    @Composable
    private fun HudText(@StringRes res: Int, modifier: Modifier = Modifier, small: Boolean = false) {
        Text(
            stringResource(res),
            modifier = modifier,
            style = TextStyle(
                color = Color.White,
                fontSize = if (small) 11.sp else 14.sp,
                fontWeight = if (small) FontWeight.Medium else FontWeight.SemiBold,
                shadow = Shadow(Color(0xFF201827), Offset(0f, 1f), 4f),
            ),
        )
    }
}
