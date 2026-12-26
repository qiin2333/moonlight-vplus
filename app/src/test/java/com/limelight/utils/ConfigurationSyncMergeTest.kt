package com.limelight.utils

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.limelight.binding.input.MouseAxisCorrection
import com.limelight.preferences.TouchPointerPresetPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ConfigurationSyncMergeTest {
    @Test
    fun touchpadSectionsSurviveOlderBackupAndDoNotMixWithDirectTouch() {
        val id = "00000000-0000-0000-0000-000000000025"
        val configured = JsonParser.parseString(syncPackage("device-a")).asJsonObject.apply {
            val sections = getAsJsonObject("sections")
            sections.add("touchpadInput", preferenceSection(values(
                "touch_sense" to typedValue("int", JsonPrimitive(250), 1000L, "device-a"))))
            sections.add("touchpadPresets", preferenceSection(values(
                TouchPointerPresetPreferences.JSON_KEY to typedValue("string",
                    JsonPrimitive(touchPresetJson(id, "Touchpad", 1000L)), 1000L, "device-a"))))
        }.toString()
        val merged = ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(configured, syncPackage("device-b")))
        assertEquals(250, preferenceValues(merged, "touchpadInput")["touch_sense"].asJsonObject["value"].asInt)
        assertEquals(setOf(id), presetIds(preferenceValues(merged, "touchpadPresets")))
        assertFalse(preferenceValues(merged, "touchPointerPresets").has(TouchPointerPresetPreferences.JSON_KEY))
    }

    @Test
    fun touchpadDeletionSurvivesMergeAndActiveSelectionStaysLocal() {
        val id = "00000000-0000-0000-0000-000000000026"
        fun packageWithPresetValues(presetValues: JsonObject) =
            JsonParser.parseString(syncPackage("device-a")).asJsonObject.apply {
                getAsJsonObject("sections").add("touchpadPresets", preferenceSection(presetValues))
            }.toString()
        val saved = packageWithPresetValues(values(
            TouchPointerPresetPreferences.JSON_KEY to typedValue("string",
                JsonPrimitive(touchPresetJson(id, "Deleted", 1000L)), 1000L, "device-a"),
            TouchPointerPresetPreferences.ACTIVE_PRESET_ID_KEY to typedValue("string", JsonPrimitive(id), 1000L, "device-a")))
        val deleted = packageWithPresetValues(values(TouchPointerPresetPreferences.DELETED_IDS_KEY to
            typedValue("stringSet", stringArray(id), 2000L, "device-a")))
        val merged = preferenceValues(ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(saved, deleted)), "touchpadPresets")
        assertTrue(presetArray(merged).isEmpty)
        assertFalse(merged.has(TouchPointerPresetPreferences.ACTIVE_PRESET_ID_KEY))
    }

    @Test
    fun implicitOscStyleNeverOverridesAnExplicitChoiceInEitherMergeOrder() {
        val key = "list_osc_settings_style"
        fun backup(device: String, style: String, time: Long) = syncPackage(
            device, defaultValues = values(key to typedValue("string", JsonPrimitive(style), time, device))
        )
        val untouched = backup("device-z", "adaptive", 0L)
        val configured = backup("device-a", "gear", 1000L)
        for (packages in listOf(listOf(untouched, configured), listOf(configured, untouched))) {
            val merged = ConfigurationSyncManager.mergeSyncPackagesForTest(packages)
            val style = preferenceValues(merged, "defaultPreferences")[key].asJsonObject
            assertEquals("gear", style["value"].asString)
            assertEquals(1000L, style["updatedAt"].asLong)
        }
    }

    @Test
    fun mergePreservesMouseAxisCorrectionWhenAnotherPackageHasNoSetting() {
        for (correction in MouseAxisCorrection.entries) {
            val configured = syncPackage(
                deviceId = "device-a",
                defaultValues = values(
                    "list_mouse_axis_correction" to typedValue(
                        "string", JsonPrimitive(correction.preferenceValue), 1000L, "device-a"
                    )
                )
            )
            val unconfigured = syncPackage(deviceId = "device-b")

            val merged = preferenceValues(
                ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(configured, unconfigured)),
                "defaultPreferences"
            )

            assertTrue(merged.has("list_mouse_axis_correction"))
            val encoded = merged["list_mouse_axis_correction"].asJsonObject
            assertEquals("string", encoded["type"].asString)
            assertEquals(correction.preferenceValue, encoded["value"].asString)
        }
    }

    @Test
    fun mergeUnionsDedicatedTouchPointerPresetsById() {
        val presetA = "00000000-0000-0000-0000-000000000001"
        val presetB = "00000000-0000-0000-0000-000000000002"
        val deviceA = syncPackage(
            deviceId = "device-a",
            touchPointerPresetValues = values(
                "touch_pointer_sensitivity_presets_json" to typedValue(
                    "string",
                    JsonPrimitive(touchPresetJson(presetA, "Preset A", 1000L)),
                    1000L,
                    "device-a"
                )
            )
        )
        val deviceB = syncPackage(
            deviceId = "device-b",
            touchPointerPresetValues = values(
                "touch_pointer_sensitivity_presets_json" to typedValue(
                    "string",
                    JsonPrimitive(touchPresetJson(presetB, "Preset B", 2000L)),
                    2000L,
                    "device-b"
                )
            )
        )

        val mergedValues = preferenceValues(
            ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(deviceA, deviceB)),
            "touchPointerPresets"
        )

        assertEquals(setOf(presetA, presetB), presetIds(mergedValues))
    }

    @Test
    fun mergeUsesNewestItemForMatchingPresetId() {
        val presetId = "00000000-0000-0000-0000-000000000003"
        val older = syncPackage(
            deviceId = "device-a",
            touchPointerPresetValues = values(
                TouchPointerPresetPreferences.JSON_KEY to typedValue(
                    "string",
                    JsonPrimitive(touchPresetJson(presetId, "Older", 1000L)),
                    3000L,
                    "device-a"
                )
            )
        )
        val newerItem = syncPackage(
            deviceId = "device-b",
            touchPointerPresetValues = values(
                TouchPointerPresetPreferences.JSON_KEY to typedValue(
                    "string",
                    JsonPrimitive(touchPresetJson(presetId, "Newer", 2000L)),
                    2000L,
                    "device-b"
                )
            )
        )

        val mergedValues = preferenceValues(
            ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(older, newerItem)),
            "touchPointerPresets"
        )
        val preset = presetArray(mergedValues)[0].asJsonObject
        assertEquals("Newer", preset["name"].asString)
    }

    @Test
    fun mergeTombstonePreventsDeletedPresetFromReturning() {
        val presetId = "00000000-0000-0000-0000-000000000004"
        val withPreset = syncPackage(
            deviceId = "device-a",
            touchPointerPresetValues = values(
                TouchPointerPresetPreferences.JSON_KEY to typedValue(
                    "string",
                    JsonPrimitive(touchPresetJson(presetId, "Deleted", 1000L)),
                    1000L,
                    "device-a"
                )
            )
        )
        val withDeletion = syncPackage(
            deviceId = "device-b",
            touchPointerPresetValues = values(
                TouchPointerPresetPreferences.DELETED_IDS_KEY to typedValue(
                    "stringSet",
                    stringArray(presetId),
                    2000L,
                    "device-b"
                )
            )
        )

        val mergedValues = preferenceValues(
            ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(withPreset, withDeletion)),
            "touchPointerPresets"
        )
        assertTrue(presetArray(mergedValues).isEmpty)
    }

    private fun touchPresetJson(id: String, name: String, updatedAt: Long): String {
        return JsonObject().apply {
            addProperty("version", 1)
            add("presets", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("id", id)
                    addProperty("name", name)
                    addProperty("updatedAt", updatedAt)
                    add("values", JsonObject().apply {
                        addProperty("pointer_velocity_factor", "100")
                    })
                })
            })
        }.toString()
    }

    private fun presetArray(values: JsonObject): JsonArray {
        val encoded = values[TouchPointerPresetPreferences.JSON_KEY].asJsonObject
        return JsonParser.parseString(encoded["value"].asString)
            .asJsonObject["presets"].asJsonArray
    }

    private fun presetIds(values: JsonObject): Set<String> {
        return presetArray(values).mapTo(linkedSetOf()) { it.asJsonObject["id"].asString }
    }

    @Test
    fun mergeChoosesNewestScalarAndUnionsStringSets() {
        val deviceA = syncPackage(
            deviceId = "device-a",
            defaultValues = values(
                "list_resolution" to typedValue("string", JsonPrimitive("1280x720"), 1000L, "device-a"),
                "perf_overlay_display_items" to typedValue(
                    "stringSet",
                    stringArray("decode_latency"),
                    3000L,
                    "device-a"
                )
            )
        )
        val deviceB = syncPackage(
            deviceId = "device-b",
            defaultValues = values(
                "list_resolution" to typedValue("string", JsonPrimitive("1920x1080"), 2000L, "device-b"),
                "perf_overlay_display_items" to typedValue(
                    "stringSet",
                    stringArray("network_latency"),
                    2500L,
                    "device-b"
                )
            )
        )

        val mergedValues = preferenceValues(
            ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(deviceA, deviceB)),
            "defaultPreferences"
        )

        assertEquals("1920x1080", mergedValues["list_resolution"].asJsonObject["value"].asString)
        assertEquals(
            listOf("decode_latency", "network_latency"),
            strings(mergedValues["perf_overlay_display_items"].asJsonObject["value"].asJsonArray)
        )
        assertEquals(3000L, mergedValues["perf_overlay_display_items"].asJsonObject["updatedAt"].asLong)
        assertEquals("device-a", mergedValues["perf_overlay_display_items"].asJsonObject["updatedBy"].asString)
    }

    @Test
    fun mergeUsesDeterministicUpdatedByTieBreakForScalars() {
        val deviceA = syncPackage(
            deviceId = "device-a",
            defaultValues = values(
                "checkbox_enable_hdr" to typedValue("boolean", JsonPrimitive(false), 1000L, "device-a")
            )
        )
        val deviceB = syncPackage(
            deviceId = "device-b",
            defaultValues = values(
                "checkbox_enable_hdr" to typedValue("boolean", JsonPrimitive(true), 1000L, "device-b")
            )
        )

        val mergedValues = preferenceValues(
            ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(deviceA, deviceB)),
            "defaultPreferences"
        )
        val hdr = mergedValues["checkbox_enable_hdr"].asJsonObject

        assertTrue(hdr["value"].asBoolean)
        assertEquals("device-b", hdr["updatedBy"].asString)
    }

    @Test
    fun mergeDedupesCrownProfilesByPayloadAcrossDeviceShards() {
        val deviceA = syncPackage(
            deviceId = "device-a",
            crownProfiles = crownProfiles(
                crownProfile(1L, "A shared profile", "payload-one")
            )
        )
        val deviceB = syncPackage(
            deviceId = "device-b",
            crownProfiles = crownProfiles(
                crownProfile(2L, "B shared profile", "payload-one"),
                crownProfile(3L, "B only profile", "payload-two")
            )
        )

        val merged = ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(deviceA, deviceB, deviceB))
        val profiles = sections(merged)["crownProfiles"].asJsonArray
        val payloads = profiles.map { it.asJsonObject["payload"].asString }.toSet()

        assertEquals(2, profiles.size())
        assertEquals(setOf("payload-one", "payload-two"), payloads)
    }

    @Test
    fun mergeUpdatesCrownProfilesByStableProfileId() {
        val deviceA = syncPackage(
            deviceId = "device-a",
            crownProfiles = crownProfiles(
                crownProfile(
                    sourceConfigId = 1L,
                    name = "Shared profile",
                    payload = "old-payload",
                    profileId = "profile-shared",
                    updatedAt = 1000L,
                    updatedBy = "device-a"
                )
            )
        )
        val deviceB = syncPackage(
            deviceId = "device-b",
            crownProfiles = crownProfiles(
                crownProfile(
                    sourceConfigId = 2L,
                    name = "Shared profile",
                    payload = "new-payload",
                    profileId = "profile-shared",
                    updatedAt = 2000L,
                    updatedBy = "device-b"
                )
            )
        )

        val profiles = sections(
            ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(deviceA, deviceB))
        )["crownProfiles"].asJsonArray
        val profile = profiles[0].asJsonObject

        assertEquals(1, profiles.size())
        assertEquals("profile-shared", profile["profileId"].asString)
        assertEquals("new-payload", profile["payload"].asString)
        assertEquals(2000L, profile["updatedAt"].asLong)
        assertEquals("device-b", profile["updatedBy"].asString)
    }

    @Test
    fun mergePropagatesCrownProfileDeletionByStableProfileId() {
        val deviceA = syncPackage(
            deviceId = "device-a",
            crownProfiles = crownProfiles(
                crownProfile(
                    sourceConfigId = 1L,
                    name = "Shared profile",
                    payload = "old-payload",
                    profileId = "profile-shared",
                    updatedAt = 1000L,
                    updatedBy = "device-a"
                )
            )
        )
        val deviceB = syncPackage(
            deviceId = "device-b",
            crownProfiles = crownProfiles(
                crownProfile(
                    sourceConfigId = 0L,
                    name = "Shared profile",
                    payload = "",
                    profileId = "profile-shared",
                    updatedAt = 2000L,
                    updatedBy = "device-b",
                    deleted = true
                )
            )
        )

        val profiles = sections(
            ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(deviceA, deviceB))
        )["crownProfiles"].asJsonArray
        val profile = profiles[0].asJsonObject

        assertEquals(1, profiles.size())
        assertEquals("profile-shared", profile["profileId"].asString)
        assertTrue(profile["deleted"].asBoolean)
        assertEquals("", profile["payload"].asString)
        assertEquals(2000L, profile["updatedAt"].asLong)
        assertEquals("device-b", profile["updatedBy"].asString)
    }

    @Test
    fun mergeFiltersNonPortableDefaultPreferenceKeys() {
        val deviceA = syncPackage(
            deviceId = "device-a",
            defaultValues = values(
                "config_sync_last_background_sync_error" to typedValue(
                    "string",
                    JsonPrimitive("should stay local"),
                    1000L,
                    "device-a"
                ),
                "list_fps" to typedValue("string", JsonPrimitive("60"), 1000L, "device-a")
            )
        )

        val mergedValues = preferenceValues(
            ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(deviceA)),
            "defaultPreferences"
        )

        assertEquals("60", mergedValues["list_fps"].asJsonObject["value"].asString)
        assertFalse(mergedValues.has("config_sync_last_background_sync_error"))
    }

    @Test
    fun mergePropagatesNewerDeletionTombstone() {
        val deviceA = syncPackage(
            deviceId = "device-a",
            defaultValues = values(
                "list_resolution" to typedValue("string", JsonPrimitive("1920x1080"), 1000L, "device-a")
            )
        )
        val deviceB = syncPackage(
            deviceId = "device-b",
            defaultValues = values(
                "list_resolution" to deletedValue(2000L, "device-b")
            )
        )

        val mergedValues = preferenceValues(
            ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(deviceA, deviceB)),
            "defaultPreferences"
        )
        val resolution = mergedValues["list_resolution"].asJsonObject

        assertEquals("deleted", resolution["type"].asString)
        assertTrue(resolution["value"].isJsonNull)
        assertEquals(2000L, resolution["updatedAt"].asLong)
        assertEquals("device-b", resolution["updatedBy"].asString)
    }

    @Test
    fun mergeKeepsNewerValueOverOlderDeletionTombstone() {
        val deviceA = syncPackage(
            deviceId = "device-a",
            defaultValues = values(
                "list_resolution" to deletedValue(1000L, "device-a")
            )
        )
        val deviceB = syncPackage(
            deviceId = "device-b",
            defaultValues = values(
                "list_resolution" to typedValue("string", JsonPrimitive("1920x1080"), 2000L, "device-b")
            )
        )

        val mergedValues = preferenceValues(
            ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(deviceA, deviceB)),
            "defaultPreferences"
        )
        val resolution = mergedValues["list_resolution"].asJsonObject

        assertEquals("string", resolution["type"].asString)
        assertEquals("1920x1080", resolution["value"].asString)
        assertEquals(2000L, resolution["updatedAt"].asLong)
        assertEquals("device-b", resolution["updatedBy"].asString)
    }

    @Test
    fun legacyPairingBackupPreservesRoutesButNewerAutomaticChoiceClearsPin() {
        fun backup(timestamp: Long, pinned: Boolean? = null): String {
            val pairing = pairingState(updatedAt = timestamp, computerUuid = "gaming-pc")
            val host = pairing.getAsJsonArray("computers")[0].asJsonObject
            if (pinned != null) {
                val endpoint = pairingAddress("Office.Example", 41234)
                host.add("routes", JsonArray().apply { add(endpoint.deepCopy().apply {
                    addProperty("httpsPort", 42000)
                }) })
                host.add("preferredRoute", if (pinned) endpoint else null)
            }
            return syncPackage("local", pairingState = pairing)
        }
        fun merged(vararg backups: String): JsonObject {
            val output = ConfigurationSyncManager.mergeSyncPackagesForTest(backups.toList())
            return sections(output).getAsJsonObject("pairing").getAsJsonArray("computers")[0].asJsonObject
        }
        val pinned = backup(1, pinned = true)
        val inherited = merged(pinned, backup(2))
        assertEquals("office.example", inherited["preferredRoute"].asJsonObject["address"].asString)
        assertEquals(42000, inherited["routes"].asJsonArray[0].asJsonObject["httpsPort"].asInt)

        val auto = backup(3, pinned = false)
        val newestLegacy = backup(4)
        assertTrue(merged(newestLegacy, pinned, auto)["preferredRoute"].isJsonNull)
        assertTrue(merged(auto, pinned, newestLegacy)["preferredRoute"].isJsonNull)
    }

    @Test
    fun mergeChoosesNewerPairingSnapshotAsWhole() {
        val older = syncPackage(
            deviceId = "device-a",
            pairingState = pairingState(
                updatedAt = 1000L,
                uniqueId = "aaaaaaaaaaaaaaaa",
                computerUuid = "old-host"
            )
        )
        val newer = syncPackage(
            deviceId = "device-a",
            pairingState = pairingState(
                updatedAt = 2000L,
                uniqueId = "bbbbbbbbbbbbbbbb",
                computerUuid = "new-host"
            )
        )

        val pairing = sections(
            ConfigurationSyncManager.mergeSyncPackagesForTest(listOf(older, newer))
        )["pairing"].asJsonObject
        val computers = pairing["computers"].asJsonArray

        assertEquals(2000L, pairing["updatedAt"].asLong)
        assertEquals("bbbbbbbbbbbbbbbb", pairing["uniqueId"].asString)
        assertEquals(1, computers.size())
        assertEquals("new-host", computers[0].asJsonObject["uuid"].asString)
    }

    @Test
    fun importedTombstoneKeysStayTrackedForFutureExports() {
        val trackedKeys = ConfigurationSyncManager.trackedKeysAfterImportForTest(
            existingKeys = setOf("list_fps"),
            importedKey = "list_resolution"
        )

        assertEquals(setOf("list_fps", "list_resolution"), trackedKeys)
    }

    @Test
    fun encryptedSyncPackageRoundTripsWithoutLeakingPairingPrivateKey() {
        val pairing = pairingState(
            updatedAt = 2000L,
            uniqueId = "aaaaaaaaaaaaaaaa",
            computerUuid = "encrypted-host"
        ).apply {
            addProperty("clientCertificatePem", "client-cert-plain-text")
            addProperty("clientPrivateKeyPkcs8", "client-key-plain-text")
        }
        val plainPackage = syncPackage(deviceId = "device-a", pairingState = pairing)

        val encryptedPackage = ConfigurationSyncManager.encryptSyncPackageForTest(
            plainPackage,
            "correct horse battery staple"
        )

        assertTrue(ConfigurationSyncManager.isEncryptedSyncPackage(encryptedPackage))
        assertFalse(encryptedPackage.contains("client-key-plain-text"))
        assertFalse(encryptedPackage.contains("client-cert-plain-text"))
        assertEquals(
            plainPackage,
            ConfigurationSyncManager.decryptSyncPackageForTest(encryptedPackage, "correct horse battery staple")
        )
    }

    @Test
    fun encryptedSyncPackageRejectsWrongPassword() {
        val encryptedPackage = ConfigurationSyncManager.encryptSyncPackageForTest(
            syncPackage(deviceId = "device-a"),
            "right-password"
        )

        try {
            ConfigurationSyncManager.decryptSyncPackageForTest(encryptedPackage, "wrong-password")
            fail("Expected encrypted backup decryption to reject the wrong password")
        } catch (_: Exception) {
            // Expected.
        }
    }

    @Test
    fun externalSnapshotRewriteMigratesPlaintextBackupEvenWhenContentMatches() {
        assertTrue(
            ConfigurationSyncManager.shouldWriteExternalSnapshotForTest(
                mergedHash = "same-content",
                externalHash = "same-content",
                externalRequiresEncryptionRewrite = true
            )
        )
        assertTrue(
            ConfigurationSyncManager.shouldWriteExternalSnapshotForTest(
                mergedHash = "new-content",
                externalHash = "old-content",
                externalRequiresEncryptionRewrite = false
            )
        )
        assertFalse(
            ConfigurationSyncManager.shouldWriteExternalSnapshotForTest(
                mergedHash = "same-content",
                externalHash = "same-content",
                externalRequiresEncryptionRewrite = false
            )
        )
    }

    private fun syncPackage(
        deviceId: String,
        defaultValues: JsonObject = JsonObject(),
        touchPointerPresetValues: JsonObject = JsonObject(),
        crownProfiles: JsonArray = JsonArray(),
        pairingState: JsonObject = pairingState()
    ): String {
        val root = JsonObject()
        root.addProperty("schemaVersion", 2)
        root.addProperty("syncId", "$deviceId-sync")
        root.addProperty("deviceId", deviceId)
        root.addProperty("backupDeviceKey", "same-device-backup-key")
        root.addProperty("backupTarget", "sameDevice")
        root.addProperty("packageName", "com.limelight.test")
        root.addProperty("appVersionCode", 1L)
        root.addProperty("appVersionName", "test")
        root.addProperty("exportedAt", 1781010000000L)

        val packageSections = JsonObject()
        packageSections.add("defaultPreferences", preferenceSection(defaultValues))
        packageSections.add("appLastSettings", preferenceSection())
        packageSections.add("customResolutions", preferenceSection())
        packageSections.add("sceneConfigs", preferenceSection())
        packageSections.add("appViewPreferences", preferenceSection())
        packageSections.add("hiddenApps", preferenceSection())
        packageSections.add("touchPointerPresets", preferenceSection(touchPointerPresetValues))
        packageSections.add("crownProfiles", crownProfiles)
        packageSections.add("pairing", pairingState)
        root.add("sections", packageSections)
        return root.toString()
    }

    private fun pairingState(
        updatedAt: Long = 0L,
        uniqueId: String = "",
        computerUuid: String? = null
    ): JsonObject {
        val pairing = JsonObject()
        pairing.addProperty("updatedAt", updatedAt)
        if (uniqueId.isNotBlank()) {
            pairing.addProperty("uniqueId", uniqueId)
        }
        pairing.add("computers", JsonArray().apply {
            if (computerUuid != null) {
                add(pairingComputer(computerUuid))
            }
        })
        return pairing
    }

    private fun pairingComputer(uuid: String): JsonObject {
        val computer = JsonObject()
        computer.addProperty("uuid", uuid)
        computer.addProperty("name", "Gaming PC")
        computer.add("localAddress", pairingAddress("192.168.1.10", 47989))
        computer.add("remoteAddress", null)
        computer.add("manualAddress", null)
        computer.add("ipv6Address", null)
        computer.addProperty("ipv6Disabled", false)
        computer.add("activeAddress", pairingAddress("192.168.1.10", 47989))
        computer.addProperty("httpsPort", 47984)
        computer.addProperty("macAddress", "00:11:22:33:44:55")
        computer.addProperty("pairName", "Moonlight V+")
        computer.addProperty("serverCertificateDer", "c2VydmVyLWNlcnQ=")
        return computer
    }

    private fun pairingAddress(address: String, port: Int): JsonObject {
        val encoded = JsonObject()
        encoded.addProperty("address", address)
        encoded.addProperty("port", port)
        return encoded
    }

    private fun preferenceSection(values: JsonObject = JsonObject()): JsonObject {
        val section = JsonObject()
        section.add("values", values)
        return section
    }

    private fun values(vararg entries: Pair<String, JsonObject>): JsonObject {
        val values = JsonObject()
        for ((key, value) in entries) {
            values.add(key, value)
        }
        return values
    }

    private fun typedValue(
        type: String,
        value: JsonElement,
        updatedAt: Long,
        updatedBy: String
    ): JsonObject {
        val encoded = JsonObject()
        encoded.addProperty("type", type)
        encoded.add("value", value)
        encoded.addProperty("updatedAt", updatedAt)
        encoded.addProperty("updatedBy", updatedBy)
        return encoded
    }

    private fun deletedValue(updatedAt: Long, updatedBy: String): JsonObject {
        val encoded = JsonObject()
        encoded.addProperty("type", "deleted")
        encoded.add("value", null)
        encoded.addProperty("updatedAt", updatedAt)
        encoded.addProperty("updatedBy", updatedBy)
        return encoded
    }

    private fun stringArray(vararg values: String): JsonArray {
        val array = JsonArray()
        for (value in values) {
            array.add(value)
        }
        return array
    }

    private fun crownProfiles(vararg profiles: JsonObject): JsonArray {
        val array = JsonArray()
        for (profile in profiles) {
            array.add(profile)
        }
        return array
    }

    private fun crownProfile(
        sourceConfigId: Long,
        name: String,
        payload: String,
        profileId: String? = null,
        updatedAt: Long? = null,
        updatedBy: String? = null,
        deleted: Boolean = false
    ): JsonObject {
        val profile = JsonObject()
        profile.addProperty("sourceConfigId", sourceConfigId)
        profile.addProperty("name", name)
        profile.addProperty("payload", payload)
        if (profileId != null) {
            profile.addProperty("profileId", profileId)
        }
        if (updatedAt != null) {
            profile.addProperty("updatedAt", updatedAt)
        }
        if (updatedBy != null) {
            profile.addProperty("updatedBy", updatedBy)
        }
        if (deleted) {
            profile.addProperty("deleted", true)
        }
        return profile
    }

    private fun preferenceValues(syncPackage: String, sectionName: String): JsonObject {
        return sections(syncPackage)[sectionName].asJsonObject["values"].asJsonObject
    }

    private fun sections(syncPackage: String): JsonObject {
        return JsonParser.parseString(syncPackage)
            .asJsonObject["sections"]
            .asJsonObject
    }

    private fun strings(array: JsonArray): List<String> {
        return array.map { it.asString }
    }
}
