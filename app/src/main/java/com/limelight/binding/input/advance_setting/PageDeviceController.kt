package com.limelight.binding.input.advance_setting

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.Toast
import com.limelight.Game
import com.limelight.R
import com.limelight.binding.input.advance_setting.config.PageConfigController
import com.limelight.binding.input.advance_setting.element.CrownBindingActions
import com.limelight.binding.input.advance_setting.element.CrownContexts
import com.limelight.binding.input.advance_setting.element.CrownUnifiedActionPicker

class PageDeviceController(
    private val context: Context,
    private val controllerManager: ControllerManager
) {
    fun interface DeviceCallBack {
        fun OnKeyClick(key: TextView)
    }

    // Keep the original localized key names without pushing another inspector page.
    private val devicePage by lazy { LayoutInflater.from(context).inflate(R.layout.page_device, null) }

    fun open(
        deviceCallBack: DeviceCallBack,
        keyboardVisible: Int,
        mouseVisible: Int,
        gamepadVisible: Int,
        initialTag: String? = null,
        allowMacro: Boolean = true,
        onDismiss: () -> Unit = {},
        allowLayerActions: Boolean = true
    ) {
        val host = controllerManager.advanceSettingView ?: return onDismiss()
        val sourceId = controllerManager.pageConfigController!!.currentConfigId
        fun deliver(value: String, label: String) {
            if (controllerManager.pageConfigController!!.currentConfigId != sourceId) return
            deviceCallBack.OnKeyClick(TextView(context).apply { tag = value; text = label })
        }
        var choosingProfile = false
        val keyLayers = if (allowLayerActions) {
            controllerManager.elementController?.contexts?.let { session ->
                val set = session.model.sets.firstOrNull { it.id == session.setId }
                    ?: session.model.sets.firstOrNull()
                set?.layers.orEmpty().map { it.id to it.name }
            }.orEmpty()
        } else {
            emptyList()
        }
        CrownUnifiedActionPicker.show(
            host, initialTag = initialTag,
            keyboardVisible = keyboardVisible == View.VISIBLE,
            mouseVisible = mouseVisible == View.VISIBLE,
            gamepadVisible = gamepadVisible == View.VISIBLE,
            allowMacro = allowMacro,
            keyLayers = keyLayers,
            resolveKeyLabel = ::getKeyNameByValue,
            onSelected = { tag, label ->
                if (tag == "DCS") {
                    choosingProfile = true
                    chooseDirectConfig(sourceId, ::deliver, onDismiss)
                } else {
                    deliver(tag, label)
                }
            },
            onDismiss = { if (!choosingProfile) onDismiss() }
        )
    }

    fun getKeyNameByValue(value: String?): String {
        if (value.isNullOrEmpty() || value == "null" || CrownBindingActions.isRetiredLayerTag(value)) {
            return context.getString(R.string.empty_value)
        }
        if (value.startsWith(CrownBindingActions.MACRO_PREFIX)) {
            val macro = CrownBindingActions.parseMacro(value)
            return if (macro.isValid) context.getString(R.string.crown_binding_macro_label, macro.steps.size)
            else context.getString(R.string.empty_value)
        }
        if (value.startsWith(DirectConfigAction.PREFIX)) {
            val id = DirectConfigAction.parse(value)
            val database = controllerManager.superConfigDatabaseHelper!!
            val name = id?.takeIf { it in database.queryAllConfigIds() }?.let {
                database.queryConfigAttribute(it, PageConfigController.COLUMN_STRING_CONFIG_NAME, null) as? String
            }
            return when {
                name == null -> context.getString(R.string.crown_direct_config_unavailable)
                id == controllerManager.pageConfigController!!.currentConfigId ->
                    context.getString(R.string.crown_direct_config_self)
                else -> context.getString(R.string.crown_direct_config_target, name)
            }
        }
        CrownContexts.parseLayerAction(value)?.let { action ->
            val session = controllerManager.elementController?.contexts
            val layerName = if (action.layerId.isEmpty()) {
                context.getString(R.string.crown_ctx_base_layer)
            } else {
                session?.model?.sets?.firstOrNull { it.id == session.setId }
                    ?.layers?.firstOrNull { it.id == action.layerId }?.name
                    ?: action.layerId
            }
            val verb = when (action.prefix) {
                "@hold:" -> context.getString(R.string.crown_ctx_action_hold)
                "@toggle:" -> context.getString(R.string.crown_ctx_action_toggle)
                "@switch:" -> context.getString(R.string.crown_ctx_action_switch_verb)
                else -> context.getString(R.string.crown_ctx_layer_kind)
            }
            val baseText = context.getString(R.string.crown_ctx_action_layer_label_fmt, verb, layerName)
            val keyTag = action.keyTag
            return if (keyTag != null) "$baseText + ${getKeyNameByValue(keyTag)}" else baseText
        }
        return (devicePage.findViewWithTag<View>(value) as? TextView)?.text?.toString() ?: value
    }

    private fun chooseDirectConfig(sourceId: Long, deliver: (String, String) -> Unit, onDismiss: () -> Unit) {
        val config = controllerManager.pageConfigController!!
        val ids = config.directSwitchTargetIds
        if (ids.isEmpty()) {
            Toast.makeText(context, R.string.crown_direct_config_no_other, Toast.LENGTH_SHORT).show()
            return onDismiss()
        }
        val choices = CrownConfigChoiceFactory.create(controllerManager.superConfigDatabaseHelper!!, ids, sourceId)
        val onSelected = { choice: CrownConfigChoice ->
            if (choice.configId != sourceId && choice.configId in config.directSwitchTargetIds) {
                val tag = DirectConfigAction.encode(choice.configId)
                deliver(tag, getKeyNameByValue(tag))
            }
        }
        if (context is Game) {
            context.showCrownConfigPicker(choices, onSelected, onDismiss)
        } else {
            CrownConfigPickerDialog(context, choices, { emptyList<Pair<Float, Float>>() to 0f }, {}, onSelected)
                .apply { setOnDismissListener { onDismiss() } }.show()
        }
    }
}
