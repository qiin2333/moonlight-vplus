package com.limelight.binding.video

import com.limelight.preferences.PreferenceConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StandardLowLatencyPolicyTest {

    @Test
    fun matchesXringHardwareDecodersOnly() {
        assertTrue(StandardLowLatencyPolicy.isXringDecoder("c2.xring.avc.decoder"))
        assertTrue(StandardLowLatencyPolicy.isXringDecoder("c2.xring.hevc.decoder"))
        assertTrue(StandardLowLatencyPolicy.isXringDecoder("c2.xring.av1.decoder"))
        assertTrue(StandardLowLatencyPolicy.isXringDecoder("c2.xring.dolby.decoder"))
        assertFalse(StandardLowLatencyPolicy.isXringDecoder("c2.xring.avc.encoder"))
        assertFalse(StandardLowLatencyPolicy.isXringDecoder("c2.qti.avc.decoder"))
    }

    @Test
    fun requiresApi30AndAppliesStrictlyToXringDecoders() {
        assertFalse(
            StandardLowLatencyPolicy.isEligible(
                sdkInt = 29,
                decoderName = "c2.xring.avc.decoder",
                mimeType = "video/avc",
                hevcLowLatencyMode = PreferenceConfiguration.HEVC_LOW_LATENCY_AUTO,
            )
        )
        assertTrue(
            StandardLowLatencyPolicy.isEligible(
                sdkInt = 30,
                decoderName = "c2.xring.avc.decoder",
                mimeType = "video/avc",
                hevcLowLatencyMode = PreferenceConfiguration.HEVC_LOW_LATENCY_AUTO,
            )
        )
        // Non-XRing decoders stay on LEGACY_LADDER so Qualcomm/MTK tiers remain unchanged.
        assertFalse(
            StandardLowLatencyPolicy.isEligible(
                sdkInt = 34,
                decoderName = "c2.qti.hevc.decoder",
                mimeType = "video/hevc",
                hevcLowLatencyMode = PreferenceConfiguration.HEVC_LOW_LATENCY_AUTO,
            )
        )
        assertFalse(
            StandardLowLatencyPolicy.isEligible(
                sdkInt = 34,
                decoderName = "c2.mtk.hevc.decoder",
                mimeType = "video/hevc",
                hevcLowLatencyMode = PreferenceConfiguration.HEVC_LOW_LATENCY_AUTO,
            )
        )
    }

    @Test
    fun twoStageFallbackProgressesFromExtraToStandardOnlyThenDefault() {
        val s0 = StandardLowLatencyPolicy.stageForAttempt(standardLowLatencyEligible = true, attempt = 0)
        val s1 = StandardLowLatencyPolicy.stageForAttempt(standardLowLatencyEligible = true, attempt = 1)
        val s2 = StandardLowLatencyPolicy.stageForAttempt(standardLowLatencyEligible = true, attempt = 2)
        val legacy = StandardLowLatencyPolicy.stageForAttempt(standardLowLatencyEligible = false, attempt = 0)

        assertEquals(StandardLowLatencyPolicy.ConfigureStage.EXTRA_AND_STANDARD, s0)
        assertEquals(StandardLowLatencyPolicy.ConfigureStage.STANDARD_ONLY, s1)
        assertEquals(StandardLowLatencyPolicy.ConfigureStage.DEFAULT_NO_LOW_LATENCY, s2)
        assertEquals(StandardLowLatencyPolicy.ConfigureStage.LEGACY_LADDER, legacy)

        assertTrue(StandardLowLatencyPolicy.hasMoreStages(true, s0, legacyMoreAttempts = false))
        assertTrue(StandardLowLatencyPolicy.hasMoreStages(true, s1, legacyMoreAttempts = false))
        assertFalse(StandardLowLatencyPolicy.hasMoreStages(true, s2, legacyMoreAttempts = true))
    }

    @Test
    fun hevcLowLatencyOffDoesNotDisableAvcOrAv1OnXring() {
        assertFalse(
            StandardLowLatencyPolicy.isEligible(
                sdkInt = 36,
                decoderName = "c2.xring.hevc.decoder",
                mimeType = "video/hevc",
                hevcLowLatencyMode = PreferenceConfiguration.HEVC_LOW_LATENCY_OFF,
            )
        )
        assertTrue(
            StandardLowLatencyPolicy.isEligible(
                sdkInt = 36,
                decoderName = "c2.xring.avc.decoder",
                mimeType = "video/avc",
                hevcLowLatencyMode = PreferenceConfiguration.HEVC_LOW_LATENCY_OFF,
            )
        )
        assertTrue(
            StandardLowLatencyPolicy.isEligible(
                sdkInt = 36,
                decoderName = "c2.xring.av1.decoder",
                mimeType = "video/av01",
                hevcLowLatencyMode = PreferenceConfiguration.HEVC_LOW_LATENCY_OFF,
            )
        )
    }

    @Test
    fun configureWithFallbackStopsAtStageZeroWhenAccepted() {
        val tried = mutableListOf<Pair<StandardLowLatencyPolicy.ConfigureStage, Boolean>>()
        val fallbacks = mutableListOf<Triple<StandardLowLatencyPolicy.ConfigureStage, StandardLowLatencyPolicy.ConfigureStage, String?>>()

        val ok = StandardLowLatencyPolicy.configureWithFallback(
            maxAttempts = 10,
            attemptStage = { stage, isFinal ->
                tried += stage to isFinal
                StandardLowLatencyPolicy.ConfigureAttempt(configured = true)
            },
            onFallback = { from, to, reason -> fallbacks += Triple(from, to, reason) },
        )

        assertTrue(ok)
        assertEquals(
            listOf(StandardLowLatencyPolicy.ConfigureStage.EXTRA_AND_STANDARD to false),
            tried,
        )
        assertTrue(fallbacks.isEmpty())
    }

    @Test
    fun configureWithFallbackRetriesStandardOnlyAfterStageZeroFailure() {
        val tried = mutableListOf<Pair<StandardLowLatencyPolicy.ConfigureStage, Boolean>>()
        val fallbacks = mutableListOf<Triple<StandardLowLatencyPolicy.ConfigureStage, StandardLowLatencyPolicy.ConfigureStage, String?>>()

        val ok = StandardLowLatencyPolicy.configureWithFallback(
            maxAttempts = 10,
            attemptStage = { stage, isFinal ->
                tried += stage to isFinal
                if (stage == StandardLowLatencyPolicy.ConfigureStage.EXTRA_AND_STANDARD) {
                    StandardLowLatencyPolicy.ConfigureAttempt(configured = false, failureReason = "vendor key rejected")
                } else {
                    StandardLowLatencyPolicy.ConfigureAttempt(configured = true)
                }
            },
            onFallback = { from, to, reason -> fallbacks += Triple(from, to, reason) },
        )

        assertTrue(ok)
        assertEquals(
            listOf(
                StandardLowLatencyPolicy.ConfigureStage.EXTRA_AND_STANDARD to false,
                StandardLowLatencyPolicy.ConfigureStage.STANDARD_ONLY to false,
            ),
            tried,
        )
        assertEquals(
            listOf(
                Triple(
                    StandardLowLatencyPolicy.ConfigureStage.EXTRA_AND_STANDARD,
                    StandardLowLatencyPolicy.ConfigureStage.STANDARD_ONLY,
                    "vendor key rejected",
                )
            ),
            fallbacks,
        )
    }

    @Test
    fun configureWithFallbackReachesDefaultAndMarksFinalAttemptAfterAllFailures() {
        val tried = mutableListOf<Pair<StandardLowLatencyPolicy.ConfigureStage, Boolean>>()
        val fallbacks = mutableListOf<Triple<StandardLowLatencyPolicy.ConfigureStage, StandardLowLatencyPolicy.ConfigureStage, String?>>()

        val ok = StandardLowLatencyPolicy.configureWithFallback(
            maxAttempts = 10,
            attemptStage = { stage, isFinal ->
                tried += stage to isFinal
                StandardLowLatencyPolicy.ConfigureAttempt(configured = false, failureReason = "fail-$stage")
            },
            onFallback = { from, to, reason -> fallbacks += Triple(from, to, reason) },
        )

        assertFalse(ok)
        assertEquals(
            listOf(
                StandardLowLatencyPolicy.ConfigureStage.EXTRA_AND_STANDARD to false,
                StandardLowLatencyPolicy.ConfigureStage.STANDARD_ONLY to false,
                StandardLowLatencyPolicy.ConfigureStage.DEFAULT_NO_LOW_LATENCY to true,
            ),
            tried,
        )
        assertEquals(
            listOf(
                Triple(
                    StandardLowLatencyPolicy.ConfigureStage.EXTRA_AND_STANDARD,
                    StandardLowLatencyPolicy.ConfigureStage.STANDARD_ONLY,
                    "fail-EXTRA_AND_STANDARD",
                ),
                Triple(
                    StandardLowLatencyPolicy.ConfigureStage.STANDARD_ONLY,
                    StandardLowLatencyPolicy.ConfigureStage.DEFAULT_NO_LOW_LATENCY,
                    "fail-STANDARD_ONLY",
                ),
            ),
            fallbacks,
        )
    }
}
