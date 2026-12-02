package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.metadata.ItunesAlbumLookupObservation
import com.music.aria.data.catalog.metadata.ItunesCatalogFailure
import com.music.aria.data.catalog.metadata.ItunesCatalogItem
import com.music.aria.data.catalog.metadata.ItunesCatalogResult
import com.music.aria.data.catalog.metadata.ItunesCatalogItemType
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.catalog.metadata.ItunesEditorialReleaseFormat
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogTrack
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseJsonCompleteness
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderDescriptor
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test

class A0ItunesNativeEditionProofTest {
    private val release = "541adf5a-48d4-4f7b-a7bb-afd3cea5af27"
    private val other = "271b31f8-8ab6-483c-97d9-8f0fabb2d4f4"
    private val group = "529f87a1-1081-48a4-8ee1-3c08de229858"
    private val recA = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
    private val recB = "3e619ba2-34f0-4649-83d8-05483e2fabe5"
    private val trackA = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val trackB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"

    private fun song(id: Long, title: String, position: Int) = ItunesCatalogItem(
        type = ItunesCatalogItemType.TRACK, id = id, storefront = "br", title = title,
        artistName = "Fixture Artist", artistId = 99, collectionId = 101,
        storeUrl = null, releaseDate = null, genre = null, durationMs = 120_000,
        trackNumber = position, discNumber = 1,
    )

    private fun album() = ItunesEditorialRelease(
        appleScopedId = "itunes:br:album:101", appleCollectionId = 101,
        storefront = "br", title = "Fixture Album - EP", artistName = "Fixture Artist",
        artistId = 99, releaseDate = "2024-03-25", genre = null,
        format = ItunesEditorialReleaseFormat.EP, artworkUrl = null,
        trackCount = 2, tracks = listOf(song(201, "First", 1), song(202, "Second", 2)),
        musicBrainzReleaseGroupId = null, musicBrainzArtistId = null,
        musicBrainzRecordingIds = emptyMap(), upc = "8801234567890",
        storeUrl = "https://music.apple.com/br/album/fixture/101",
    )

    private fun lookup(album: ItunesEditorialRelease): ItunesCatalogResult.Success {
        val header = ItunesCatalogItem(
            type = ItunesCatalogItemType.ALBUM, id = album.appleCollectionId,
            storefront = album.storefront, title = album.title, artistName = album.artistName,
            artistId = album.artistId, collectionId = null, storeUrl = album.storeUrl,
            releaseDate = album.releaseDate, genre = album.genre, durationMs = null,
            trackNumber = null, discNumber = null, upc = album.upc,
            trackCount = album.trackCount,
        )
        return ItunesCatalogResult.Success(
            items = listOf(header) + album.tracks,
            albumLookupObservation = ItunesAlbumLookupObservation(
                declaredResults = album.tracks.size + 1, rawRows = album.tracks.size + 1,
                matchingSongRows = album.tracks.size, matchingNonSongRows = 0,
                foreignSongRows = 0, rejectedSongRows = 0, removedDuplicateOrDisputedSongs = 0,
            ),
        )
    }

    private fun A0ItunesNativeEditionProof.project(
        album: ItunesEditorialRelease,
        candidates: List<MusicBrainzCatalogReleaseDetail>,
        complete: Boolean,
    ) = project(album.storefront, album.appleCollectionId, lookup(album), candidates, complete)

    private fun mb() = MusicBrainzCatalogReleaseDetail(
        musicBrainzId = release, groupMbid = group, title = "Fixture Album",
        artistDisplay = "Fixture Artist", country = "KR", releaseDate = "2024-03-25",
        tracks = listOf(
            MusicBrainzCatalogTrack(trackA, recA, "First", 1, 1, 120_000),
            MusicBrainzCatalogTrack(trackB, recB, "Second", 1, 2, 120_000),
        ),
        hasCompleteTracklist = true, status = "Official", barcode = "8801234567890",
        artistCreditNames = listOf("Fixture Artist"),
        completeness = MusicBrainzReleaseJsonCompleteness(true, true, true),
    )

    private fun policy(apple: Boolean = true, identity: Boolean = true,
        mbEditorial: Boolean = true) =
        ProviderCapabilityPolicy(
            listOf(
                ProviderDescriptor(BuiltInProviderKeys.ITUNES,
                    setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY), ProviderReadiness.READY),
                ProviderDescriptor(BuiltInProviderKeys.MUSICBRAINZ,
                    setOf(ProviderCapability.IDENTITY, ProviderCapability.EDITORIAL_DISCOGRAPHY),
                    ProviderReadiness.READY),
            ),
            mapOf(
                ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(
                    ProviderChoice(BuiltInProviderKeys.ITUNES, apple, 0),
                    ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, mbEditorial, 1)),
                ProviderCapability.IDENTITY to listOf(
                    ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, identity, 0)),
            ),
        )

    private fun session(gate: ProviderPolicyGate = ProviderPolicyGate(policy()),
        current: () -> Boolean = { true }) =
        checkNotNull(A0ItunesNativeEditionProof.open(gate, "generation-1", current))

    @Test fun realMatcherProjectsExactNativeSlotsInCanonicalOrder() {
        val album = album()
        val mb = mb()
        val proof = checkNotNull(session().project(
            album.copy(tracks = album.tracks.reversed()),
            listOf(mb.copy(tracks = mb.tracks.reversed())), true,
        ))
        assertEquals(release, proof.canonical.releaseMbid)
        assertEquals(group, proof.canonical.groupMbid)
        assertEquals(listOf(trackA, trackB), proof.canonical.slots.map { it.trackMbid })
        assertEquals(listOf(recA, recB), proof.canonical.slots.map { it.recordingMbid })
        assertEquals(listOf("itunes:br:track:201", "itunes:br:track:202"),
            proof.source.slots.map { it.key })
        assertEquals("generation-1", proof.source.revision)
        assertFalse(proof.authorizesTransfer)
        assertFalse(proof.authorizesPublication)
    }

    @Test fun nativeProofRejectsIncompleteObservationsAndAmbiguousEditions() {
        val album = album()
        val mb = mb()
        assertNull(session().project(album, listOf(mb), false))
        assertNull(session().project(album.copy(tracks = album.tracks.dropLast(1)), listOf(mb), true))
        assertNull(session().project(album, listOf(mb.copy(
            completeness = mb.completeness.copy(positionsExplicitUnique = false))), true))
        assertNull(session().project(album, listOf(mb.copy(
            completeness = mb.completeness.copy(offsetsValid = false))), true))
        assertNull(session().project(album, listOf(mb, mb.copy(musicBrainzId = other)), true))
        assertNull(session().project(album, listOf(mb, mb.copy(title = "Conflicting")), true))
        assertNull(session().project("br", 999, lookup(album), listOf(mb), true))
        assertNull(session().project(album.copy(tracks = listOf(
            album.tracks.first().copy(storefront = "us"), album.tracks.last())), listOf(mb), true))
        assertNull(session().project(album.copy(tracks = listOf(
            album.tracks.first().copy(collectionId = 999), album.tracks.last())), listOf(mb), true))
    }

    @Test fun explicitReleaseLinkWithoutUpcRequiresRealLinkedStorefront() {
        val album = album().copy(upc = null)
        val linked = mb().copy(barcode = null, linkedAppleAlbumIds = listOf(101L))
        assertNotNull(session().project(album, listOf(linked), true))
        assertNull(session().project(album, listOf(linked.copy(linkedAppleAlbumIds = emptyList())), true))
        assertNull(session().project(album.copy(storeUrl =
            "https://music.apple.com/us/album/fixture/101"), listOf(linked), true))
    }

    @Test fun bothEvidenceCapabilitiesAndOriginalGenerationMustRemainCurrent() {
        for (apple in listOf(true, false)) {
            val gate = ProviderPolicyGate(policy())
            val session = session(gate)
            val job = Job()
            val unregister = session.cancelJobOnRevoke(job)
            assertNotNull(session.project(album(), listOf(mb()), true))
            gate.replace(policy(apple = apple, identity = !apple))
            assertTrue(job.isCancelled)
            assertFalse(session.isCurrent())
            gate.replace(policy())
            assertNull(session.project(album(), listOf(mb()), true))
            unregister()
        }
        assertNull(A0ItunesNativeEditionProof.open(ProviderPolicyGate(policy(apple = false)), "g") { true })
        assertNull(A0ItunesNativeEditionProof.open(ProviderPolicyGate(policy(identity = false)), "g") { true })
        assertNull(A0ItunesNativeEditionProof.open(
            ProviderPolicyGate(policy(mbEditorial = false)), "g") { true })
        assertNull(A0ItunesNativeEditionProof.open(null, "g") { true })
        val mbGate = ProviderPolicyGate(policy())
        val mbSession = session(mbGate)
        val mbJob = Job()
        val unregisterMb = mbSession.cancelJobOnRevoke(mbJob)
        assertNotNull(mbSession.project(album(), listOf(mb()), true))
        mbGate.replace(policy(mbEditorial = false))
        assertTrue(mbJob.isCancelled)
        assertFalse(mbSession.isCurrent())
        unregisterMb()

        var checks = 0
        val stale = session(current = { ++checks < 3 })
        assertNull(stale.project(album(), listOf(mb()), true))
        assertEquals(3, checks)
        assertFalse(stale.isCurrent())
    }

    @Test fun changedCanonicalSlotPermanentlyRevokesSameGeneration() {
        val session = session()
        val mb = mb()
        assertNotNull(session.project(album(), listOf(mb), true))
        val changed = mb.copy(tracks = listOf(
            mb.tracks.first().copy(trackMbid = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"),
            mb.tracks.last(),
        ))
        assertNull(session.project(album(), listOf(changed), true))
        assertNull(session.project(album(), listOf(mb), true))
        assertFalse(session.isCurrent())
    }

    @Test fun nativeLookupCountersCannotHideMissingOrForeignRows() {
        val result = lookup(album())
        val counts = checkNotNull(result.albumLookupObservation)
        fun reject(observation: ItunesCatalogResult) {
            assertNull(session().project("br", 101, observation, listOf(mb()), true))
        }
        reject(result.copy(possiblyTruncated = true))
        reject(result.copy(albumLookupObservation = null))
        reject(result.copy(albumLookupObservation = counts.copy(declaredResults = 4)))
        reject(result.copy(albumLookupObservation = counts.copy(rawRows = 4)))
        reject(result.copy(albumLookupObservation = counts.copy(matchingSongRows = 3)))
        reject(result.copy(albumLookupObservation = counts.copy(foreignSongRows = 1)))
        reject(result.copy(albumLookupObservation = counts.copy(rejectedSongRows = 1)))
        reject(result.copy(albumLookupObservation = counts.copy(removedDuplicateOrDisputedSongs = 1)))
        reject(result.copy(albumLookupObservation = counts.copy(matchingNonSongRows = 1)))
        reject(result.copy(albumLookupObservation = counts.copy(verifiedMusicVideoRows = 1)))
        reject(result.copy(albumLookupObservation = counts.copy(verifiedBookletRows = 1)))
        reject(ItunesCatalogResult.Failure(ItunesCatalogFailure.MALFORMED_RESPONSE))
        assertNotNull(session().project("br", 101, result, listOf(mb()), true))
    }

    @Test fun unchangedProjectionDoesNotExcuseChangedNativeObservation() {
        val album = album()
        val mb = mb()
        val first = session()
        assertNotNull(first.project(album, listOf(mb), true))
        val modified = album.copy(tracks = listOf(
            album.tracks.first().copy(durationMs = 121_000), album.tracks.last(),
        ))
        assertNull(first.project(modified, listOf(mb), true))
        assertFalse(first.isCurrent())

        val second = session()
        assertNotNull(second.project(album, listOf(mb), true))
        assertNull(second.project(album, listOf(mb, mb.copy(
            musicBrainzId = other, title = "Unrelated")), true))
        assertFalse(second.isCurrent())
    }

    @Test fun cancellationPropagatesAndCannotRestoreTheSession() {
        var active = true
        val cancellation = CancellationException("fixture")
        val session = session(current = { if (!active) throw cancellation; true })
        active = false
        try {
            session.project(album(), listOf(mb()), true)
            fail("Cancellation must propagate")
        } catch (actual: CancellationException) {
            assertSame(cancellation, actual)
        }
        active = true
        assertFalse(session.isCurrent())
    }
}
