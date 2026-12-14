package com.music.aria.ui

import com.music.aria.data.catalog.metadata.LastFmGenreTrackHint
import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import org.junit.Assert.*
import org.junit.Test

class LastFmGenreDiscoveryPresentationTest {
    private fun candidate(n: Int, route: String = "itunes:br:track:$n") =
        GenreDiscoveryCard("11111111-1111-4111-8111-${n.toString().padStart(12,'0')}",
            ShelfItem("Song $n", "Artist", null, null, route))

    @Test fun popularityDuplicatesAreExcludedByRecordingAndNativeRoute() {
        val a = candidate(1)
        val b = candidate(2)
        val c = candidate(3)
        val popular = HomeShelf("Popular", listOf(b.card), catalogRole = CatalogShelfRole.GENRE_POPULAR_SONGS)
        val result = genreCommunityShelf(
            listOf(a, candidate(4, b.card.browseId!!), b, c, c),
            listOf(popular), setOf(a.recordingMbid),
        )!!
        assertEquals(listOf(c.card), result.items)
        assertEquals(CatalogShelfRole.GENRE_COMMUNITY_SONGS, result.catalogRole)
    }

    @Test fun preservesRankLimitsAndNativeShelfDoesNotRepeatExactly() {
        val rows = (1..15).map { candidate(it) }
        val section = genreCommunityShelf(rows, emptyList(), emptySet(), true)!!
        assertEquals(rows.take(12).map { it.card }, section.items)
        assertEquals("Músicas para descobrir", section.title)
        assertEquals(section.title, genreCommunityShelf(rows, emptyList(), emptySet(), false)?.title)
        assertTrue(section.subtitle.isBlank())
        val native = HomeShelf("Style", section.items, catalogRole = CatalogShelfRole.GENRE_STYLE_SONGS)
        assertNull(genreCommunityShelf(rows.take(12), listOf(native), emptySet()))
        assertEquals(rows.drop(12).map { it.card }, genreCommunityShelf(rows, listOf(native), emptySet())?.items)
        assertNull(genreCommunityShelf(rows.take(12), listOf(native.copy(items = native.items.reversed())), emptySet()))
        assertNull(genreCommunityShelf(rows.take(3), listOf(native), emptySet()))
        assertNull(genreCommunityShelf(emptyList(), emptyList(), emptySet()))
    }

    @Test fun exactNativeClickRequiresTheCurrentCardAndProof() {
        val mbid = "11111111-1111-4111-8111-111111111111"
        val apple = NativeGenreRecordingEvidence(
            com.music.aria.data.providers.BuiltInProviderKeys.ITUNES,
            "itunes:br:track:123", mbid, "Song", "Artist", "itunes:br:album:456",
        )
        val card = itunesGenreDiscoveryCard(apple)!!
        assertEquals(apple, itunesGenreDiscoverySelection(card, listOf(apple)))
        assertNull(itunesGenreDiscoverySelection(card.copy(title = "Other"), listOf(apple)))
        assertNull(itunesGenreDiscoverySelection(card, emptyList()))
        assertNull(itunesGenreDiscoverySelection(card, listOf(apple, apple.copy(nativeAlbumId = "itunes:br:album:789"))))
        val discogs = DiscogsGenreRecordingProof(123, "1", mbid, "Song", "Artist")
        val native = discogsGenreRecordingCard(discogs)!!
        assertEquals(discogs, discogsGenreDiscoverySelection(native, listOf(discogs)))
        assertNull(discogsGenreDiscoverySelection(native, listOf(discogs.copy(position = "2"))))
    }

    @Test fun compositorUsesOnlyChosenAuthorizedProviderAndSuppressesStaleRoute() {
        val provider = com.music.aria.data.providers.BuiltInProviderKeys.DISCOGS
        val mbid = "11111111-1111-4111-8111-111111111111"
        val proof = DiscogsGenreRecordingProof(123, "1", mbid, "Song", "Artist")
        val snapshot = LastFmGenreDiscoverySnapshot("jazz", "Jazz", provider, listOf(proof),
            listOf(com.music.aria.data.catalog.metadata.LastFmGenreTrackHint(mbid, "Song", "Artist", 1)))
        val release = HomeShelf("Álbuns", listOf(ShelfItem("Album", "Artist", null, null, "discogs:release:123")),
            catalogRole = CatalogShelfRole.GENRE_ALBUMS)
        fun project(authorized: Boolean, label: String, evidence: List<DiscogsGenreRecordingProof>) =
            (projectCanonicalGenreState(
                tag = "jazz", genrePlaylists = emptyList(), playlistHeading = "Playlists",
                appleByTag = emptyMap(), musicBrainzRows = com.music.aria.data.model.UiState.Loading,
                ordered = listOf(provider), releasesHeading = "Lançamentos",
                discogsByTag = mapOf("jazz" to com.music.aria.data.model.UiState.Success(listOf(release))),
                discogsRecordingEvidence = evidence, discogsCommunity = snapshot,
                communityLabel = label, communityAuthorized = if (authorized) setOf(provider) else emptySet(),
            ) as? com.music.aria.data.model.UiState.Success)?.data.orEmpty()
        val cards = project(true, "Jazz", listOf(proof))
        assertEquals(listOf(discogsGenreRecordingCard(proof)), cards.last().items)
        assertTrue(isVisibleGenreCommunityCard(cards, cards.last().items.single()))
        assertFalse(isVisibleGenreCommunityCard(project(false, "Jazz", listOf(proof)), cards.last().items.single()))
        assertFalse(isVisibleGenreCommunityCard(project(true, "Other", listOf(proof)), cards.last().items.single()))
        assertFalse(isVisibleGenreCommunityCard(project(true, "Jazz", emptyList()), cards.last().items.single()))
    }

    @Test fun nativeStyleOrderUsesBoundedCommunityBoostWithoutAddingCardsOrSections() {
        val rows = (1..9).map { candidate(it) }
        val style = HomeShelf("Músicas", rows.map { it.card }, catalogRole = CatalogShelfRole.GENRE_STYLE_SONGS)
        val albums = HomeShelf("Álbuns", emptyList(), catalogRole = CatalogShelfRole.GENRE_ALBUMS)
        val popular = HomeShelf("Mais populares", listOf(rows.last().card),
            catalogRole = CatalogShelfRole.GENRE_POPULAR_SONGS)
        val base = listOf(albums, popular, style)
        val ranked = rows.reversed() + candidate(20)
        val result = orderGenreStyleSongsWithCommunity(base, ranked, setOf(rows[8].card.browseId!!))
        assertEquals(albums, result.first())
        assertEquals(popular, result[1])
        assertEquals(listOf(rows[7], rows[6], rows[5], rows[4], rows[0], rows[1], rows[2], rows[3], rows[8]).map { it.card }, result.last().items)
        assertEquals(style.items.toSet(), result.last().items.toSet())
        assertEquals(style.title, result.last().title)
        assertEquals(style.catalogRole, result.last().catalogRole)
        assertEquals(base, orderGenreStyleSongsWithCommunity(base, listOf(rows.last()), emptySet()))
        assertEquals(base, orderGenreStyleSongsWithCommunity(base, emptyList(), emptySet()))
    }

    @Test fun diversityPrefersDifferentCreditsButBackfillsWithoutInventingIdentity() {
        val first = candidate(1).let { it.copy(card = it.card.copy(subtitle = "Artist A")) }
        val duplicateCredit = candidate(2).let { it.copy(card = it.card.copy(subtitle = "  ARTIST   A ")) }
        val second = candidate(3).let { it.copy(card = it.card.copy(subtitle = "Artist B")) }
        val third = candidate(4).let { it.copy(card = it.card.copy(subtitle = "Artist C")) }
        val rows = listOf(first, duplicateCredit, second, third)
        assertEquals(listOf(first, second, third), diverseGenreDiscoveryCards(rows, 3))
        assertEquals(listOf(first, second, third, duplicateCredit), diverseGenreDiscoveryCards(rows, 4))
        assertEquals(listOf(first, duplicateCredit), diverseGenreDiscoveryCards(rows.take(2), 4))
    }

    @Test fun diversityDoesNotPromoteArbitrarilyLowRankedCommunityCandidates() {
        val ranked = (1..45).map { n ->
            val row = candidate(n)
            row.copy(card = row.card.copy(subtitle = when (n) {
                12 -> "Near alternative"
                13 -> "Beyond boost window"
                36 -> "Near discovery alternative"
                37 -> "Beyond discovery window"
                else -> "Same artist"
            }))
        }
        assertEquals(listOf(ranked[0], ranked[11], ranked[1], ranked[2]),
            diverseGenreDiscoveryCards(ranked, 4))
        val discovery = diverseGenreDiscoveryCards(ranked, 12)
        assertEquals(ranked.first(), discovery.first())
        assertTrue(ranked[35] in discovery)
        assertFalse(ranked[36] in discovery)
        assertEquals(12, discovery.size)
    }

    @Test fun conflictingNativeRouteIsNotSilentlyResolvedAndDisplayedStyleIsExcluded() {
        val first = candidate(1)
        val conflicting = candidate(2, first.card.browseId!!)
        val existing = candidate(3)
        val fresh = candidate(4)
        val style = HomeShelf("Músicas", listOf(existing.card), catalogRole = CatalogShelfRole.GENRE_STYLE_SONGS)
        assertEquals(listOf(fresh.card), genreCommunityShelf(
            listOf(first, conflicting, existing, fresh), listOf(style), emptySet(),
        )?.items)
        assertEquals(listOf(first), uniqueGenreDiscoveryCards(listOf(first, first)))
        val alternateEdition = first.copy(
            card = first.card.copy(browseId = "itunes:br:track:alternate"),
        )
        assertEquals(listOf(first), uniqueGenreDiscoveryCards(listOf(first, alternateEdition)))
        val formattingEdition = first.copy(
            card = first.card.copy(
                browseId = "itunes:br:track:formatted",
                title = " SONG 1 ",
                subtitle = " ARTIST ",
            ),
        )
        assertEquals(listOf(first), uniqueGenreDiscoveryCards(listOf(first, formattingEdition)))
        val contradictoryEdition = alternateEdition.copy(
            card = alternateEdition.card.copy(title = "Contradictory title"),
        )
        assertTrue(uniqueGenreDiscoveryCards(listOf(first, contradictoryEdition)).isEmpty())
    }

    @Test fun visibleStyleRecordingSuppressesAnAlternateNativeEditionWithoutSuppressingUnseenSongs() {
        val provider = com.music.aria.data.providers.BuiltInProviderKeys.ITUNES
        val visible = candidate(1)
        val alternate = candidate(1, "itunes:br:track:101")
        val unseen = candidate(2)
        val evidence = NativeGenreRecordingEvidence(provider, visible.card.browseId!!,
            visible.recordingMbid, visible.card.title, visible.card.subtitle, "itunes:br:album:456")
        val unseenEvidence = NativeGenreRecordingEvidence(provider, unseen.card.browseId!!,
            unseen.recordingMbid, unseen.card.title, unseen.card.subtitle, "itunes:br:album:789")
        val style = HomeShelf("Músicas", listOf(visible.card), catalogRole = CatalogShelfRole.GENRE_STYLE_SONGS)
        val albums = HomeShelf("Álbuns", listOf(unseen.card), catalogRole = CatalogShelfRole.GENRE_ALBUMS)
        val existing = listOf(style, albums)
        val known = visibleGenreRecordingMbids(existing, listOf(evidence, unseenEvidence), emptyList())
        assertEquals(setOf(visible.recordingMbid), known)
        assertEquals(listOf(unseen.card), genreCommunityShelf(listOf(alternate, unseen), existing, known)?.items)
        assertEquals(setOf(visible.recordingMbid, unseen.recordingMbid),
            visibleGenreRecordingMbids(existing,
                listOf(evidence, evidence.copy(recordingMbid = unseen.recordingMbid)), emptyList()))
        assertEquals(setOf(visible.recordingMbid),
            visibleGenreRecordingMbids(existing,
                listOf(evidence, evidence.copy(artist = "Contradictory credit")), emptyList()))
        val alternateVisible = candidate(1, "itunes:br:track:alternate")
            .let { it.copy(card = it.card.copy(title = "Different title")) }
        val twoRoutes = listOf(style.copy(items = listOf(visible.card, alternateVisible.card)), albums)
        assertEquals(setOf(visible.recordingMbid), visibleGenreRecordingMbids(twoRoutes,
            listOf(evidence, evidence.copy(
                nativeTrackId = alternateVisible.card.browseId!!,
                title = "Different title",
            )), emptyList()))
        val discogsProof = DiscogsGenreRecordingProof(123, "1", visible.recordingMbid,
            visible.card.title, visible.card.subtitle)
        val discogsCard = discogsGenreRecordingCard(discogsProof)!!
        val discogsStyle = style.copy(items = listOf(discogsCard))
        assertEquals(setOf(visible.recordingMbid),
            visibleGenreRecordingMbids(listOf(discogsStyle), emptyList(),
                listOf(discogsProof, discogsProof.copy(title = "Contradictory title"))))
    }

    @Test fun highestRankedTrackRemainsTheLeaderEvenWhenItsDisplayedCreditIsMissing() {
        val leader = candidate(1).let { it.copy(card = it.card.copy(subtitle = "")) }
        val artistB = candidate(2).let { it.copy(card = it.card.copy(subtitle = "Artist B")) }
        val artistC = candidate(3).let { it.copy(card = it.card.copy(subtitle = "Artist C")) }
        val repeatedB = candidate(4).let { it.copy(card = it.card.copy(subtitle = "artist b")) }
        val rows = listOf(leader, artistB, repeatedB, artistC)
        assertEquals(listOf(leader, artistB, artistC, repeatedB), diverseGenreDiscoveryCards(rows, 4))
        assertEquals(listOf(leader), diverseGenreDiscoveryCards(rows, 1))
    }

    @Test fun styleBoostDoesNotPromoteAnAlternateEditionOfAnAlreadyPopularRecording() {
        val rows = (1..6).map { candidate(it) }
        val style = HomeShelf("Músicas", rows.map { it.card }, catalogRole = CatalogShelfRole.GENRE_STYLE_SONGS)
        val ranked = rows.reversed()
        val boosted = orderGenreStyleSongsWithCommunity(
            listOf(style), ranked, setOf("itunes:br:track:alternate-popular"),
            setOf(rows.last().recordingMbid),
        ).single()
        assertEquals(listOf(rows[4], rows[3], rows[2], rows[1], rows[0], rows[5]).map { it.card }, boosted.items)
        assertEquals(style.items.toSet(), boosted.items.toSet())
    }

    @Test fun styleBoostAvoidsOtherVisibleSongRailsButNotAlbumContainers() {
        val rows = (1..7).map { candidate(it) }
        val style = HomeShelf("Músicas", rows.map { it.card },
            catalogRole = CatalogShelfRole.GENRE_STYLE_SONGS)
        val playlistSongs = HomeShelf("Playlist songs", listOf(rows[6].card),
            catalogRole = CatalogShelfRole.GENRE_PLAYLIST_SONGS)
        val alternate = candidate(6, "itunes:br:track:606")
        val albumSongs = HomeShelf("Album songs", listOf(alternate.card),
            catalogRole = CatalogShelfRole.GENRE_STYLE_ALBUM_SONGS)
        val albums = HomeShelf("Albums", listOf(rows[4].card),
            catalogRole = CatalogShelfRole.GENRE_ALBUMS)
        val provider = com.music.aria.data.providers.BuiltInProviderKeys.ITUNES
        val proof = NativeGenreRecordingEvidence(provider, alternate.card.browseId!!,
            alternate.recordingMbid, alternate.card.title, alternate.card.subtitle,
            "itunes:br:album:456")
        val others = listOf(playlistSongs, albumSongs, albums)
        val known = visibleGenreRecordingMbids(others, listOf(proof), emptyList())
        val boosted = orderGenreStyleSongsWithCommunity(
            others + style, rows.reversed(), emptySet(), known,
        )
        assertEquals(others, boosted.dropLast(1))
        assertEquals(listOf(rows[4], rows[3], rows[2], rows[1], rows[0], rows[5], rows[6])
            .map { it.card }, boosted.last().items)
        assertEquals(style.items.toSet(), boosted.last().items.toSet())
    }

    @Test fun communityNavigationUsesOnlyTheRoleAndNeverTheDisplayedLabel() {
        val song = candidate(1).card
        val album = ShelfItem("Album", "Artist", null, null, "discogs:release:123")
        val releases = HomeShelf("Para descobrir", listOf(album), catalogRole = CatalogShelfRole.GENRE_DISCOVERY)
        val community = HomeShelf(releases.title, listOf(song), catalogRole = CatalogShelfRole.GENRE_COMMUNITY_SONGS)
        assertFalse(isGenreCommunityRole(releases.catalogRole))
        assertFalse(isGenreCommunityRole(CatalogShelfRole.HOME_DISCOVERY))
        assertFalse(isGenreCommunityRole(null))
        assertTrue(isGenreCommunityRole(community.catalogRole))
        assertTrue(isGenreCommunityRole(community.copy(title = "Translated heading").catalogRole))
        assertFalse(isVisibleGenreCommunityCard(listOf(releases, community), album))
        assertTrue(isVisibleGenreCommunityCard(listOf(releases, community), song))
    }

    @Test fun communityDoesNotRepeatSongsFromPlaylistOrAlbumSongRails() {
        val provider = com.music.aria.data.providers.BuiltInProviderKeys.ITUNES
        val playlistSong = candidate(1)
        val albumSong = candidate(2)
        val alternate = candidate(2, "itunes:br:track:202")
        val fresh = candidate(3)
        val existing = listOf(
            HomeShelf("Playlist songs", listOf(playlistSong.card),
                catalogRole = CatalogShelfRole.GENRE_PLAYLIST_SONGS),
            HomeShelf("Album songs", listOf(albumSong.card),
                catalogRole = CatalogShelfRole.GENRE_STYLE_ALBUM_SONGS),
            HomeShelf("Albums", listOf(fresh.card),
                catalogRole = CatalogShelfRole.GENRE_ALBUMS),
        )
        val proof = NativeGenreRecordingEvidence(provider, albumSong.card.browseId!!,
            albumSong.recordingMbid, albumSong.card.title, albumSong.card.subtitle,
            "itunes:br:album:456")
        val known = visibleGenreRecordingMbids(existing, listOf(proof), emptyList())
        assertEquals(setOf(albumSong.recordingMbid), known)
        val section = genreCommunityShelf(listOf(playlistSong, alternate, fresh), existing, known)!!
        assertEquals(listOf(fresh.card), section.items)
        assertNull(genreCommunityShelf(listOf(fresh), existing + section, emptySet()))
    }

    @Test fun rejectedNativeRouteCannotHideContradictoryRecordingCredits() {
        val first = candidate(1)
        val alternate = candidate(1, "itunes:br:track:101")
        val conflict = first.copy(card = first.card.copy(subtitle = "Different artist"))
        val unrelated = candidate(2)
        assertEquals(listOf(unrelated),
            uniqueGenreDiscoveryCards(listOf(first, conflict, alternate, unrelated)))
        assertEquals(listOf(first, unrelated),
            uniqueGenreDiscoveryCards(listOf(first, alternate, unrelated)))
    }

    @Test fun amsHeldCommunityTargetRequiresOriginalProof() {
        val scope = com.music.aria.ui.screens.AmsShelfHoldScope(1, "jazz", null)
        val card = candidate(1).card
        val proof = candidate(1)
        assertNotNull(com.music.aria.ui.screens.AmsShelfHeldTarget(scope, card = card))
        assertEquals(proof, com.music.aria.ui.screens.AmsShelfHeldTarget(
            scope, card = card, fromCommunity = true, communityProof = proof,
        ).communityProof)
        try {
            com.music.aria.ui.screens.AmsShelfHeldTarget(scope, card = card, fromCommunity = true)
            fail("A community target without an original proof must not exist")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test fun heldCommunityProofMustRemainTheExactRecordingAndDestination() {
        val provider = com.music.aria.data.providers.BuiltInProviderKeys.ITUNES
        val proof = NativeGenreRecordingEvidence(provider, "itunes:br:track:123",
            "11111111-1111-4111-8111-111111111111", "Song", "Artist", "itunes:br:album:456")
        assertTrue(communityHeldProofMatches(proof, proof.copy()))
        assertFalse(communityHeldProofMatches(proof, proof.copy(
            recordingMbid = "22222222-2222-4222-8222-222222222222")))
        assertFalse(communityHeldProofMatches(proof, proof.copy(nativeAlbumId = "itunes:br:album:789")))
        assertFalse(communityHeldProofMatches(proof, proof.copy(artist = "Different credit")))
        assertFalse(communityHeldProofMatches(proof, null))
        assertFalse(communityHeldProofMatches(null, proof))
        assertFalse(communityHeldProofMatches(null, null))
    }

    @Test fun heldCommunityActionCannotFollowTheSameCardIntoAnotherGenre() {
        val song = candidate(1).card
        val section = HomeShelf("Discovery", listOf(song),
            catalogRole = CatalogShelfRole.GENRE_COMMUNITY_SONGS)
        val shelves = listOf(section)
        assertTrue(genreCommunityCardActionAllowed("jazz", "jazz", shelves, song))
        assertFalse(genreCommunityCardActionAllowed("jazz", "rock", shelves, song))
        assertFalse(genreCommunityCardActionAllowed(null, null, shelves, song))
        assertFalse(genreCommunityCardActionAllowed("jazz", "jazz", emptyList(), song))
        assertFalse(genreCommunityCardActionAllowed("jazz", "jazz", shelves + section, song))
        assertFalse(genreCommunityCardActionAllowed("jazz", "jazz",
            listOf(section.copy(items = listOf(song, song.copy(title = "Conflicting title")))), song))
        assertFalse(genreCommunityCardActionAllowed("jazz", "jazz",
            listOf(section.copy(items = listOf(song.copy(title = "Changed title")))), song))
    }

    @Test fun contradictoryRouteCannotReappearThroughEitherAlternateRecording() {
        val first = candidate(1)
        val second = candidate(2, first.card.browseId!!)
        val firstAlternate = candidate(1, "itunes:br:track:101")
        val secondAlternate = candidate(2, "itunes:br:track:102")
        val unrelated = candidate(3)
        val batch = listOf(first, second, firstAlternate, secondAlternate, unrelated)
        assertEquals(listOf(unrelated), uniqueGenreDiscoveryCards(batch))
        assertEquals(listOf(unrelated), uniqueGenreDiscoveryCards(batch.reversed()))
    }

    @Test fun amsFullComposerKeepsListenBrainzRankingIndependentOfCommunityBoost() {
        val tag = "death metal"
        val provider = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val rows = (1..6).map { n ->
            candidate(n, "apple_music_web:br:song:$n").let { row ->
                row.copy(card = row.card.copy(
                    appleStoreUrl = "https://music.apple.com/br/album/album/8?i=$n",
                    hasAudioPreview = true,
                ))
            }
        }
        val cards = rows.map { it.card }
        val source = HomeShelf("Músicas do estilo", cards, catalogRole = CatalogShelfRole.GENRE_STYLE_SONGS)
        val proofs = rows.map { NativeGenreRecordingEvidence(provider, it.card.browseId!!,
            it.recordingMbid, it.card.title, it.card.subtitle, "apple_music_web:br:album:8") }
        val snapshot = LastFmGenreDiscoverySnapshot(tag, "Death Metal", provider, proofs,
            rows.reversed().mapIndexed { index, row ->
                LastFmGenreTrackHint(row.recordingMbid, row.card.title, row.card.subtitle, index + 1)
            })
        val measured = NativeGenrePopularitySnapshot(tag, proofs, listOf(
            ListenBrainzPopularityEvidence.Known(rows.first().recordingMbid, 20, 10),
            ListenBrainzPopularityEvidence.Known(rows.last().recordingMbid, 100, 50),
        ))
        fun project(community: Boolean, popularity: Boolean, label: String = "Death Metal") =
            (projectCanonicalGenreState(
                tag = tag, genrePlaylists = emptyList(), playlistHeading = "Playlists",
                appleByTag = emptyMap(), musicBrainzRows = UiState.Loading,
                ordered = listOf(provider), releasesHeading = "Lançamentos",
                amsByTag = mapOf(tag to UiState.Success(listOf(source))),
                amsPopularity = measured, amsRecordingEvidence = proofs,
                genrePopularityAuthorized = popularity, communityLabel = label,
                amsCommunity = snapshot, communityAuthorized = if (community) setOf(provider) else emptySet(),
            ) as UiState.Success).data
        fun style(shelves: List<HomeShelf>) = shelves.single {
            it.catalogRole == CatalogShelfRole.GENRE_STYLE_SONGS
        }.items
        fun popular(shelves: List<HomeShelf>) = shelves.filter {
            it.catalogRole == CatalogShelfRole.GENRE_POPULAR_SONGS
        }.flatMap { it.items }
        val baseline = project(false, true)
        val enriched = project(true, true)
        assertEquals(cards, style(baseline))
        assertEquals(listOf(cards[4], cards[3], cards[2], cards[1], cards[0], cards[5]), style(enriched))
        assertEquals(listOf(cards.last(), cards.first()), popular(baseline))
        assertEquals(popular(baseline), popular(enriched))
        assertEquals(cards.toSet(), style(enriched).toSet())
        assertTrue(enriched.none { isGenreCommunityRole(it.catalogRole) })
        assertEquals(baseline, project(true, true, "Other"))
        assertTrue(popular(project(true, false)).isEmpty())
        assertEquals(listOf(cards[5], cards[4], cards[3], cards[2], cards[0], cards[1]),
            style(project(true, false)))
    }

    @Test fun musicBrainzFallbackCommunityCannotLeakThroughPrimaryDiscogsOrOldTag() {
        val tag = "k-pop"
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val discogs = BuiltInProviderKeys.DISCOGS
        val release = CanonicalCatalogSearchRow("33333333-3333-4333-8333-333333333333",
            CanonicalSearchKind.RELEASE_GROUP, "Album", "Artist", releaseDate = "2026-11-01",
            releaseKind = "Album")
        val track = CanonicalCatalogSearchRow("22222222-2222-4222-8222-222222222222",
            CanonicalSearchKind.RECORDING, "Song", "Artist")
        val discogsRelease = HomeShelf("Álbuns", listOf(ShelfItem("Album", "Artist", null, null,
            "discogs:release:123")), catalogRole = CatalogShelfRole.GENRE_ALBUMS)
        fun project(primary: UiState<List<HomeShelf>>, resultTag: String = tag, authorized: Boolean = true) =
            projectCanonicalGenreState(
                tag = tag, genrePlaylists = emptyList(), playlistHeading = "Playlists",
                appleByTag = emptyMap(), musicBrainzRows = UiState.Success(listOf(release)),
                ordered = listOf(discogs, mb), releasesHeading = "Lançamentos",
                musicBrainzResultTag = resultTag, todayIsoDate = "2026-11-30",
                discogsByTag = mapOf(tag to primary), communityLabel = "K-pop",
                mbCommunityRows = listOf(track), communityAuthorized = if (authorized) setOf(mb) else emptySet(),
            )
        fun discovery(state: UiState<List<HomeShelf>>) =
            (state as? UiState.Success)?.data.orEmpty().filter { isGenreCommunityRole(it.catalogRole) }
        val miss = UiState.Success(emptyList<HomeShelf>())
        val fallback = discovery(project(miss)).single()
        assertEquals(listOf(musicBrainzGenreDiscoveryCard(track)), fallback.items)
        assertEquals("Músicas para descobrir", fallback.title)
        assertTrue(fallback.subtitle.isBlank())
        assertTrue(discovery(project(UiState.Success(listOf(discogsRelease)))).isEmpty())
        assertTrue(discovery(project(UiState.Loading)).isEmpty())
        assertTrue(discovery(project(miss, "rock")).isEmpty())
        assertTrue(discovery(project(miss, authorized = false)).isEmpty())
    }
}
