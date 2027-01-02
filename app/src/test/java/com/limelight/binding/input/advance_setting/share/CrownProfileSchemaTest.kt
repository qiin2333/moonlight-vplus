package com.limelight.binding.input.advance_setting.share

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CrownProfileSchemaTest {
    @Test fun pointerOverrideTravelsAsAnOptionalBooleanWithoutLocalIds() {
        for (mode in listOf("OFF", "ON", null)) {
            val settings = JsonObject().apply { addProperty("config_name", "Desktop") }
            CrownProfileSchema.writePointerOverride(settings, mode)
            val encoded = settings.toString()
            assertFalse(encoded.contains("crown_pointer_mode_"))
            val restored = JsonParser.parseString(encoded).asJsonObject
            assertEquals(mode != null, restored.has("crown_pointer_enabled"))
            if (mode != null) assertEquals(mode == "ON", restored["crown_pointer_enabled"].asBoolean)
            assertEquals(mode, CrownProfileSchema.takePointerOverride(restored))
            assertEquals("""{"config_name":"Desktop"}""", restored.toString())
        }
    }

    @Test fun malformedOverridesAreDiscardedBeforeDatabaseInsertion() {
        for (value in listOf("null", "1", "\"false\"", "{}", "[]")) {
            val settings = JsonParser.parseString("""{"crown_pointer_enabled":$value}""").asJsonObject
            assertNull(CrownProfileSchema.takePointerOverride(settings))
            assertFalse(settings.has("crown_pointer_enabled"))
        }
    }
}
