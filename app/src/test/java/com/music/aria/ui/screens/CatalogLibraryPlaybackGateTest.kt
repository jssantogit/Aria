package com.music.aria.ui.screens

import com.music.aria.data.catalog.CanonicalBrowseLibrary
import com.music.aria.data.catalog.CanonicalBrowseMediaAsset
import com.music.aria.data.catalog.CanonicalBrowseTrack
import com.music.aria.data.catalog.SpotifyCanonicalAssetCandidate
import com.music.aria.data.model.Song
import com.music.aria.playback.CanonicalCollectionIntent
import com.music.aria.playback.CanonicalCollectionIntentPlanner
import com.music.aria.playback.CanonicalPlayableAsset
import com.music.aria.playback.CanonicalQueueIdentity
import com.music.aria.playback.CanonicalQueueResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogLibraryPlaybackGateTest {
    private val ref = CatalogLibraryTrackReference(
        "apple_music_web", "apple_music_web:br:song:123", "Magnetic", "ILLIT", 160_000L,
    )
    private val local = "local-mediastore"
    private val resolver = object : CanonicalQueueResolver {
        override suspend fun identifyAll(songs: List<Song>): List<CanonicalQueueIdentity?> =
            songs.map { null }
        override suspend fun resolveAll(identities: List<CanonicalQueueIdentity?>): List<CanonicalPlayableAsset?> =
            identities.map { id -> id?.let { CanonicalPlayableAsset(it, "content://local/1") } }
    }
    private fun library(id: String, provider: String = local) = CanonicalBrowseLibrary(
        listOf(CanonicalBrowseTrack(id, "Magnetic", "ILLIT", 160_000L, null,
            listOf(CanonicalBrowseMediaAsset("asset", provider)))),
    )
    private fun candidate(id: String = "recording", asset: String = "asset") =
        SpotifyCanonicalAssetCandidate(id, asset, local, "Magnetic", "ILLIT", 160_000L,
            "content://local/1", null, null)

    @Test
    fun amsCollectionUsesTenLocalFilesAndFortyExactPreviewsInSourceOrder() = runBlocking {
        val refs = (1..50).map { ref.copy(externalId = "apple_music_web:br:song:$it") }
        val previews = refs.map {
            Song(videoId = it.externalId, title = it.title, artist = it.artist,
                thumbnailUrl = null, isAudioPreview = true)
        }
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { if (it.externalId.substringAfterLast(':').toInt() % 5 == 0) it.externalId else null },
            browseSelected = { ids -> CanonicalBrowseLibrary(ids.flatMap { library(it).tracks }) },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        for (intent in CanonicalCollectionIntent.entries) {
            val result = requireNotNull(gate.planCollection(refs, intent, false, amsPreviews = previews))
            assertEquals(10, result.availableCount)
            assertEquals(40, result.previewCount)
            assertEquals(0, result.omittedOccurrences)
            assertEquals(50, result.plan.entryCount)
            assertEquals((0 until 50).filter { (it + 1) % 5 != 0 }, result.plan.amsPreviewSlots.map { it.index })
            assertEquals(refs.filterIndexed { index, _ -> (index + 1) % 5 == 0 }.map { it.externalId },
                result.plan.selections.map { it.catalogRecordingSourceId })
            assertEquals(true, result.plan.validPreviewSlots())
        }
        val selected = requireNotNull(gate.planCollection(refs, CanonicalCollectionIntent.PLAY_NOW,
            true, selectedIndex = 1, amsPreviews = previews))
        assertEquals(49, selected.plan.entryCount)
        assertEquals(refs[1].externalId, selected.plan.amsPreviewSlots.first().song.videoId)
        assertEquals(0, selected.plan.amsPreviewSlots.first().index)
        assertEquals(10, selected.availableCount)
        assertEquals(40, selected.previewCount)
        val localOnly = requireNotNull(gate.planCollection(refs, CanonicalCollectionIntent.PLAY_NOW, false))
        assertEquals(10, localOnly.plan.entryCount)
        assertEquals(40, localOnly.omittedOccurrences)
    }

    @Test
    fun amsPreviewOnlyStillRequiresExactTrackAndSelectedOccurrence() = runBlocking {
        val next = ref.copy(externalId = "apple_music_web:br:song:124")
        val preview = Song(videoId = next.externalId, title = next.title, artist = next.artist,
            thumbnailUrl = null, isAudioPreview = true)
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { null },
            browseSelected = { error("Preview-only playback must not query local assets") },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        assertNull(gate.planCollection(listOf(ref, next), CanonicalCollectionIntent.PLAY_NOW,
            true, selectedIndex = 0, amsPreviews = listOf(preview)))
        val result = requireNotNull(gate.planCollection(listOf(ref, next), CanonicalCollectionIntent.PLAY_NOW,
            true, selectedIndex = 1, amsPreviews = listOf(preview)))
        assertEquals(0, result.availableCount)
        assertEquals(1, result.previewCount)
        assertEquals(1, result.omittedOccurrences)
        assertEquals(next.externalId, result.plan.amsPreviewSlots.single().song.videoId)
        assertNull(gate.planCollection(listOf(next), CanonicalCollectionIntent.PLAY_NOW,
            false, amsPreviews = listOf(preview.copy(title = "Different version"))))
        assertNull(gate.planCollection(listOf(next.copy(providerKey = "itunes")), CanonicalCollectionIntent.PLAY_NOW,
            false, amsPreviews = listOf(preview)))
    }

    @Test
    fun partialMembershipSummaryNeverTreatsUnloadedRowsAsUnavailable() {
        assertEquals("3 locais + 2 prévias / 6 faixas carregadas de 9 informadas pelo catálogo (1 indisponíveis entre as carregadas).",
            catalogCollectionAvailabilitySummary(6, 9, 3, 2, 1))
        assertEquals("6 locais / 6 faixas carregadas.",
            catalogCollectionAvailabilitySummary(6, null, 6, 0, 0))
    }

    @Test
    fun batchedResolutionDeduplicatesRequestsAndRevalidatesSelectedReferences() = runBlocking {
        val next = ref.copy(externalId = "apple_music_web:br:song:124")
        val calls = mutableListOf<List<CatalogLibraryTrackReference>>()
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { error("Expected batch path") },
            browseSelected = { ids -> CanonicalBrowseLibrary(ids.flatMap { library(it).tracks }) },
            planner = CanonicalCollectionIntentPlanner(resolver),
            resolveBatch = { refs -> calls += refs; refs.map { if (it == ref) "a" else "b" } },
        )
        val result = requireNotNull(gate.planCollection(listOf(ref, next, ref),
            CanonicalCollectionIntent.PLAY_NOW, false))
        assertEquals(listOf(listOf(ref, next), listOf(ref, next)), calls)
        assertEquals(3, result.availableCount)
        assertEquals(2, result.plan.entryCount)
    }

    @Test
    fun exactProviderAliasWinsAndDoesNotRunTextMatching() = runBlocking {
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { assertEquals(ref, it); "exact" },
            provisionalLocalRecordingId = { error("Exact alias must win") },
            browseSelected = { assertEquals(listOf("exact"), it); library("exact") },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        assertEquals("exact", gate.plan(ref, CanonicalCollectionIntent.PLAY_NOW)?.selections?.single()?.recordingId)
    }

    @Test
    fun claimedButUnavailableRecordingDoesNotFallThrough() = runBlocking {
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { "exact" },
            provisionalLocalRecordingId = { error("Must not substitute another recording") },
            browseSelected = { CanonicalBrowseLibrary.EMPTY },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        assertNull(gate.plan(ref, CanonicalCollectionIntent.PLAY_NOW))
    }

    @Test
    fun trustedProviderIdentityStillRequiresAFullLocalAsset() = runBlocking {
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { "recording" },
            browseSelected = { library("recording", "opensubsonic:server") },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        assertNull(gate.plan(ref, CanonicalCollectionIntent.PLAY_NOW))
    }

    @Test
    fun collectionCannotChooseRemoteAssetsForTrustedProviderIds() = runBlocking {
        val second = ref.copy(externalId = "second")
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { "recording" },
            browseSelected = { library("recording", "opensubsonic:server") },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        assertNull(gate.planCollection(
            listOf(ref, second), CanonicalCollectionIntent.PLAY_NOW, requireFirst = false,
        ))
    }

    @Test
    fun provisionalMatchCanUseLocalButNotRemoteAsset() = runBlocking {
        val localGate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { null },
            provisionalLocalRecordingId = { "recording" },
            browseSelected = { library("recording") },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        assertEquals("recording", localGate.plan(ref, CanonicalCollectionIntent.PLAY_NOW)?.selections?.single()?.recordingId)
        val remoteGate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { null },
            provisionalLocalRecordingId = { "recording" },
            browseSelected = { library("recording", "opensubsonic:other") },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        assertNull(remoteGate.plan(ref, CanonicalCollectionIntent.PLAY_NOW))
    }

    @Test
    fun textMatchRequiresUniqueRenditionTitleCreditAndDuration() {
        val row = candidate()
        assertEquals("recording", uniqueCatalogLocalMetadataRecording(ref, listOf(row)))
        assertNull(uniqueCatalogLocalMetadataRecording(ref, listOf(row, candidate("another"))))
        assertEquals("recording", uniqueCatalogLocalMetadataRecording(ref, listOf(row, candidate(asset = "second"))))
        assertNull(uniqueCatalogLocalMetadataRecording(ref, listOf(row.copy(title = "Magnetic (Live)"))))
        assertNull(uniqueCatalogLocalMetadataRecording(ref, listOf(row.copy(artistDisplay = "Another artist"))))
        assertNull(uniqueCatalogLocalMetadataRecording(ref, listOf(row.copy(durationMs = 163_000L))))
        assertNull(uniqueCatalogLocalMetadataRecording(ref.copy(durationMs = null), listOf(row)))
        assertNull(uniqueCatalogLocalMetadataRecording(ref, List(50) { row }))
        assertNull(uniqueCatalogLocalMetadataRecording(ref, listOf(row.copy(uri = "https://example.com/audio"))))
    }

    @Test
    fun collectionKeepsOrderAndReportsUnavailableAndRepeatedOccurrences() = runBlocking {
        val second = ref.copy(externalId = "second")
        val missing = ref.copy(externalId = "missing")
        var requested = emptyList<String>()
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { when (it.externalId) { ref.externalId -> "a"; "second" -> "b"; else -> null } },
            browseSelected = { ids ->
                requested = ids
                CanonicalBrowseLibrary(ids.flatMap { library(it).tracks })
            },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        val result = gate.planCollection(listOf(ref, missing, second, ref), CanonicalCollectionIntent.PLAY_NOW, true)
        assertEquals(listOf("a", "b"), requested)
        assertEquals(listOf("a", "b"), result?.plan?.selections?.map { it.recordingId })
        assertEquals(3, result?.availableCount)
        assertEquals(1, result?.omittedOccurrences)
        assertNull(gate.planCollection(listOf(missing, second), CanonicalCollectionIntent.PLAY_NOW, true))
    }

    @Test
    fun selectedIndexChangesQueueSuffixButNotFullCollectionAvailability() = runBlocking {
        val second = ref.copy(externalId = "second")
        val missing = ref.copy(externalId = "missing")
        val third = ref.copy(externalId = "third")
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { when (it.externalId) {
                ref.externalId -> "a"
                "second" -> "b"
                "third" -> "c"
                else -> null
            } },
            browseSelected = { ids -> CanonicalBrowseLibrary(ids.flatMap { library(it).tracks }) },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        val album = listOf(ref, missing, second, third)
        val first = gate.planCollection(album, CanonicalCollectionIntent.PLAY_NOW, true, selectedIndex = 0)
        val later = gate.planCollection(album, CanonicalCollectionIntent.PLAY_NOW, true, selectedIndex = 2)
        assertEquals(3, first?.availableCount)
        assertEquals(3, later?.availableCount)
        assertEquals(1, later?.omittedOccurrences)
        assertEquals(listOf("b", "c"), later?.plan?.selections?.map { it.recordingId })
        assertNull(gate.planCollection(album, CanonicalCollectionIntent.PLAY_NOW, true, selectedIndex = 1))
    }

    @Test
    fun unidentifiedPlaylistRowsCountAsUnavailableWithoutShiftingSelectedIndex() = runBlocking {
        val unknown = ref.copy(externalId = "")
        val second = ref.copy(externalId = "second")
        val third = ref.copy(externalId = "third")
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = {
                check(it.externalId.isNotBlank())
                when (it.externalId) {
                    ref.externalId -> "a"
                    "second" -> "b"
                    else -> "c"
                }
            },
            browseSelected = { ids -> CanonicalBrowseLibrary(ids.flatMap { library(it).tracks }) },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        val playlist = listOf(ref, unknown, second, third)
        val result = gate.planCollection(playlist, CanonicalCollectionIntent.PLAY_NOW, true, selectedIndex = 2)
        assertEquals(3, result?.availableCount)
        assertEquals(1, result?.omittedOccurrences)
        assertEquals(listOf("b", "c"), result?.plan?.selections?.map { it.recordingId })
        assertNull(gate.planCollection(playlist, CanonicalCollectionIntent.PLAY_NOW, true, selectedIndex = 1))
    }

    @Test
    fun collectionAvailabilityCountsCatalogOccurrencesWhileQueueDeduplicatesCanonicalRecordings() = runBlocking {
        val repeated = ref.copy(externalId = "same-recording-different-occurrence")
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { if (it == ref || it == repeated) "a" else "b" },
            browseSelected = { ids -> CanonicalBrowseLibrary(ids.flatMap { library(it).tracks }) },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        val result = gate.planCollection(
            listOf(ref, repeated, ref.copy(externalId = "second")),
            CanonicalCollectionIntent.PLAY_NOW, requireFirst = false,
        )
        assertEquals(3, result?.availableCount)
        assertEquals(0, result?.omittedOccurrences)
        assertEquals(listOf("a", "b"), result?.plan?.selections?.map { it.recordingId })
    }

    @Test
    fun collectionDoesNotStartAnotherTrackWhenTappedAssetDisappears() = runBlocking {
        val second = ref.copy(externalId = "second")
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { if (it == ref) "missing" else "b" },
            browseSelected = { library("b") },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        assertNull(gate.planCollection(listOf(ref, second), CanonicalCollectionIntent.PLAY_NOW, true))
        assertEquals(listOf("b"), gate.planCollection(listOf(ref, second), CanonicalCollectionIntent.PLAY_NOW, false)
            ?.plan?.selections?.map { it.recordingId })
    }

    @Test
    fun collectionQueueIntentsUseOnlyVerifiedLocalSubsetAndPreserveOrder() = runBlocking {
        val second = ref.copy(externalId = "second")
        val missing = ref.copy(externalId = "missing")
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { when (it.externalId) {
                ref.externalId -> "a"
                "second" -> "b"
                else -> null
            } },
            browseSelected = { ids -> CanonicalBrowseLibrary(ids.flatMap { library(it).tracks }) },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        for (intent in listOf(CanonicalCollectionIntent.ADD_NEXT, CanonicalCollectionIntent.ADD_TO_QUEUE)) {
            val result = gate.planCollection(listOf(ref, missing, second), intent, requireFirst = false)
            assertEquals(intent, result?.plan?.intent)
            assertEquals(listOf("a", "b"), result?.plan?.selections?.map { it.recordingId })
            assertEquals(1, result?.omittedOccurrences)
        }
    }

    @Test
    fun expandedMetadataWindowStillFailsClosedAtItsLimit() {
        val row = candidate()
        assertEquals("recording", uniqueCatalogLocalMetadataRecording(ref, List(499) { row },
            candidateLimit = 500))
        assertNull(uniqueCatalogLocalMetadataRecording(ref, List(500) { row }, candidateLimit = 500))
    }

    @Test
    fun identityRevokedDuringAssetPlanningNeverReachesQueue() = runBlocking {
        var linked = true
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = { if (linked) "recording" else null },
            browseSelected = { linked = false; library("recording") },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        assertNull(gate.plan(ref, CanonicalCollectionIntent.PLAY_NOW))
    }

    @Test
    fun changedCollectionIdentityCannotSubmitAnEarlierSelection() = runBlocking {
        val second = ref.copy(externalId = "second")
        var changed = false
        val gate = CatalogLibraryPlaybackGate(
            trustedRecordingId = {
                if (it == second) "b" else if (changed) "different" else "a"
            },
            browseSelected = { ids ->
                changed = true
                CanonicalBrowseLibrary(ids.flatMap { library(it).tracks })
            },
            planner = CanonicalCollectionIntentPlanner(resolver),
        )
        assertNull(gate.planCollection(listOf(ref, second), CanonicalCollectionIntent.ADD_TO_QUEUE,
            requireFirst = false))
    }

    @Test
    fun catalogAlbumMenuRequiresExplicitLocalActionAndCurrentSource() {
        val spec = canonicalCatalogEntityMenuSpec(
            "catalog:RELEASE:66dd7663-76a4-4e31-93ae-730ccd49d7d8",
        )!!
        var current = true
        val events = mutableListOf<String>()
        val execute: (CanonicalCollectionIntent, Boolean) -> Unit = { intent, shuffle ->
            events.add("${intent.name}:$shuffle")
        }
        val action = catalogLocalCollectionMenuAction(spec, execute,
            CanonicalCollectionIntent.PLAY_NOW, true, { current }, { events.add("dismiss") })!!
        action()
        assertEquals(listOf("dismiss", "PLAY_NOW:true"), events)
        current = false
        action()
        assertEquals(2, events.size)
        assertNull(catalogLocalCollectionMenuAction(spec, execute,
            CanonicalCollectionIntent.ADD_NEXT, true, { true }, {}))
        assertNull(catalogLocalCollectionMenuAction(spec, null,
            CanonicalCollectionIntent.PLAY_NOW, false, { true }, {}))
        val artist = spec.copy(browseType = com.music.aria.data.model.BrowseType.ARTIST)
        assertNull(catalogLocalCollectionMenuAction(artist, execute,
            CanonicalCollectionIntent.PLAY_NOW, false, { true }, {}))
    }
}
