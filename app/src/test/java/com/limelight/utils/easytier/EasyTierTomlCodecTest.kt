package com.limelight.utils.easytier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyTierTomlCodecTest {
    @Test
    fun buildPreservesEmptyNetworkSecret() {
        val toml = EasyTierTomlCodec.build(EasyTierConfigUiState(
                networkName = "easytier",
                networkSecret = ""
        ))

        assertTrue(toml.contains("network_secret = \"\""))
    }

    @Test
    fun buildUsesDefaultIpv4WhenConfigIpv4IsBlank() {
        val toml = EasyTierTomlCodec.build(EasyTierConfigUiState(ipv4 = ""))

        assertTrue(toml.contains("ipv4 = \"10.0.0.1/24\""))
    }

    @Test
    fun stringsRoundTripEscapedCharacters() {
        val original = EasyTierConfigUiState(
                networkName = "easy\"tier\\name",
                networkSecret = "line1\nline2\\secret\"",
                ipv4 = "10.0.0.6",
                peers = "tcp://example.com/path\\with\"quote"
        )

        val parsed = EasyTierTomlCodec.parseConfig(EasyTierTomlCodec.build(original))

        assertEquals(original.networkName, parsed.networkName)
        assertEquals(original.networkSecret, parsed.networkSecret)
        assertEquals(original.peers, parsed.peers)
    }

    @Test
    fun listenersArrayRoundTripsEscapedItems() {
        val original = EasyTierConfigUiState(
                listeners = "udp://0.0.0.0:11010\ntcp://host/with\\slash\nwg://host/with\"quote"
        )

        val parsed = EasyTierTomlCodec.parseConfig(EasyTierTomlCodec.build(original))

        assertEquals(original.listeners, parsed.listeners)
    }

    @Test
    fun secureModeIsOmittedFromDefaultConfig() {
        val toml = EasyTierTomlCodec.build(EasyTierConfigUiState())

        assertFalse(toml.contains("[secure_mode]"))
    }

    @Test
    fun secureModeIdentityRoundTripsAndPrivateKeyIsRedactedFromToString() {
        val secureMode = EasyTierSecureModeConfig().withEnabled(true)
        val original = EasyTierConfigUiState(secureMode = secureMode)

        val toml = EasyTierTomlCodec.build(original)
        val parsed = EasyTierTomlCodec.parseConfig(toml)

        assertTrue(toml.contains("[secure_mode]"))
        assertEquals(secureMode, parsed.secureMode)
        assertTrue(secureMode.localPrivateKey.isNotBlank())
        assertTrue(secureMode.localPublicKey.isNotBlank())
        assertEquals(secureMode, secureMode.withEnabled(true))
        assertFalse(secureMode.toString().contains(secureMode.localPrivateKey))
    }

    @Test
    fun disablingSecureModeKeepsTheGeneratedIdentity() {
        val enabled = EasyTierSecureModeConfig().withEnabled(true)
        val disabled = enabled.withEnabled(false)

        assertFalse(disabled.enabled)
        assertEquals(enabled.localPrivateKey, disabled.localPrivateKey)
        assertEquals(enabled.localPublicKey, disabled.localPublicKey)
        assertEquals(disabled, EasyTierTomlCodec.parseConfig(EasyTierTomlCodec.build(
                EasyTierConfigUiState(secureMode = disabled)
        )).secureMode)
    }

    @Test
    fun secureModeDerivesMissingPublicKeyFromValidPrivateKey() {
        val generated = EasyTierSecureModeConfig().withEnabled(true)
        val privateOnly = EasyTierSecureModeConfig(
                enabled = true,
                localPrivateKey = generated.localPrivateKey
        ).withEnabled(true)

        assertEquals(generated.localPublicKey, privateOnly.localPublicKey)
        assertEquals(generated.localPrivateKey, privateOnly.localPrivateKey)
    }

    @Test
    fun secureModeParsesWhitespaceAndLiteralStringKeyAssignments() {
        val generated = EasyTierSecureModeConfig().withEnabled(true)
        val toml = "[secure_mode]\n" +
                "enabled=true\n" +
                "local_private_key   = '" + generated.localPrivateKey + "'\n" +
                "local_public_key=\"" + generated.localPublicKey + "\"\n"

        assertEquals(generated, EasyTierTomlCodec.parseConfig(toml).secureMode)
    }

    @Test
    fun peerTablesKeepTheirOwnKeysAcrossWhitespaceQuotesAndOtherSections() {
        val toml = """
            [[ peer ]]
            peer_public_key='first='
            uri="tcp://one#fragment" # comment
            [["peer"]]
            uri = "tcp://two"
            [other]
            uri = "ignored"
            peer_public_key = "ignored"
            [[peer]]
            peer_public_key = "orphan"
            [['peer']]
            uri = 'tcp://three'
            peer_public_key  = "third="
        """.trimIndent()
        val parsed = EasyTierTomlCodec.parseConfig(toml)
        assertEquals("tcp://one#fragment\ntcp://two\ntcp://three", parsed.peers)
        assertEquals(mapOf(PeerAddress("tcp://one#fragment") to "first=",
                PeerAddress("tcp://three") to "third="), parsed.peerPublicKeys)
        assertEquals(parsed.peerPublicKeys, EasyTierTomlCodec.parseConfig(EasyTierTomlCodec.build(parsed)).peerPublicKeys)
    }

    @Test
    fun removingAndReorderingPeersWhileDisabledKeepsPinsOnTheirOwnAddresses() {
        val original = EasyTierConfigUiState(
                peers = "one\ntwo\nthree",
                peerPublicKeys = mapOf(PeerAddress("one") to "a", PeerAddress("two") to "b", PeerAddress("three") to "c")
        )
        val edited = original.copy(peers = "three\n\nnew\n two ").withoutRemovedPeers()
        assertFalse(edited.peerPublicKeys.containsKey(PeerAddress("one")))
        val parsed = EasyTierTomlCodec.parseConfig(EasyTierTomlCodec.build(edited))
        assertEquals("three\nnew\ntwo", parsed.peers)
        assertEquals(mapOf(PeerAddress("three") to "c", PeerAddress("two") to "b"), parsed.peerPublicKeys)
    }

    @Test
    fun closingWithoutSavingKeepsIdentityButDoesNotEnableSecureMode() {
        val key = EasyTierSecureModeConfig().withEnabled(true)
        val original = "hostname = \"custom\"\n[flags]\n"
        val stored = EasyTierTomlCodec.restoreSecurity(original, "", key.localPrivateKey)
        val reopened = EasyTierTomlCodec.parseConfig(stored)
        assertEquals(key.withEnabled(false), reopened.secureMode)
        assertEquals(key, reopened.secureMode.withEnabled(true))
        assertTrue(stored.startsWith(original))
        assertEquals(stored, EasyTierTomlCodec.restoreSecurity(stored, EasyTierTomlCodec.securityBackup(reopened)))
    }

    @Test
    fun rollbackRecoversSavedModeAndPinsOnlyForMatchingPeersBeforeServiceStarts() {
        val saved = EasyTierConfigUiState(
                peers = "one\ntwo\nthree",
                peerPublicKeys = mapOf(PeerAddress("one") to "a", PeerAddress("two") to "b", PeerAddress("three") to "c"),
                secureMode = EasyTierSecureModeConfig().withEnabled(true)
        )
        val backup = EasyTierTomlCodec.securityBackup(saved)
        val older = """
            hostname = "custom"
            [[peer]]
            uri="three"
            [[peer]]
            uri = "new"
            [[peer]]
            uri = "two"
            [flags]
            custom = true
        """.trimIndent()
        val restored = EasyTierTomlCodec.restoreSecurity(older, backup)
        val config = EasyTierTomlCodec.parseConfig(restored)
        assertEquals(saved.secureMode, config.secureMode)
        assertEquals(mapOf(PeerAddress("three") to "c", PeerAddress("two") to "b"), config.peerPublicKeys)
        assertTrue(restored.contains("custom = true"))
        assertEquals(restored, EasyTierTomlCodec.restoreSecurity(restored, backup))
    }

    @Test
    fun explicitDisabledSectionAndClearedPinOverrideOldBackup() {
        val saved = EasyTierConfigUiState(peers = "one", peerPublicKeys = mapOf(PeerAddress("one") to "a"),
                secureMode = EasyTierSecureModeConfig().withEnabled(true))
        val updated = EasyTierTomlCodec.build(saved.copy(secureMode = saved.secureMode.withEnabled(false),
                peerPublicKeys = emptyMap()))
        assertEquals(updated, EasyTierTomlCodec.restoreSecurity(updated, EasyTierTomlCodec.securityBackup(saved)))
    }

    @Test
    fun repeatedUriKeepsItsOwnOptionalPinAfterRoundTrip() {
        val config = EasyTierConfigUiState(peers = "same\nother\nsame",
                peerPublicKeys = mapOf(PeerAddress("same", 1) to "second"))
        val parsed = EasyTierTomlCodec.parseConfig(EasyTierTomlCodec.build(config))
        assertEquals(config.peerPublicKeys, parsed.peerPublicKeys)
    }

    @Test
    fun runtimeRepairsPublicKeyWithoutRewritingUnrelatedOptions() {
        val mode = EasyTierSecureModeConfig().withEnabled(true)
        val toml = "[ secure_mode ]\nenabled=true\nlocal_private_key='" + mode.localPrivateKey +
                "'\nlocal_public_key='wrong'\n[flags]\ncustom = true"
        val restored = EasyTierTomlCodec.restoreSecurity(toml, "")
        assertEquals(mode, EasyTierTomlCodec.parseConfig(restored).secureMode)
        assertTrue(restored.endsWith("[flags]\ncustom = true"))
    }

    @Test
    fun duplicateCountChangeRequiresReviewInEditorAndRollback() {
        val original = EasyTierConfigUiState(
                peers = "same\nother\nsame",
                peerPublicKeys = mapOf(PeerAddress("same") to "first", PeerAddress("other") to "keep",
                        PeerAddress("same", 1) to "last"),
                secureMode = EasyTierSecureModeConfig().withEnabled(true))
        val edited = original.withPeers("other\nsame")
        val oldToml = EasyTierTomlCodec.build(EasyTierConfigUiState(peers = edited.peers))
        val (_, restored) = EasyTierTomlCodec.recoverConfig(oldToml, EasyTierTomlCodec.securityBackup(original), "")
        for (config in listOf(edited, restored)) {
            assertEquals(setOf("same"), config.pinsToConfirm)
            assertEquals(mapOf(PeerAddress("other") to "keep"), config.peerPublicKeys)
            assertTrue(config.withPeers("other").withoutRemovedPeers().pinsToConfirm.isEmpty())
        }
    }

    @Test
    fun invalidPrivateKeyIsPreservedAndCanBeDisabled() {
        for (key in listOf("!!!", "YQ==")) {
            val toml = "[secure_mode]\nenabled=true\nlocal_private_key='$key'\n"
            val (restored, config) = EasyTierTomlCodec.recoverConfig(toml, "", "")
            assertEquals(toml, restored)
            assertTrue(config.secureMode.hasInvalidPrivateKey())
            assertTrue(config.secureMode.enabled)
            val disabled = config.secureMode.withEnabled(false)
            assertFalse(disabled.enabled)
            assertEquals(key, disabled.localPrivateKey)
        }
    }

    @Test
    fun recoveryIgnoresApparentTablesAndAssignmentsInMultilineValues() {
        val backup = EasyTierTomlCodec.securityBackup(EasyTierConfigUiState(
                peers = "real", peerPublicKeys = mapOf(PeerAddress("real") to "pin"),
                secureMode = EasyTierSecureModeConfig().withEnabled(true)))
        for (delimiter in listOf("'''", "\"\"\"")) {
            val text = "note = $delimiter\n[secure_mode]\nenabled = true\n[[peer]]\nuri='real'\n$delimiter\n" +
                    "groups = [\n ['peer'],\n ['secure_mode']\n]\n"
            val toml = text + "[[peer]]\nuri='real'\n"
            val restored = EasyTierTomlCodec.restoreSecurity(toml, backup)
            assertTrue(restored.startsWith(text))
            val parsed = EasyTierTomlCodec.parseConfig(restored)
            assertEquals("real", parsed.peers)
            assertEquals("pin", parsed.peerPublicKeys[PeerAddress("real")])
            assertTrue(parsed.secureMode.enabled)
        }
    }

    @Test
    fun repairingIdentityKeepsKeyLikeLinesInsideMultilineStrings() {
        val mode = EasyTierSecureModeConfig().withEnabled(true)
        val text = "note = '''\nlocal_private_key = 'example'\nlocal_public_key = 'example'\n'''\n"
        val toml = "[secure_mode]\nenabled=true\n" + text + "local_private_key='" + mode.localPrivateKey + "'\n"
        val restored = EasyTierTomlCodec.restoreSecurity(toml, "")
        assertTrue(restored.contains(text))
        assertEquals(mode, EasyTierTomlCodec.parseConfig(restored).secureMode)
    }

    @Test
    fun tripleQuotedIdentityAndPinSurviveRecoveryAndUnrelatedEdits() {
        val mode = EasyTierSecureModeConfig().withEnabled(true)
        for (quote in listOf("'''", "\"\"\"")) {
            val toml = "[[peer]]\nuri='one'\npeer_public_key=$quote\n" + mode.localPublicKey + quote +
                    " # key\n[secure_mode]\nenabled=true\nlocal_private_key=$quote" +
                    mode.localPrivateKey + quote + "\nlocal_public_key=$quote\n" + mode.localPublicKey + quote
            val (restored, config) = EasyTierTomlCodec.recoverConfig(toml, "", "")
            assertEquals(toml, restored)
            assertEquals(mode, config.secureMode)
            assertEquals(mode.localPublicKey, config.peerPublicKeys[PeerAddress("one")])
            val edited = EasyTierTomlCodec.build(config.copy(latencyFirst = true))
            val backup = EasyTierTomlCodec.securityBackup(config)
            for (saved in listOf(edited, backup)) {
                val parsed = EasyTierTomlCodec.parseConfig(saved)
                assertEquals(mode, parsed.secureMode)
                assertEquals(config.peerPublicKeys, parsed.peerPublicKeys)
            }
        }
    }

    @Test
    fun repairReplacesCompleteMultilineKeyAssignmentsAndFoldsEscapedNewlines() {
        val mode = EasyTierSecureModeConfig().withEnabled(true)
        val wrapped = mode.localPrivateKey.chunked(16).joinToString("\\\n    ")
        val toml = "[secure_mode]\nenabled=true\nlocal_private_key=\"\"\"\n" + wrapped +
                "\"\"\"\nlocal_public_key='''\nwrong'''\n[flags]\nlatency_first=true"
        val restored = EasyTierTomlCodec.restoreSecurity(toml, "")
        assertEquals(mode, EasyTierTomlCodec.parseConfig(restored).secureMode)
        assertFalse(org.tomlj.Toml.parse(restored).hasErrors())
        assertTrue(restored.endsWith("[flags]\nlatency_first=true"))
    }

    @Test
    fun mixedListenerQuotesAndCommentsRoundTrip() {
        val toml = """
            listeners = [
                'tcp://one/#literal', # "not a listener"
                "udp://two/a,b", # 'ignored'
                'wg://three/path\literal'
            ] # "another example" ]
        """.trimIndent()
        val config = EasyTierTomlCodec.parseConfig(toml)
        assertEquals("tcp://one/#literal\nudp://two/a,b\nwg://three/path\\literal", config.listeners)
        val edited = EasyTierTomlCodec.build(config.copy(latencyFirst = true))
        assertEquals(config.listeners, EasyTierTomlCodec.parseConfig(edited).listeners)
    }

    @Test
    fun inlineIdentityOverridesBackupAndDoesNotCreateDuplicateTable() {
        val mode = EasyTierSecureModeConfig().withEnabled(true)
        val backup = EasyTierTomlCodec.securityBackup(EasyTierConfigUiState(
                secureMode = EasyTierSecureModeConfig().withEnabled(true)))
        val toml = "secure_mode = { enabled = true, local_private_key = '" + mode.localPrivateKey +
                "', local_public_key = '" + mode.localPublicKey + "' }\nhostname = 'custom'"
        val (restored, config) = EasyTierTomlCodec.recoverConfig(toml, backup, "")
        assertEquals(toml, restored)
        assertEquals(mode, config.secureMode)
        val partial = toml.replace(", local_public_key = '" + mode.localPublicKey + "'", "")
        val repaired = EasyTierTomlCodec.restoreSecurity(partial, backup)
        assertFalse(org.tomlj.Toml.parse(repaired).hasErrors())
        assertEquals(mode, EasyTierTomlCodec.parseConfig(repaired).secureMode)
        assertTrue(repaired.endsWith("hostname = 'custom'"))
    }

    @Test
    fun quotedSeparatorsInTableNamesAndKeysDoNotHideTheIdentity() {
        val mode = EasyTierSecureModeConfig().withEnabled(true)
        val toml = "\"note=tag\" = \"hello\"\n[\"a#b\"] # comment\n'key=1' = 'value'\n" +
                "[secure_mode]\n'enabled'=true\n\"local_private_key\"='" + mode.localPrivateKey + "'"
        val restored = EasyTierTomlCodec.restoreSecurity(toml, "")
        assertEquals(mode, EasyTierTomlCodec.parseConfig(restored).secureMode)
        assertEquals("value", org.tomlj.Toml.parse(restored).getString("\"a#b\".\"key=1\""))
    }

    @Test
    fun replacementChangesOnlyLocalIdentityAndSurvivesRecovery() {
        val mode = EasyTierSecureModeConfig().withEnabled(true)
        for (enabled in listOf(true, false)) {
            val original = EasyTierConfigUiState(
                    secureMode = mode.withEnabled(enabled), networkName = "custom", peers = "one",
                    peerPublicKeys = mapOf(PeerAddress("one") to "pin"))
            val toml = EasyTierTomlCodec.build(original) + "custom_setting = 'retain'\n"
            val updated = EasyTierTomlCodec.rotateIdentity(toml)
            val parsed = EasyTierTomlCodec.parseConfig(updated)
            assertEquals(enabled, parsed.secureMode.enabled)
            assertFalse(parsed.secureMode.localPrivateKey == mode.localPrivateKey)
            assertFalse(parsed.secureMode.localPublicKey == mode.localPublicKey)
            assertFalse(updated.contains(mode.localPrivateKey))
            assertEquals("retain", org.tomlj.Toml.parse(updated).getString("secure_mode.custom_setting"))
            assertEquals(parsed.secureMode, parsed.secureMode.withEnabled(true).withEnabled(enabled))
            assertEquals(original.peerPublicKeys, parsed.peerPublicKeys)
            val backup = EasyTierTomlCodec.securityBackup(parsed)
            val restored = EasyTierTomlCodec.restoreSecurity("[[peer]]\nuri='one'", backup)
            assertEquals(parsed.secureMode, EasyTierTomlCodec.parseConfig(restored).secureMode)
        }
    }

    @Test
    fun replacingInvalidInlineIdentityKeepsQuotedFieldsAndDisabledMode() {
        val toml = "secure_mode = {enabled=false, 'note=tag'='keep', local_private_key='!!!'}"
        val updated = EasyTierTomlCodec.rotateIdentity(toml)
        val mode = EasyTierTomlCodec.parseConfig(updated).secureMode
        assertFalse(mode.enabled)
        assertFalse(mode.hasInvalidPrivateKey())
        assertTrue(mode.localPublicKey.isNotBlank())
        assertEquals("keep", org.tomlj.Toml.parse(updated).getString("secure_mode.\"note=tag\""))
    }

    @Test
    fun settingsAreReadOnlyFromTheirOwningTables() {
        val toml = """
            ipv4 = "10.0.0.5/24"
            [metadata]
            "network_name" = "wrong"
            network_secret = "wrong"
            enable_encryption = false
            listeners = ["wrong"]
            [network_identity]
            network_name = "actual"
            network_secret = "original"
            [flags]
            enable_encryption = true
        """.trimIndent()
        val config = EasyTierTomlCodec.parseConfig(toml)
        assertEquals("actual", config.networkName)
        assertEquals("original", config.networkSecret)
        assertFalse(config.disableEncryption)
        assertEquals("", config.listeners)
        val edited = EasyTierTomlCodec.build(config.copy(latencyFirst = true))
        assertEquals("actual", org.tomlj.Toml.parse(edited).getString("network_identity.network_name"))
    }

    @Test
    fun dottedKeysKeepTheirPathsDuringRepairAndRotation() {
        val mode = EasyTierSecureModeConfig().withEnabled(true)
        val original = """
            "secure_mode" . enabled = false
            secure_mode.'local_private_key' = '__PRIVATE__'
            "secure_mode.enabled" = true
            network_identity."network_name" = "actual"
            flags.enable_encryption = false
        """.trimIndent().replace("__PRIVATE__", mode.localPrivateKey)
        val parsed = EasyTierTomlCodec.parseConfig(original)
        assertFalse(parsed.secureMode.enabled)
        assertEquals(mode, parsed.secureMode.withEnabled(true))
        assertTrue(parsed.disableEncryption)
        assertEquals("actual", parsed.networkName)
        val repaired = EasyTierTomlCodec.restoreSecurity(original.replace("enabled = false", "enabled = true"), "")
        assertEquals(mode, EasyTierTomlCodec.parseConfig(repaired).secureMode)
        val rotated = EasyTierTomlCodec.rotateIdentity(original)
        val check = org.tomlj.Toml.parse(rotated)
        assertFalse(check.hasErrors())
        assertEquals(false, check.getBoolean("secure_mode.enabled"))
        assertEquals(true, check.getBoolean("\"secure_mode.enabled\""))
        assertFalse(mode.localPrivateKey == check.getString("secure_mode.local_private_key"))
        assertTrue(check.getString("secure_mode.local_public_key")!!.isNotEmpty())
    }

    @Test
    fun nestedTablesCannotImpersonateSecurityOrPeers() {
        val toml = """
            ["secure_mode".metadata]
            enabled = false
            local_private_key = 'untouched'
            [secure_mode]
            enabled = true
            [["peer".x]]
            uri = 'phantom'
            [[peer]]
            uri = 'actual'
            "peer_public_key".metadata = 'ignored'
        """.trimIndent()
        val config = EasyTierTomlCodec.parseConfig(toml)
        assertTrue(config.secureMode.enabled)
        assertTrue(config.secureMode.localPrivateKey.isEmpty())
        assertEquals("actual", config.peers)
        assertTrue(config.peerPublicKeys.isEmpty())
        val rotated = EasyTierTomlCodec.rotateIdentity(toml)
        assertTrue(rotated.contains("local_private_key = 'untouched'"))
        assertTrue(EasyTierTomlCodec.parseConfig(rotated).secureMode.localPrivateKey.isNotEmpty())
    }

    @Test
    fun failedBackupWriteCannotLoseExplicitPinConfirmationOnStart() {
        val oldPolicy = EasyTierConfigUiState(peers = "same\nsame",
                peerPublicKeys = mapOf(PeerAddress("same") to "first", PeerAddress("same", 1) to "last"))
        val backup = EasyTierTomlCodec.securityBackup(oldPolicy)
        val toml = EasyTierTomlCodec.build(EasyTierConfigUiState(peers = "same"))
        val confirmed = EasyTierTomlCodec.parseConfig(toml)
        assertFalse(EasyTierTomlCodec.canStartFromStorage(toml, backup, confirmed))
        assertTrue(EasyTierTomlCodec.canStartFromStorage(toml, "", confirmed))
        val durable = confirmed.copy(secureMode = EasyTierSecureModeConfig().withEnabled(true))
        assertTrue(EasyTierTomlCodec.canStartFromStorage(EasyTierTomlCodec.build(durable), "", durable))
    }

    @Test
    fun metadataAloneDoesNotSuppressSecurityRecoveryOrRedefineItsTable() {
        val mode = EasyTierSecureModeConfig().withEnabled(true)
        val original = EasyTierConfigUiState(peers = "one", secureMode = mode,
                peerPublicKeys = mapOf(PeerAddress("one") to "pin"))
        val backup = EasyTierTomlCodec.securityBackup(original)
        for (metadata in listOf("secure_mode.metadata.value = 1", "\"secure_mode\".metadata = { value = 1 }",
                "[secure_mode.metadata]\nvalue = 1")) {
            val toml = metadata + "\n[[peer]]\nuri = 'one'"
            val (restored, config) = EasyTierTomlCodec.recoverConfig(toml, backup, "")
            assertEquals(mode, config.secureMode)
            assertEquals(original.peerPublicKeys, config.peerPublicKeys)
            assertEquals(restored, EasyTierTomlCodec.restoreSecurity(restored, backup))
            for (document in listOf(restored, EasyTierTomlCodec.rotateIdentity(toml))) {
                val parsed = org.tomlj.Toml.parse(document)
                assertFalse(parsed.hasErrors())
                assertEquals(1L, parsed.getLong("secure_mode.metadata.value"))
                assertTrue(parsed.getString("secure_mode.local_public_key")!!.isNotEmpty())
            }
        }
    }

    @Test
    fun unicodeEscapesRoundTripWithoutDecodingLiteralStrings() {
        val toml = """
            listeners = ["tcp://\U00000061"]
            [network_identity]
            network_name = "a\U0001F600b"
            network_secret = '\U0001F600'
            [[peer]]
            uri = "tcp://host/\u00E9\U0001F600"
        """.trimIndent()
        val config = EasyTierTomlCodec.parseConfig(toml)
        assertEquals("a😀b", config.networkName)
        assertEquals("\\U0001F600", config.networkSecret)
        assertEquals("tcp://a", config.listeners)
        assertEquals("tcp://host/é😀", config.peers)
        val saved = EasyTierTomlCodec.build(config.copy(latencyFirst = true))
        assertEquals("a😀b", org.tomlj.Toml.parse(saved).getString("network_identity.network_name"))
        assertEquals(config.peers, EasyTierTomlCodec.parseConfig(saved).peers)
    }

    @Test
    fun unicodeEscapesRejectSurrogatesOutOfRangeAndMalformedDigits() {
        for (escape in listOf("\\U0000D800", "\\uDFFF", "\\U00110000", "\\UFFFFFFFF",
                "\\U0001F60", "\\U+0000001", "\\U0000000Z")) {
            val result = runCatching { EasyTierTomlCodec.parseConfig("[network_identity]\nnetwork_name = \"$escape\"") }
            assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test
    fun savingAnOlderPanelKeepsTheReplacementIdentityAndUnrelatedDraftEdits() {
        val original = EasyTierConfigUiState(secureMode = EasyTierSecureModeConfig().withEnabled(true))
        val stale = original.copy(latencyFirst = true, secureMode = original.secureMode.withEnabled(false))
        val rotated = EasyTierTomlCodec.rotateIdentity(EasyTierTomlCodec.build(original))
        val current = EasyTierTomlCodec.parseConfig(rotated).secureMode
        val updated = stale.withStoredIdentity(current)
        assertTrue(updated.latencyFirst)
        assertFalse(updated.secureMode.enabled)
        for (toml in listOf(EasyTierTomlCodec.build(updated), EasyTierTomlCodec.securityBackup(updated))) {
            val persisted = EasyTierTomlCodec.parseConfig(toml).secureMode
            assertEquals(current, persisted.withEnabled(true))
            assertFalse(toml.contains(original.secureMode.localPrivateKey))
        }
    }
}
