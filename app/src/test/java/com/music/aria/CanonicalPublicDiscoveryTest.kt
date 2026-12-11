package com.music.aria

import com.music.aria.data.catalog.metadata.MusicBrainzReleaseGroupHit
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist
import com.music.aria.ui.canonicalPublicPlaylistShelf
import com.music.aria.ui.canonicalGenreDisplayState
import com.music.aria.data.model.UiState
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.ui.canonicalExploreDiscoveryShelves
import com.music.aria.ui.canonicalDailyPublicPicks
import com.music.aria.ui.canonicalExploreGenreForBrowseId
import com.music.aria.ui.canonicalExploreGenreShelf
import com.music.aria.ui.canonicalExploreGenres
import com.music.aria.ui.canonicalHomeWithWorldwideEditorial
import com.music.aria.ui.canonicalPublicReleaseRows
import com.music.aria.ui.canonicalPublicGenreRows
import com.music.aria.ui.canonicalPublicNeedsMoreEditorialRows
import com.music.aria.ui.canonicalPublicGenreReleaseShelf
import com.music.aria.ui.canonicalGenreEditorialShelves
import com.music.aria.ui.screens.CanonicalSearchKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalPublicDiscoveryTest {
    private val recent = MusicBrainzReleaseGroupHit(
        "03f3f1f2-12a4-4e47-9d52-459ee4a4f0ce", "Verified release",
        "Album", "2026-11-01", "Artist", null,
    )
    private val another = MusicBrainzReleaseGroupHit(
        "08f3f1f2-12a4-4e47-9d52-459ee4a4f0ce", "Verified single",
        "Single", "2026-10-28", "Another artist", null,
    )

    @Test fun coldInstallCanShowRealPublicReleasesWithoutAnySavedMetadata() {
        val rows = canonicalPublicReleaseRows(
            listOf(recent, another), "2026-10-01", "2026-11-05",
        )
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.kind == CanonicalSearchKind.RELEASE_GROUP })
        val picks = canonicalDailyPublicPicks(rows, "2026-11-05")
        assertEquals(2, picks.size)
        assertTrue(picks.all { it.videoId == null &&
            it.browseId.orEmpty().startsWith("catalog:RELEASE_GROUP:") })
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-05",
        )
        assertEquals(listOf("Lançamentos", "Para descobrir"), home.map { it.title })
        assertEquals("catalog:RELEASE_GROUP:${recent.musicBrainzId}", home.first().items.first().browseId)
        assertTrue(home.flatMap { it.items }.all { it.videoId == null })
    }

    @Test fun publicHomePageReservesAlbumAtRawPositionOneHundred() {
        // One source page, not 100 pagination calls: the historical first
        // 40-rows clip lost an album hidden behind 99 source-typed singles.
        val singles = (1..99).map { index ->
            another.copy(
                musicBrainzId = "81000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                title = "Verified recent single ${index}",
                firstReleaseDate = "2026-11-15",
            )
        }
        val lastAlbum = recent.copy(
            musicBrainzId = "81000000-0000-4000-8000-000000000100",
            title = "Last source row is a real album",
            firstReleaseDate = "2026-11-01",
        )
        val rows = canonicalPublicReleaseRows(singles + lastAlbum,
            "2026-10-01", "2026-11-23")
        assertEquals(40, rows.size)
        assertTrue(rows.any { it.musicBrainzId == lastAlbum.musicBrainzId })
        assertTrue(rows.any { it.releaseKind == "Single" })
        assertFalse(canonicalPublicNeedsMoreEditorialRows(rows))
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo",
            "Em alta", null, "2026-11-23",
        )
        assertTrue(home.flatMap { it.items }.any {
            it.browseId == "catalog:RELEASE_GROUP:${lastAlbum.musicBrainzId}"
        })
        assertTrue(home.any { it.title == "Álbuns" || it.title == "Lançamentos" })
        val ids = home.flatMap { it.items }.mapNotNull { it.browseId }
        assertEquals(ids.size, ids.distinct().size)
    }

    @Test fun homeRetainsRarePositiveGenreEvidenceWithoutInventingTags() {
        val dense = (1..60).map { index ->
            another.copy(
                musicBrainzId = "82000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                title = "Dense single $index", firstReleaseDate = "2026-11-15",
            ).apply { editorialGenreTags = listOf("pop") }
        }
        val rare = listOf("rock", "jazz", "folk", "metal").mapIndexed { index, tag ->
            recent.copy(
                musicBrainzId = "83000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                title = "Tagged album $index",
            ).apply { editorialGenreTags = listOf(tag) }
        }
        val rows = canonicalPublicReleaseRows(dense + rare, "2026-10-01", "2026-11-23")
        assertEquals(40, rows.size)
        assertTrue(rare.all { hit -> rows.any { it.musicBrainzId == hit.musicBrainzId } })
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo",
            "Em alta", null, "2026-11-23",
        )
        val ids = home.flatMap { it.items }.mapNotNull { it.browseId }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(rare.all { "catalog:RELEASE_GROUP:${it.musicBrainzId}" in ids })
        assertEquals(5, com.music.aria.ui.musicBrainzHomeVerifiedGenreCount(
            (dense + rare).associate { it.musicBrainzId to it.editorialGenreTags.toSet() },
            ids.toSet(),
        ))
    }

    @Test fun aNonemptyRawShortWindowCanStillHaveNoEligiblePublicRows() {
        // The worldwide loader must inspect verified rows, not just whether
        // MusicBrainz returned a nonempty raw page before trying 90 days.
        val uncredited = recent.copy(artistDisplay = null)
        val first = canonicalPublicReleaseRows(
            listOf(uncredited), "2026-10-06", "2026-11-05",
        )
        assertTrue(first.isEmpty())
        val expanded = canonicalPublicReleaseRows(
            listOf(another), "2026-08-07", "2026-11-05",
        )
        assertEquals(listOf(another.musicBrainzId), expanded.map { it.musicBrainzId })
    }

    @Test fun disallowFutureUncreditedUntypedOrVideoEditionsFromPublicReleases() {
        val rows = canonicalPublicReleaseRows(
            listOf(
                recent,
                recent.copy(musicBrainzId = "bbbbbbbb-1111-2222-3333-444444444444",
                    firstReleaseDate = "2027-01-01"),
                recent.copy(musicBrainzId = "cccccccc-1111-2222-3333-444444444444",
                    artistDisplay = null),
                recent.copy(musicBrainzId = "dddddddd-1111-2222-3333-444444444444",
                    primaryType = "Other"),
                recent.copy(musicBrainzId = "eeeeeeee-1111-2222-3333-444444444444",
                    title = "Dance Practice Version"),
            ),
            "2026-10-01", "2026-11-05",
        )
        assertEquals(listOf(recent.musicBrainzId), rows.map { it.musicBrainzId })
    }

    @Test fun publicReleasesReplaceStaleLocalLaunchShelfButOfflineLocalFallbackSurvives() {
        val stale = HomeShelf("Lançamentos", listOf(
            ShelfItem("Downloaded album", "Offline", null, null, "local:album:old"),
        ))
        val fresh = canonicalPublicReleaseRows(
            listOf(recent, another), "2026-10-01", "2026-11-05",
        )
        val online = canonicalHomeWithWorldwideEditorial(
            listOf(stale), fresh, "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-05",
        )
        assertEquals(listOf("Lançamentos", "Para descobrir"), online.map { it.title })
        assertEquals(listOf(recent.musicBrainzId),
            online.first().items.map { it.browseId!!.removePrefix("catalog:RELEASE_GROUP:") })
        assertEquals("catalog:RELEASE_GROUP:${another.musicBrainzId}",
            online.first { it.title == "Para descobrir" }.items.single().browseId)
        assertEquals(online.flatMap { it.items }.size,
            online.flatMap { it.items }.map { it.browseId }.distinct().size)
        assertTrue(online.first().items.none { it.videoId != null })
        val offline = canonicalHomeWithWorldwideEditorial(
            listOf(stale), emptyList(), "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-05",
        )
        assertEquals(listOf(stale), offline)
    }

    @Test fun exploreGenreCardsAppearImmediatelyAfterPublicReleaseShelf() {
        val releases = HomeShelf("Lançamentos", listOf(
            ShelfItem("Verified", "Artist", null, null,
                "catalog:RELEASE_GROUP:${recent.musicBrainzId}"),
        ))
        val community = HomeShelf("Popular na comunidade", listOf(
            ShelfItem("Song", "Artist", null, null,
                "catalog:RECORDING:11111111-1111-4111-8111-111111111111"),
        ))
        val personal = HomeShelf("Para você", listOf(
            ShelfItem("Discovery", "Artist", null, null,
                "catalog:RECORDING:22222222-2222-4222-8222-222222222222"),
        ))
        val genres = canonicalExploreGenreShelf("Gêneros")
        val result = canonicalExploreDiscoveryShelves(listOf(releases, community), "Lançamentos", genres, personal)
        assertEquals(listOf("Lançamentos", "Gêneros", "Popular na comunidade", "Para você"),
            result.map { it.title })
        assertEquals(listOf(genres),
            canonicalExploreDiscoveryShelves(emptyList(), "Lançamentos", genres, null))
        // A daily public pick can contain a ReleaseGroup, but its shelf is
        // not Lançamentos. Categories should still lead Explore here.
        val picks = releases.copy(title = "Escolha a dedo")
        assertEquals(listOf("Gêneros", "Escolha a dedo"),
            canonicalExploreDiscoveryShelves(
                listOf(picks), "Lançamentos", genres, null,
            ).map { it.title })

    }

    @Test fun genreNavigationExistsWithoutAlbumsAndNeverProducesPlayableSongs() {
        val shelf = canonicalExploreGenreShelf("Gêneros")
        assertEquals("Gêneros", shelf.title)
        assertEquals(canonicalExploreGenres.size, shelf.items.size)
        assertTrue(shelf.items.all { it.videoId == null && it.thumbnailUrl == null })
        // The category card itself names the genre; repeating a metadata
        // provider below all twelve tiles is not useful user-facing content.
        assertTrue(shelf.items.all { it.subtitle.isBlank() })
        assertEquals("K-pop", canonicalExploreGenreForBrowseId("catalog:GENRE:k-pop")?.title)
        assertNull(canonicalExploreGenreForBrowseId("catalog:GENRE:youtube"))
        val genre = canonicalExploreGenreForBrowseId("catalog:GENRE:pop")!!
        val rows = canonicalPublicReleaseRows(listOf(recent), "1900-01-01", "2026-11-05")
        val results = canonicalPublicGenreReleaseShelf(genre, rows)
        assertEquals("catalog:RELEASE_GROUP:${recent.musicBrainzId}",
            results!!.items.single().browseId)
        assertNull(results.items.single().videoId)
    }

    @Test fun genrePagesIncludeHistoricallyVerifiedAlbumsWithPartialOrUnknownDates() {
        val samples = listOf(
            recent.copy(musicBrainzId = "11111111-1111-4111-8111-111111111111",
                title = "Year only", firstReleaseDate = "1998"),
            recent.copy(musicBrainzId = "22222222-2222-4222-8222-222222222222",
                title = "Month only", firstReleaseDate = "2001-04"),
            recent.copy(musicBrainzId = "33333333-3333-4333-8333-333333333333",
                title = "Undated album", firstReleaseDate = null),
            recent.copy(musicBrainzId = "44444444-4444-4444-8444-444444444444",
                title = "Future year", firstReleaseDate = "2028"),
            recent.copy(musicBrainzId = "55555555-5555-4555-8555-555555555555",
                title = "Invalid month", firstReleaseDate = "2001-14"),
            recent.copy(musicBrainzId = "66666666-6666-4666-8666-666666666666",
                title = "Uncredited", artistDisplay = null, firstReleaseDate = "1998"),
            recent.copy(musicBrainzId = "77777777-7777-4777-8777-777777777777",
                title = "Invalid type", primaryType = "Other", firstReleaseDate = "1998"),
        )
        // The worldwide new-releases shelf must remain strict; genre discovery
        // is not claiming that an undated or year-only album launched recently.
        assertTrue(canonicalPublicReleaseRows(samples, "2026-10-01", "2026-11-06").isEmpty())
        val rows = canonicalPublicGenreRows(samples, "2026-11-06")
        assertEquals(listOf("Month only", "Year only", "Undated album"), rows.map { it.title })
        assertEquals(listOf("2001-04", "1998", null), rows.map { it.releaseDate })
        val shelves = canonicalGenreEditorialShelves(
            canonicalExploreGenres.first { it.tag == "rock" }, rows, "2026-11-06",
        )
        assertTrue(shelves.isNotEmpty())
        assertTrue(shelves.none { it.title.startsWith("Lançamentos") })
        assertTrue(shelves.flatMap { it.items }.all {
            it.videoId == null && it.browseId.orEmpty().startsWith("catalog:RELEASE_GROUP:")
        })
    }

    @Test fun directWorldwideComposerCannotPublishInvalidCachedDate() {
        val source = canonicalPublicGenreRows(listOf(recent), "2026-11-23").single()
        val malformed = source.copy(
            musicBrainzId = "60000000-0000-4000-8000-000000000999",
            title = "Invalid date in direct Home", releaseDate = "2025-99",
        )
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), listOf(malformed, source),
            "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-23",
        )
        assertTrue(home.flatMap { it.items }.none {
            it.title == malformed.title
        })
        assertTrue(home.flatMap { it.items }.any { it.title == source.title })
    }

    @Test fun directGenreComposerRejectsInvalidCachedCalendarEvidence() {
        val canonical = canonicalPublicGenreRows(listOf(recent), "2026-11-06").single()
        val invalidMonth = canonical.copy(
            musicBrainzId = "70000000-0000-4000-8000-000000000001",
            title = "Impossible month", releaseDate = "2025-99",
        )
        val invalidDay = canonical.copy(
            musicBrainzId = "70000000-0000-4000-8000-000000000002",
            title = "Impossible day", releaseDate = "2026-02-30",
        )
        val yearOnly = canonical.copy(
            musicBrainzId = "70000000-0000-4000-8000-000000000003",
            title = "Verified historical year", releaseDate = "2024",
        )
        val shelves = canonicalGenreEditorialShelves(
            canonicalExploreGenres.first(),
            listOf(invalidMonth, invalidDay, yearOnly), "2026-11-06",
        )
        assertEquals(listOf("Verified historical year"),
            shelves.flatMap { it.items }.map { it.title }.distinct())
        assertTrue(shelves.none { it.title == "Lançamentos" })
    }

    @Test fun fullGenreReservesFourRealRecentReleasesBeforeDiscoveryAndFormatShelves() {
        val fresh = (1..4).map { i -> recent.copy(
            musicBrainzId = "81000000-0000-4000-8000-${i.toString().padStart(12, '0')}",
            title = "Recent album $i", firstReleaseDate = "2026-11-01",
        ) }
        val historical = (5..20).map { i -> another.copy(
            musicBrainzId = "81000000-0000-4000-8000-${i.toString().padStart(12, '0')}",
            title = "Historical single $i", firstReleaseDate = "2020-01-01",
        ) }
        val rows = canonicalPublicGenreRows(fresh + historical, "2026-11-05")
        val genre = canonicalExploreGenreForBrowseId("catalog:GENRE:house")!!
        val shelves = canonicalGenreEditorialShelves(genre, rows, "2026-11-05")
        val releases = shelves.single { it.catalogRole == com.music.aria.data.model.CatalogShelfRole.GENRE_RELEASES }
        assertEquals(fresh.map { "catalog:RELEASE_GROUP:${it.musicBrainzId}" }.toSet(),
            releases.items.map { it.browseId }.toSet())
        val ids = shelves.flatMap { it.items }.map { it.browseId }
        assertEquals(ids.distinct().size, ids.size)
    }

    @Test fun boundedGenreSampleReservesAlbumHeadroomBehindRecentSingles() {
        val albums = (1..16).map { i -> recent.copy(
            musicBrainzId = "83000000-0000-4000-8000-${i.toString().padStart(12, '0')}",
            title = "Historical album $i", firstReleaseDate = "2020-01-01",
        ) }
        val singles = (17..76).map { i -> another.copy(
            musicBrainzId = "83000000-0000-4000-8000-${i.toString().padStart(12, '0')}",
            title = "Recent single $i", firstReleaseDate = "2026-11-01",
        ) }
        val rows = canonicalPublicGenreRows(singles + albums, "2026-11-05")
        assertEquals(40, rows.size)
        assertEquals(16, rows.count { it.releaseKind == "Album" })
        assertEquals(24, rows.count { it.releaseKind == "Single" })
    }

    @Test fun homeAlbumRailDiversifiesWithinAdmittedBoundedCreditWindow() {
        val hits = (1..60).map { i -> recent.copy(
            musicBrainzId = "84000000-0000-4000-8000-${i.toString().padStart(12, '0')}",
            title = "Historical album $i",
            artistDisplay = if (i <= 18) "Repeated artist" else "Artist $i",
            firstReleaseDate = "2020-01-01",
        ) }
        val rows = hits.chunked(40).flatMap {
            canonicalPublicReleaseRows(it, "2019-01-01", "2026-11-05")
        }
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo", "Em alta", null, "2026-11-05",
        )
        val albums = home.first { it.title == "Álbuns" }.items
        assertEquals(12, albums.size)
        assertEquals(12, albums.map { it.subtitle }.distinct().size)
        val ids = home.flatMap { it.items }.map { it.browseId }
        assertEquals(ids.size, ids.distinct().size)
    }

    @Test fun partiallyFilledAlbumRailTriggersBoundedRepairWithoutLosingRecentOrSingles() {
        val genre = canonicalExploreGenreForBrowseId("catalog:GENRE:house")!!
        val singles = (1..16).map { i -> another.copy(
            musicBrainzId = "85000000-0000-4000-8000-${i.toString().padStart(12, '0')}",
            title = "Single $i", firstReleaseDate = if (i <= 4) "2026-11-01" else "2020-01-01",
        ) }
        val albums = (17..32).map { i -> recent.copy(
            musicBrainzId = "85000000-0000-4000-8000-${i.toString().padStart(12, '0')}",
            title = "Album $i", firstReleaseDate = "2020-01-01",
        ) }
        val date = "2026-11-05"
        val hits = singles + albums.take(3)
        val initial = canonicalPublicGenreRows(hits, date)
        assertTrue(com.music.aria.ui.canonicalGenreNeedsAlbumRepair(genre, initial, date))
        val repaired = requireNotNull(com.music.aria.ui.canonicalGenreImprovedAlbumRows(
            genre, initial, hits, albums.drop(3), date,
        ))
        assertFalse(com.music.aria.ui.canonicalGenreNeedsAlbumRepair(genre, repaired, date))
        val shelves = canonicalGenreEditorialShelves(genre, repaired, date)
        val byRole = shelves.associateBy { it.catalogRole }
        assertTrue(byRole[com.music.aria.data.model.CatalogShelfRole.GENRE_ALBUMS]!!.items.size >= 12)
        assertEquals(4, byRole[com.music.aria.data.model.CatalogShelfRole.GENRE_RELEASES]!!.items.size)
        assertTrue(byRole[com.music.aria.data.model.CatalogShelfRole.GENRE_SINGLES_EPS]!!.items.size >= 4)
        val ids = shelves.flatMap { it.items }.map { it.browseId }
        assertEquals(ids.size, ids.distinct().size)
        assertNull(com.music.aria.ui.canonicalGenreImprovedAlbumRows(
            genre, initial, hits, hits + singles, date,
        ))
    }

    @Test fun fullGenreProtectsTwelveAlbumsFromRecentReleaseAndDiscoveryAllocation() {
        val hits = (1..24).map { i ->
            (if (i <= 16) recent else another).copy(
                musicBrainzId = "82000000-0000-4000-8000-${i.toString().padStart(12, '0')}",
                title = "Verified release $i",
                firstReleaseDate = if (i <= 16) "2026-11-01" else "2020-01-01",
            )
        }
        val rows = canonicalPublicGenreRows(hits, "2026-11-05")
        val genre = canonicalExploreGenreForBrowseId("catalog:GENRE:house")!!
        val shelves = canonicalGenreEditorialShelves(genre, rows, "2026-11-05")
        val byRole = shelves.associateBy { it.catalogRole }
        val albums = byRole[com.music.aria.data.model.CatalogShelfRole.GENRE_ALBUMS]!!.items
        val releases = byRole[com.music.aria.data.model.CatalogShelfRole.GENRE_RELEASES]!!.items
        val singles = byRole[com.music.aria.data.model.CatalogShelfRole.GENRE_SINGLES_EPS]!!.items
        val discovery = byRole[com.music.aria.data.model.CatalogShelfRole.GENRE_DISCOVERY]!!.items
        assertEquals(12, albums.size)
        assertEquals(4, releases.size)
        assertEquals(4, discovery.size)
        assertEquals(4, singles.size)
        val ids = shelves.flatMap { it.items }.map { it.browseId }
        assertEquals(24, ids.distinct().size)
        assertEquals(ids.distinct().size, ids.size)
    }

    @Test fun nativeGenreDetailBuildsDistinctEditorialSectionsWithoutInventedCharts() {
        val sample = buildList {
            repeat(5) { index ->
                add(recent.copy(
                    musicBrainzId = "00000000-0000-4000-8000-${(index + 1).toString().padStart(12, '0')}",
                    title = "Album ${index + 1}",
                    firstReleaseDate = if (index < 2) "2026-11-01" else "2025-05-10",
                ))
            }
            repeat(5) { index ->
                add(another.copy(
                    musicBrainzId = "00000000-0000-4000-8001-${(index + 1).toString().padStart(12, '0')}",
                    title = "Single ${index + 1}",
                    firstReleaseDate = if (index < 2) "2026-11-01" else "2025-05-10",
                ))
            }
        }
        val rows = canonicalPublicReleaseRows(sample, "2025-01-01", "2026-11-06")
        val shelves = canonicalGenreEditorialShelves(
            canonicalExploreGenres.first { it.tag == "rock" }, rows, "2026-11-06",
        )
        assertTrue(shelves.size >= 3)
        assertEquals("Para descobrir", shelves.first().title)
        assertTrue(shelves.any { it.title == "Lançamentos" })
        assertTrue(shelves.any { it.title == "Álbuns" })
        assertTrue(shelves.any { it.title == "Singles e EPs" })
        assertTrue(shelves.none { it.title.contains(" · Rock") })
        val allCards = shelves.flatMap { it.items }
        assertEquals(allCards.size, allCards.map { it.browseId }.distinct().size)
        assertTrue(allCards.all { it.videoId == null &&
            it.browseId.orEmpty().startsWith("catalog:RELEASE_GROUP:") })
        assertTrue(shelves.none { it.title.contains("Top") || it.title.contains("Em alta") })
    }

    @Test fun genreSearchKeepsOlderAlbumsWhenRecentSinglesFillTheFirstForty() {
        val singles = (1..62).map { index ->
            another.copy(
                musicBrainzId = "50000000-0000-4000-8001-${index.toString().padStart(12, '0')}",
                title = "Single ${index}", firstReleaseDate = "2026-11-01",
            )
        }
        val albums = (1..12).map { index ->
            recent.copy(
                musicBrainzId = "60000000-0000-4000-8001-${index.toString().padStart(12, '0')}",
                title = "Metal Album ${index}", firstReleaseDate = "2002-01-01",
            )
        }
        val rows = canonicalPublicGenreRows(singles + albums, "2026-11-06")
        assertEquals(40, rows.size)
        assertTrue(rows.any { it.releaseKind == "Album" })
        val shelves = canonicalGenreEditorialShelves(
            canonicalExploreGenres.first { it.tag == "metal" }, rows, "2026-11-06",
        )
        assertTrue(shelves.any { it.title == "Álbuns" })
        assertEquals(shelves.flatMap { it.items }.size,
            shelves.flatMap { it.items }.map { it.browseId }.distinct().size)
    }

    @Test fun genreCategoryCardsCanUseVerifiedCoversWithoutChangingNavigation() {
        val covers = mapOf("rock" to "https://coverartarchive.org/release-group/verified/front-500")
        val rows = canonicalExploreGenreShelf("Gêneros", covers).items
        assertEquals(covers["rock"], rows.first { it.title == "Rock" }.thumbnailUrl)
        assertNull(rows.first { it.title == "Pop" }.thumbnailUrl)
        assertEquals("catalog:GENRE:rock", rows.first { it.title == "Rock" }.browseId)
    }

    @Test fun sparseGenreStillReservesRealAlbumAndSingleSections() {
        val samples = listOf(
            recent.copy(musicBrainzId = "10000000-0000-4000-8000-000000000001", title = "A1"),
            recent.copy(musicBrainzId = "10000000-0000-4000-8000-000000000002", title = "A2"),
            recent.copy(musicBrainzId = "10000000-0000-4000-8000-000000000003", title = "A3"),
            another.copy(musicBrainzId = "10000000-0000-4000-8000-000000000004", title = "S1"),
            another.copy(musicBrainzId = "10000000-0000-4000-8000-000000000005", title = "S2"),
            another.copy(musicBrainzId = "10000000-0000-4000-8000-000000000006", title = "S3"),
        )
        val rows = canonicalPublicReleaseRows(samples, "2026-10-01", "2026-11-06")
        val shelves = canonicalGenreEditorialShelves(
            canonicalExploreGenres.first { it.tag == "rock" }, rows, "2026-11-06",
        )
        assertTrue(shelves.any { it.title == "Lançamentos" })
        assertTrue(shelves.any { it.title == "Álbuns" })
        assertTrue(shelves.any { it.title == "Singles e EPs" })
        assertEquals(shelves.flatMap { it.items }.size,
            shelves.flatMap { it.items }.map { it.browseId }.distinct().size)
    }

    @Test fun tinyPublicBatchRequiresMoreDiscoveryBeforeHomeIsComplete() {
        val few = canonicalPublicReleaseRows(listOf(recent, another), "2026-10-01", "2026-11-06")
        assertTrue(canonicalPublicNeedsMoreEditorialRows(few))
        val many = (1..36).map { index ->
            val hit = if (index % 2 == 0) recent else another
            hit.copy(musicBrainzId = "30000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                title = "Release ${index}")
        }
        val rows = canonicalPublicReleaseRows(many, "2026-10-01", "2026-11-06")
        assertFalse(canonicalPublicNeedsMoreEditorialRows(rows))
    }

    @Test fun publicPlaylistsMakeGenreAndHomeDifferentWithoutFakeMedia() {
        val playlist = ListenBrainzPublicPlaylist(
            "33333333-3333-4333-8333-333333333333",
            "Pop Discovery", "Curator", "Pop genre collection",
        )
        val playlists = canonicalPublicPlaylistShelf("Playlists", listOf(playlist))!!
        assertEquals(playlist.browseId, playlists.items.single().browseId)
        assertTrue(playlists.items.single().videoId == null)

        val rows = canonicalPublicReleaseRows(
            (1..10).map { index ->
                val hit = if (index % 2 == 0) recent else another
                hit.copy(
                    musicBrainzId = "40000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                    title = "Release ${index}",
                )
            }, "2026-10-01", "2026-11-06",
        )
        val genre = canonicalGenreEditorialShelves(
            canonicalExploreGenres.first { it.tag == "pop" }, rows,
            "2026-11-06", playlists = listOf(playlist),
        )
        assertEquals("Para descobrir", genre.first().title)
        assertEquals(1, genre.count { it.title == "Playlists" })
        // A public playlist stays discoverable without a MusicBrainz release
        // batch; an upstream outage must not erase the independent result.
        assertEquals(listOf("Playlists"), canonicalGenreEditorialShelves(
            canonicalExploreGenres.first { it.tag == "pop" }, emptyList(),
            "2026-11-06", playlists = listOf(playlist),
        ).map { it.title })
        val offline = canonicalGenreDisplayState(
            canonicalExploreGenres.first { it.tag == "pop" },
            UiState.Error("MusicBrainz unavailable"),
            listOf(playlist), "2026-11-06",
        )
        assertTrue(offline is UiState.Success)
        assertEquals("Playlists", (offline as UiState.Success).data.single().title)
        assertTrue(genre.any { it.title == "Singles e EPs" })
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-06",
            publicPlaylists = playlists.copy(title = "Playlists para descobrir"),
        )
        assertTrue(home.any { it.title == "Playlists para descobrir" })
        // Public playlists and typed singles are distinct sources of discovery.
        assertTrue(home.any { it.title == "Singles e EPs" })
        val ids = home.flatMap { it.items }.mapNotNull { it.browseId }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(home.flatMap { it.items }.all { it.videoId == null })
    }

    @Test fun worldwideHomeKeepsGenreFormatsOnlyInGenreDetails() {
        val samples = (1..12).map { index ->
            val sample = if (index % 2 == 0) recent else another
            sample.copy(
                musicBrainzId = "50000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                title = "Worldwide discovery ${index}",
            )
        }
        val rows = canonicalPublicReleaseRows(samples, "2026-10-01", "2026-11-06")
        val playlist = ListenBrainzPublicPlaylist(
            "60000000-0000-4000-8000-000000000001",
            "Global Discoveries", "ListenBrainz", null,
        )
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-06",
            publicPlaylists = canonicalPublicPlaylistShelf(
                "Playlists para descobrir", listOf(playlist),
            ),
            globalDiscoveryHeading = "Descobertas do mundo",
        )
        assertEquals(listOf("Lançamentos", "Para descobrir",
            "Playlists para descobrir", "Descobertas do mundo", "Mais"),
            home.map { it.title })
        assertTrue(home.none { it.title == "Álbuns" || it.title == "Singles e EPs" })
        val ids = home.flatMap { it.items }.mapNotNull { it.browseId }
        assertEquals(ids.size, ids.distinct().size)
    }

    @Test fun worldwideHomeUsesDistinctReleasesAndFourEditorialSectionsWhenAvailable() {
        val all = (1..40).map { index ->
            val id = "00000000-0000-4000-8002-${index.toString().padStart(12, '0')}"
            val type = if (index % 3 == 0) "Single" else "Album"
            recent.copy(
                musicBrainzId = id,
                title = "Verified title $index",
                primaryType = type,
                firstReleaseDate = "2026-11-01",
                // The CAA identity for each cover is supplied by metadata,
                // never inferred from a different title or provider.
                artworkUri = if (index % 2 == 0) "https://coverartarchive.org/release-group/$id/front-500" else null,
            )
        }
        val rows = canonicalPublicReleaseRows(all, "2026-10-01", "2026-11-06")
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-06", "Álbuns", "Singles e EPs", "Mais",
        )
        assertTrue("Expected multiple independent editorial sections", home.size >= 4)
        assertEquals("Lançamentos", home.first().title)
        val ids = home.flatMap { it.items }.map { it.browseId }
        assertEquals("The same album must not appear twice in Home", ids.size, ids.distinct().size)
        assertTrue(home.flatMap { it.items }.all { it.videoId == null })
        assertTrue(home.first { it.title == "Para descobrir" }.items.first().thumbnailUrl != null)
        // No worldwide ranking is fabricated from release dates alone.
        assertTrue(home.none { it.title == "Em alta" })
    }

    @Test fun aSmallVerifiedReleaseBatchCanStillFillFiveDistinctHomeShelves() {
        val samples = (1..8).map { index ->
            val hit = if (index % 2 == 0) recent else another
            hit.copy(
                musicBrainzId = "40000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                title = "Album or single ${index}",
            )
        }
        val rows = canonicalPublicReleaseRows(samples, "2026-10-01", "2026-11-06")
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-06", "Álbuns", "Singles e EPs", "Mais para explorar",
        )
        assertEquals(
            listOf("Lançamentos", "Para descobrir", "Álbuns",
                "Singles e EPs", "Mais para explorar"),
            home.map { it.title },
        )
        val cards = home.flatMap { it.items }
        assertEquals(8, cards.size)
        assertEquals(cards.size, cards.map { it.browseId }.distinct().size)
        assertTrue(home.none { it.title == "Em alta" })
    }

    @Test fun homeLaunchHeroPrefersVerifiedCoverWithoutUsingPopularityOrFutureDates() {
        val newerWithoutArt = recent.copy(
            musicBrainzId = "60000000-0000-4000-8000-000000000001",
            title = "Recent with no verified sleeve",
            firstReleaseDate = "2026-11-05", artworkUri = null,
        )
        val olderWithArt = recent.copy(
            musicBrainzId = "60000000-0000-4000-8000-000000000002",
            title = "Recent with actual sleeve",
            firstReleaseDate = "2026-10-21",
            artworkUri = "https://coverartarchive.org/release-group/60000000-0000-4000-8000-000000000002/front-500",
        )
        val rows = canonicalPublicReleaseRows(
            listOf(newerWithoutArt, olderWithArt), "2026-10-01", "2026-11-06",
        )
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo",
            "Em alta", null, "2026-11-06",
        )
        assertEquals("Recent with actual sleeve",
            home.first { it.title == "Lançamentos" }.items.single().title)
        assertEquals(olderWithArt.artworkUri,
            home.first { it.title == "Lançamentos" }.items.single().thumbnailUrl)
        assertTrue(home.none { it.title == "Em alta" || it.title == "Escolha a dedo" })
    }

    @Test fun largeVerifiedFeedFillsAlbumAndSingleShelvesAfterLaunchAndDiscoveryDedup() {
        // An 80-record source page is already sufficient to fill every
        // carousel. Raw take(12) before excluding earlier shelves used to
        // truncate legitimate Album and Single IDs out of their own rails.
        val hits = (1..80).map { index ->
            recent.copy(
                musicBrainzId = "90000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                title = "Verified unique ${index}",
                primaryType = if (index % 2 == 0) "Album" else "Single",
                firstReleaseDate = "2026-11-01",
            )
        }
        // The real scanner concatenates multiple typed source pages. Each
        // page can publish 40 rows; do not treat one-page gate as a global cap.
        val rows = hits.chunked(40).flatMap {
            canonicalPublicReleaseRows(it, "2026-10-01", "2026-11-06")
        }
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-06", "Álbuns", "Singles e EPs", "Mais",
        )
        assertEquals(12, home.first { it.title == "Álbuns" }.items.size)
        assertEquals(12, home.first { it.title == "Singles e EPs" }.items.size)
        assertEquals(12, home.first { it.title == "Mais" }.items.size)
        assertTrue(home.none { it.title == "Escolha a dedo" })
        val ids = home.flatMap { it.items }.mapNotNull { it.browseId }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(ids.all { it.startsWith("catalog:RELEASE_GROUP:") })
    }

    @Test fun historicalWorldwideGroupsRemainBrowseableButNeverBecomeFreshLaunches() {
        val historicalAlbum = recent.copy(
            musicBrainzId = "77777777-1111-4111-8111-111111111111",
            firstReleaseDate = "2025-02-15", title = "Verified old album",
        )
        val historicalSingle = another.copy(
            musicBrainzId = "88888888-1111-4111-8111-111111111111",
            firstReleaseDate = "2024-11-03", title = "Verified old single",
        )
        val rows = canonicalPublicReleaseRows(
            listOf(historicalAlbum, historicalSingle),
            "2024-01-01", "2026-11-23",
        )
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo",
            "Em alta", null, "2026-11-23",
        )
        assertTrue(home.none { it.title == "Lançamentos" })
        assertTrue(home.any { it.title == "Álbuns" })
        assertTrue(home.any { it.title == "Singles e EPs" })
        val ids = home.flatMap { it.items }.mapNotNull { it.browseId }.toSet()
        assertEquals(setOf(
            "catalog:RELEASE_GROUP:${historicalAlbum.musicBrainzId}",
            "catalog:RELEASE_GROUP:${historicalSingle.musicBrainzId}",
        ), ids)
    }

    @Test fun historicalHomeAnchorsPreferOfficialArtAndNewerEvidenceWithinFormat() {
        val artAlbum = recent.copy(
            musicBrainzId = "90100000-0000-4000-8000-000000000001",
            title = "Verified cover album", firstReleaseDate = "2022-04-03",
            artworkUri = "https://coverartarchive.org/release-group/90100000-0000-4000-8000-000000000001/front-500",
        )
        val newerCoverlessAlbum = recent.copy(
            musicBrainzId = "90100000-0000-4000-8000-000000000002",
            title = "Newer coverless album", firstReleaseDate = "2024-09-03",
        )
        val olderAlbum = recent.copy(
            musicBrainzId = "90100000-0000-4000-8000-000000000003",
            title = "Oldest album", firstReleaseDate = "2018-05-04",
        )
        val singleOlder = another.copy(
            musicBrainzId = "90100000-0000-4000-8000-000000000004",
            title = "Old single", firstReleaseDate = "2019-05-04",
        )
        val singleNewer = another.copy(
            musicBrainzId = "90100000-0000-4000-8000-000000000005",
            title = "New single", firstReleaseDate = "2024-05-04",
        )
        val extra = another.copy(
            musicBrainzId = "90100000-0000-4000-8000-000000000006",
            title = "Extra single", firstReleaseDate = "2021-06-06",
        )
        val rows = canonicalPublicReleaseRows(
            listOf(olderAlbum, singleOlder, newerCoverlessAlbum,
                artAlbum, singleNewer, extra),
            "2018-01-01", "2026-11-23",
        )
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo",
            "Em alta", null, "2026-11-23",
        )
        assertTrue(home.none { it.title == "Lançamentos" })
        assertEquals(artAlbum.title,
            home.first { it.title == "Álbuns" }.items.first().title)
        assertEquals(artAlbum.artworkUri,
            home.first { it.title == "Álbuns" }.items.first().thumbnailUrl)
        assertEquals(singleNewer.title,
            home.first { it.title == "Singles e EPs" }.items.first().title)
        val ids = home.flatMap { it.items }.mapNotNull { it.browseId }
        assertEquals(ids.size, ids.distinct().size)
    }

    @Test fun oneFreshAlbumSurvivesHistoricalSingleAndMoreReservations() {
        // The old allocator could reserve the *only* exact-dated new Album
        // for the format rail and silently remove "Lançamentos" entirely.
        val soleFresh = recent.copy(
            musicBrainzId = "78900000-0000-4000-8000-000000000001",
            title = "Only verified fresh launch",
            firstReleaseDate = "2026-11-21",
        )
        val historicalSingles = (1..6).map { index ->
            another.copy(
                musicBrainzId = "78900000-0000-4000-8000-${(100 + index).toString().padStart(12, '0')}",
                title = "Historical single ${index}",
                firstReleaseDate = "2024-08-${index.toString().padStart(2, '0')}",
            )
        }
        val rows = canonicalPublicReleaseRows(
            historicalSingles + soleFresh, "2023-01-01", "2026-11-23",
        )
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo",
            "Em alta", null, "2026-11-23",
        )
        assertEquals(listOf("Only verified fresh launch"),
            home.single { it.title == "Lançamentos" }.items.map { it.title })
        assertTrue(home.any { it.title == "Singles e EPs" })
        val ids = home.flatMap { it.items }.mapNotNull { it.browseId }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(home.none { it.title == "Em alta" })
    }

    @Test fun coveredFreshAlbumRetainsLaunchHeroAmongManyNewSingles() {
        val covered = recent.copy(
            musicBrainzId = "78900000-0000-4000-8000-000000000002",
            title = "Official cover belongs to actual new album",
            firstReleaseDate = "2026-11-16",
            artworkUri = "https://coverartarchive.org/release-group/78900000-0000-4000-8000-000000000002/front-500",
        )
        val newerSinglesWithoutArt = (1..6).map { index ->
            another.copy(
                musicBrainzId = "78900000-0000-4000-8000-${(200 + index).toString().padStart(12, '0')}",
                title = "More recent single ${index}",
                firstReleaseDate = "2026-11-${(17 + index).toString().padStart(2, '0')}",
                artworkUri = null,
            )
        }
        val rows = canonicalPublicReleaseRows(
            newerSinglesWithoutArt + covered, "2026-11-01", "2026-11-23",
        )
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo",
            "Em alta", null, "2026-11-23",
        )
        val hero = home.first { it.title == "Lançamentos" }.items
        assertTrue(hero.any { it.title == covered.title && it.thumbnailUrl == covered.artworkUri })
        val allIds = home.flatMap { it.items }.mapNotNull { it.browseId }
        assertEquals(allIds.size, allIds.distinct().size)
        assertTrue(home.any { it.title == "Singles e EPs" })
    }

    @Test fun genreReservesOlderAlbumHiddenBehindHundredsOfRecentSingles() {
        val singles = (1..125).map { index ->
            another.copy(
                musicBrainzId = "70000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                title = "Tagged Single ${index}",
                firstReleaseDate = "2026-11-01",
            )
        }
        val album = recent.copy(
            musicBrainzId = "70000000-0000-4000-8000-000000000999",
            title = "Older but verified Album",
            firstReleaseDate = "2024-02-01",
        )
        val rows = canonicalPublicGenreRows(singles + album, "2026-11-23")
        assertEquals(40, rows.size)
        assertTrue(rows.any { it.musicBrainzId == album.musicBrainzId })
        assertTrue(rows.any { it.releaseKind == "Single" })
        // The older Album is not a current chart or fresh release, but its
        // verified genre membership remains visible in the Album section.
        val genre = com.music.aria.ui.canonicalExploreGenres.first()
        val shelves = canonicalGenreEditorialShelves(genre, rows, "2026-11-23")
        assertTrue(shelves.first { it.title == "Álbuns" }.items.any {
            it.browseId == "catalog:RELEASE_GROUP:${album.musicBrainzId}"
        })
    }

    @Test fun partialDatesCannotMasqueradeAsExactNinetyDayReleases() {
        assertFalse(com.music.aria.ui.canonicalHomeReleaseIsRecent("2026", "2026-11-23"))
        assertFalse(com.music.aria.ui.canonicalHomeReleaseIsRecent("2026-11", "2026-11-23"))
        assertFalse(com.music.aria.ui.canonicalHomeReleaseIsRecent(null, "2026-11-23"))
        assertFalse(com.music.aria.ui.canonicalHomeReleaseIsRecent("2025-11-22", "2026-11-23"))
        assertFalse(com.music.aria.ui.canonicalHomeReleaseIsRecent("2026-11-24", "2026-11-23"))
        assertFalse(com.music.aria.ui.canonicalHomeReleaseIsRecent("2026-13-01", "2026-11-23"))
        assertTrue(com.music.aria.ui.canonicalHomeReleaseIsRecent("2026-11-05", "2026-11-23"))
        assertTrue(com.music.aria.ui.canonicalHomeReleaseIsRecent("2026-08-25", "2026-11-23"))
    }

    @Test fun catalogDateGateAcceptsUnknownPrecisionButRejectsInvalidCalendarValues() {
        val current = "2026-11-23"
        val allowed = listOf(null, "", "2026", "2026-11", "2026-11-23",
            "2020-02-29", "2025-12")
        val rejected = listOf("2027", "2026-12", "2026-11-24", "2026-02-30",
            "2024-13", "2026-00-04", "2026-11-99", "2026-1", "invalid")
        allowed.forEach { date ->
            assertTrue("Known/unknown catalog date incorrectly rejected: $date",
                com.music.aria.ui.canonicalCatalogReleaseDateNotFuture(date, current))
        }
        rejected.forEach { date ->
            assertFalse("Impossible/future catalog date incorrectly accepted: $date",
                com.music.aria.ui.canonicalCatalogReleaseDateNotFuture(date, current))
        }
        assertFalse(com.music.aria.ui.canonicalCatalogReleaseDateNotFuture(
            "2026-11-22", "not-a-calendar-day",
        ))
    }

    @Test fun rankingShelfKeepsItsRealUpstreamEvidenceRatherThanInventingCharts() {
        val real = HomeShelf("Em alta", listOf(
            ShelfItem("Observed weekly song", "Artist", null, null,
                "catalog:RECORDING:11111111-1111-4111-8111-111111111111"),
        ))
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), emptyList(), "Lançamentos", "Escolha a dedo", "Em alta",
            real, "2026-11-06", "Álbuns", "Singles e EPs", "Mais",
        )
        assertEquals(real, home.single())
    }

    @Test fun homeSeparatesLaunchesPicksAndAdditionalAlbumAndSingleShelves() {
        val releases = (1..55).map { index ->
            val kind = when (index % 3) {
                0 -> "Album"
                1 -> "Single"
                else -> "EP"
            }
            recent.copy(
                musicBrainzId = "00000000-0000-4000-8000-${index.toString().padStart(12, '0')}",
                title = "Unique release ${index}",
                primaryType = kind,
                firstReleaseDate = "2026-11-${(1 + index % 5).toString().padStart(2, '0')}",
                artworkUri = "https://coverartarchive.org/release-group/${index}/front-500",
            )
        }
        val rows = canonicalPublicReleaseRows(releases, "2026-10-01", "2026-11-06")
        val chart = HomeShelf("Em alta", listOf(
            ShelfItem("World chart", "Global artist", null, null,
                "catalog:RECORDING:11111111-1111-4111-8111-111111111111"),
        ))
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), rows, "Lançamentos", "Escolha a dedo", "Em alta",
            chart, "2026-11-06", "Álbuns recentes", "Singles e EPs",
        )
        assertEquals(
            listOf("Lançamentos", "Para descobrir", "Em alta",
                "Álbuns recentes", "Singles e EPs", "Mais"), home.map { it.title },
        )
        val cards = home.flatMap { it.items }
        assertEquals(cards.size, cards.map { it.browseId }.distinct().size)
        assertEquals(cards.size, cards.map { it.title to it.subtitle }.distinct().size)
        assertTrue(home.all { it.items.isNotEmpty() })
        assertTrue(cards.all { it.videoId == null })
    }

    @Test fun allTimeCommunityEvidenceIsLabeledHonestlyWhenWeeklyChartUnavailable() {
        val observed = HomeShelf("Popular na comunidade", listOf(
            ShelfItem("Observed recording", "Artist", null, null,
                "catalog:RECORDING:33333333-3333-4333-8333-333333333333"),
        ))
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), emptyList(), "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-06", community = observed,
        )
        assertEquals(listOf(observed), home)
        assertTrue(home.none { it.title == "Em alta" })
    }

    @Test fun verifiedPersonalRecommendationsBelongOnHomeNotGenreRoot() {
        val personal = HomeShelf("Para você", listOf(
            ShelfItem("Verified recording", "Credited artist", null, null,
                "catalog:RECORDING:44444444-4444-4444-8444-444444444444"),
        ))
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), emptyList(), "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-06", personal = personal,
        )
        assertEquals(listOf(personal), home)
    }

    @Test fun personalAndCommunityCardsDoNotShowTheSameRecordingTwice() {
        val item = ShelfItem("Shared recording", "Artist", null, null,
            "catalog:RECORDING:44444444-4444-4444-8444-444444444444")
        val home = canonicalHomeWithWorldwideEditorial(
            emptyList(), emptyList(), "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-06",
            community = HomeShelf("Popular na comunidade", listOf(item)),
            personal = HomeShelf("Para você", listOf(item)),
        )
        assertEquals(1, home.flatMap { it.items }.count { it.browseId == item.browseId })
    }

    @Test fun publicChartOverridesLocalEmAltaOnlyWithVerifiedRanking() {
        val fallback = HomeShelf("Em alta", emptyList())
        val preserved = canonicalHomeWithWorldwideEditorial(
            listOf(fallback), emptyList(), "Lançamentos", "Escolha a dedo", "Em alta",
            null, "2026-11-05",
        )
        assertEquals(fallback, preserved.single())
        assertTrue(canonicalDailyPublicPicks(emptyList(), "2026-11-05").isEmpty())
    }

    @Test fun publicPlaylistShelvesAvoidOneWordGenericOrDuplicateTitles() {
        val lists = listOf(
            ListenBrainzPublicPlaylist("11111111-1111-4111-8111-111111111111", "Rock", "A", null),
            ListenBrainzPublicPlaylist("22222222-2222-4222-8222-222222222222", "Music", "B", null),
            ListenBrainzPublicPlaylist("33333333-3333-4333-8333-333333333333", "Rock Anthems 2026", "C", null),
            ListenBrainzPublicPlaylist("44444444-4444-4444-8444-444444444444", "Rock Anthems 2026", "D", null),
        )
        assertEquals(listOf("Rock Anthems 2026"),
            canonicalPublicPlaylistShelf("Playlists", lists)!!.items.map { it.title })
    }

    @Test fun recommendationShelfCanDisplayTwentyDistinctDescriptivePublicPlaylists() {
        val playlists = (1..21).map { n ->
            ListenBrainzPublicPlaylist(
                n.toString(16).padStart(8, '0') + "-1111-4111-8111-111111111111",
                "Playlist collection $n",
                "Curator",
                null,
            )
        }
        val shelf = canonicalPublicPlaylistShelf("Playlists", playlists)!!
        assertEquals(20, shelf.items.size)
        assertEquals(20, shelf.items.map { it.browseId }.distinct().size)
    }

}
