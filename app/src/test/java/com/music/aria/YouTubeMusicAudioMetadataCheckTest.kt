package com.music.aria

import com.music.aria.data.catalog.provider.youtubemusic.*
import org.junit.Assert.assertEquals
import org.junit.Test

/** Synthetic metadata only: no real recordings, network, locators or player. */
class YouTubeMusicAudioMetadataCheckTest {
    private val identity = YouTubeMusicAudioMetadataReference(
        nativeSongId = "fictional-song", market = "br", title = "Synthetic Song",
        artistIds = listOf("fictional-artist-1", "fictional-artist-2"),
        albumId = "fictional-edition", durationMs = 180_000L,
    )
    private val candidate = YouTubeMusicItem(
        kind = YouTubeMusicKind.SONG, id = "fictional-song", market = "br",
        title = "Synthetic Song", artists = listOf(
            YouTubeMusicArtistRef("Artist One", "fictional-artist-1"),
            YouTubeMusicArtistRef("Artist Two", "fictional-artist-2"),
        ),
        album = YouTubeMusicAlbumRef("Synthetic Album", "fictional-edition"),
        durationMs = 180_000L, musicVideoType = "MUSIC_VIDEO_TYPE_ATV",
    )
    private fun check(
        expected: YouTubeMusicAudioMetadataResult,
        row: YouTubeMusicItem = candidate,
        reference: YouTubeMusicAudioMetadataReference? = identity,
    ) = assertEquals(expected, YouTubeMusicAudioMetadataCheck.evaluate(reference, row))

    @Test fun matchingOfficialAudioTypeIsMetadataOnly() {
        check(YouTubeMusicAudioMetadataResult.MATCHED_METADATA_NOT_PLAYBACK_AUTHORITY)
    }
    @Test fun missingReferenceNeverAdmits() {
        check(YouTubeMusicAudioMetadataResult.INCOMPLETE_REFERENCE, reference = null)
    }
    @Test fun incompleteReferenceNeverAdmits() {
        listOf(
            identity.copy(nativeSongId = ""), identity.copy(market = ""), identity.copy(title = ""),
            identity.copy(albumId = ""), identity.copy(durationMs = 0),
            identity.copy(artistIds = emptyList()), identity.copy(artistIds = listOf("")),
            identity.copy(artistIds = listOf("same", "same")),
        ).forEach { check(YouTubeMusicAudioMetadataResult.INCOMPLETE_REFERENCE, reference = it) }
    }
    @Test fun wrongKindNeverAdmits() {
        check(YouTubeMusicAudioMetadataResult.WRONG_KIND, candidate.copy(kind = YouTubeMusicKind.ALBUM))
    }
    @Test fun videoAndUnknownTypesNeverAdmitEvenWithMatchingTitleAndIdentity() {
        listOf(null, "", "MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC",
            "MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK", "MUSIC_VIDEO_TYPE_FUTURE")
            .forEach { check(YouTubeMusicAudioMetadataResult.NO_POSITIVE_AUDIO_TYPE, candidate.copy(musicVideoType = it)) }
    }
    @Test fun alternateIdNeverAdmits() {
        check(YouTubeMusicAudioMetadataResult.DIFFERENT_NATIVE_IDENTITY, candidate.copy(id = "different-id"))
    }
    @Test fun differentMarketNeverAdmits() {
        check(YouTubeMusicAudioMetadataResult.DIFFERENT_NATIVE_IDENTITY, candidate.copy(market = "us"))
    }
    @Test fun alternateVersionsNeverAdmit() {
        listOf("Synthetic Song (Live)", "Synthetic Song (Remix)", "Synthetic Song (Instrumental)", "Synthetic Song (Edit)")
            .forEach { check(YouTubeMusicAudioMetadataResult.DIFFERENT_TITLE_OR_VERSION, candidate.copy(title = it)) }
    }
    @Test fun caseAndSpacingNormalizeWithoutDroppingVersion() {
        check(YouTubeMusicAudioMetadataResult.MATCHED_METADATA_NOT_PLAYBACK_AUTHORITY, candidate.copy(title = "  SYNTHETIC   SONG "))
    }
    @Test fun missingOrDifferentArtistNativeIdsNeverAdmit() {
        listOf(emptyList(), listOf(YouTubeMusicArtistRef("Artist One")),
            candidate.artists.reversed(), candidate.artists.take(1),
            candidate.artists.map { it.copy(browseId = "wrong") })
            .forEach { check(YouTubeMusicAudioMetadataResult.MISSING_OR_DIFFERENT_CREDITS, candidate.copy(artists = it)) }
    }
    @Test fun missingOrDifferentEditionNeverAdmits() {
        listOf(null, YouTubeMusicAlbumRef("Synthetic Album"), YouTubeMusicAlbumRef("Synthetic Album", "different-edition"))
            .forEach { check(YouTubeMusicAudioMetadataResult.MISSING_OR_DIFFERENT_EDITION, candidate.copy(album = it)) }
    }
    @Test fun missingOrExcessivelyDifferentDurationNeverAdmits() {
        listOf(null, 0L, 177_999L, 182_001L)
            .forEach { check(YouTubeMusicAudioMetadataResult.MISSING_OR_DIFFERENT_DURATION, candidate.copy(durationMs = it)) }
    }
    @Test fun boundedDurationDifferenceMatchesMetadata() {
        listOf(178_000L, 182_000L).forEach {
            check(YouTubeMusicAudioMetadataResult.MATCHED_METADATA_NOT_PLAYBACK_AUTHORITY, candidate.copy(durationMs = it))
        }
    }
}
