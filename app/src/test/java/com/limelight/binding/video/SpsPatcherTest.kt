package com.limelight.binding.video

import java.nio.ByteBuffer
import org.jcodec.codecs.h264.H264Utils
import org.jcodec.codecs.h264.io.model.SeqParameterSet
import org.jcodec.common.model.ColorSpace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpsPatcherTest {
    @Test
    fun codecRestartReplaysBaselineThenHighAgain() {
        val patcher = patcher(baselineRequired = true)
        val input = highProfileSps()
        repeat(2) {
            patcher.onCodecConfigured()
            assertEquals(66, readSps(patch(patcher, input)).profileIdc)
            assertEquals(100, readSps(patcher.buildReplaySps()).profileIdc)
            patcher.onReplaySubmitted()
            assertFalse(patcher.needsBaselineSpsReplay)
            assertEquals(100, readSps(patch(patcher, input)).profileIdc)
        }
    }

    @Test
    fun restartDiscardsReplayFromPreviousConfiguration() {
        val patcher = patcher(baselineRequired = true)
        patch(patcher, highProfileSps(widthInMbs = 120))
        patcher.onCodecConfigured()
        assertThrows(IllegalStateException::class.java) { patcher.buildReplaySps() }

        patch(patcher, highProfileSps(widthInMbs = 80))
        assertEquals(79, readSps(patcher.buildReplaySps()).picWidthInMbsMinus1)
    }

    @Test
    fun buildingReplayDoesNotConsumeItBeforeQueueSuccess() {
        val patcher = patcher(baselineRequired = true)
        patch(patcher, highProfileSps())
        patcher.buildReplaySps()
        assertTrue(patcher.needsBaselineSpsReplay)
        assertEquals(100, readSps(patcher.buildReplaySps()).profileIdc)
        patcher.onReplaySubmitted()
        assertFalse(patcher.needsBaselineSpsReplay)
        assertThrows(IllegalStateException::class.java) { patcher.buildReplaySps() }
    }

    @Test
    fun otherDecodersKeepHighProfileAcrossRestart() {
        val patcher = patcher(baselineRequired = false)
        repeat(2) {
            patcher.onCodecConfigured()
            assertFalse(patcher.needsBaselineSpsReplay)
            assertEquals(100, readSps(patch(patcher, highProfileSps())).profileIdc)
        }
    }

    @Test
    fun cropped1080pKeepsItsVisibleHeightForEitherAnnexBStartCode() {
        val fourBytePrefix = hex("0000000167420428e8a03c0113f2ffe00020002840404050000003001000000303c8f0884658")
        val threeBytePrefix = fourBytePrefix.copyOfRange(1, fourBytePrefix.size)
        for (nalu in listOf(fourBytePrefix, threeBytePrefix)) {
            val parsed = SpsPatcher.parseSps(nalu, nalu.size)
            assertEquals(1088, (parsed.picHeightInMapUnitsMinus1 + 1) * 16)
            assertEquals(1920 to 1080, visibleSize(parsed))
        }
    }

    @Test
    fun interlaced420CropsFourLumaRowsPerVerticalOffset() {
        val parsed = SeqParameterSet().apply {
            chromaFormatIdc = ColorSpace.YUV420
            picWidthInMbsMinus1 = 119
            picHeightInMapUnitsMinus1 = 33
            frameMbsOnlyFlag = false
            frameCroppingFlag = true
            frameCropBottomOffset = 1
        }
        assertEquals(1920 to 1084, visibleSize(parsed))
    }

    @Test
    fun monochromeCropUsesSingleLumaSamplesInEachDirection() {
        val parsed = SeqParameterSet().apply {
            chromaFormatIdc = ColorSpace.MONO
            picWidthInMbsMinus1 = 79
            picHeightInMapUnitsMinus1 = 49
            frameMbsOnlyFlag = true
            frameCroppingFlag = true
            frameCropRightOffset = 2
            frameCropBottomOffset = 2
        }
        assertEquals(1278 to 798, visibleSize(parsed))
    }

    @Test
    fun real1440pAnd2160pParameterSetsOnlyRequireRestartOnGrowth() {
        val hd = hex("0000000167420432e8a014005adff80008000a10101014000003000400000300f23c221196")
        val uhd = hex("0000000167420433e8a01e0021f7fe00020002840404050000030001000003003c8f08846580")
        val tracker = DecoderConfigurationTracker()
        tracker.reset(2560, 1440)
        assertTrue(tracker.markConfigured(tracker.snapshot()))

        val updates = listOf(hd, uhd, hd).map { nalu ->
            val (width, height) = visibleSize(SpsPatcher.parseSps(nalu, nalu.size))
            val restart = tracker.updateResolution(width, height)
            if (restart) assertTrue(tracker.markConfigured(tracker.snapshot()))
            Triple(width, height, restart)
        }
        assertEquals(
            listOf(Triple(2560, 1440, false), Triple(3840, 2160, true), Triple(2560, 1440, false)),
            updates,
        )
    }

    @Test
    fun parseUsesOnlyValidBytesOfTheReusedJniBuffer() {
        val nalu = highProfileSps()
        // The bytes after the start code belong to an earlier decode unit.
        assertThrows(IndexOutOfBoundsException::class.java) { SpsPatcher.parseSps(nalu, 4) }
    }

    private fun visibleSize(sps: SeqParameterSet): Pair<Int, Int> =
        SpsPatcher.pictureSize(sps).let { it.width to it.height }

    // Annex B samples from Media Foundation encoding a synthetic test pattern at each size.
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun patcher(baselineRequired: Boolean) =
        SpsPatcher(false, false, false, true, false, baselineRequired)

    private fun patch(patcher: SpsPatcher, input: ByteArray): ByteArray {
        val sps = SpsPatcher.parseSps(input, input.size)
        return patcher.patchSps(sps, input, input.size, true, SpsPatcher.pictureSize(sps), 60)
    }

    private fun highProfileSps(widthInMbs: Int = 120): ByteArray {
        val sps = SeqParameterSet().apply {
            profileIdc = 100
            levelIdc = 42
            chromaFormatIdc = ColorSpace.YUV420J
            picOrderCntType = 2
            numRefFrames = 1
            picWidthInMbsMinus1 = widthInMbs - 1
            picHeightInMapUnitsMinus1 = 67
            frameMbsOnlyFlag = true
            direct8x8InferenceFlag = true
        }
        val payload = H264Utils.writeSPS(sps, 128)
        return byteArrayOf(0, 0, 0, 1, 0x67) + ByteArray(payload.remaining()).also(payload::get)
    }

    private fun readSps(nalu: ByteArray): SeqParameterSet =
        H264Utils.readSPS(ByteBuffer.wrap(nalu).apply { position(5) })
}
