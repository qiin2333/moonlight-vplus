package com.limelight.binding.input.advance_setting.element

import com.limelight.R

internal enum class CrownInspectorActionRole {
    COPY,
    DELETE,
    RESET,
    ENSURE
}

internal enum class CrownInspectorColorRole {
    NORMAL,
    PRESSED,
    BACKGROUND,
    NORMAL_TEXT,
    PRESSED_TEXT,
    BORDER
}

/**
 * Explicit R.id role tables for the Crown inspector pages. Every id below comes
 * from an existing page_*_clean.xml (plus the dynamically inflated wheel row
 * item_key_value.xml). Unknown ids intentionally have no role.
 */
internal object CrownInspectorRoles {
    private val copyIds: Set<Int> = setOf(
        R.id.page_analog_stick_copy,
        R.id.page_digital_combine_button_copy,
        R.id.page_digital_common_button_copy,
        R.id.page_digital_movable_button_copy,
        R.id.page_digital_pad_copy,
        R.id.page_digital_stick_copy,
        R.id.page_digital_switch_button_copy,
        R.id.page_invisible_analog_stick_copy,
        R.id.page_invisible_digital_stick_copy,
        R.id.page_simplify_performance_copy,
        R.id.page_wheel_pad_copy
    )

    private val deleteIds: Set<Int> = setOf(
        R.id.page_analog_stick_delete,
        R.id.page_digital_combine_button_delete,
        R.id.page_digital_common_button_delete,
        R.id.page_digital_movable_button_delete,
        R.id.page_digital_pad_delete,
        R.id.page_digital_stick_delete,
        R.id.page_digital_switch_button_delete,
        R.id.page_group_button_delete,
        R.id.page_invisible_analog_stick_delete,
        R.id.page_invisible_digital_stick_delete,
        R.id.page_simplify_performance_delete,
        R.id.page_wheel_pad_delete
    )

    private val resetIds: Set<Int> = setOf(
        R.id.page_simplify_performance_text_reset
    )

    private val ensureIds: Set<Int> = setOf(
        R.id.page_simplify_performance_text_ensure
    )

    private val normalColorIds: Set<Int> = setOf(
        R.id.page_analog_stick_normal_color,
        R.id.page_analog_stick_stick_normal_color,
        R.id.page_digital_combine_button_normal_color,
        R.id.page_digital_common_button_normal_color,
        R.id.page_digital_movable_button_normal_color,
        R.id.page_digital_pad_normal_color,
        R.id.page_digital_stick_normal_color,
        R.id.page_digital_switch_button_normal_color,
        R.id.page_group_button_normal_color,
        R.id.page_invisible_analog_stick_normal_color,
        R.id.page_invisible_digital_stick_normal_color,
        R.id.page_wheel_pad_normal_color
    )

    private val pressedColorIds: Set<Int> = setOf(
        R.id.page_analog_stick_pressed_color,
        R.id.page_analog_stick_stick_pressed_color,
        R.id.page_digital_combine_button_pressed_color,
        R.id.page_digital_common_button_pressed_color,
        R.id.page_digital_movable_button_pressed_color,
        R.id.page_digital_pad_pressed_color,
        R.id.page_digital_stick_pressed_color,
        R.id.page_digital_switch_button_pressed_color,
        R.id.page_group_button_pressed_color,
        R.id.page_invisible_analog_stick_pressed_color,
        R.id.page_invisible_digital_stick_pressed_color,
        R.id.page_wheel_pad_pressed_color
    )

    private val backgroundColorIds: Set<Int> = setOf(
        R.id.page_analog_stick_background_color,
        R.id.page_digital_combine_button_background_color,
        R.id.page_digital_common_button_background_color,
        R.id.page_digital_movable_button_background_color,
        R.id.page_digital_pad_background_color,
        R.id.page_digital_stick_background_color,
        R.id.page_digital_switch_button_background_color,
        R.id.page_group_button_background_color,
        R.id.page_invisible_analog_stick_background_color,
        R.id.page_invisible_digital_stick_background_color,
        R.id.page_simplify_performance_background_color,
        R.id.page_wheel_pad_background_color
    )

    private val normalTextColorIds: Set<Int> = setOf(
        R.id.page_digital_combine_button_normal_text_color,
        R.id.page_digital_common_button_normal_text_color,
        R.id.page_digital_movable_button_normal_text_color,
        R.id.page_digital_switch_button_normal_text_color,
        R.id.page_group_button_normal_text_color,
        R.id.page_simplify_performance_text_color,
        R.id.page_wheel_pad_normal_text_color,
        R.id.page_wheel_pad_center_text_color
    )

    private val pressedTextColorIds: Set<Int> = setOf(
        R.id.page_digital_combine_button_pressed_text_color,
        R.id.page_digital_common_button_pressed_text_color,
        R.id.page_digital_movable_button_pressed_text_color,
        R.id.page_digital_switch_button_pressed_text_color,
        R.id.page_group_button_pressed_text_color,
        R.id.page_wheel_pad_pressed_text_color
    )

    /** Auto color does not update the border field; Tabs still treats it as a color input. */
    private val borderColorIds: Set<Int> = setOf(
        R.id.page_simplify_performance_border_color
    )

    private val secondaryTweakIds: Set<Int> = setOf(
        R.id.page_analog_stick_central_x,
        R.id.page_analog_stick_central_y,
        R.id.page_analog_stick_layer,
        R.id.page_analog_stick_thick,
        R.id.page_digital_combine_button_central_x,
        R.id.page_digital_combine_button_central_y,
        R.id.page_digital_combine_button_thick,
        R.id.page_digital_combine_button_layer,
        R.id.page_digital_common_button_central_x,
        R.id.page_digital_common_button_central_y,
        R.id.page_digital_common_button_thick,
        R.id.page_digital_common_button_layer,
        R.id.page_digital_movable_button_central_x,
        R.id.page_digital_movable_button_central_y,
        R.id.page_digital_movable_button_thick,
        R.id.page_digital_movable_button_layer,
        R.id.page_digital_pad_central_x,
        R.id.page_digital_pad_central_y,
        R.id.page_digital_pad_thick,
        R.id.page_digital_pad_layer,
        R.id.page_digital_stick_central_x,
        R.id.page_digital_stick_central_y,
        R.id.page_digital_stick_thick,
        R.id.page_digital_stick_layer,
        R.id.page_digital_switch_button_central_x,
        R.id.page_digital_switch_button_central_y,
        R.id.page_digital_switch_button_thick,
        R.id.page_digital_switch_button_layer,
        R.id.page_group_button_central_x,
        R.id.page_group_button_central_y,
        R.id.page_group_button_thick,
        R.id.page_group_button_layer,
        R.id.page_invisible_analog_stick_central_x,
        R.id.page_invisible_analog_stick_central_y,
        R.id.page_invisible_analog_stick_layer,
        R.id.page_invisible_analog_stick_thick,
        R.id.page_invisible_digital_stick_central_x,
        R.id.page_invisible_digital_stick_central_y,
        R.id.page_invisible_digital_stick_layer,
        R.id.page_invisible_digital_stick_thick,
        R.id.page_simplify_performance_central_x,
        R.id.page_simplify_performance_central_y,
        R.id.page_simplify_performance_layer,
        R.id.page_wheel_pad_central_x,
        R.id.page_wheel_pad_central_y,
        R.id.page_wheel_pad_thick,
        R.id.page_wheel_pad_layer
    )

    /** Value text labels, including the dynamically inflated wheel row labels. */
    private val valueLabelIds: Set<Int> = setOf(
        R.id.page_analog_stick_middle_value,
        R.id.page_digital_combine_button_value_1,
        R.id.page_digital_combine_button_value_2,
        R.id.page_digital_combine_button_value_3,
        R.id.page_digital_combine_button_value_4,
        R.id.page_digital_combine_button_value_5,
        R.id.page_digital_common_button_value,
        R.id.page_digital_movable_button_value,
        R.id.page_digital_pad_up_value,
        R.id.page_digital_pad_left_value,
        R.id.page_digital_pad_right_value,
        R.id.page_digital_pad_down_value,
        R.id.page_digital_stick_up_value,
        R.id.page_digital_stick_left_value,
        R.id.page_digital_stick_right_value,
        R.id.page_digital_stick_down_value,
        R.id.page_digital_stick_middle_value,
        R.id.page_digital_switch_button_value,
        R.id.page_invisible_analog_stick_middle_value,
        R.id.page_invisible_digital_stick_up_value,
        R.id.page_invisible_digital_stick_left_value,
        R.id.page_invisible_digital_stick_right_value,
        R.id.page_invisible_digital_stick_down_value,
        R.id.page_invisible_digital_stick_middle_value,
        R.id.item_key_value_title,
        R.id.item_key_value_name,
        R.id.item_key_value_value
    )

    fun actionRoleFor(resourceId: Int): CrownInspectorActionRole? = when (resourceId) {
        in copyIds -> CrownInspectorActionRole.COPY
        in deleteIds -> CrownInspectorActionRole.DELETE
        in resetIds -> CrownInspectorActionRole.RESET
        in ensureIds -> CrownInspectorActionRole.ENSURE
        else -> null
    }

    fun colorRoleFor(resourceId: Int): CrownInspectorColorRole? = when (resourceId) {
        in normalColorIds -> CrownInspectorColorRole.NORMAL
        in pressedColorIds -> CrownInspectorColorRole.PRESSED
        in backgroundColorIds -> CrownInspectorColorRole.BACKGROUND
        in normalTextColorIds -> CrownInspectorColorRole.NORMAL_TEXT
        in pressedTextColorIds -> CrownInspectorColorRole.PRESSED_TEXT
        in borderColorIds -> CrownInspectorColorRole.BORDER
        else -> null
    }

    fun isColorInput(resourceId: Int): Boolean = colorRoleFor(resourceId) != null

    fun isSecondaryTweak(resourceId: Int): Boolean = resourceId in secondaryTweakIds

    fun isValueLabel(resourceId: Int): Boolean = resourceId in valueLabelIds
}
