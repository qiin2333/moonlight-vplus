package com.limelight.binding.input

/**
 * Stylus mapping mode. Stored independently in shared preferences as [PREF_KEY]
 * so existing preference XML keys stay untouched.
 */
enum class StylusMappingMode(val prefValue: String) {
    /** Moonlight V+ original behavior (native pen events / fallback). */
    NATIVE("native"),
    /** Hover moves the cursor, tap clicks, drag with the pen, long-press right-clicks. */
    MOUSE("mouse"),
    /** Treat the pen as a direct finger touch on the host screen. */
    TOUCH("touch");

    companion object {
        const val PREF_KEY = "stylus_mapping_mode"

        fun parse(value: String?): StylusMappingMode = when (value?.trim()?.lowercase()) {
            MOUSE.prefValue -> MOUSE
            TOUCH.prefValue -> TOUCH
            else -> NATIVE
        }
    }
}
