package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.model.*
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.projectCanonicalGenreDisplay
import com.music.aria.ui.MusicBrainzIndexGenreDiscoveryRequest
import com.music.aria.ui.MusicBrainzIndexGenreDiscoverySession
import com.music.aria.ui.currentMusicBrainzIndexGenreDiscoveryResolution
import com.music.aria.ui.musicBrainzShardGenreDiscoveryRows
import com.music.aria.ui.screens.CanonicalSearchKind
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class MusicBrainzShardGenreDiscoveryProjectionTest {
    private fun id(n: Long)=UUID(0x4000L,Long.MIN_VALUE+n)
    private fun descriptor(snapshot:Long)=MusicBrainzCompactShardDescriptor(
        id(900),"jazz fusion",snapshot,12,"b".repeat(64),
    )
    private fun candidate(n:Long)=MusicBrainzCompactCandidate(id(n),10,listOf(id(n+100)))
    private fun verified(n:Long, observedAt:Long=1_800_000_060L)=MusicBrainzShardRevalidatedCandidate(
        candidate(n),"Track $n","Artist $n",8,id(999),observedAt,
    )

    @Test fun preservesResolverOrderAndCanonicalRecordingIdentity() {
        val result=MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.TARGET_REACHED,
            listOf(verified(1),verified(2)),2,0,0,
        )
        val rows=musicBrainzShardGenreDiscoveryRows(result)
        assertEquals(listOf(id(1).toString(),id(2).toString()),rows.map { it.musicBrainzId })
        assertEquals(listOf("Track 1","Track 2"),rows.map { it.title })
        assertEquals(listOf("Artist 1","Artist 2"),rows.map { it.subtitle })
        assertTrue(rows.all { it.kind==CanonicalSearchKind.RECORDING && it.artworkUri==null })
        assertTrue(rows.all { it.coverReleaseMbid == id(999).toString() })
    }

    @Test fun exactIndexArtworkTargetPreservesRecordingNavigationAndActionEvidence() {
        val result = MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.TARGET_REACHED,
            listOf(verified(1)), 1, 0, 0,
        )
        val rows = musicBrainzShardGenreDiscoveryRows(result)
        val card = requireNotNull(com.music.aria.ui.musicBrainzShardCommunityShelf(
            result, emptyList(), emptySet(),
        )).items.single()
        assertEquals("catalog:RECORDING:${id(1)}", card.browseId)
        assertEquals(id(999).toString(), card.recordingArtworkReleaseMbid)
        assertNull(card.thumbnailUrl)
        assertEquals(rows.single(), com.music.aria.ui.musicBrainzGenreDiscoverySelection(card, rows))
        assertNull(com.music.aria.ui.musicBrainzGenreDiscoverySelection(
            card.copy(recordingArtworkReleaseMbid = id(998).toString()), rows,
        ))
        val nil = result.copy(candidates = listOf(verified(1).copy(officialAudioRelease = UUID(0, 0))))
        assertNull(musicBrainzShardGenreDiscoveryRows(nil).single().coverReleaseMbid)
    }

    @Test fun unauthorizedOrExpiredResolutionCannotBecomeUiRows() {
        for(status in listOf(MusicBrainzShardResolutionStatus.NOT_AUTHORIZED,
            MusicBrainzShardResolutionStatus.STALE_OR_FUTURE)) {
            val result=MusicBrainzShardResolution(status,listOf(verified(1)),1,0,0)
            assertTrue(musicBrainzShardGenreDiscoveryRows(result).isEmpty())
        }
    }

    @Test fun partialSourceMayExposeOnlyItsAlreadyRevalidatedRows() {
        val result=MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.PARTIAL_SOURCE,listOf(verified(1)),2,1,0,
        )
        assertEquals(listOf(id(1).toString()),
            musicBrainzShardGenreDiscoveryRows(result).map { it.musicBrainzId })
    }

    @Test fun communityShelfPreservesSignedVoteOrderAndFiltersVisibleRecordings() {
        val resolution=MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.TARGET_REACHED,
            listOf(
                verified(1).copy(artistDisplay="Artist A"),
                verified(2).copy(artistDisplay="Artist A"),
                verified(3).copy(artistDisplay="Artist B"),
            ),3,0,0,
        )
        val existing= listOf(com.music.aria.data.model.HomeShelf(
            "Popular",
            listOf(
                com.music.aria.data.model.ShelfItem("Already shown","Artist",null,null,
                    "catalog:RECORDING:${id(3)}"),
                com.music.aria.data.model.ShelfItem("Other shown","Artist",null,null,
                    "catalog:RECORDING:${id(4)}"),
            ),
            catalogRole=com.music.aria.data.model.CatalogShelfRole.GENRE_POPULAR_SONGS,
        ))
        val shelf=com.music.aria.ui.musicBrainzShardCommunityShelf(
            resolution,existing,setOf(id(2).toString()),
        )
        assertNotNull(shelf)
        assertEquals(listOf(id(1).toString()),
            shelf!!.items.map { it.browseId!!.removePrefix("catalog:RECORDING:") })
        assertEquals(com.music.aria.data.model.CatalogShelfRole.GENRE_COMMUNITY_SONGS,shelf.catalogRole)
    }

    @Test fun vpopPromotionPreservesLegacyAndAppendsOnlyApprovedVerifiedNovelRows() {
        val approved = UUID.fromString(com.music.aria.ui.currentAriaIndexV2Promotion().promoted.first().mbid)
        val legacy = verified(1)
        val extra = verified(2).let { it.copy(candidate = it.candidate.copy(recordingMbid = approved)) }
        val unapproved = verified(3)
        val resolution = MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.TARGET_REACHED,
            listOf(legacy, extra, unapproved), 3, 0, 0,
            supplementalRecordingMbids = setOf(approved, id(3)),
        )
        val actionRows = com.music.aria.ui.musicBrainzShardGenreDiscoveryRowsForRoute(resolution, "v-pop")
        assertEquals(listOf(id(1).toString(), approved.toString()), actionRows.map { it.musicBrainzId })
        val disabled = com.music.aria.ui.currentAriaIndexV2Promotion().copy(enabled = false)
        assertEquals(listOf(id(1).toString()),
            com.music.aria.ui.musicBrainzShardGenreDiscoveryRowsForRoute(resolution, "v-pop", disabled)
                .map { it.musicBrainzId })
        val shelf = requireNotNull(com.music.aria.ui.musicBrainzShardCommunityShelf(
            resolution, emptyList(), emptySet(), "v-pop",
        ))
        assertEquals(listOf("catalog:RECORDING:${id(1)}", "catalog:RECORDING:$approved"),
            shelf.items.map { it.browseId })
        val deduplicated = requireNotNull(com.music.aria.ui.musicBrainzShardCommunityShelf(
            resolution, emptyList(), setOf(approved.toString()), "v-pop",
        ))
        assertEquals(listOf("catalog:RECORDING:${id(1)}"), deduplicated.items.map { it.browseId })
        val otherGenre = requireNotNull(com.music.aria.ui.musicBrainzShardCommunityShelf(
            resolution, emptyList(), emptySet(), "djent",
        ))
        assertEquals(listOf("catalog:RECORDING:${id(1)}"), otherGenre.items.map { it.browseId })
    }

    @Test fun sourceSpecificShelfDoesNotApplyAnotherCreditDiversityReorder() {
        val resolution=MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.TARGET_REACHED,
            listOf(
                verified(1).copy(artistDisplay="Artist A"),
                verified(2).copy(artistDisplay="Artist A"),
                verified(3).copy(artistDisplay="Artist B"),
            ),3,0,0,
        )
        val shelf=com.music.aria.ui.musicBrainzShardCommunityShelf(resolution,emptyList(),emptySet())
        assertEquals(listOf(id(1).toString(),id(2).toString(),id(3).toString()),
            shelf!!.items.map { it.browseId!!.removePrefix("catalog:RECORDING:") })
    }


    @Test fun signedSessionProjectionRequiresCurrentFloorAuthorizationAndTwoFreshnessClocks() {
        val floor=MusicBrainzManifestFloor(2,1_800_000_000L,"a".repeat(64))
        val result=MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.TARGET_REACHED,listOf(verified(1)),1,0,0,
        )
        val proofStarted=floor.snapshotEpochSeconds+50
        val completed=floor.snapshotEpochSeconds+60
        val session=MusicBrainzSignedShardSessionResult.Resolved(
            floor,result.copy(candidates=listOf(verified(1,proofStarted+5))),proofStarted,completed,
            descriptor(floor.snapshotEpochSeconds),
        )
        fun rows(
            current:MusicBrainzManifestFloor?=floor,
            now:Long=completed,
            proofStartedAt:Long=proofStarted,
            resolvedAt:Long=completed,
            maxSnapshotAge:Long=3600,
            maxLiveAge:Long=300,
            authorized:Boolean=true,
        )=musicBrainzShardGenreDiscoveryRows(
            session.copy(proofStartedAtEpochSeconds=proofStartedAt,resolvedAtEpochSeconds=resolvedAt),
            current,now,maxSnapshotAge,maxLiveAge,authorized,
        )
        assertEquals(1,rows().size)
        assertTrue(rows(current=floor.copy(generation=3)).isEmpty())
        assertTrue(rows(authorized=false).isEmpty())
        assertTrue(rows(now=completed+301).isEmpty())
        assertTrue(rows(now=floor.snapshotEpochSeconds+3601,maxLiveAge=5000).isEmpty())
        assertTrue(rows(resolvedAt=completed+1).isEmpty())
        assertTrue(rows(resolvedAt=floor.snapshotEpochSeconds-1).isEmpty())
        assertTrue(rows(now=floor.snapshotEpochSeconds+400,
            proofStartedAt=floor.snapshotEpochSeconds+99,
            resolvedAt=floor.snapshotEpochSeconds+400).isEmpty())
        assertTrue(rows(proofStartedAt=floor.snapshotEpochSeconds-1).isEmpty())
        assertTrue(musicBrainzShardGenreDiscoveryRows(
            MusicBrainzSignedShardSessionResult.StorageUnavailableOrNotEnrolled,
            floor,completed,3600,300,true,
        ).isEmpty())
    }

    @Test fun sessionStartMayBeOldWhenEachPublishedCandidateHasItsOwnFreshObservation() {
        val floor=MusicBrainzManifestFloor(2,1_800_000_000L,"a".repeat(64))
        val started=floor.snapshotEpochSeconds+10
        val resolvedAt=started+700
        val now=resolvedAt+20
        val result=MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.TARGET_REACHED,
            listOf(verified(1,started+5),verified(2,resolvedAt-10)),24,3,19,
        )
        val session=MusicBrainzSignedShardSessionResult.Resolved(
            floor,result,started,resolvedAt,descriptor(floor.snapshotEpochSeconds),
        )
        val rows=musicBrainzShardGenreDiscoveryRows(session,floor,now,3600,300,true)
        assertEquals(listOf(id(2).toString()),rows.map { it.musicBrainzId })
    }


    @Test fun indexSessionRejectsOtherRouteGenerationAndAuthenticatedShardScope() {
        val floor=MusicBrainzManifestFloor(2,1_800_000_000L,"a".repeat(64))
        val scope=descriptor(floor.snapshotEpochSeconds)
        val result=MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.TARGET_REACHED,listOf(verified(1)),1,0,0,
        )
        val signed=MusicBrainzSignedShardSessionResult.Resolved(
            floor,result,floor.snapshotEpochSeconds+50,floor.snapshotEpochSeconds+70,scope,
        )
        val request=MusicBrainzIndexGenreDiscoveryRequest("mb:jazz fusion",7,scope)
        val session=MusicBrainzIndexGenreDiscoverySession(request,signed)
        fun current(
            active:MusicBrainzIndexGenreDiscoveryRequest?=request,
            completed:MusicBrainzIndexGenreDiscoverySession=session,
            persisted:MusicBrainzManifestFloor?=floor,
            now:Long=floor.snapshotEpochSeconds+70,
            authorized:Boolean=true,
        )=currentMusicBrainzIndexGenreDiscoveryResolution(completed,active,persisted,now,3600,300,authorized)
        assertEquals(result,current())
        assertNull(current(active=null))
        assertNull(current(active=request.copy(route="mb:indie pop")))
        assertNull(current(active=request.copy(generation=8)))
        for (wrong in listOf(
            scope.copy(genreMbid=id(901)),scope.copy(exactTag="indie pop"),
            scope.copy(target=24),scope.copy(sha256="c".repeat(64)),
            scope.copy(snapshotEpochSeconds=floor.snapshotEpochSeconds+1),
        )) {
            assertNull(current(active=request.copy(descriptor=wrong)))
            assertNull(current(completed=session.copy(signed=signed.copy(descriptor=wrong))))
            val wrongRequest=request.copy(descriptor=wrong)
            if (wrong.snapshotEpochSeconds!=floor.snapshotEpochSeconds) {
                assertNull(current(active=wrongRequest,completed=MusicBrainzIndexGenreDiscoverySession(
                    wrongRequest,signed.copy(descriptor=wrong),
                )))
            }
        }
        assertNull(current(persisted=floor.copy(generation=3)))
        assertNull(current(authorized=false))
        assertTrue(current(now=floor.snapshotEpochSeconds+361)!!.candidates.isEmpty())
        assertNull(current(now=floor.snapshotEpochSeconds+3601))
        assertNull(current(completed=session.copy(signed=MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded)))
    }

    @Test fun signedIndexCanComplementAmsWithoutTakingEditorialOwnership() {
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val release = HomeShelf("Lançamentos", listOf(
            ShelfItem("Album", "Artist", null, null, "apple_music_web:br:album:123"),
        ), catalogRole = CatalogShelfRole.GENRE_RELEASES)
        val resolution = MusicBrainzShardResolution(
            MusicBrainzShardResolutionStatus.TARGET_REACHED, listOf(verified(1)), 1, 0, 0,
        )
        val mixed = projectCanonicalGenreDisplay(
            tag = "death metal", genrePlaylists = emptyList(), playlistHeading = "Playlists",
            appleByTag = emptyMap(), musicBrainzRows = UiState.Loading,
            ordered = listOf(ams, mb), releasesHeading = "Lançamentos",
            musicBrainzResultTag = null, amsByTag = mapOf("death metal" to UiState.Success(listOf(release))),
            mbIndexResolution = resolution,
        )
        assertEquals(ams, mixed.editorialProvider)
        val shelves = (mixed.state as UiState.Success).data
        assertEquals(release, shelves.first())
        assertEquals(listOf("catalog:RECORDING:${id(1)}"), shelves.single {
            it.catalogRole == CatalogShelfRole.GENRE_COMMUNITY_SONGS
        }.items.map { it.browseId })
        val isolated = projectCanonicalGenreDisplay(
            tag = "death metal", genrePlaylists = emptyList(), playlistHeading = "Playlists",
            appleByTag = emptyMap(), musicBrainzRows = UiState.Loading,
            ordered = listOf(ams), releasesHeading = "Lançamentos",
            musicBrainzResultTag = null, amsByTag = mapOf("death metal" to UiState.Success(listOf(release))),
            mbIndexResolution = resolution,
        )
        assertEquals(ams, isolated.editorialProvider)
        assertTrue((isolated.state as UiState.Success).data.none {
            it.catalogRole == CatalogShelfRole.GENRE_COMMUNITY_SONGS
        })
    }

}
