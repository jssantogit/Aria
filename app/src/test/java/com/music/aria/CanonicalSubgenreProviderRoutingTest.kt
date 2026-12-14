package com.music.aria.ui

import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalSubgenreProviderRoutingTest {
    @Test fun unsupportedAppleSubgenreDoesNotRemainStuckWaitingForApple() {
        val projected = projectCanonicalGenreState(
            tag = "soul jazz",
            genrePlaylists = emptyList(),
            playlistHeading = "Playlists",
            appleByTag = emptyMap(),
            musicBrainzRows = UiState.Success(emptyList()),
            ordered = listOf(BuiltInProviderKeys.ITUNES, BuiltInProviderKeys.MUSICBRAINZ),
            releasesHeading = "Lançamentos",
            musicBrainzResultTag = "soul jazz",
        )
        assertFalse(projected is UiState.Loading)
    }

    @Test fun unsupportedAppleSubgenreDoesNotUseDisabledMusicBrainz() {
        val projected = projectCanonicalGenreState(
            tag = "soul jazz",
            genrePlaylists = emptyList(),
            playlistHeading = "Playlists",
            appleByTag = emptyMap(),
            musicBrainzRows = UiState.Success(emptyList()),
            ordered = listOf(BuiltInProviderKeys.ITUNES),
            releasesHeading = "Lançamentos",
            musicBrainzResultTag = "soul jazz",
        )
        assertFalse(projected is UiState.Loading)
        assertFalse(projected is UiState.Success && projected.data.any { it.items.isNotEmpty() })
    }

    @Test fun exactSubgenreQueryWaitsForItsOwnSourceBeforeFallback() {
        val apple = BuiltInProviderKeys.ITUNES
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        fun project(appleState: UiState<List<com.music.aria.data.catalog.metadata.ItunesEditorialRelease>>, ordered: List<com.music.aria.data.providers.ProviderKey>) =
            projectCanonicalGenreState(
                tag = "death metal",
                genrePlaylists = emptyList(),
                playlistHeading = "Playlists",
                appleByTag = mapOf("death metal" to appleState),
                musicBrainzRows = UiState.Success(emptyList()),
                ordered = ordered,
                releasesHeading = "Lançamentos",
                musicBrainzResultTag = "death metal",
            )
        assertTrue(project(UiState.Loading, listOf(apple, mb)) is UiState.Loading)
        assertFalse(project(UiState.Success(emptyList()), listOf(apple, mb)) is UiState.Loading)
        val isolated = project(UiState.Success(emptyList()), listOf(apple))
        assertFalse(isolated is UiState.Loading)
        assertFalse(isolated is UiState.Success && isolated.data.any { it.items.isNotEmpty() })
    }

    @Test fun rootAndExactSubgenreQueriesRequireIndependentGenreEvidence() {
        assertTrue(com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy.supports("metal"))
        assertFalse(com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy.supports("soul jazz"))
        assertTrue(com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy.supports("death metal"))
        assertFalse(com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy.matches("death metal", "Metal"))
        assertTrue(com.music.aria.data.catalog.metadata.AppleExploreGenrePolicy.matches("death metal", "Death Metal"))
    }
}
