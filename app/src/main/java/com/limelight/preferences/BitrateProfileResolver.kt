package com.limelight.preferences

/** Identifies the bitrate configuration selected for one stream connection. */
enum class BitrateProfile {
    NORMAL,
    METERED
}

/** Keeps startup and network-quality checks on the same metered-network rule. */
object BitrateProfileResolver {
    fun resolve(
        enableMeteredBitrate: Boolean,
        isActiveNetworkMetered: Boolean
    ): BitrateProfile {
        return if (enableMeteredBitrate && isActiveNetworkMetered) {
            BitrateProfile.METERED
        } else {
            BitrateProfile.NORMAL
        }
    }
}
