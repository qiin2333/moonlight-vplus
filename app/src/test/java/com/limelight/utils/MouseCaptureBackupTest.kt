package com.limelight.utils

import com.limelight.preferences.PreferenceConfiguration
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MouseCaptureBackupTest {
    private val oldKey = PreferenceConfiguration.ABSOLUTE_MOUSE_LOCK_PREF_STRING
    private val modeKey = PreferenceConfiguration.MOUSE_CAPTURE_MODE_PREF_STRING

    @Test fun legacyOnlyBackupOverwritesAnExistingModeAndKeepsSyncMetadata() {
        for ((enabled, mode) in listOf(true to "always", false to "auto")) {
            val old = JSONObject().put("type", "boolean").put("value", enabled).put("updatedAt", 42)
            val values = JSONObject().put(oldKey, old)
            ConfigurationSyncManager.normalizeMouseCaptureBackup(values)
            assertFalse(values.has(oldKey))
            val entry = values.getJSONObject(modeKey)
            assertEquals("string", entry.getString("type"))
            assertEquals(mode, entry.getString("value"))
            assertEquals(42, entry.getInt("updatedAt"))
        }
    }

    @Test fun legacyResetDeletesTheModeAndKeepsSyncMetadata() {
        val reset = JSONObject().put("type", "deleted").put("value", JSONObject.NULL)
            .put("updatedAt", 42).put("updatedBy", "source")
        val values = JSONObject().put(oldKey, reset)
        ConfigurationSyncManager.normalizeMouseCaptureBackup(values)
        assertFalse(values.has(oldKey))
        val entry = values.getJSONObject(modeKey)
        assertEquals("deleted", entry.getString("type"))
        assertEquals(JSONObject.NULL, entry.get("value"))
        assertEquals(42, entry.getInt("updatedAt"))
        assertEquals("source", entry.getString("updatedBy"))
    }

    @Test fun explicitModeInSameBackupWins() {
        for (legacy in listOf(
            JSONObject().put("type", "boolean").put("value", true),
            JSONObject().put("type", "deleted").put("value", JSONObject.NULL)
        )) {
            val values = JSONObject().put(oldKey, legacy)
                .put(modeKey, JSONObject().put("type", "string").put("value", "never"))
            ConfigurationSyncManager.normalizeMouseCaptureBackup(values)
            assertFalse(values.has(oldKey))
            assertEquals("never", values.getJSONObject(modeKey).getString("value"))
        }
    }
}
