package com.limelight.binding.video

/**
 * Pure policy for Android 11+ (API 30+) standard low-latency MediaFormat
 * configuration and two-stage safe fallback on Xiaomi XRing decoders (GitHub Issue #580).
 *
 * Devices such as XRing O1/O3 expose standard Codec2 low-latency controls on
 * `c2.xring.*.decoder` components even when CodecCapabilities omits
 * FEATURE_LowLatency, while extra vendor/legacy keys in stage 0 must never
 * cause a fallback that strips KEY_LOW_LATENCY before retrying standard keys
 * alone. Non-XRing decoders stay on the existing LEGACY_LADDER so SoC-specific
 * vendor policies (e.g. Qualcomm/MediaTek) remain untouched. Decisions are
 * scoped purely per (decoderName, mimeType) with no cross-codec global state so
 * AVC, HEVC, and AV1 remain independent.
 */
internal object StandardLowLatencyPolicy {
    enum class ConfigureStage {
        EXTRA_AND_STANDARD,
        STANDARD_ONLY,
        DEFAULT_NO_LOW_LATENCY,
    }

    private val configureStages = ConfigureStage.values()

    fun isXringDecoder(decoderName: String): Boolean =
        decoderName.startsWith("c2.xring.", ignoreCase = true) &&
            decoderName.endsWith(".decoder", ignoreCase = true)

    fun isEligible(
        sdkInt: Int,
        decoderName: String,
        mimeType: String?,
        hevcLowLatencyMode: Int,
    ): Boolean {
        if (sdkInt < 30) return false
        if (!isXringDecoder(decoderName)) return false
        return !HevcLowLatencyPolicy.shouldSkipLowLatencyOptions(mimeType, decoderName, hevcLowLatencyMode)
    }

    fun stageForAttempt(attempt: Int): ConfigureStage =
        configureStages.getOrElse(attempt) { ConfigureStage.DEFAULT_NO_LOW_LATENCY }

    internal data class ConfigureAttempt(
        val configured: Boolean,
        val failureReason: String? = null,
    )

    /**
     * Drives Stage 0 (EXTRA_AND_STANDARD) -> Stage 1 (STANDARD_ONLY) ->
     * Stage 2 (DEFAULT_NO_LOW_LATENCY) retries, marking only the final stage
     * when no fallback remains.
     */
    internal fun configureWithFallback(
        maxAttempts: Int,
        attemptStage: (stage: ConfigureStage, isFinalAttempt: Boolean) -> ConfigureAttempt,
        onFallback: (from: ConfigureStage, to: ConfigureStage, reason: String?) -> Unit = { _, _, _ -> },
    ): Boolean {
        if (maxAttempts <= 0) return false
        val attempts = minOf(maxAttempts, configureStages.size)
        for (attempt in 0 until attempts) {
            val stage = stageForAttempt(attempt)
            val hasNextStage = attempt < attempts - 1
            val result = attemptStage(stage, !hasNextStage)
            if (result.configured) return true
            if (!hasNextStage) return false
            val nextStage = stageForAttempt(attempt + 1)
            onFallback(stage, nextStage, result.failureReason)
        }
        return false
    }
}
