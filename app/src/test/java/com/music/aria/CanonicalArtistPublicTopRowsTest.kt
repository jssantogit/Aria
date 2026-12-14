package com.music.aria

import com.music.aria.data.catalog.metadata.ListenBrainzArtistTopRecording
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRecording
import com.music.aria.ui.canonicalArtistSitewideAllTimeRanking
import com.music.aria.data.catalog.metadata.MusicBrainzArtistCredit
import com.music.aria.data.catalog.metadata.RecordingMetadataEnrichment
import com.music.aria.ui.canonicalVerifiedArtistTopRows
import com.music.aria.ui.canonicalArtistTopPlaybackDecoration
import com.music.aria.ui.canonicalArtistSampledPopularityRanking
import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import com.music.aria.ui.CanonicalArtistPublicTopState
import com.music.aria.ui.canonicalArtistPublicTopIsFresh
import com.music.aria.ui.screens.CanonicalSearchKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import com.music.aria.ui.canonicalProcessArtistTopInParallel

class CanonicalArtistPublicTopRowsTest {
    private val artist = "b7ffd2af-418f-4be2-bdd1-22f8b48613da"
    private val otherArtist = "b7ffd2af-418f-4be2-bdd1-22f8b48613db"
    private val first = "13dd61c7-ce73-4e97-9f0c-9f0e53144411"
    private val second = "22ad712e-ce73-9f0c-4e97-9f0e53144411"
    private val officialRelease = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"

    private fun recordingMemoPolicy(enabled: Boolean): com.music.aria.data.providers.ProviderCapabilityPolicy {
        val provider = com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ
        val capability = com.music.aria.data.providers.ProviderCapability.IDENTITY
        return com.music.aria.data.providers.ProviderCapabilityPolicy(
            descriptors = listOf(com.music.aria.data.providers.ProviderDescriptor(
                provider, setOf(capability), com.music.aria.data.providers.ProviderReadiness.READY)),
            choices = mapOf(capability to listOf(com.music.aria.data.providers.ProviderChoice(provider, enabled, 0))),
        )
    }

    @Test fun recordingMemoSharesOnlyExactFreshEvidenceAndUpgradesBasicLookup() = runBlocking {
        val gate = com.music.aria.data.providers.ProviderPolicyGate(recordingMemoPolicy(true))
        var now = 1000L
        val calls = mutableListOf<Boolean>()
        val memo = com.music.aria.ui.CanonicalRecordingMetadataMemo(
            fetch = { id, official ->
                calls += official
                RecordingMetadataEnrichment(id, "Song", artistDisplay = "Artist",
                    officialAudioReleaseMbid = officialRelease.takeIf { official })
            },
            gateProvider = { gate }, clock = { now }, ttlMs = 100L,
        )
        assertEquals(null, memo.lookup(first, false)?.officialAudioReleaseMbid)
        assertEquals(officialRelease, memo.lookup(first, true)?.officialAudioReleaseMbid)
        assertEquals(officialRelease, memo.lookup(first, false)?.officialAudioReleaseMbid)
        assertEquals(listOf(false, true), calls)
        now += 100L
        assertEquals(officialRelease, memo.lookup(first, true)?.officialAudioReleaseMbid)
        assertEquals(listOf(false, true, true), calls)
    }

    @Test fun recordingMemoDoesNotReuseRevokedOrMismatchedEvidence() = runBlocking {
        val gate = com.music.aria.data.providers.ProviderPolicyGate(recordingMemoPolicy(true))
        var calls = 0
        val memo = com.music.aria.ui.CanonicalRecordingMetadataMemo(
            fetch = { id, _ ->
                calls++
                if (calls == 1) gate.replace(recordingMemoPolicy(false))
                RecordingMetadataEnrichment(if (calls == 2) second else id, "Song",
                    artistDisplay = "Artist", officialAudioReleaseMbid = officialRelease)
            },
            gateProvider = { gate }, clock = { 1000L },
        )
        assertEquals(null, memo.lookup(first, true))
        assertEquals(null, memo.lookup(first, true))
        assertEquals(1, calls)
        gate.replace(recordingMemoPolicy(true))
        assertEquals(null, memo.lookup(first, true))
        assertEquals(officialRelease, memo.lookup(first, true)?.officialAudioReleaseMbid)
        assertEquals(3, calls)
        gate.replace(recordingMemoPolicy(false))
        gate.replace(recordingMemoPolicy(true))
        assertEquals(officialRelease, memo.lookup(first, true)?.officialAudioReleaseMbid)
        assertEquals(4, calls)
    }

    @Test fun unrankedFallbackUsesOnlyExactArtistScopedMusicBrainzMetadata() {
        val eligible = com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit(
            musicBrainzId = first,
            title = "Official track", artistDisplay = "Artist", durationMs = 181_000L,
            hasOfficialAudioRelease = true, isVideo = false,
        )
        val video = eligible.copy(
            musicBrainzId = second, title = "Video only", isVideo = true,
        )
        val withoutProof = eligible.copy(
            musicBrainzId = officialRelease, hasOfficialAudioRelease = null,
        )
        val accepted = com.music.aria.ui.canonicalUnrankedArtistRecordingRows(
            artist, listOf(eligible, eligible, video, withoutProof),
        )
        assertEquals(listOf(first), accepted.map { it.musicBrainzId })
        assertEquals(artist, accepted.single().artistScopeMbid)
        assertFalse(accepted.single().hasCatalogedAsset)
        assertTrue(com.music.aria.ui.canonicalUnrankedArtistRecordingRows(
            "not-an-artist-mbid", listOf(eligible),
        ).isEmpty())
    }

    @Test fun unrankedArtistFallbackRetainsExactEditionAndRejectsContradictoryCredit() {
        val valid = com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit(
            musicBrainzId = first, title = "Song", artistDisplay = "Artist",
            durationMs = 180_000L, coverReleaseMbid = officialRelease,
            hasOfficialAudioRelease = true, isVideo = false,
        ).also { it.artistCreditMbids = listOf(artist) }
        val unrelated = valid.copy(musicBrainzId = second).also {
            it.artistCreditMbids = listOf(otherArtist)
        }
        val result = com.music.aria.ui.canonicalUnrankedArtistRecordingRows(artist, listOf(valid, unrelated))
        assertEquals(listOf(first), result.map { it.musicBrainzId })
        assertEquals(officialRelease, result.single().coverReleaseMbid)
        assertEquals(180_000L, result.single().durationMs)
        assertFalse(result.single().hasCatalogedAsset)
    }

    @Test fun artistFallbackCannotLeakAcrossDifferentArtistPagesOrAlbums() {
        val recording = com.music.aria.ui.screens.CanonicalCatalogSearchRow(
            musicBrainzId = first,
            kind = CanonicalSearchKind.RECORDING,
            title = "Scoped song", subtitle = "Artist",
            artistScopeMbid = artist,
        )
        val artistState = CanonicalArtistPublicTopState(
            artistMbid = artist, fallbackRows = listOf(recording),
        )
        val page = com.music.aria.ui.screens.CanonicalCatalogDetailPage(
            title = "Album", summary = null, rows = listOf(recording),
        )
        val catalog = com.music.aria.data.model.UiState.Success(page)
        assertEquals(listOf(recording),
            com.music.aria.ui.canonicalNativeDetailTracksForPage(
                "catalog:ARTIST:$artist", artistState, catalog,
            ))
        assertTrue(com.music.aria.ui.canonicalNativeDetailTracksForPage(
            "catalog:ARTIST:$otherArtist", artistState, catalog,
        ).isEmpty())
        assertEquals(listOf(recording),
            com.music.aria.ui.canonicalNativeDetailTracksForPage(
                "catalog:RELEASE:$officialRelease", artistState, catalog,
            ))
    }

    @Test fun artistPublicRankIsFreshOnlyWithinSameArtistAndSixHourWindow() {
        val row = com.music.aria.ui.screens.CanonicalCatalogSearchRow(
            musicBrainzId = first,
            kind = CanonicalSearchKind.RECORDING,
            title = "Song",
            subtitle = "Artist",
            artistScopeMbid = artist,
        )
        val state = CanonicalArtistPublicTopState(
            artistMbid = artist, rows = listOf(row), fetchedAtMs = 1_000L,
        )
        assertTrue(canonicalArtistPublicTopIsFresh(artist.uppercase(), state, 1_000L))
        assertTrue(canonicalArtistPublicTopIsFresh(artist, state, 1_000L + 60_000L))
        assertFalse(canonicalArtistPublicTopIsFresh(otherArtist, state, 1_001L))
        assertFalse(canonicalArtistPublicTopIsFresh(artist, state,
            1_000L + 6L * 60 * 60 * 1_000L))
        assertFalse(canonicalArtistPublicTopIsFresh(artist, state, 999L))
        assertFalse(canonicalArtistPublicTopIsFresh(artist, state.copy(fetchedAtMs = null),
            1_000L))
        // A successful empty upstream chart is still fresh evidence of no rank.
        assertTrue(canonicalArtistPublicTopIsFresh(artist,
            state.copy(rows = emptyList()), 1_000L + 100L))
    }

    @Test fun onlyIndependentMusicBrainzIdentityAndArtistCreditsCanSupplyTopRows() {
        val ranked = listOf(
            ListenBrainzArtistTopRecording(first, listens = 100, listeners = 10),
            ListenBrainzArtistTopRecording(second, listens = 80, listeners = 9),
        )
        val metadata = mapOf(
            first to RecordingMetadataEnrichment(
                musicBrainzId = first, title = "Closer", artistDisplay = "Nine Inch Nails",
                officialAudioReleaseMbid = officialRelease,
                artistCredits = listOf(
                    MusicBrainzArtistCredit(artist, "Nine Inch Nails"),
                    MusicBrainzArtistCredit(otherArtist, "Guest"),
                ),
            ),
            second to RecordingMetadataEnrichment(
                musicBrainzId = second, title = "Other artist track", artistDisplay = "Nine Inch Nails",
                officialAudioReleaseMbid = officialRelease,
                artistCredits = listOf(MusicBrainzArtistCredit(otherArtist, "Nine Inch Nails")),
            ),
        )
        val result = canonicalVerifiedArtistTopRows(artist, ranked, metadata)
        assertEquals(listOf(first), result.map { it.musicBrainzId })
        val row = result.single()
        assertEquals(CanonicalSearchKind.RECORDING, row.kind)
        assertEquals(artist, row.artistScopeMbid)
        assertEquals("Closer", row.title)
        // The album byline must use the exact Official audio edition link,
        // never a guessed album from the Recording's artist/title strings.
        assertEquals(officialRelease, row.coverReleaseMbid)
        assertFalse(row.hasCatalogedAsset)
        assertEquals(null, row.artworkUri)
    }

    @Test fun verifiedOnlineRecordingCarriesItsOfficialAlbumCaptionEvidence() {
        val ranked = listOf(ListenBrainzArtistTopRecording(first, listens = 99, listeners = 9))
        val proof = RecordingMetadataEnrichment(
            musicBrainzId = first, title = "Song", artistDisplay = "Artist",
            artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist")),
            officialAudioReleaseMbid = officialRelease,
            officialAudioReleaseTitle = "Get Up",
            officialAudioReleaseDate = "2023-07-21",
        )
        val result = canonicalVerifiedArtistTopRows(artist, ranked, mapOf(first to proof))
        assertEquals(officialRelease, result.single().coverReleaseMbid)
        assertEquals("Get Up", result.single().officialReleaseTitle)
        assertEquals("2023-07-21", result.single().releaseDate)
        assertTrue(canonicalVerifiedArtistTopRows(
            artist, ranked, mapOf(first to proof.copy(officialAudioReleaseMbid = null)),
        ).isEmpty())
    }

    @Test fun mismatchedRecordingIdentityMissingCreditsAndUnsafeVersionsFailClosed() {
        val ranking = listOf(
            ListenBrainzArtistTopRecording(first, 100, 10),
            ListenBrainzArtistTopRecording(second, 99, 10),
        )
        val wrongIdentity = mapOf(
            first to RecordingMetadataEnrichment(
                musicBrainzId = second, title = "Wrong", artistDisplay = "Artist",
                artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist")),
            ),
        )
        assertTrue(canonicalVerifiedArtistTopRows(artist, ranking, wrongIdentity).isEmpty())
        val unproven = mapOf(
            first to RecordingMetadataEnrichment(first, "Song", artistDisplay = "Artist",
                artistCredits = null),
            second to RecordingMetadataEnrichment(second, "Song (fan edit)", artistDisplay = "Artist",
                artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist"))),
        )
        assertTrue(canonicalVerifiedArtistTopRows(artist, ranking, unproven).isEmpty())
        assertTrue(canonicalVerifiedArtistTopRows("invalid", ranking, unproven).isEmpty())
    }

    @Test fun rankedSampleUsesRealListenerCountsAndOnlyRequestedMbids() {
        val artist = "b7ffd2af-418f-4be2-bdd1-22f8b48613da"
        val sample = listOf(
            "11111111-1111-4111-8111-111111111111",
            "22222222-2222-4222-8222-222222222222",
        )
        val rows = canonicalArtistSampledPopularityRanking(
            sample,
            listOf(
                ListenBrainzPopularityEvidence.Known(sample[0], 50, 5),
                ListenBrainzPopularityEvidence.Known(sample[1], 300, 30),
                ListenBrainzPopularityEvidence.Known(
                    "33333333-3333-4333-8333-333333333333", 999, 100),
            ),
        )
        assertEquals(listOf(sample[1], sample[0]), rows.map { it.recordingMbid })
        assertTrue(rows.all { row -> row.listeners?.let { n -> n > 0L && row.listens >= n } == true })
        assertTrue(canonicalArtistSampledPopularityRanking(sample,
            listOf(ListenBrainzPopularityEvidence.Unknown(sample[0]))).isEmpty())
    }

    @Test fun rankedRecordingRejectsLegacyCaaAndRequiresExactAppleStoreBadge() {
        val caa = "https://coverartarchive.org/release/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa/123-250.jpg"
        val apple = "https://is1-ssl.mzstatic.com/image/thumb/Music/a/600x600bb.jpg"
        val store = "https://music.apple.com/br/album/hot/101"
        val verified = RecordingMetadataEnrichment(
            musicBrainzId = first,
            title = "Verified track",
            artistDisplay = "Artist", officialAudioReleaseMbid = officialRelease,
            artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist")),
        )
        val ranking = listOf(ListenBrainzArtistTopRecording(
            first, 120, 15, artworkUri = caa,
        ))
        val unresolved = canonicalVerifiedArtistTopRows(
            artist, ranking, mapOf(first to verified),
        ).single()
        assertEquals(null, unresolved.artworkUri)
        val withApple = canonicalVerifiedArtistTopRows(
            artist, ranking, mapOf(first to verified.copy(
                officialAudioArtworkUri = apple,
                officialAudioAppleStoreUrl = store,
            )),
        ).single()
        assertEquals(apple, withApple.artworkUri)
        assertEquals(store, withApple.appleStoreUrl)
        assertEquals("https://www.apple.com/ca/itunes/link/images/link-badge-music.png",
            withApple.appleStoreBadgeUrl)
        assertFalse(withApple.hasCatalogedAsset)
        val noStore = canonicalVerifiedArtistTopRows(
            artist, ranking, mapOf(first to verified.copy(
                officialAudioArtworkUri = apple,
            )),
        ).single()
        assertEquals(null, noStore.artworkUri)
    }

    @Test fun chartCannotDisplayUnknownEditionOrLiveVersionEvenWithRealListenerCounts() {
        val ranked = listOf(
            ListenBrainzArtistTopRecording(first, 400, 24),
            ListenBrainzArtistTopRecording(second, 300, 20),
        )
        val notOfficial = RecordingMetadataEnrichment(
            musicBrainzId = first,
            title = "Official title, but no edition evidence",
            artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist")),
        )
        val live = RecordingMetadataEnrichment(
            musicBrainzId = second,
            title = "Burning Up (FIRE) - Live",
            officialAudioReleaseMbid = officialRelease,
            artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist")),
        )
        assertTrue(canonicalVerifiedArtistTopRows(
            artist, ranked, mapOf(first to notOfficial, second to live),
        ).isEmpty())
        assertEquals(listOf(first), canonicalVerifiedArtistTopRows(
            artist, ranked, mapOf(first to notOfficial.copy(
                officialAudioReleaseMbid = officialRelease,
            ), second to live),
        ).map { it.musicBrainzId })
    }


    @Test fun artistChartGetsPlayableRowOnlyFromExactCanonicalAssetMbid() {
        val metadata = RecordingMetadataEnrichment(
            musicBrainzId = first,
            title = "Real studio track",
            officialAudioReleaseMbid = officialRelease,
            artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist")),
        )
        val ranked = canonicalVerifiedArtistTopRows(
            artist, listOf(ListenBrainzArtistTopRecording(first, 100, 20)),
            mapOf(first to metadata),
        )
        assertFalse(ranked.single().hasCatalogedAsset)
        assertTrue(canonicalArtistTopPlaybackDecoration(
            ranked, setOf(first),
        ).single().hasCatalogedAsset)
        assertFalse(canonicalArtistTopPlaybackDecoration(
            ranked, setOf(second),
        ).single().hasCatalogedAsset)
    }


    @Test fun sitewideDuplicateUsesHighestObservedListenCountBeforeRanking() {
        val other = "33333333-3333-4333-8333-333333333333"
        val ranked = canonicalArtistSitewideAllTimeRanking(
            artist, listOf(
                ListenBrainzSitewideRecording(first, 50, listOf(artist)),
                ListenBrainzSitewideRecording(other, 400, listOf(artist)),
                ListenBrainzSitewideRecording(first, 900, listOf(artist)),
            ),
        )
        assertEquals(listOf(first, other), ranked.map { it.recordingMbid })
        assertEquals(listOf(900L, 400L), ranked.map { it.listens })
    }

    @Test fun slowCoverFetchDoesNotDelayVerificationOfNextPopularRecording() = runBlocking {
        val firstCoverMayFinish = CompletableDeferred<Unit>()
        val secondVerified = CompletableDeferred<Unit>()
        val seenCovers = mutableListOf<String>()
        val work = async {
            canonicalProcessArtistTopInParallel(
                candidates = listOf("first", "second", "unverified"),
                verifyAndPublish = { id ->
                    if (id == "second") secondVerified.complete(Unit)
                    id != "unverified"
                },
                enrichCoverAndPublish = { id ->
                    if (id == "first") firstCoverMayFinish.await()
                    synchronized(seenCovers) { seenCovers += id }
                },
            )
        }
        try {
            withTimeout(3_000L) { secondVerified.await() }
        } finally {
            firstCoverMayFinish.complete(Unit)
        }
        work.await()
        assertEquals(setOf("first", "second"), seenCovers.toSet())
    }

    @Test fun sitewideAllTimeChartPrecedesArbitrarySearchSamplingAndChecksExactArtist() {
        val candidates = listOf(
            ListenBrainzSitewideRecording(first, 220, listOf(artist)),
            ListenBrainzSitewideRecording(second, 550, listOf(otherArtist)),
            ListenBrainzSitewideRecording(
                "33333333-3333-4333-8333-333333333333", 320, listOf(artist)),
            ListenBrainzSitewideRecording(
                "44444444-4444-4444-8444-444444444444", 9000),
        )
        val ranked = canonicalArtistSitewideAllTimeRanking(artist, candidates)
        assertEquals(listOf("33333333-3333-4333-8333-333333333333", first),
            ranked.map { it.recordingMbid })
        assertEquals(listOf(320L, 220L), ranked.map { it.listens })
        assertTrue(ranked.all { it.listeners == null })
        val studio = RecordingMetadataEnrichment(
            musicBrainzId = first, title = "Famous studio song",
            officialAudioReleaseMbid = officialRelease,
            artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist")),
        )
        assertEquals(listOf(first), canonicalVerifiedArtistTopRows(
            artist, ranked, mapOf(first to studio),
        ).map { it.musicBrainzId })
        assertTrue(canonicalArtistSitewideAllTimeRanking(otherArtist,
            candidates.filter { it.artistMbids.isEmpty() }).isEmpty())
    }


    @Test fun sampledPopularityScansWiderArtistCorpusAndOrdersByActualListenCounts() {
        val candidates = (1..75).map { n ->
            n.toString(16).padStart(8, '0') + "-1111-4111-8111-111111111111"
        }
        val popularity = candidates.mapIndexed { index, id ->
            ListenBrainzPopularityEvidence.Known(
                id, listens = if (index == 60) 10_000L else (index + 100).toLong(),
                listeners = if (index == 60) 1L else (index + 10).toLong(),
            )
        }
        val ranked = canonicalArtistSampledPopularityRanking(candidates, popularity)
        assertEquals(candidates[60], ranked.first().recordingMbid)
        assertEquals(10_000L, ranked.first().listens)
        assertEquals(8, ranked.size)
    }


    @Test fun publicTopPresentationAlwaysRanksByListenCountEvenIfProviderRowsArriveOutOfOrder() {
        val actual = listOf(
            ListenBrainzArtistTopRecording(first, listens = 120, listeners = 110),
            ListenBrainzArtistTopRecording(second, listens = 480, listeners = 10),
        )
        val metadata = listOf(first to "Lesser track", second to "Popular track").associate {
            (mbid, title) -> mbid to RecordingMetadataEnrichment(
                musicBrainzId = mbid, title = title,
                artistDisplay = "Artist",
                officialAudioReleaseMbid = officialRelease,
                artistCredits = listOf(MusicBrainzArtistCredit(artist, "Artist")),
            )
        }
        val visible = canonicalVerifiedArtistTopRows(artist, actual, metadata)
        // Plays, not unique listeners or search relevance, determine placement.
        assertEquals(listOf(second, first), visible.map { it.musicBrainzId })
    }

    @Test fun optionalCoverProofStartsOnlyAfterAllRankedRecordingChecks() = runBlocking {
        val checked = mutableListOf<Int>()
        val covers = mutableListOf<Int>()
        var metadataComplete = false
        canonicalProcessArtistTopInParallel(
            candidates = listOf(1, 2, 3),
            maxConcurrentCovers = 2,
            verifyAndPublish = { candidate ->
                assertTrue(covers.isEmpty())
                checked += candidate
                candidate != 2
            },
            enrichCoverAndPublish = { candidate ->
                assertTrue(metadataComplete)
                assertEquals(listOf(1, 2, 3), checked)
                covers += candidate
            },
            onMetadataComplete = {
                assertTrue(covers.isEmpty())
                metadataComplete = true
            },
        )
        assertTrue(metadataComplete)
        assertEquals(setOf(1, 3), covers.toSet())
        assertEquals(2, covers.size)
    }

}
