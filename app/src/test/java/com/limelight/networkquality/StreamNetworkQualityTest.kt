package com.limelight.networkquality

import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.PairingManager.PairState
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamNetworkQualityTest {
    @Test
    fun aProbeCannotOutliveItsNetworkOrPairing() {
        val tested = ComputerDetails().apply {
            uuid = "host"
            serverCert = HeldCertificate.Builder().build().certificate
            routeNetworkGeneration = 1
        }
        assertTrue(tested.matchesProbeHost(ComputerDetails(tested)))
        assertFalse(tested.matchesProbeHost(null))
        assertFalse(tested.matchesProbeHost(ComputerDetails(tested).apply { routeNetworkGeneration++ }))
        assertFalse(tested.matchesProbeHost(ComputerDetails(tested).apply { serverCert = null }))
        assertFalse(tested.matchesProbeHost(ComputerDetails(tested).apply { uuid = "other" }))
    }

    @Test
    fun verifiedRemoteDoesNotRequireAPollOrCachedVersion() {
        val host = ComputerDetails().apply { state = ComputerDetails.State.OFFLINE }
        assertTrue(host.canRunNetworkQualityProbe(directReady = true))
        assertFalse(host.canRunNetworkQualityProbe(directReady = false))
        host.state = ComputerDetails.State.ONLINE
        host.sunshineVersion = "test-杂鱼"
        host.pairState = PairState.NOT_PAIRED
        assertFalse(host.canRunNetworkQualityProbe(false))
        host.pairState = PairState.PAIRED
        assertTrue(host.canRunNetworkQualityProbe(false))
        host.nvidiaServer = true
        assertFalse(host.canRunNetworkQualityProbe(false))
    }

    @Test
    fun probeScalesToOneSecondAndRespectsRequestAndSessionLimits() {
        val initial = 128L * 1024
        val limit = 4L * 1024 * 1024
        val caps = NvHTTP.NetworkProbeCapabilities("/api/network/probe", 65536, limit)
        assertEquals(initial * 5, caps.followUpBytes(initial, 200_000_000L))
        assertEquals(0L, caps.followUpBytes(initial, 1_000_000_000L))
        assertEquals(limit - initial, caps.copy(maxBytes = limit * 2).followUpBytes(initial, 1L))
        assertEquals(0L, caps.copy(maxBytes = initial + 1).followUpBytes(initial, 1L))
    }

    @Test
    fun recommendationUsesNativeDisplayShapeAndRefreshRate() {
        val result = StreamNetworkTestResult(
            bandwidthMbps = 62.4,
            responseLatencyMs = 9.0,
            responseJitterMs = 2.1
        )
        val recommendation = requireNotNull(result.recommendationFor(
            StreamDeviceDisplay(nativeWidth = 1080, nativeHeight = 2340, maxFps = 120)
        ))

        assertEquals(StreamNetworkQuality.GOOD, result.quality)
        assertEquals(2340, recommendation.width)
        assertEquals(1080, recommendation.height)
        assertEquals(120, recommendation.fps)
        assertEquals(40_500, recommendation.bitrateKbps)
        assertTrue(recommendation.usesNativeResolution)
    }

    @Test
    fun recommendationKeepsNativeAspectRatioWhenBandwidthRequiresScaling() {
        val result = StreamNetworkTestResult(
            bandwidthMbps = 20.0,
            responseLatencyMs = 9.0,
            responseJitterMs = 2.1
        )
        val recommendation = requireNotNull(result.recommendationFor(
            StreamDeviceDisplay(nativeWidth = 1080, nativeHeight = 2340, maxFps = 120)
        ))

        assertEquals(1170, recommendation.width)
        assertEquals(540, recommendation.height)
        assertEquals(120, recommendation.fps)
        // 20 Mbps measured with 35% headroom leaves a 13 Mbps network ceiling.
        assertEquals(13_000, recommendation.bitrateKbps)
        assertFalse(recommendation.usesNativeResolution)
    }

    @Test
    fun highBandwidthCanUseUpToTwiceTheDefaultBitrate() {
        val result = StreamNetworkTestResult(
            bandwidthMbps = 217.0,
            responseLatencyMs = 10.0,
            responseJitterMs = 1.0
        )
        val recommendation = requireNotNull(result.recommendationFor(
            StreamDeviceDisplay(nativeWidth = 1080, nativeHeight = 2340, maxFps = 120)
        ))

        assertEquals(2340, recommendation.width)
        assertEquals(1080, recommendation.height)
        assertEquals(120, recommendation.fps)
        assertEquals(72_000, recommendation.bitrateKbps)
    }

    @Test
    fun staleResultsDoNotTriggerStartWarning() {
        val stale = StreamNetworkTestResult(
            bandwidthMbps = 20.0,
            responseLatencyMs = 30.0,
            responseJitterMs = 4.0,
            testedAtEpochMs = 1L
        )
        val recommendation = requireNotNull(stale.recommendationFor(
            StreamDeviceDisplay(nativeWidth = 1080, nativeHeight = 2340, maxFps = 120)
        ))

        assertFalse(stale.shouldWarnForBitrate(80_000, recommendation))
    }

    @Test
    fun freshResultWarnsOnlyWellAboveSafeBitrate() {
        val result = StreamNetworkTestResult(
            bandwidthMbps = 62.4,
            responseLatencyMs = 9.0,
            responseJitterMs = 2.1
        )

        val recommendation = requireNotNull(result.recommendationFor(
            StreamDeviceDisplay(nativeWidth = 1080, nativeHeight = 2340, maxFps = 120)
        ))

        assertFalse(result.shouldWarnForBitrate(45_000, recommendation))
        assertTrue(result.shouldWarnForBitrate(50_000, recommendation))
    }

    @Test
    fun bandwidthBelowSupportedMinimumHasNoRecommendation() {
        val result = StreamNetworkTestResult(
            bandwidthMbps = 0.5,
            responseLatencyMs = 20.0,
            responseJitterMs = 4.0
        )

        assertEquals(
            null,
            result.recommendationFor(
                StreamDeviceDisplay(nativeWidth = 1080, nativeHeight = 2340, maxFps = 120)
            )
        )
    }

    @Test
    fun resultIsFreshAtThirtyMinuteBoundary() {
        val testedAt = 1_000L
        val result = StreamNetworkTestResult(
            bandwidthMbps = 20.0,
            responseLatencyMs = 20.0,
            responseJitterMs = 4.0,
            testedAtEpochMs = testedAt
        )

        assertTrue(result.isFresh(testedAt + 30L * 60L * 1000L))
    }

    @Test
    fun resultIsExpiredBeyondThirtyMinuteBoundary() {
        val testedAt = 1_000L
        val result = StreamNetworkTestResult(
            bandwidthMbps = 20.0,
            responseLatencyMs = 20.0,
            responseJitterMs = 4.0,
            testedAtEpochMs = testedAt
        )

        assertFalse(result.isFresh(testedAt + 30L * 60L * 1000L + 1L))
    }

}
