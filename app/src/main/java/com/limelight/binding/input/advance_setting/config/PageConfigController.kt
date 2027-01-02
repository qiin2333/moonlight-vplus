package com.limelight.binding.input.advance_setting.config

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.preference.PreferenceManager
import android.database.sqlite.SQLiteException
import android.util.Log
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.edit
import com.limelight.utils.AppDialogStyler
import com.limelight.utils.AppSwitchStyle

import com.limelight.Game // 确保导入 Game 类
import com.limelight.R
import com.limelight.binding.input.advance_setting.ControllerManager
import com.limelight.binding.input.advance_setting.CrownConfigChoiceFactory
import com.limelight.binding.input.advance_setting.CrownConfigChoice
import com.limelight.binding.input.advance_setting.CrownThumbnailView
import com.limelight.binding.input.advance_setting.element.DigitalMovableButton
import com.limelight.binding.input.advance_setting.share.CrownProfileSchema
import com.limelight.binding.input.advance_setting.share.CrownProfileSchema.pointerPreferenceKey
import com.limelight.utils.ConfigurationSyncScheduler
import com.limelight.binding.input.advance_setting.share.CrownProfileShareManager
import com.limelight.binding.input.advance_setting.superpage.NumberSeekbar
import com.limelight.binding.input.advance_setting.superpage.SuperPageLayout

import java.util.ArrayList

class PageConfigController(private val controllerManager: ControllerManager, private val context: Context) {

    private var pageConfig: SuperPageLayout
    var currentConfigId: Long = 0L
    var sessionConfigId: Long? = null
        private set
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private var selectedProfileName: TextView
    private var selectedProfileSummary: TextView
    private var selectedProfileThumbnail: CrownThumbnailView
    private var enhancedTouchLayout: LinearLayout

    private var configIds: MutableList<Long> = ArrayList()
    private var configNames: MutableList<String> = ArrayList()

    init {
        pageConfig = LayoutInflater.from(context).inflate(R.layout.page_config, null) as SuperPageLayout
        enhancedTouchLayout = pageConfig.findViewById(R.id.enhanced_touch_layout)
        selectedProfileName = pageConfig.findViewById(R.id.config_selected_profile_name)
        selectedProfileSummary = pageConfig.findViewById(R.id.config_selected_profile_summary)
        selectedProfileThumbnail = pageConfig.findViewById(R.id.config_selected_profile_thumbnail)
        (pageConfig.findViewById<View>(R.id.crown_page_title_text) as TextView)
            .setText(R.string.layout_page_super_menu_text_899a4)

        pageConfig.findViewById<View>(R.id.config_profile_picker).setOnClickListener { openConfigPicker() }
        bindConfigSegments()

        pageConfig.findViewById<View>(R.id.add_config_button).setOnClickListener { openProfileNameDialog() }
        pageConfig.findViewById<View>(R.id.rename_config_button).setOnClickListener {
            if (currentConfigId != 0L) openProfileNameDialog(currentConfigId)
        }
        //删除布局按钮
        pageConfig.findViewById<View>(R.id.delete_config_button).setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View) {
                val pageWindow = LayoutInflater.from(context).inflate(R.layout.page_window, null) as SuperPageLayout
                val title = pageWindow.findViewById<TextView>(R.id.window_title)
                val titleString = context.getString(R.string.crown_delete_prefix) + configNames[configIds.indexOf(currentConfigId)]
                title.text = getCrownDialogTitle(titleString)
                pageWindow.findViewById<View>(R.id.window_edittext).visibility = View.GONE
                //窗口确认按钮
                pageWindow.findViewById<View>(R.id.window_confirm).setOnClickListener(object : View.OnClickListener {
                    override fun onClick(v: View) {
                        if (currentConfigId == 0L) {
                            controllerManager.superPagesController!!.returnToPreviousPage(pageWindow)
                            return
                        }
                        controllerManager.superConfigDatabaseHelper!!.deleteConfig(currentConfigId)
                        replaceLocalProfile(preferences, currentConfigId, null)
                        sessionConfigId = null
                        loadAllConfigToSpinner()
                        loadCurrentConfig()
                        controllerManager.superPagesController!!.returnToPreviousPage(pageWindow)
                    }
                })
                //窗口取消按钮
                pageWindow.findViewById<View>(R.id.window_cancel).setOnClickListener(object : View.OnClickListener {
                    override fun onClick(v: View) {
                        controllerManager.superPagesController!!.returnToPreviousPage(pageWindow)
                    }
                })
                controllerManager.superPagesController!!.openNewPage(pageWindow, fitToViewport = true)
            }
        })

        // 退出王冠配置按钮
        pageConfig.findViewById<View>(R.id.exit_crown_config_button).setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View) {
                // 一次性模式（NO_MENU_LOCKED）退出后回到游戏菜单，否则保持王冠模式
                if ((context as Game).getCurrentBackKeyMenuMode() === Game.BackKeyMenuMode.NO_MENU_LOCKED) {
                    (context as Game).setcurrentBackKeyMenu(Game.BackKeyMenuMode.GAME_MENU)
                } else {
                    (context as Game).setcurrentBackKeyMenu(Game.BackKeyMenuMode.CROWN_MODE)
                }

                // 关闭当前的高级设置页面，相当于按返回键
                controllerManager.superPagesController!!.returnOperation()
            }
        })
    }

    private fun getCrownDialogTitle(titleResId: Int): String {
        return "♛ " + context.getString(titleResId)
    }

    private fun getCrownDialogTitle(title: String): String {
        return "♛ " + title
    }

    fun initConfig() {
        loadAllConfigToSpinner()
        loadCurrentConfig()
    }

    private fun loadAllConfigToSpinner() {
        configIds = controllerManager.superConfigDatabaseHelper!!.queryAllConfigIds()
        //判断是否有default布局
        if (!configIds.contains(0L)) {
            val contentValues = ContentValues()
            contentValues.put(COLUMN_LONG_CONFIG_ID, 0L)
            contentValues.put(COLUMN_STRING_CONFIG_NAME, "default")
            //保存到数据库中
            controllerManager.superConfigDatabaseHelper!!.insertConfig(contentValues)
            configIds = controllerManager.superConfigDatabaseHelper!!.queryAllConfigIds()
        }
        configNames.clear()
        for (configId in configIds) {
            val name = controllerManager.superConfigDatabaseHelper!!.queryConfigAttribute(configId, COLUMN_STRING_CONFIG_NAME, "default") as String
            configNames.add(name)
        }
    }

    private fun bindConfigSegments() {
        pageConfig.findViewById<View>(R.id.crown_config_segment_layout)
            .setOnClickListener { showConfigSection(CONFIG_SECTION_LAYOUT) }
        pageConfig.findViewById<View>(R.id.crown_config_segment_touch)
            .setOnClickListener { showConfigSection(CONFIG_SECTION_TOUCH) }
        pageConfig.findViewById<View>(R.id.crown_config_segment_feedback)
            .setOnClickListener { showConfigSection(CONFIG_SECTION_FEEDBACK) }
    }

    private fun showConfigSection(section: Int) {
        val layoutTab = pageConfig.findViewById<TextView>(R.id.crown_config_segment_layout)
        val touchTab = pageConfig.findViewById<TextView>(R.id.crown_config_segment_touch)
        val feedbackTab = pageConfig.findViewById<TextView>(R.id.crown_config_segment_feedback)
        val primaryText = androidx.core.content.ContextCompat.getColor(context, R.color.crown_text_primary)
        val secondaryText = androidx.core.content.ContextCompat.getColor(context, R.color.crown_text_secondary)
        layoutTab.setBackgroundResource(if (section == CONFIG_SECTION_LAYOUT)
            R.drawable.crown_segment_selected_bg else R.drawable.crown_segment_unselected_bg)
        layoutTab.setTextColor(if (section == CONFIG_SECTION_LAYOUT) primaryText else secondaryText)
        touchTab.setBackgroundResource(if (section == CONFIG_SECTION_TOUCH)
            R.drawable.crown_segment_selected_bg else R.drawable.crown_segment_unselected_bg)
        touchTab.setTextColor(if (section == CONFIG_SECTION_TOUCH) primaryText else secondaryText)
        feedbackTab.setBackgroundResource(if (section == CONFIG_SECTION_FEEDBACK)
            R.drawable.crown_segment_selected_bg else R.drawable.crown_segment_unselected_bg)
        feedbackTab.setTextColor(if (section == CONFIG_SECTION_FEEDBACK) primaryText else secondaryText)

        val showTouch = section == CONFIG_SECTION_TOUCH
        val showFeedback = section == CONFIG_SECTION_FEEDBACK
        pageConfig.findViewById<View>(R.id.crown_config_touch_title)
            .setVisibility(if (showTouch) View.VISIBLE else View.GONE)
        pageConfig.findViewById<View>(R.id.crown_config_touch_section)
            .setVisibility(if (showTouch) View.VISIBLE else View.GONE)
        pageConfig.findViewById<View>(R.id.crown_config_layout_section)
            .setVisibility(if (section == CONFIG_SECTION_LAYOUT) View.VISIBLE else View.GONE)
        pageConfig.findViewById<View>(R.id.crown_config_feedback_title)
            .setVisibility(if (showFeedback) View.VISIBLE else View.GONE)
        pageConfig.findViewById<View>(R.id.crown_config_feedback_section)
            .setVisibility(if (showFeedback) View.VISIBLE else View.GONE)
    }

    private fun openConfigPicker() {
        if (configIds.isEmpty()) return
        if (context !is Game) return

        // Keep the currently active profile at the top, show its real layout
        // thumbnail, and let the shared Crown picker handle touch and controller
        // focus consistently with the in-stream direct-switch action.
        val choices = CrownConfigChoiceFactory.create(
            controllerManager.superConfigDatabaseHelper!!, configIds, currentConfigId)
        (context as Game).showCrownConfigPicker(choices, { choice ->
            if (!choice.isSelectable || choice.configId == currentConfigId) {
                return@showCrownConfigPicker
            }
            switchDirectlyToConfig(choice.configId)
        }, { })
    }

    fun switchDirectlyToConfig(targetId: Long) {
        // A deleted binding disables only this action. Never select by name or fall back.
        if (currentConfigId == targetId || !controllerManager.superConfigDatabaseHelper!!.configExists(targetId)) {
            return
        }
        sessionConfigId = null
        preferences.edit().putLong(CURRENT_CONFIG_KEY, targetId).apply()
        initConfig()
    }

    /** Select for this Game only. A manual profile switch still changes the user's default. */
    fun switchToSessionConfig(targetId: Long): Boolean {
        loadAllConfigToSpinner()
        if (targetId !in configIds) return false
        sessionConfigId = targetId
        if (currentConfigId != targetId) loadCurrentConfig()
        return currentConfigId == targetId
    }

    /** Returns the effective touch state of the currently selected Crown profile. */
    fun isTouchEnabled(): Boolean {
        return java.lang.Boolean.parseBoolean(controllerManager.superConfigDatabaseHelper!!
            .queryConfigAttribute(currentConfigId, COLUMN_BOOLEAN_TOUCH_ENABLE, true.toString()) as String?)
    }

    /** Toggles the current profile and applies the result immediately. */
    fun toggleTouchEnabled(): Boolean {
        val enabled = !isTouchEnabled()
        val contentValues = ContentValues()
        contentValues.put(COLUMN_BOOLEAN_TOUCH_ENABLE, enabled.toString())
        controllerManager.superConfigDatabaseHelper!!.updateConfig(currentConfigId, contentValues)
        // Refresh both the settings switch and the runtime state from the saved profile value.
        loadMouseEnable()
        return enabled
    }

    fun isVibrationEnabled(): Boolean {
        return isBooleanConfigEnabled(COLUMN_BOOLEAN_GAME_VIBRATOR)
            || isBooleanConfigEnabled(COLUMN_BOOLEAN_BUTTON_VIBRATOR)
    }

    fun setVibrationEnabled(enabled: Boolean) {
        val values = ContentValues()
        values.put(COLUMN_BOOLEAN_GAME_VIBRATOR, enabled.toString())
        values.put(COLUMN_BOOLEAN_BUTTON_VIBRATOR, enabled.toString())
        controllerManager.superConfigDatabaseHelper!!.updateConfig(currentConfigId, values)
        controllerManager.elementController!!.setGameVibrator(enabled)
        controllerManager.elementController!!.setButtonVibrator(enabled)
    }

    private fun isBooleanConfigEnabled(column: String): Boolean {
        return java.lang.Boolean.parseBoolean(controllerManager.superConfigDatabaseHelper!!
            .queryConfigAttribute(currentConfigId, column, false.toString()) as String?)
    }

    val directSwitchTargetIds: List<Long>
        get() {
            val targets = ArrayList<Long>()
            for (id in controllerManager.superConfigDatabaseHelper!!.queryAllConfigIds()) {
                if (id >= 0L && id != currentConfigId) targets.add(id)
            }
            return targets
        }

    private fun loadCurrentConfig() {
        sessionConfigId = sessionConfigId?.takeIf { it in configIds }
        val nextId = sessionConfigId ?: preferences.getLong(CURRENT_CONFIG_KEY, 0L).takeIf { it in configIds } ?: 0L
        if (currentConfigId != nextId) {
            // Cancel the old touch targets before a new touch mode or keyboard handler is installed.
            // Momentary keys and sticks release on CANCEL. Toggled keys release when the elements are removed.
            val layer = (context as Game).findViewById<View>(R.id.layer_2_element)
            val now = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try {
                layer?.dispatchTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
        }
        currentConfigId = nextId
        loadMouseEnable()
        loadMouseMode()
        val applyInputSettings = (context as Game).shouldApplyCrownInputProfile(currentConfigId)
        loadMouseSense(applyInputSettings)
        loadMouseWheelSpeed(applyInputSettings)
        loadGameVibrator()
        loadButtonVibrator()
        loadEnhancedTouch()
        controllerManager.elementController!!.loadAllElement(currentConfigId)
        bindPointerControls()
        val headerSubtitle = pageConfig.findViewById<TextView>(R.id.crown_page_subtitle)
        val currentName = getCurrentConfigName()
        headerSubtitle.text = currentName
        headerSubtitle.visibility = View.VISIBLE
        selectedProfileName.text = currentName
        selectedProfileSummary.text = context.getString(
            R.string.crown_menu_profile_summary,
            currentName,
            getCurrentElementCount())
        if (selectedProfileThumbnail != null) {
            var preview: CrownProfileShareManager.ProfilePreview? = null
            try {
                preview = CrownProfileShareManager.parsePreview(
                    controllerManager.superConfigDatabaseHelper!!.exportConfig(currentConfigId), null)
            } catch (ignored: RuntimeException) {
                // Keep the empty preview state for legacy profiles without layout data.
            }
            selectedProfileThumbnail.bind(preview)
        }
        if (currentConfigId == 0L) {
            pageConfig.findViewById<View>(R.id.rename_config_button).setVisibility(View.GONE)
            pageConfig.findViewById<View>(R.id.delete_config_button).setVisibility(View.GONE)
        } else {
            pageConfig.findViewById<View>(R.id.rename_config_button).setVisibility(View.VISIBLE)
            pageConfig.findViewById<View>(R.id.delete_config_button).setVisibility(View.VISIBLE)
        }
    }

    internal fun bindPointerControls() {
        val game = context as? Game ?: return
        val pointer = controllerManager.pointer ?: return
        val toggle = pageConfig.findViewById<SwitchCompat>(R.id.crown_pointer_enabled)
        val byDefault = controllerManager.elementController?.elements?.any {
            it is DigitalMovableButton && it.isDedicatedMouseControl
        } == true
        val pointerPreferenceKey = pointerPreferenceKey(currentConfigId)
        val enabled = preferences.getString(pointerPreferenceKey, null)?.let { it != "OFF" } ?: byDefault
        AppSwitchStyle.apply(toggle)
        toggle.setOnCheckedChangeListener(null)
        toggle.isChecked = enabled
        pointer.configure(game, enabled)
        toggle.setOnCheckedChangeListener { _, checked ->
            preferences.edit { putString(pointerPreferenceKey, if (checked) "ON" else "OFF") }
            pointer.configure(game, checked)
            ConfigurationSyncScheduler.requestSyncSoon(context)
        }
    }

    private fun loadMouseEnable() {
        //mouse enable
        val mouseEnableSwitch = pageConfig.findViewById<SwitchCompat>(R.id.mouse_enable_switch)
        AppSwitchStyle.apply(mouseEnableSwitch)
        val mouseEnable = isTouchEnabled()
        //设置switch
        mouseEnableSwitch.setOnCheckedChangeListener(null)
        mouseEnableSwitch.isChecked = mouseEnable
        //做实际的设置
        controllerManager.touchController!!.enableTouch(mouseEnable)
        //设置listener
        mouseEnableSwitch.setOnCheckedChangeListener(object : CompoundButton.OnCheckedChangeListener {
            override fun onCheckedChanged(buttonView: CompoundButton, isChecked: Boolean) {
                val contentValues = ContentValues()
                contentValues.put(COLUMN_BOOLEAN_TOUCH_ENABLE, isChecked.toString())
                //保存到数据库中
                controllerManager.superConfigDatabaseHelper!!.updateConfig(currentConfigId, contentValues)
                //做实际的设置
                controllerManager.touchController!!.enableTouch(isChecked)
            }
        })
    }

    private fun loadMouseMode() {
        //mouse mode
        val mouseModeSwitch = pageConfig.findViewById<SwitchCompat>(R.id.trackpad_enable_switch)
        AppSwitchStyle.apply(mouseModeSwitch)
        val mouseMode = java.lang.Boolean.parseBoolean(controllerManager.superConfigDatabaseHelper!!
            .queryConfigAttribute(currentConfigId, COLUMN_BOOLEAN_TOUCH_MODE, true.toString()) as String?)
        if (mouseMode) {
            enhancedTouchLayout.setVisibility(View.GONE) // 如果是触控板模式，隐藏
        } else {
            enhancedTouchLayout.setVisibility(View.VISIBLE) // 否则，显示
        }
        mouseModeSwitch.setOnCheckedChangeListener(null)
        mouseModeSwitch.isChecked = mouseMode
        controllerManager.touchController!!.setTouchMode(mouseMode)
        mouseModeSwitch.setOnCheckedChangeListener(object : CompoundButton.OnCheckedChangeListener {
            override fun onCheckedChanged(buttonView: CompoundButton, isChecked: Boolean) {
                if (isChecked) {
                    // 如果开启了触控板模式，隐藏“多点触控模式”布局
                    enhancedTouchLayout.setVisibility(View.GONE)
                } else {
                    // 如果关闭了触控板模式，显示“多点触控模式”布局
                    enhancedTouchLayout.setVisibility(View.VISIBLE)
                }
                val contentValues = ContentValues()
                contentValues.put(COLUMN_BOOLEAN_TOUCH_MODE, isChecked.toString())
                //保存到数据库中
                controllerManager.superConfigDatabaseHelper!!.updateConfig(currentConfigId, contentValues)
                //做实际的设置
                controllerManager.touchController!!.setTouchMode(isChecked)
            }
        })
    }

    private fun loadMouseSense(applyInputSettings: Boolean) {
        bindProfileParameter(R.id.mouse_sense_number_seekbar, R.id.apply_touchpad_sensitivity_switch,
            COLUMN_INT_TOUCH_SENSE, COLUMN_APPLY_TOUCHPAD_SENSITIVITY, 100, 1000,
            applyInputSettings) { value -> controllerManager.touchController!!.adjustTouchSense(value) }
    }

    private fun loadMouseWheelSpeed(applyInputSettings: Boolean) {
        bindProfileParameter(R.id.mouse_wheel_speed_number_seekbar, R.id.apply_mouse_wheel_speed_switch,
            COLUMN_INT_MOUSE_WHEEL_SPEED, COLUMN_APPLY_MOUSE_WHEEL_SPEED, 20, 100,
            applyInputSettings) { value -> (context as Game).updateCrownWheelSpeed(value) }
    }

    private fun interface ParameterApplier {
        fun apply(value: Int)
    }

    private fun bindProfileParameter(sliderId: Int, switchId: Int, valueColumn: String, flagColumn: String,
                                     defaultValue: Int, maximum: Int, applyInputSettings: Boolean,
                                     applier: ParameterApplier) {
        val slider = pageConfig.findViewById<NumberSeekbar>(sliderId)
        val value = Math.max(1, Math.min(maximum, (controllerManager.superConfigDatabaseHelper!!
            .queryConfigAttribute(currentConfigId, valueColumn, defaultValue.toLong()) as Long).toInt()))
        slider.setValueWithNoCallBack(value)
        bindApplySwitch(switchId, flagColumn, slider)
        if (applyInputSettings && shouldApply(flagColumn)) applier.apply(value)
        slider.setOnNumberSeekbarChangeListener(object : NumberSeekbar.OnNumberSeekbarChangeListener {
            private var trackingTouch = false

            fun saveAndApply(progress: Int) {
                val bounded = Math.max(1, Math.min(maximum, progress))
                val values = ContentValues()
                values.put(valueColumn, bounded)
                controllerManager.superConfigDatabaseHelper!!.updateConfig(currentConfigId, values)
                if (shouldApply(flagColumn)) applier.apply(bounded)
            }

            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser && !trackingTouch) saveAndApply(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                trackingTouch = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                trackingTouch = false
                saveAndApply(slider.value)
            }
        })
    }

    private fun shouldApply(column: String): Boolean {
        val value = controllerManager.superConfigDatabaseHelper!!
            .queryConfigAttribute(currentConfigId, column, 0L)
        return java.lang.Long.valueOf(1L) == value
    }

    private fun bindApplySwitch(viewId: Int, column: String, seekbar: NumberSeekbar) {
        val toggle = pageConfig.findViewById<SwitchCompat>(viewId)
        AppSwitchStyle.apply(toggle)
        toggle.setOnCheckedChangeListener(null)
        toggle.isChecked = shouldApply(column)
        seekbar.setControlsEnabled(toggle.isChecked)
        toggle.setOnCheckedChangeListener { button, checked ->
            val values = ContentValues()
            values.put(column, if (checked) 1 else 0)
            controllerManager.superConfigDatabaseHelper!!.updateConfig(currentConfigId, values)
            seekbar.setControlsEnabled(checked)
        }
    }

    private fun loadGameVibrator() {
        //mouse mode
        val gameVibratorSwitch = pageConfig.findViewById<SwitchCompat>(R.id.game_vibrator_enable_switch)
        AppSwitchStyle.apply(gameVibratorSwitch)
        val gameVibrator = java.lang.Boolean.parseBoolean(controllerManager.superConfigDatabaseHelper!!
            .queryConfigAttribute(currentConfigId, COLUMN_BOOLEAN_GAME_VIBRATOR, false.toString()) as String?)
        gameVibratorSwitch.setOnCheckedChangeListener(null)
        gameVibratorSwitch.isChecked = gameVibrator
        controllerManager.elementController!!.setGameVibrator(gameVibrator)
        gameVibratorSwitch.setOnCheckedChangeListener(object : CompoundButton.OnCheckedChangeListener {
            override fun onCheckedChanged(buttonView: CompoundButton, isChecked: Boolean) {
                val contentValues = ContentValues()
                contentValues.put(COLUMN_BOOLEAN_GAME_VIBRATOR, isChecked.toString())
                //保存到数据库中
                controllerManager.superConfigDatabaseHelper!!.updateConfig(currentConfigId, contentValues)
                //做实际的设置
                controllerManager.elementController!!.setGameVibrator(isChecked)
            }
        })
    }

    private fun loadButtonVibrator() {
        //mouse mode
        val buttonVibratorSwitch = pageConfig.findViewById<SwitchCompat>(R.id.button_vibrator_enable_switch)
        AppSwitchStyle.apply(buttonVibratorSwitch)
        val buttonVibrator = java.lang.Boolean.parseBoolean(controllerManager.superConfigDatabaseHelper!!
            .queryConfigAttribute(currentConfigId, COLUMN_BOOLEAN_BUTTON_VIBRATOR, false.toString()) as String?)
        buttonVibratorSwitch.setOnCheckedChangeListener(null)
        buttonVibratorSwitch.isChecked = buttonVibrator
        controllerManager.elementController!!.setButtonVibrator(buttonVibrator)
        buttonVibratorSwitch.setOnCheckedChangeListener(object : CompoundButton.OnCheckedChangeListener {
            override fun onCheckedChanged(buttonView: CompoundButton, isChecked: Boolean) {
                val contentValues = ContentValues()
                contentValues.put(COLUMN_BOOLEAN_BUTTON_VIBRATOR, isChecked.toString())
                //保存到数据库中
                controllerManager.superConfigDatabaseHelper!!.updateConfig(currentConfigId, contentValues)
                //做实际的设置
                controllerManager.elementController!!.setButtonVibrator(isChecked)
            }
        })
    }

    private fun loadEnhancedTouch() {
        val enhancedTouchSwitch = pageConfig.findViewById<SwitchCompat>(R.id.enhanced_touch_switch)
        AppSwitchStyle.apply(enhancedTouchSwitch)

        // 从数据库读取值，提供一个默认值 'false'
        val dbValue = controllerManager.superConfigDatabaseHelper!!.queryConfigAttribute(
            currentConfigId,
            COLUMN_BOOLEAN_ENHANCED_TOUCH,
            false.toString()
        ) as String?
        val isEnabled = java.lang.Boolean.parseBoolean(dbValue)
        // 更新 UI，但不触发监听器
        enhancedTouchSwitch.setOnCheckedChangeListener(null)
        enhancedTouchSwitch.isChecked = isEnabled
        controllerManager.touchController!!.setEnhancedTouch(isEnabled)
        // 重新设置监听器，用于用户手动操作
        enhancedTouchSwitch.setOnCheckedChangeListener { buttonView, isChecked ->
            val contentValues = ContentValues()
            // 使用我们新定义的常量来保存新的状态
            contentValues.put(PageConfigController.COLUMN_BOOLEAN_ENHANCED_TOUCH, isChecked.toString())
            // 更新到数据库
            controllerManager.superConfigDatabaseHelper!!.updateConfig(currentConfigId, contentValues)
            controllerManager.touchController!!.setEnhancedTouch(isChecked)
        }
    }

    /** Returns the profile name used by the Crown panel header. */
    fun getCurrentConfigName(): String {
        return controllerManager.superConfigDatabaseHelper!!
            .queryConfigAttribute(currentConfigId, COLUMN_STRING_CONFIG_NAME, "default") as String
    }

    /** Returns the number of controls in the profile used by the Crown panel header. */
    fun getCurrentElementCount(): Int {
        return controllerManager.superConfigDatabaseHelper!!
            .queryAllElementIds(currentConfigId).size
    }

    private fun openProfileNameDialog(renameId: Long? = null) {
        val builder = AlertDialog.Builder(context, R.style.AppDialogStyle)
        val content = LayoutInflater.from(builder.context).inflate(R.layout.dialog_crown_profile_name, null)
        val input = content.findViewById<EditText>(R.id.window_edittext)
        val error = content.findViewById<TextView>(R.id.crown_profile_name_error)
        if (renameId != null) {
            input.setText(getCurrentConfigName())
            input.selectAll()
        }
        val dialog = builder.setTitle(getCrownDialogTitle(R.string.crown_profile_name_title))
            .setView(content)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnShowListener {
            input.requestFocus()
            val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            confirm.setOnClickListener {
                val name = input.text.toString()
                if (name.isBlank() || !name.matches(PROFILE_NAME_PATTERN)) {
                    error.setText(R.string.crown_profile_name_error)
                    error.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                if (!saveProfileName(name, renameId)) {
                    error.setText(R.string.config_save_failed)
                    error.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                confirm.isEnabled = false
                if (renameId == null) {
                    Toast.makeText(context, context.getString(R.string.crown_profile_created, name),
                        Toast.LENGTH_SHORT).show()
                }
                dialog.dismiss()
                initConfig()
            }
            input.setOnEditorActionListener { _, action, _ ->
                action == EditorInfo.IME_ACTION_DONE && confirm.performClick()
            }
        }
        AppDialogStyler.installDismissKeys(dialog)
        (context as Game).showCrownInputDialog(dialog)
    }

    private fun saveProfileName(name: String, renameId: Long?): Boolean {
        val db = controllerManager.superConfigDatabaseHelper!!
        val values = ContentValues().apply { put(COLUMN_STRING_CONFIG_NAME, name) }
        if (renameId == null) {
            values.put(COLUMN_BOOLEAN_TOUCH_ENABLE, true.toString())
            values.put(COLUMN_BOOLEAN_TOUCH_MODE, true.toString())
            values.put(COLUMN_INT_TOUCH_SENSE, 100)
            return db.createConfig(values)
        }
        return try {
            db.updateConfig(renameId, values)
        } catch (error: SQLiteException) {
            Log.e("CrownConfig", "Failed to rename Crown profile", error)
            false
        }
    }

    fun open() {
        showConfigSection(CONFIG_SECTION_LAYOUT)
        controllerManager.superPagesController!!.openNewPage(pageConfig, fitToViewport = true)
        pageConfig.post {
            if (controllerManager.superPagesController!!.pageNow !== pageConfig) return@post
            // Give the first direction key to the panel without making a touch on
            // the profile picker spend its first tap acquiring focus.
            if (!pageConfig.findViewById<View>(R.id.config_profile_picker).requestFocus()) {
                pageConfig.requestFocus()
            }
            val scrollView = pageConfig.findViewById<View>(R.id.crown_config_scroll)
            if (scrollView != null) {
                scrollView.scrollTo(0, 0)
            }
        }
        pageConfig.setPageReturnListener(object : SuperPageLayout.ReturnListener {
            override fun returnCallBack() {
                controllerManager.superPagesController!!.openNewPage(controllerManager.superPagesController!!.pageNull)
            }
        })
    }

    fun hasNavigationFocus(): Boolean = pageConfig.hasFocus() && pageConfig.isShown

    companion object {
        private val PROFILE_NAME_PATTERN = Regex("^.{1,10}$")
        private const val CURRENT_CONFIG_KEY = "current_config_id"

        /** Sync assigns a new local ID even for profiles that aren't currently selected. */
        internal fun replaceLocalProfile(prefs: SharedPreferences, oldId: Long, newId: Long?) {
            if (oldId == newId) return
            val oldKey = pointerPreferenceKey(oldId)
            val pointerMode = prefs.getString(oldKey, null)
            val selected = prefs.getLong(CURRENT_CONFIG_KEY, 0L) == oldId
            prefs.edit {
                if (selected) putLong(CURRENT_CONFIG_KEY, newId ?: 0L)
                // The winning profile was already imported. Only legacy/automatic profiles
                // without an explicit choice inherit the previous local override.
                if (newId != null && pointerMode != null && !prefs.contains(pointerPreferenceKey(newId))) {
                    putString(pointerPreferenceKey(newId), pointerMode)
                }
                remove(oldKey)
            }
        }

        const val COLUMN_STRING_CONFIG_NAME = CrownProfileSchema.CONFIG_NAME_KEY
        const val COLUMN_BOOLEAN_TOUCH_ENABLE = "touch_enable"
        const val COLUMN_BOOLEAN_TOUCH_MODE = "touch_mode"
        internal const val COLUMN_INT_TOUCH_SENSE = "touch_sense"
        const val COLUMN_BOOLEAN_GAME_VIBRATOR = "game_vibrator"
        const val COLUMN_BOOLEAN_BUTTON_VIBRATOR = "button_vibrator"
        const val COLUMN_LONG_CONFIG_ID = "config_id"
        private const val COLUMN_INT_MOUSE_WHEEL_SPEED = "mouse_wheel_speed"
        const val COLUMN_APPLY_TOUCHPAD_SENSITIVITY = "apply_touchpad_sensitivity"
        const val COLUMN_APPLY_MOUSE_WHEEL_SPEED = "apply_mouse_wheel_speed"
        const val COLUMN_BOOLEAN_ENHANCED_TOUCH = "enhanced_touch"
        const val COLUMN_STRING_QUICK_ACTION_IDS = "quick_action_ids"

        private const val CONFIG_SECTION_LAYOUT = 0
        private const val CONFIG_SECTION_TOUCH = 1
        private const val CONFIG_SECTION_FEEDBACK = 2
    }
}
