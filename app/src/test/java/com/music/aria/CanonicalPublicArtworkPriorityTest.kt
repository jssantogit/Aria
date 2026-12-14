package com.music.aria

import com.music.aria.ui.CanonicalExploreGenre
import com.music.aria.ui.canonicalGenreArtworkPriority
import com.music.aria.ui.canonicalWorldwideArtworkPriority
import com.music.aria.ui.canonicalAppleGroupCardArtworkCandidates
import com.music.aria.ui.canonicalPublicWithoutLegacyArchiveArtwork
import com.music.aria.ui.canonicalAppleGroupCardArtworkBatches
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalPublicArtworkPriorityTest {
    @Test fun archiveAndPortraitResolversUseSeparateExactIdentitiesAndPriority() {
        val group = "00000000-0000-4000-8000-000000000001"
        assertEquals(group, com.music.aria.ui.publicArchiveGroupId("catalog:RELEASE_GROUP:$group"))
        assertEquals(null, com.music.aria.ui.publicArchiveGroupId("catalog:ARTIST:$group"))
        assertEquals(null, com.music.aria.ui.publicArchiveGroupId("catalog:RELEASE_GROUP:$group/other"))
        assertEquals("https://music.apple.com/br/artist/123",
            com.music.aria.ui.exactItunesShelfArtistUrl("itunes:br:artist:123"))
        assertEquals(null, com.music.aria.ui.exactItunesShelfArtistUrl("itunes:br:album:123"))
        assertEquals(null, com.music.aria.ui.exactItunesShelfArtistUrl("itunes:br:artist:123/other"))
        val caa = com.music.aria.data.providers.BuiltInProviderKeys.COVER_ART_ARCHIVE
        val apple = com.music.aria.data.providers.BuiltInProviderKeys.ITUNES
        assertTrue(com.music.aria.ui.publicArchiveIsPreferred(listOf(caa, apple)))
        org.junit.Assert.assertFalse(com.music.aria.ui.publicArchiveIsPreferred(listOf(apple, caa)))
        org.junit.Assert.assertFalse(com.music.aria.ui.publicArchiveIsPreferred(emptyList()))
        assertTrue(com.music.aria.ui.publicArchiveMayResolve(listOf(apple, caa), null))
        org.junit.Assert.assertFalse(com.music.aria.ui.publicArchiveMayResolve(listOf(apple, caa), "verified"))
        assertTrue(com.music.aria.ui.publicArchiveMayResolve(listOf(caa, apple), "verified"))
        org.junit.Assert.assertFalse(com.music.aria.ui.publicArchiveMayResolve(listOf(apple), null))
        assertEquals(group, com.music.aria.ui.publicArchiveReleaseId("catalog:RELEASE:$group"))
        assertEquals(null, com.music.aria.ui.publicArchiveReleaseId("catalog:RELEASE_GROUP:$group"))
    }

    private fun row(number: Int): CanonicalCatalogSearchRow =
        CanonicalCatalogSearchRow(
            musicBrainzId = "00000000-0000-4000-8000-${number.toString().padStart(12, '0')}",
            kind = CanonicalSearchKind.RELEASE_GROUP,
            title = "Release ${number}",
            subtitle = "Artist ${number}",
            releaseDate = "2026-11-01",
            releaseKind = if (number % 2 == 0) "Album" else "Single",
        )

    @Test fun publicMusicBrainzRowsNeverResurrectArchivedCaaCovers() {
        val caa = "https://coverartarchive.org/release/abc/front-500"
        val archived = "https://ia903102.us.archive.org/12/items/mbid-abc/front.jpg"
        val apple = "https://is1-ssl.mzstatic.com/image/thumb/Music/a/600x600bb.jpg"
        val ordinary = "https://cdn.example.com/user-owned-cover.jpg"
        assertEquals(null, canonicalPublicWithoutLegacyArchiveArtwork(caa))
        assertEquals(null, canonicalPublicWithoutLegacyArchiveArtwork(archived))
        assertEquals(apple, canonicalPublicWithoutLegacyArchiveArtwork(apple))
        assertEquals(ordinary, canonicalPublicWithoutLegacyArchiveArtwork(ordinary))
        val spoof = "https://coverartarchive.org.attacker.example/release/abc/front-500"
        assertEquals(spoof, canonicalPublicWithoutLegacyArchiveArtwork(spoof))
        assertEquals(null, canonicalPublicWithoutLegacyArchiveArtwork(null))
    }

    @Test fun worldwideArtworkPrioritizesMoreThanTheOldFirstEighteen() {
        val rows = (1..40).map(::row)
        val priority = canonicalWorldwideArtworkPriority(rows, "2026-11-06")
        assertTrue(priority.size in 24..32)
        assertEquals(priority.size, priority.distinctBy { it.musicBrainzId }.size)
        assertTrue(priority.take(12).map { it.musicBrainzId } ==
            rows.take(12).map { it.musicBrainzId })
        assertTrue(priority.drop(12).any { it.musicBrainzId !in
            rows.take(18).map { first -> first.musicBrainzId } })
        assertTrue(canonicalWorldwideArtworkPriority(rows, "2026-11-06", 0).isEmpty())
    }

    @Test fun itunesCandidatesIncludeAlreadyCoveredGroupsBeforeArchiveFallback() {
        val caa = "https://coverartarchive.org/release/123/front-500"
        val official = row(2).copy(artworkUri = caa)
        val missing = row(3)
        val untyped = row(4).copy(releaseKind = "Other")
        val otherKind = row(5).copy(kind = CanonicalSearchKind.RECORDING)
        val result = canonicalAppleGroupCardArtworkCandidates(
            listOf(official, missing, official, untyped, otherKind), limit = 12,
        )
        assertEquals(listOf(official, missing), result)
        assertEquals(listOf(official), canonicalAppleGroupCardArtworkCandidates(
            listOf(official, missing), limit = 1,
        ))
        assertTrue(canonicalAppleGroupCardArtworkCandidates(
            listOf(official), limit = 0,
        ).isEmpty())
    }

    @Test fun longArtistDiscographiesQueueAllVerifiedGroupCandidatesWithoutDuplication() {
        val rows = (1..125).map(::row)
        val batches = canonicalAppleGroupCardArtworkBatches(
            rows + rows.take(8), batchSize = 24,
        )
        assertEquals(6, batches.size)
        assertEquals(125, batches.flatten().size)
        assertEquals(rows.map { it.musicBrainzId },
            batches.flatten().map { it.musicBrainzId })
        assertEquals(24, batches.first().size)
        assertEquals(5, batches.last().size)
        assertTrue(canonicalAppleGroupCardArtworkBatches(rows, 24, 0).isEmpty())
        assertEquals(48, canonicalAppleGroupCardArtworkBatches(
            rows, 24, maxCandidates = 48,
        ).flatten().size)
    }

    @Test fun genreArtworkTargetsVisibleEditorialCardsOnly() {
        val rows = (1..30).map(::row)
        val priority = canonicalGenreArtworkPriority(
            CanonicalExploreGenre("rock", "Rock"), rows, "2026-11-06",
        )
        assertTrue(priority.isNotEmpty())
        assertEquals(priority.size, priority.distinctBy { it.musicBrainzId }.size)
        assertTrue(priority.all { it in rows })
    }
}
