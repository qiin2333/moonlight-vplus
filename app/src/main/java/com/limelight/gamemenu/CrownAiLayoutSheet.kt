package com.limelight.gamemenu

import android.app.Dialog
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.view.SurfaceHolder
import android.view.View
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.limelight.Game
import com.limelight.R
import com.limelight.binding.input.advance_setting.ai.CrownAiDraft
import com.limelight.binding.input.advance_setting.ai.CrownAiEvidence
import com.limelight.binding.input.advance_setting.ai.CrownAiLayout
import com.limelight.binding.input.advance_setting.element.Element
import com.limelight.utils.AppActionSheet
import com.limelight.utils.CrownAiFrameCapture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Owns one interactive draft and one request at a time in the current Game menu. */
internal class CrownAiLayoutSheet(
    private val game: Game,
    private val isMenuOpen: () -> Boolean,
    private val onUseExisting: () -> Unit,
    private val onApplied: (name: String) -> Unit
) : DefaultLifecycleObserver {
    private enum class Step { Check, Consent, Name, Generate, Preview, Binding, Unavailable, Save }

    private val connection = game.conn
    private val preferences = capturePreferences(game)
    private val host = game.computerUuid?.takeIf(String::isNotBlank)
    private val launchName = game.crownAiLaunchName()
    private var dialog: Dialog? = null
    private var job: Job? = null
    private var holder: SurfaceHolder? = null
    private var surfaceRevision = 0
    private var frameRevision = 0
    private var step by mutableStateOf(Step.Check)
    private var error by mutableIntStateOf(0)
    private var frame by mutableStateOf<Bitmap?>(null)
    private var showFrame by mutableStateOf(false)
    private var viewport by mutableStateOf<Viewport?>(null)
    private var draft by mutableStateOf<CrownAiDraft?>(null)
    private var elements by mutableStateOf<List<ContentValues>>(emptyList())
    private var gameName by mutableStateOf(launchName.orEmpty().take(CrownAiLayout.MAX_GAME_NAME_LENGTH))
    private var bindingIndex by mutableIntStateOf(-1)
    private var rememberCapture by mutableStateOf(false)
    private var authorized by mutableStateOf(host != null && preferences.getBoolean(host, false))
    private var rememberGame by mutableStateOf(false)
    private var editingName = false

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) { surfaceRevision++ }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            surfaceRevision++
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) { surfaceRevision++ }
    }

    fun show(): Dialog = AppActionSheet.showCustom(game) { Content() }.also {
        dialog = it
        game.lifecycle.addObserver(this)
    }

    fun start() {
        val conn = connection
        if (conn == null || !isCurrentSession()) {
            step = Step.Unavailable
            return
        }
        job = game.lifecycleScope.launch {
            val available = try {
                conn.supportsCrownAi()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!isCurrentSession()) return@launch
            if (!available) {
                step = Step.Unavailable
                return@launch
            }
            val view = game.activeStreamView
            observeSurface(view?.holder)
            val revision = surfaceRevision
            val bitmap = CrownAiFrameCapture.capture(game, view)
            if (bitmap == null || revision != surfaceRevision || view !== game.activeStreamView ||
                !isCurrentSession()) {
                bitmap?.recycle()
                error = R.string.crown_ai_frame_unavailable
                step = Step.Name
                return@launch
            }
            frame = bitmap
            frameRevision = revision
            if (authorized) generate(useImage = true)
            else step = Step.Consent
        }
    }

    override fun onPause(owner: LifecycleOwner) {
        dialog?.dismiss()
    }

    fun close() {
        job?.cancel()
        job = null
        observeSurface(null)
        frame = null
        game.lifecycle.removeObserver(this)
        dialog = null
    }

    private fun observeSurface(next: SurfaceHolder?) {
        holder?.removeCallback(surfaceCallback)
        holder = next
        next?.addCallback(surfaceCallback)
    }

    private fun isCurrentSession(): Boolean = dialog?.isShowing == true && isMenuOpen() &&
        game.conn === connection && game.connected && game.isCrownFeatureEnabled &&
        !game.isFinishing && !game.isDestroyed && !game.isApplyingDisplaySettings &&
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !game.isInPictureInPictureMode)

    private fun canUseFrame(): Boolean = frame != null && frameRevision == surfaceRevision &&
        holder === game.activeStreamView?.holder && holder?.surface?.isValid == true

    private fun allowCapture() {
        if (step != Step.Consent || !isCurrentSession()) return
        if (canUseFrame() && rememberCapture && host != null) {
            preferences.edit { putBoolean(host, true) }
            authorized = true
        }
        generate(useImage = true)
    }

    private fun revokeCapture() {
        if (host != null) preferences.edit { remove(host) }
        authorized = false
        rememberCapture = false
    }

    @Suppress("DEPRECATION")
    private fun languageTag(): String {
        val config = game.resources.configuration
        return (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) config.locales[0] else config.locale)
            .toLanguageTag()
    }

    private fun generate(useImage: Boolean) {
        val ready = if (useImage) step == Step.Check || step == Step.Consent else step == Step.Name
        if (!ready || !isCurrentSession()) return
        val conn = connection ?: return
        if (useImage && !canUseFrame()) {
            step = Step.Name
            error = R.string.crown_ai_frame_unavailable
            return
        }
        val image = if (useImage) frame else null
        val hint = gameName.trim().takeIf(String::isNotEmpty)
        step = Step.Generate
        error = 0
        job = game.lifecycleScope.launch {
            val result = try {
                val dataUri = if (image == null) null else CrownAiFrameCapture.encode(image)
                if (!isCurrentSession()) return@launch
                if (image != null && (dataUri == null || !canUseFrame())) {
                    error = R.string.crown_ai_frame_unavailable
                    step = Step.Name
                    return@launch
                }
                val response = conn.requestCrownAi(CrownAiLayout.request(languageTag(), hint, dataUri))
                withContext(Dispatchers.Default) {
                    CrownAiLayout.parse(response, hasImage = image != null)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = if (useImage) R.string.crown_ai_image_failed else R.string.crown_ai_text_failed
                step = Step.Name
                return@launch
            }
            if (!isCurrentSession()) {
                dialog?.dismiss()
                return@launch
            }
            if (useImage && !canUseFrame()) {
                error = R.string.crown_ai_frame_unavailable
                step = Step.Name
                return@launch
            }
            if (result.controls.isEmpty()) {
                error = R.string.crown_ai_unknown_game
                step = Step.Name
                return@launch
            }
            val area = Viewport.read(game)
            if (area == null || !updateDraft(result, area)) {
                error = R.string.crown_ai_layout_failed
                step = Step.Name
                return@launch
            }
            showFrame = useImage && area.video != null
            rememberGame = false
            editingName = false
            step = Step.Preview
        }
    }

    private fun updateDraft(value: CrownAiDraft, area: Viewport): Boolean {
        val rows = try {
            CrownAiLayout.compile(value, area.touch, area.density, area.video)
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (rows.isEmpty()) return false
        draft = value
        viewport = area
        elements = rows
        return true
    }

    private fun editBinding(binding: String) {
        if (step != Step.Binding) return
        val current = draft ?: return
        val area = viewport ?: return
        if (binding !in CrownAiLayout.availableBindings(current.controls, bindingIndex)) return
        val controls = current.controls.toMutableList()
        val old = controls[bindingIndex]
        controls[bindingIndex] = old.copy(binding = binding, evidence = CrownAiEvidence.EDITED, cue = null)
        if (updateDraft(current.copy(controls = controls), area)) {
            error = 0
            step = Step.Preview
        } else {
            error = R.string.crown_ai_layout_failed
        }
    }

    private fun openBinding(index: Int) {
        bindingIndex = index
        error = 0
        step = Step.Binding
    }

    private fun save() {
        val current = draft ?: return
        val manager = game.controllerManager ?: return
        val configController = manager.pageConfigController ?: return
        val database = manager.superConfigDatabaseHelper ?: return
        if (step != Step.Preview || !isCurrentSession()) return
        val area = Viewport.read(game)
        if (area == null) {
            error = R.string.crown_ai_layout_failed
            return
        }
        if (viewport != area || (showFrame && !canUseFrame())) {
            val hasCurrentFrame = showFrame && canUseFrame()
            showFrame = hasCurrentFrame && area.video != null
            val reflowed = if (hasCurrentFrame) current else current.copy(avoidRegions = emptyList())
            error = if (updateDraft(reflowed, area)) {
                R.string.crown_ai_layout_reflowed
            } else {
                R.string.crown_ai_layout_failed
            }
            return
        }
        val name = current.gameName ?: gameName.trim().ifEmpty { game.getString(R.string.crown_ai_default_name) }
        val previous = configController.currentConfigId
        val rows = elements
        step = Step.Save
        dialog?.setCancelable(false)
        job = game.lifecycleScope.launch {
            val id = withContext(Dispatchers.IO) { database.createGeneratedConfig(name, rows) }
            if (id == null) {
                dialog?.setCancelable(true)
                error = R.string.crown_ai_save_failed
                step = Step.Preview
                return@launch
            }
            if (!isCurrentSession() || viewport != Viewport.read(game) ||
                (showFrame && !canUseFrame()) ||
                !configController.switchToSessionConfig(id)) {
                Toast.makeText(game, R.string.crown_ai_saved_only, Toast.LENGTH_LONG).show()
                dialog?.dismiss()
                return@launch
            }
            game.onCrownAiProfileApplied(id, previous, rememberGame)
            dialog?.dismiss()
            onApplied(name)
        }
    }

    fun handleBack(): Boolean = when (step) {
        Step.Binding -> { error = 0; step = Step.Preview; true }
        Step.Name -> if (editingName && draft != null) {
            gameName = draft?.gameName.orEmpty()
            editingName = false
            error = 0
            step = Step.Preview
            true
        } else false
        Step.Save -> true
        else -> false
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Content() {
        val page = step
        AppActionSheet.ActionSheetContainer {
            AppActionSheet.ActionSheetHeader(stringResource(R.string.crown_ai_title), null, false)
            Column(
                modifier = Modifier.fillMaxWidth()
                    .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.72f).dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (error != 0) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                when (page) {
                    Step.Check, Step.Generate, Step.Save -> {
                        Text(stringResource(when (page) {
                            Step.Check -> R.string.crown_ai_checking
                            Step.Save -> R.string.crown_ai_saving
                            else -> R.string.crown_ai_generating
                        }))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Step.Consent -> {
                        frame?.let {
                            Image(bitmap = remember(it) { it.asImageBitmap() },
                                contentDescription = stringResource(R.string.crown_ai_current_frame),
                                modifier = Modifier.fillMaxWidth().heightIn(max = 148.dp),
                                contentScale = ContentScale.Fit)
                        }
                        Text(stringResource(R.string.crown_ai_consent))
                        if (host != null) Choice(R.string.crown_ai_remember_capture, rememberCapture) {
                            rememberCapture = !rememberCapture
                        }
                    }
                    Step.Name -> {
                        OutlinedTextField(
                            value = gameName, onValueChange = { gameName = it.take(CrownAiLayout.MAX_GAME_NAME_LENGTH) },
                            label = { Text(stringResource(R.string.crown_ai_game_name)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Step.Preview -> DraftPreview()
                    Step.Binding -> BindingPicker()
                    Step.Unavailable -> Text(stringResource(R.string.crown_ai_unavailable))
                }
                if (authorized && page in listOf(Step.Name, Step.Preview, Step.Unavailable)) {
                    AppActionSheet.ActionSheetFooterAction(
                        stringResource(R.string.crown_ai_revoke_capture), ::revokeCapture, compact = true
                    )
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.End,
                verticalArrangement = Arrangement.Center
            ) {
                when (page) {
                    Step.Consent -> {
                        Button(R.string.crown_ai_text_only) { step = Step.Name }
                        Button(R.string.crown_ai_send_frame, primary = true, onClick = ::allowCapture)
                    }
                    Step.Name -> {
                        Button(android.R.string.cancel) { if (!handleBack()) dialog?.dismiss() }
                        Button(R.string.crown_ai_generate, primary = true, enabled = gameName.isNotBlank()) {
                            generate(useImage = false)
                        }
                    }
                    Step.Preview -> {
                        Button(R.string.crown_ai_change_game) {
                            gameName = draft?.gameName ?: gameName
                            editingName = true
                            error = 0
                            step = Step.Name
                        }
                        Button(R.string.crown_ai_apply, primary = true, onClick = ::save)
                    }
                    Step.Binding -> Button(android.R.string.cancel) { handleBack() }
                    Step.Unavailable -> Button(R.string.game_menu_configure_settings, primary = true) {
                        dialog?.dismiss()
                        onUseExisting()
                    }
                    Step.Save -> Unit
                    else -> Button(android.R.string.cancel) { dialog?.dismiss() }
                }
            }
        }
    }

    @Composable
    private fun DraftPreview() {
        val current = draft ?: return
        Text(current.gameName ?: gameName, style = MaterialTheme.typography.titleMedium)
        viewport?.let { PreviewCanvas(it, if (showFrame) frame else null, elements, current) }
        current.controls.forEachIndexed { index, control ->
            val evidence = when (control.evidence) {
                CrownAiEvidence.OBSERVED -> R.string.crown_ai_evidence_observed
                CrownAiEvidence.SUGGESTED -> R.string.crown_ai_evidence_suggested
                CrownAiEvidence.EDITED -> R.string.crown_ai_evidence_edited
            }
            val description = control.cue?.takeIf { control.evidence == CrownAiEvidence.OBSERVED }?.let {
                stringResource(R.string.crown_ai_evidence_cue, it)
            } ?: stringResource(evidence)
            AppActionSheet.ActionSheetRow(
                action = AppActionSheet.Action(index, control.label, description,
                    opensSubmenu = true, trailingText = bindingLabel(control.binding)),
                onAction = { openBinding(index) }
            )
        }
        if (game.crownAiLaunchName() != null) Choice(R.string.crown_ai_remember_game, rememberGame) {
            rememberGame = !rememberGame
        }
    }

    @Composable
    private fun BindingPicker() {
        val controls = draft?.controls ?: return
        val control = controls.getOrNull(bindingIndex) ?: return
        val available = remember(controls, bindingIndex) {
            CrownAiLayout.availableBindings(controls, bindingIndex)
        }
        Text(stringResource(R.string.crown_ai_edit_binding, control.label))
        LazyVerticalGrid(
            columns = GridCells.Adaptive(88.dp),
            modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(vertical = 4.dp)
        ) {
            items(available, key = { it }) { binding ->
                AppActionSheet.ActionSheetFooterAction(
                    label = bindingLabel(binding), onClick = { editBinding(binding) },
                    primary = binding == control.binding, compact = true
                )
            }
        }
    }

    @Composable
    private fun Choice(label: Int, value: Boolean, onClick: () -> Unit) {
        AppActionSheet.ActionSheetRow(
            AppActionSheet.Action(label, stringResource(label), checked = value),
            onAction = { onClick() }, multiChoice = true
        )
    }

    @Composable
    private fun Button(label: Int, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
        AppActionSheet.ActionSheetFooterAction(
            stringResource(label), onClick, enabled = enabled, primary = primary
        )
    }

    @Composable
    private fun bindingLabel(binding: String): String = when (binding) {
        "MouseLeft" -> stringResource(R.string.crown_ai_mouse_left)
        "MouseMiddle" -> stringResource(R.string.crown_ai_mouse_middle)
        "MouseRight" -> stringResource(R.string.crown_ai_mouse_right)
        "LeftStick" -> stringResource(R.string.crown_ai_left_stick)
        "RightStick" -> stringResource(R.string.crown_ai_right_stick)
        else -> binding
    }

    @Composable
    private fun PreviewCanvas(area: Viewport, bitmap: Bitmap?, rows: List<ContentValues>, model: CrownAiDraft) {
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val ratio = area.width.toFloat() / area.height
            val width = minOf(maxWidth, 168.dp * ratio)
            val height = width / ratio
            val scale = width.value / area.width
            val shape = RoundedCornerShape(8.dp)
            Box(Modifier.size(width, height).background(MaterialTheme.colorScheme.surfaceVariant, shape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape).clipToBounds()) {
                if (bitmap != null && area.video != null) {
                    val video = area.video
                    Image(remember(bitmap) { bitmap.asImageBitmap() }, contentDescription = null,
                        modifier = Modifier.absoluteOffset((video.left * scale).dp, (video.top * scale).dp)
                            .requiredSize((video.width() * scale).dp, (video.height() * scale).dp),
                        contentScale = ContentScale.FillBounds)
                }
                rows.forEachIndexed { index, row ->
                    val w = row.getAsInteger(Element.COLUMN_INT_ELEMENT_WIDTH) ?: return@forEachIndexed
                    val h = row.getAsInteger(Element.COLUMN_INT_ELEMENT_HEIGHT) ?: return@forEachIndexed
                    val x = row.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_X) ?: return@forEachIndexed
                    val y = row.getAsInteger(Element.COLUMN_INT_ELEMENT_CENTRAL_Y) ?: return@forEachIndexed
                    val control = model.controls.getOrNull(index) ?: return@forEachIndexed
                    Box(
                        Modifier.absoluteOffset(((x - w / 2f) * scale).dp, ((y - h / 2f) * scale).dp)
                            .size((w * scale).dp, (h * scale).dp)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), shape)
                            .border(1.dp, MaterialTheme.colorScheme.primary, shape)
                            .clickable { openBinding(index) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(bindingLabel(control.binding),
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Clip)
                    }
                }
            }
        }
    }

    private data class Viewport(
        val width: Int, val height: Int, val density: Float, val touch: Rect, val video: Rect?
    ) {
        companion object {
            fun read(game: Game): Viewport? {
                val layer = game.findViewById<View>(R.id.layer_2_element) ?: return null
                if (layer.width <= 0 || layer.height <= 0) return null
                val insets = ViewCompat.getRootWindowInsets(layer)?.getInsets(
                    WindowInsetsCompat.Type.systemGestures() or WindowInsetsCompat.Type.displayCutout()
                )
                val touch = Rect(insets?.left ?: 0, insets?.top ?: 0,
                    layer.width - (insets?.right ?: 0), layer.height - (insets?.bottom ?: 0))
                if (touch.isEmpty) return null
                val video = game.activeStreamView?.takeIf { it === game.streamView }?.let { view ->
                    val base = IntArray(2).also(layer::getLocationInWindow)
                    val position = IntArray(2).also(view::getLocationInWindow)
                    val left = position[0] - base[0]
                    val top = position[1] - base[1]
                    Rect(
                        left, top,
                        left + (view.width * view.scaleX).roundToInt(),
                        top + (view.height * view.scaleY).roundToInt()
                    ).takeUnless(Rect::isEmpty)
                }
                return Viewport(layer.width, layer.height, layer.resources.displayMetrics.density, touch, video)
            }
        }
    }

    companion object {
        private fun capturePreferences(game: Game) =
            game.getSharedPreferences("crown_ai_capture", Context.MODE_PRIVATE)

        fun hasFramePermission(game: Game): Boolean =
            game.computerUuid?.let { capturePreferences(game).getBoolean(it, false) } == true

        fun clearFramePermission(game: Game) {
            game.computerUuid?.let { host -> capturePreferences(game).edit { remove(host) } }
        }
    }
}
