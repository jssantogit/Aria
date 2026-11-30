package com.music.aria.ui.player

/**
 * A visual classification based on the decoder's observed codec/bitrate, not
 * a catalog claim, a user preference, or a stream the resolver hoped to obtain.
 * Unknown is intentionally distinct from lossless (and from a measured lossy tier).
 */
internal fun playerLyricsAllowed(isAudioPreview: Boolean): Boolean = !isAudioPreview

/** Neutral foreground chosen from the rendered surface's estimated relative luminance. */
internal fun playerQualityUsesDarkForeground(backgroundLuminance: Float): Boolean =
    backgroundLuminance.isFinite() && backgroundLuminance >= 0.30f

/** Prefer white on medium-toned controls, with a bounded extra neutral wash.
 * A very light control band still uses black without an unnecessary darkening. */
internal fun playerWhiteControlsWash(backgroundLuminance: Float): Float =
    if (!backgroundLuminance.isFinite() || playerQualityUsesDarkForeground(backgroundLuminance)) 0f
    else ((backgroundLuminance - 0.179f) * 1.9f).coerceIn(0f,0.23f)

internal enum class AppleQualityBadgeKind {
    NONE, LOADING, LOSSLESS, HI_RES, DOLBY_ATMOS, HIGH, MEDIUM, PREVIEW,
}

internal fun appleQualityBadgeKind(
    measuredLossless: Boolean?,
    measuredHiRes: Boolean,
    measuredAtmos: Boolean,
    measuredHighQuality: Boolean,
    measuredMediumQuality: Boolean,
    resolving: Boolean,
    isAudioPreview: Boolean = false,
): AppleQualityBadgeKind = when {
    isAudioPreview -> AppleQualityBadgeKind.PREVIEW
    measuredAtmos -> AppleQualityBadgeKind.DOLBY_ATMOS
    measuredLossless == true && measuredHiRes -> AppleQualityBadgeKind.HI_RES
    measuredLossless == true -> AppleQualityBadgeKind.LOSSLESS
    resolving && measuredLossless == null -> AppleQualityBadgeKind.LOADING
    measuredHighQuality -> AppleQualityBadgeKind.HIGH
    measuredMediumQuality -> AppleQualityBadgeKind.MEDIUM
    else -> AppleQualityBadgeKind.NONE
}
