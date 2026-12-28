package com.music.aria.data.catalog.provider.youtubemusic

import java.text.Normalizer
import java.util.Locale

/**
 * A current, independently reconciled recording-occurrence reference supplied
 * by the catalog identity layer, not constructed from a candidate's title.
 * This is metadata only: neither this reference nor a positive check supplies
 * a playable asset, service authorization, entitlement, or a media locator.
 */
internal data class YouTubeMusicAudioMetadataReference(
    val nativeSongId: String,
    val market: String,
    val title: String,
    val artistIds: List<String>,
    val albumId: String,
    val durationMs: Long,
)

internal enum class YouTubeMusicAudioMetadataResult {
    MATCHED_METADATA_NOT_PLAYBACK_AUTHORITY,
    INCOMPLETE_REFERENCE,
    WRONG_KIND,
    NO_POSITIVE_AUDIO_TYPE,
    DIFFERENT_NATIVE_IDENTITY,
    DIFFERENT_TITLE_OR_VERSION,
    MISSING_OR_DIFFERENT_CREDITS,
    MISSING_OR_DIFFERENT_EDITION,
    MISSING_OR_DIFFERENT_DURATION,
}

/** Pure catalog validation. No network, playback, download or provider lease. */
internal object YouTubeMusicAudioMetadataCheck {
    private const val DURATION_TOLERANCE_MS = 2_000L

    private fun normalizedTitle(value: String): String =
        Normalizer.normalize(value.trim(), Normalizer.Form.NFC)
            .replace(Regex("\\s+"), " ")
            .lowercase(Locale.ROOT)

    fun evaluate(
        reference: YouTubeMusicAudioMetadataReference?,
        candidate: YouTubeMusicItem,
    ): YouTubeMusicAudioMetadataResult {
        if (reference == null ||
            reference.nativeSongId.isBlank() ||
            reference.market.isBlank() ||
            reference.title.isBlank() ||
            reference.albumId.isBlank() ||
            reference.durationMs <= 0L ||
            reference.artistIds.isEmpty() ||
            reference.artistIds.any(String::isBlank) ||
            reference.artistIds.distinct().size != reference.artistIds.size
        ) return YouTubeMusicAudioMetadataResult.INCOMPLETE_REFERENCE

        if (candidate.kind != YouTubeMusicKind.SONG)
            return YouTubeMusicAudioMetadataResult.WRONG_KIND

        // A catalog row may be SONG even if its type is unknown.
        // Merely not having an explicit video flag does not establish audio.
        if (!YouTubeMusicVideoFilter.isAllowedAudioTrack(candidate.musicVideoType))
            return YouTubeMusicAudioMetadataResult.NO_POSITIVE_AUDIO_TYPE

        if (reference.nativeSongId != candidate.id || reference.market != candidate.market)
            return YouTubeMusicAudioMetadataResult.DIFFERENT_NATIVE_IDENTITY

        // Do not strip suffixes such as live, remix, instrumental or edit.
        if (normalizedTitle(reference.title) != normalizedTitle(candidate.title))
            return YouTubeMusicAudioMetadataResult.DIFFERENT_TITLE_OR_VERSION

        val ids = candidate.artists.map { it.browseId }
        if (ids.any { it.isNullOrBlank() } || ids != reference.artistIds)
            return YouTubeMusicAudioMetadataResult.MISSING_OR_DIFFERENT_CREDITS

        if (candidate.album?.browseId != reference.albumId)
            return YouTubeMusicAudioMetadataResult.MISSING_OR_DIFFERENT_EDITION

        val duration = candidate.durationMs
        if (duration == null || duration <= 0L ||
            kotlin.math.abs(duration - reference.durationMs) > DURATION_TOLERANCE_MS
        ) return YouTubeMusicAudioMetadataResult.MISSING_OR_DIFFERENT_DURATION

        return YouTubeMusicAudioMetadataResult.MATCHED_METADATA_NOT_PLAYBACK_AUTHORITY
    }
}
