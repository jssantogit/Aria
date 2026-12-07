package com.music.aria

import com.music.aria.data.model.UiState
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.catalog.metadata.ItunesEditorialRelease
import com.music.aria.data.catalog.metadata.ItunesEditorialReleaseFormat
import com.music.aria.ui.appleHomeEditorialMiss
import com.music.aria.ui.projectCanonicalHomeEditorial
import com.music.aria.ui.shouldStartAmsHomeEditorial
import com.music.aria.ui.shouldStartAppleHomeEditorial
import org.junit.Assert.assertEquals
import com.music.aria.ui.shouldStartDiscogsHomeEditorial
import com.music.aria.ui.shouldStartMusicBrainzHomeEditorial
import com.music.aria.ui.editorialPrimaryMiss
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure fallback state: dispatch may not bypass a pending preferred provider. */
class CanonicalHomeEditorialDispatchTest {
    @Test fun noSecondaryWhilePrimaryHasNotAnswered() {
        assertFalse(editorialPrimaryMiss<String>(null))
        assertFalse(editorialPrimaryMiss<String>(UiState.Loading))
        assertFalse(editorialPrimaryMiss(UiState.Success(listOf("itunes:br:album:99"))))
    }

    @Test fun nativeAppleFallbackUsesVisibleMbProductsNotUnrenderableRawRows() {
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val apple = BuiltInProviderKeys.ITUNES
        val nonCatalog = HomeShelf("Releases", listOf(
            ShelfItem("Personal", "Owner", null, null, "downloads:album:42"),
        ))
        assertTrue(shouldStartAppleHomeEditorial(
            listOf(mb, apple), false, listOf(nonCatalog), "Releases",
        ))
        assertFalse(shouldStartAppleHomeEditorial(
            listOf(mb, apple), true, listOf(nonCatalog), "Releases",
        ))
        val nativeMb = HomeShelf("Releases", listOf(
            ShelfItem("Exact MB release", "Artist", null, null,
                "catalog:RELEASE_GROUP:11111111-1111-4111-8111-111111111111"),
        ))
        assertFalse(shouldStartAppleHomeEditorial(
            listOf(mb, apple), false, listOf(nativeMb), "Releases",
        ))
        assertTrue(shouldStartAppleHomeEditorial(
            listOf(apple, mb), false, listOf(nativeMb), "Releases",
        ))
        assertFalse(shouldStartAppleHomeEditorial(
            listOf(mb), false, emptyList(), "Releases",
        ))
    }

    @Test fun loadingPrimaryHoldsFallbackEvenWhenPriorCompositionSawIdleState() {
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val apple = BuiltInProviderKeys.ITUNES
        // The dispatcher reevaluates the current loading flow after
        // initiating the MB request; a stale Idle=false snapshot cannot
        // substitute for this still-loading state.
        assertFalse(shouldStartAppleHomeEditorial(
            listOf(mb, apple), mbLoading = true,
            visibleHomeShelves = emptyList(), releasesHeading = "Releases",
        ))
        assertTrue(shouldStartAppleHomeEditorial(
            listOf(mb, apple), mbLoading = false,
            visibleHomeShelves = emptyList(), releasesHeading = "Releases",
        ))
    }

    @Test fun arbitraryThreeProviderHomeOrderNeverSkipsPendingMiddle() {
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val apple = BuiltInProviderKeys.ITUNES
        val discogs = BuiltInProviderKeys.DISCOGS
        val emptyApple = UiState.Success(emptyList<com.music.aria.data.catalog.metadata.ItunesEditorialRelease>())
        val pendingDiscogs: UiState<List<HomeShelf>> = UiState.Loading
        val missedDiscogs: UiState<List<HomeShelf>> = UiState.Error("unavailable")
        // An Apple miss is NOT sufficient to start third-choice MB.
        assertFalse(shouldStartMusicBrainzHomeEditorial(
            listOf(apple, discogs, mb), emptyApple, pendingDiscogs,
        ))
        assertTrue(shouldStartMusicBrainzHomeEditorial(
            listOf(apple, discogs, mb), emptyApple, missedDiscogs,
        ))
        // MB failed, but Apple must not bypass second-choice Discogs.
        assertFalse(shouldStartAppleHomeEditorial(
            listOf(mb, discogs, apple), false, emptyList(), "Releases",
            pendingDiscogs,
        ))
        assertTrue(shouldStartAppleHomeEditorial(
            listOf(mb, discogs, apple), false, emptyList(), "Releases",
            missedDiscogs,
        ))
        // A Discogs-first install can still fall through MB to Apple.
        assertFalse(shouldStartAppleHomeEditorial(
            listOf(discogs, mb, apple), false, emptyList(), "Releases",
            pendingDiscogs,
        ))
        assertTrue(shouldStartAppleHomeEditorial(
            listOf(discogs, mb, apple), false, emptyList(), "Releases",
            missedDiscogs,
        ))
        assertFalse(shouldStartDiscogsHomeEditorial(
            listOf(apple, mb, discogs), false, emptyList(), "Releases",
            UiState.Loading,
        ))
        assertTrue(shouldStartDiscogsHomeEditorial(
            listOf(apple, mb, discogs), false, emptyList(), "Releases",
            emptyApple,
        ))
    }

    @Test fun secondaryAllowedAfterRealEmptyOrUnavailablePrimary() {
        assertTrue(editorialPrimaryMiss(UiState.Success(emptyList<String>())))
        assertTrue(editorialPrimaryMiss<String>(UiState.Error("unavailable")))
    }

    @Test fun rejectedAppleHomeRowsPermitFallbackInAllNativeDirections() {
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val apple = BuiltInProviderKeys.ITUNES
        val discogs = BuiltInProviderKeys.DISCOGS
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val valid = ItunesEditorialRelease(
            appleScopedId = "itunes:br:album:123", appleCollectionId = 123, storefront = "br",
            title = "Album", artistName = "Artist", artistId = 99, releaseDate = "2020-01-01",
            genre = "Pop", format = ItunesEditorialReleaseFormat.ALBUM, artworkUrl = null,
            trackCount = 1, tracks = emptyList(), musicBrainzReleaseGroupId = null,
            musicBrainzArtistId = null, musicBrainzRecordingIds = emptyMap(),
        )
        for (rejected in listOf(listOf(valid.copy(artistId = null)),
            listOf(valid.copy(appleScopedId = "itunes:br:album:999")),
            listOf(valid.copy(releaseDate = "2020-02-30")),
            listOf(valid.copy(releaseDate = "9999-12-31")),
            listOf(valid, valid.copy(title = "Contradictory title")))) {
            val state = UiState.Success(rejected)
            assertTrue(appleHomeEditorialMiss(state, "2026-12-01"))
            assertTrue(shouldStartMusicBrainzHomeEditorial(listOf(apple, mb), state))
            assertTrue(shouldStartDiscogsHomeEditorial(listOf(apple, discogs),
                false, emptyList(), "Releases", state))
            assertTrue(shouldStartAmsHomeEditorial(listOf(apple, ams),
                false, emptyList(), "Releases", state, UiState.Loading))
            val choice = projectCanonicalHomeEditorial(emptyList(), state, listOf(apple, discogs),
                false, "Releases", "Discover", "2026-12-01",
                discogsEditorial = UiState.Loading)
            assertEquals(discogs, choice.provider)
            assertEquals(UiState.Loading, choice.state)
        }
        val good = UiState.Success(listOf(valid))
        assertFalse(appleHomeEditorialMiss(good, "2026-12-01"))
        assertFalse(shouldStartMusicBrainzHomeEditorial(listOf(apple, mb), good))
        assertFalse(shouldStartMusicBrainzHomeEditorial(listOf(apple, mb), UiState.Loading))
    }

    @Test fun emptyNativeHomeShelvesDoNotPreventLowerPriorityProvider() {
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val apple = BuiltInProviderKeys.ITUNES
        val discogs = BuiltInProviderKeys.DISCOGS
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val placeholder = UiState.Success(listOf(HomeShelf("Albums", emptyList())))
        val native = HomeShelf("Albums", listOf(ShelfItem("Album", "Artist", null, null,
            "discogs:release:123")))
        assertTrue(shouldStartAppleHomeEditorial(listOf(discogs, apple), false,
            emptyList(), "Releases", placeholder))
        assertTrue(shouldStartAppleHomeEditorial(listOf(ams, apple), false,
            emptyList(), "Releases", amsState = placeholder))
        assertFalse(shouldStartAppleHomeEditorial(listOf(discogs, apple), false,
            emptyList(), "Releases", UiState.Success(listOf(native))))
        val selection = projectCanonicalHomeEditorial(emptyList(), UiState.Loading,
            listOf(ams, discogs), false, "Releases", "Discover", "2026-12-01",
            discogsEditorial = UiState.Success(listOf(native)), amsEditorial = placeholder)
        assertEquals(discogs, selection.provider)
        assertEquals(UiState.Success(listOf(native)), selection.state)
        assertTrue(shouldStartMusicBrainzHomeEditorial(listOf(discogs, mb), UiState.Loading, placeholder))
    }

    @Test fun historicalMusicBrainzShelvesKeepOwnershipAndPreventUnnecessaryFallback() {
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val apple = BuiltInProviderKeys.ITUNES
        val discogs = BuiltInProviderKeys.DISCOGS
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val historical = HomeShelf("Álbuns para descobrir", listOf(
            ShelfItem("Historical album", "Artist", null, null,
                "catalog:RELEASE_GROUP:11111111-1111-4111-8111-111111111111"),
        ))
        val emptyApple = UiState.Success(emptyList<ItunesEditorialRelease>())
        val shelves = listOf(historical)
        assertFalse(shouldStartAppleHomeEditorial(listOf(mb, apple), false, shelves, "Releases"))
        assertFalse(shouldStartDiscogsHomeEditorial(listOf(mb, discogs),
            false, shelves, "Releases", emptyApple))
        assertFalse(shouldStartAmsHomeEditorial(listOf(mb, ams),
            false, shelves, "Releases", emptyApple, UiState.Loading))
        for (loading in listOf(false, true)) {
            val selected = projectCanonicalHomeEditorial(shelves, emptyApple,
                listOf(mb, apple, discogs, ams), loading, "Releases", "Discover", "2026-12-07")
            assertEquals(mb, selected.admittedProvider)
            assertEquals(UiState.Success(shelves), selected.state)
        }
        val unrelated = historical.copy(items = listOf(
            ShelfItem("Local", "Artist", null, null, "downloads:album:42")))
        assertTrue(shouldStartAppleHomeEditorial(listOf(mb, apple),
            false, listOf(unrelated), "Releases"))
    }
}
