package com.music.aria.ui.screens

import com.music.aria.ui.components.RatingDisplay
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AmsNativeRatingPresentationTest {
    private val primary = "apple_music_web:br:song:101"
    private val queued = "apple_music_web:br:song:102"
    private val unbound = "apple_music_web:br:song:103"
    private val pending = "apple_music_web:br:song:104"
    private val canonicalA = "00000000-0000-0000-0000-000000000101"
    private val canonicalB = "00000000-0000-0000-0000-000000000102"

    private fun ref(id: String) = CatalogLibraryTrackReference(
        "apple_music_web", id, title = "Verified Track", artist = "Synthetic Artist",
    )

    private fun snapshot(vararg notes: Pair<String, Double>, clears: Set<String> = emptySet()) =
        buildCanonicalRatingPresentation(emptyList(), notes.toMap(), emptyList(),
            activeProvider = null, activeScope = null, clearedRecordingIds = clears)

    @Test fun verifiedCanonicalEditOrClearWinsButNoProofKeepsNativeScopedStars() {
        val edited = snapshot(primary to 5.0, canonicalA to 2.0)
        val cleared = snapshot(primary to 5.0, clears = setOf(canonicalA))
        assertEquals(2.0, edited.forVerifiedAmsRecording(primary, canonicalA)?.localValue)
        assertNull(cleared.forVerifiedAmsRecording(primary, canonicalA, RatingDisplay(localValue = 4.0)))
        assertEquals(5.0, cleared.forVerifiedAmsRecording(primary, null)?.localValue)
        assertEquals(5.0, edited.forVerifiedAmsRecording(primary, canonicalB)?.localValue)
    }

    @Test fun queueProjectsEveryVerifiedEntryAndLeavesOtherSourcesIntact() {
        val initial = snapshot(primary to 5.0, queued to 5.0, unbound to 4.0, canonicalB to 2.5,
            clears = setOf(canonicalA))
        val localRating = RatingDisplay(localValue = 3.0)
        val snapshot = initial.copy(bySongKey = initial.bySongKey + ("content://fake/song" to localRating))
        val projection = AmsRatingPresentation(
            recordingIds = mapOf(primary to canonicalA, queued to canonicalB),
            preparedByExternalId = mapOf(pending to RatingDisplay(localValue = 3.5)),
        )
        val result = overlayAmsPlaybackRatings(
            snapshot, listOf(ref(primary), ref(queued), ref(unbound), ref(pending)), projection,
        )
        assertNull(result.bySongKey[primary])
        assertEquals(2.5, result.bySongKey[queued]?.localValue)
        assertEquals(4.0, result.bySongKey[unbound]?.localValue)
        assertEquals(3.5, result.bySongKey[pending]?.localValue)
        assertSame(localRating, result.bySongKey["content://fake/song"])
        val conflicting = overlayAmsPlaybackRatings(snapshot,
            listOf(ref(queued), ref(queued).copy(title = "Another Recording")), projection,
        )
        assertSame(snapshot, conflicting)
    }

    @Test fun fiveHundredMetadataRichQueueRowsDoNotTriggerFiveHundredLocalIdentityReads() {
        val all = (1..500).map { index ->
            CatalogLibraryTrackReference(
                "apple_music_web", "apple_music_web:br:song:${1000 + index}",
                title = "Track $index", artist = "Interesting Artist", durationMs = 215_000,
                isrc = if (index == 4) "XXAAA2600004" else null,
                albumTitle = "Verified Album", trackNumber = index, discNumber = 1,
            )
        }
        val focused = all.first().externalId
        assertEquals(listOf(all[0]), amsQueueRatingCandidates(all, focused, emptySet(), emptySet(), emptySet()))
        val prepared = all[5]
        val key = requireNotNull(SymfoniumCatalogRatingEvidence.matchKey(prepared.title, prepared.artist, prepared.albumTitle))
        assertEquals(listOf(all[0], all[2], all[3], all[5]), amsQueueRatingCandidates(
            all, focused, setOf(all[2].externalId), setOf("XXAAA2600004"), setOf(key),
        ))
    }

    @Test fun editorUsesVerifiedCanonicalDecisionAndNeverLosesScopeToAnUnverifiedClaim() {
        val explicitCanonical = setOf(canonicalA)
        assertEquals(canonicalA, amsRecordingRatingEditOwner(primary, canonicalA, explicitCanonical))
        assertEquals(primary, amsRecordingRatingEditOwner(primary, null, explicitCanonical))
        assertEquals(primary, amsRecordingRatingEditOwner(primary, canonicalA, emptySet()))
        assertNull(amsRecordingRatingEditOwner(primary, "untrusted-key", setOf("untrusted-key")))
        assertNull(amsRecordingRatingEditOwner("song:invalid", canonicalA, explicitCanonical))
    }
}
