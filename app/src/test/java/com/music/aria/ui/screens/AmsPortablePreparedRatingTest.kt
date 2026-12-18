package com.music.aria.ui.screens

import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebItem
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebKind
import com.music.aria.data.listening.PreparedCatalogRating
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import com.music.aria.ui.AppleMusicWebNativeDetail
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmsPortablePreparedRatingTest {
    private val artist = AppleMusicWebItem("8041", AppleMusicWebKind.ARTIST, "br", "Example Artist")
    private val folder = "Example Signal Set"
    private val release = AppleMusicWebItem(
        "8042", AppleMusicWebKind.ALBUM, "br", "$folder - EP", artistName = artist.title,
        artistId = artist.id, trackCount = 8,
    )
    private val clearIdentity = CatalogLibraryLocalIdentityRepository.RatingIdentity(null, false)

    private fun song(
        position: Int,
        title: String,
        parent: AppleMusicWebItem = release,
        credit: String = artist.title,
    ) = AppleMusicWebItem(
        (8100 + position).toString(), AppleMusicWebKind.SONG, "br", title,
        artistName = credit, artistId = artist.id, albumId = parent.id,
        albumName = parent.title, trackNumber = position, discNumber = 1,
        storeUrl = "https://music.apple.com/br/album/example/${parent.id}?i=${8100 + position}",
    )

    private fun detail(
        tracks: List<AppleMusicWebItem>,
        parent: AppleMusicWebItem = release,
        incomplete: Boolean = false,
    ): AppleSharedDetail {
        val album = AppleMusicWebAlbum(parent, tracks, listOf(artist), incomplete)
        return requireNotNull(appleMusicWebAsSharedDetail(
            parent.scopedId, AppleMusicWebNativeDetail.Album(album), incomplete = incomplete,
        ))
    }

    private fun note(
        position: Int,
        localTitle: String,
        score: Double = 4.5,
        localArtist: String = artist.title,
        localAlbum: String = folder,
        library: String = "Synthetic",
    ): PreparedCatalogRating = requireNotNull(SymfoniumCatalogRatingEvidence.fromVerifiedPath(
        "Music/$library/$localArtist/$localAlbum/${position.toString().padStart(2, '0')} $localTitle.flac", score,
    ))

    private suspend fun project(
        page: AppleSharedDetail,
        local: List<PreparedCatalogRating>,
        exact: List<PreparedCatalogRating> = emptyList(),
        explicit: Set<String> = emptySet(),
        identityOverrides: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity> = emptyMap(),
    ): Map<String, Double> {
        val proof = page.amsIndividualReleaseRating?.portable ?: return emptyMap()
        val refs = page.metadataTracks.mapNotNull(::amsDetailRatingReference)
        val folder = requireNotNull(page.amsIndividualReleaseRating).folderTitle
        val aliasRows = PreparedAmsRatingProjection.observe(refs.map { it.copy(albumTitle = folder) } + proof.drafts) { keys ->
            flowOf(local.filter { it.matchKey in keys })
        }.first()
        val exactRows = PreparedAmsRatingProjection.observe(refs) { keys ->
            flowOf(exact.filter { it.matchKey in keys })
        }.first()
        return proof.project(refs, exactRows, aliasRows, refs.associate { it.externalId to clearIdentity } +
            identityOverrides, explicit)
    }

    @Test fun verifiedAlbumCanRecoverSixExactPositionPortableFilesWithoutInferringMissingSlots() = runBlocking {
        val originals = listOf(
            "<Signal>", "Road / Field", "Clock:Phase", "We’re Here",
            "Signal <North>", "Absent:Six", "Track:Seven", "Absent:Eight",
        )
        val tracks = originals.mapIndexed { index, title -> song(index + 1, title) }
        val page = detail(tracks)
        val local = listOf(
            note(1, "_Signal_", 4.0), note(2, "Road _ Field", 3.0),
            note(3, "Clock_Phase"), note(4, "We're Here", 3.5),
            note(5, "Signal _North_", 4.0), note(7, "Track_Seven", 5.0),
        )
        assertEquals(linkedMapOf(
            tracks[0].scopedId to 4.0, tracks[1].scopedId to 3.0, tracks[2].scopedId to 4.5,
            tracks[3].scopedId to 3.5, tracks[4].scopedId to 4.0, tracks[6].scopedId to 5.0,
        ), project(page, local))
        assertTrue(project(page, listOf(note(4, "Road _ Field"))).isEmpty())
    }

    @Test fun exactNativeFullLengthAlbumCanUseItsFilesystemFolderWithoutEditionRenaming() = runBlocking {
        for ((display, stored) in listOf("<Orbital>" to "_Orbital_", "Daybreak: Together" to "Daybreak_ Together")) {
            val lp = release.copy(title = display, trackCount = 3)
            val tracks = listOf(song(1, "First", lp), song(2, "Sky/Air", lp), song(3, "End", lp))
            val page = detail(tracks, lp)
            assertEquals(mapOf(tracks[0].scopedId to 4.5, tracks[1].scopedId to 4.5), project(page,
                listOf(note(1, "First", localAlbum = stored), note(2, "Sky_Air", localAlbum = stored)),
            ))
            assertTrue(project(page, listOf(note(1, "First", localAlbum = "Different Edition"))).isEmpty())
        }
    }

    @Test fun plainPopAlbumUsesOnlySavedSparsePositionsWithAFilesystemFolderAlias() = runBlocking {
        val lp = release.copy(title = "Daybreak: Together")
        val tracks = (1..8).map { song(it, "Track $it", lp) }
        val observed = listOf(1, 2, 3, 4, 5, 7)
        val saved = observed.map { note(it, "Track $it", localAlbum = "Daybreak_ Together") }
        val expected = observed.associate { tracks[it - 1].scopedId to 4.5 }
        assertEquals(expected, project(detail(tracks, lp), saved))
        assertEquals(expected - tracks[6].scopedId, project(detail(tracks, lp),
            saved.dropLast(1) + note(6, "Track 7", localAlbum = "Daybreak_ Together")))
    }

    @Test fun typedSingleWithIndependentParentCanMatchOnlyItsTerminalFeaturedGuest() = runBlocking {
        val title = "Still Here (feat. Example Guest)"
        val album = release.copy(title = "$title - Single", isSingle = true, trackCount = 1)
        val one = song(1, title, album)
        val page = detail(listOf(one), album)
        val saved = note(1, title, localAlbum = title,
            localArtist = "Example Artist, Example Guest")
        assertEquals(mapOf(one.scopedId to 4.5), project(page, listOf(saved)))
        assertTrue(project(page, listOf(note(
            1, title, localAlbum = title, localArtist = "Example Artist, Unrelated Guest",
        ))).isEmpty())
        assertTrue(project(page, listOf(note(
            1, "Still Here", localAlbum = title, localArtist = "Example Artist, Example Guest",
        ))).isEmpty())
        assertEquals(mapOf(one.scopedId to 4.5), project(
            detail(listOf(one.copy(albumId = null, storeUrl = null)), album), listOf(saved),
        ))
        assertTrue(project(detail(listOf(one.copy(albumId = "9999")), album), listOf(saved)).isEmpty())
        assertTrue(project(detail(listOf(one.copy(storeUrl =
            "https://music.apple.com/br/album/other/9999?i=8101")), album), listOf(saved)).isEmpty())
        assertTrue(project(detail(listOf(one), album.copy(isSingle = false)), listOf(saved)).isEmpty())
    }

    @Test fun signedAlbumAllowsCollaborativeCreditOnlyWithFirstArtistCorroboration() = runBlocking {
        val collab = song(1, "Bright:Orbit", credit = "Example Artist, Guest A & Guest B")
        val rest = (2..8).map { song(it, "Filler $it") }
        val local = listOf(note(1, "Bright_Orbit"))
        assertEquals(mapOf(collab.scopedId to 4.5), project(detail(listOf(collab) + rest), local))
        val typedChild = collab.copy(albumName = folder, title = "Bright Orbit")
        assertEquals(mapOf(collab.scopedId to 4.5),
            project(detail(listOf(typedChild) + rest), listOf(note(1, "Bright Orbit"))))
        val contradicted = collab.copy(artistId = "9999")
        assertTrue(project(detail(listOf(contradicted) + rest), local).isEmpty())
        val differentPrimary = collab.copy(artistName = "Guest A, Example Artist & Guest B")
        assertTrue(project(detail(listOf(differentPrimary) + rest), local).isEmpty())
    }

    @Test fun exactAndPrimaryCreditProjectionRecoverFiveOfSixMembersWithoutReusingASingle() = runBlocking {
        val album = release.copy(title = "Example Name - EP", trackCount = 6)
        val tracks = (1..6).map { index ->
            val credit = when (index) {
                4 -> "Example Artist, Guest A & Guest B"
                5 -> "Example Artist, Guest C & Guest D"
                else -> artist.title
            }
            song(index, "Plain Track $index", album, credit)
        }
        val page = detail(tracks, album)
        val saved = (1..5).map { note(it, "Plain Track $it", localAlbum = album.title) } +
            note(1, "Plain Track 1", score = 2.5, localAlbum = "Plain Track 1 - Single")
        val refs = page.metadataTracks.mapNotNull(::amsDetailRatingReference)
        val scopes = refs.associate { it.externalId to clearIdentity }
        val exactRows = PreparedAmsRatingProjection.observe(refs) { keys ->
            flowOf(saved.filter { it.matchKey in keys })
        }.first()
        val exact = PreparedAmsRatingProjection.project(refs, scopes, exactRows, emptySet()).ratings
        val portable = project(page, saved, exact = exactRows)
        assertEquals(tracks.take(3).associate { it.scopedId to 4.5 }, exact)
        assertEquals(tracks.subList(3, 5).associate { it.scopedId to 4.5 }, portable)
        assertEquals(tracks.take(5).associate { it.scopedId to 4.5 }, portable + exact)
    }

    @Test fun exactRowsExplicitClearAndConflictingCanonicalIdentityOutrankPortableNotes() = runBlocking {
        val main = song(1, "Where’s Home")
        val tracks = listOf(main) + (2..8).map { song(it, "Filler $it") }
        val page = detail(tracks)
        val local = listOf(note(1, "Where's Home"))
        val strict = note(1, "Where’s Home", score = 2.5, localAlbum = release.title)
        assertEquals(mapOf(main.scopedId to 4.5), project(page, local))
        assertTrue(project(page, local, exact = listOf(strict)).isEmpty())
        assertTrue(project(page, local, exact = listOf(strict.copy(trackNumber = 2))).isEmpty())
        assertTrue(project(page, local, explicit = setOf(main.scopedId)).isEmpty())
        assertTrue(project(page, local, explicit = setOf("verified-local"),
            identityOverrides = mapOf(main.scopedId to clearIdentity.copy(recordingId = "verified-local"))).isEmpty())
        assertTrue(project(page, local,
            identityOverrides = mapOf(main.scopedId to clearIdentity.copy(blocksPreparedRating = true))).isEmpty())
        val refs = page.metadataTracks.mapNotNull(::amsDetailRatingReference)
        assertEquals(mapOf(main.scopedId to 2.5), PreparedAmsRatingProjection.project(
            refs, refs.associate { it.externalId to clearIdentity }, listOf(strict), emptySet(),
        ).ratings)
    }

    @Test fun normalizedFileAmbiguityDoesNotVetoDifferentUnambiguousMember() = runBlocking {
        val first = song(1, "<Signal>")
        val second = song(2, "Place:Twice")
        val page = detail(listOf(first, second) + (3..8).map { song(it, "Filler $it") })
        val duplicated = listOf(note(1, "_Signal_"), note(1, "_Signal_", 3.5, library = "Second folder"))
        assertEquals(mapOf(second.scopedId to 4.5),
            project(page, duplicated + note(2, "Place_Twice")))
        val secondSpelling = song(3, "Place/Twice")
        val collisions = detail(listOf(first, second, secondSpelling) + (4..8).map { song(it, "Filler $it") })
        assertTrue(project(collisions, listOf(note(2, "Place_Twice"))).isEmpty())
    }

    @Test fun unsupportedEditionParentAndAlternateVocalFailClosed() = runBlocking {
        val main = song(1, "Where’s Home")
        val rest = (2..8).map { song(it, "Filler $it") }
        val local = listOf(note(1, "Where's Home"))
        assertTrue(project(detail(listOf(main) + rest, incomplete = true), local).isEmpty())
        val foreignId = main.copy(albumId = "9999")
        assertTrue(project(detail(listOf(foreignId) + rest), local).isEmpty())
        val wrongSignedUrl = main.copy(storeUrl = "https://music.apple.com/br/album/other/9999?i=8101")
        assertTrue(project(detail(listOf(wrongSignedUrl) + rest), local).isEmpty())
        val foreignEdition = main.copy(albumName = "$folder (Deluxe) - EP")
        assertTrue(project(detail(listOf(foreignEdition) + rest), local).isEmpty())
        val deluxe = release.copy(title = "$folder (Deluxe) - EP")
        val deluxeTracks = (1..8).map { position ->
            song(position, if (position == 1) main.title else "Filler $position", deluxe)
        }
        assertTrue(project(detail(deluxeTracks, deluxe), local).isEmpty())
        for (variant in listOf("Live", "Acoustic", "Instrumental", "Remastered", "Remix")) {
            val alternative = main.copy(title = "${main.title} ($variant)")
            val page = detail(listOf(alternative) + rest)
            assertTrue(project(page, listOf(note(1, "Where's Home ($variant)"))).isEmpty())
            assertFalse(page.amsIndividualReleaseRating?.portable?.drafts.orEmpty().any { it.externalId == main.scopedId })
        }
    }
}
