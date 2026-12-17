package com.music.aria.ui.screens

import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedAmsRatingProjectionTest {
    private val reference = CatalogLibraryTrackReference(
        "apple_music_web", "apple_music_web:br:song:123", "24 Hours (Live)", "Test Artist",
        albumTitle = "Test Album - EP", trackNumber = 3, discNumber = 2,
    )
    private val identity = CatalogLibraryLocalIdentityRepository.RatingIdentity(null, false)
    private val path = "Music/Library/Rock/Test Artist/Test Album - EP/Disc 2/03 24 Hours (Live).mp3"
    private val prepared = requireNotNull(SymfoniumCatalogRatingEvidence.fromVerifiedPath(path, 4.5))

    @Test fun strictEditionAndPositionAndNoWeakIdentityOverride() {
        fun project(ref: CatalogLibraryTrackReference,
            candidate: CatalogLibraryLocalIdentityRepository.RatingIdentity = identity,
            explicit: Set<String> = emptySet(),
        ) = PreparedAmsRatingProjection.project(listOf(ref), mapOf(ref.externalId to candidate), listOf(prepared), explicit).ratings
        assertEquals(mapOf(reference.externalId to 4.5), project(reference))
        assertTrue(project(reference.copy(albumTitle = "Test Album")).isEmpty())
        assertTrue(project(reference.copy(albumTitle = null)).isEmpty())
        assertTrue(project(reference.copy(title = "24 Hours")).isEmpty())
        assertTrue(project(reference.copy(trackNumber = 2)).isEmpty())
        assertTrue(project(reference.copy(discNumber = 1)).isEmpty())
        assertTrue(project(reference.copy(externalId = "itunes:br:track:123")).isEmpty())
        assertTrue(project(reference, identity.copy(blocksPreparedRating = true)).isEmpty())
        assertTrue(project(reference, explicit = setOf(reference.externalId)).isEmpty())
        assertTrue(project(reference, identity.copy(recordingId = "local"), setOf("local")).isEmpty())
    }

    @Test fun ambiguousSourcesOrCatalogRowsStayUnmatched() {
        val alternative = requireNotNull(SymfoniumCatalogRatingEvidence.fromVerifiedPath(path.replace(".mp3", ".flac"), 3.5))
        val sameTriplet = reference.copy(externalId = "apple_music_web:br:song:456")
        val two = listOf(reference, sameTriplet)
        val sources = PreparedAmsRatingProjection.project(listOf(reference), mapOf(reference.externalId to identity),
            listOf(prepared, alternative), emptySet())
        assertTrue(sources.ratings.isEmpty())
        assertEquals(1, sources.ambiguous)
        val catalog = PreparedAmsRatingProjection.project(two, two.associate { it.externalId to identity },
            listOf(prepared), emptySet())
        assertTrue(catalog.ratings.isEmpty())
        assertEquals(2, catalog.ambiguous)
    }

    @Test fun observedQueriesAreBoundedForLargeCollections() = runBlocking {
        val refs = (1..1_001).map {
            reference.copy(externalId = "apple_music_web:br:song:$it", title = "Song $it")
        }
        val batches = mutableListOf<Int>()
        PreparedAmsRatingProjection.observe(refs) { keys ->
            batches += keys.size
            flowOf(emptyList())
        }.first()
        assertEquals(listOf(400, 400, 201), batches)
    }
}
