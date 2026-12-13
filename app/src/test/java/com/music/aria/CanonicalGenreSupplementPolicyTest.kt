package com.music.aria.ui

import com.music.aria.data.model.CatalogShelfRole
import com.music.aria.data.model.HomeShelf
import com.music.aria.data.model.ShelfItem
import com.music.aria.data.model.UiState
import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class CanonicalGenreSupplementPolicyTest {
    private val apple = BuiltInProviderKeys.ITUNES
    private val mb = BuiltInProviderKeys.MUSICBRAINZ

    @Test fun supportedApplePrimaryGenreLoadsIndependentMusicBrainzTagFacts() {
        assertTrue(shouldSupplementAppleGenre("metal", listOf(apple, mb), UiState.Loading))
        assertTrue(shouldSupplementAppleGenre("metal", listOf(apple, mb), null))
    }

    @Test fun noSupplementForUnsupportedAppleTagsOrDisabledMusicBrainz() {
        assertTrue(shouldSupplementAppleGenre("death metal", listOf(apple, mb), UiState.Loading))
        assertFalse(shouldSupplementAppleGenre("death metal", listOf(apple, mb), UiState.Success(emptyList())))
        assertFalse(shouldSupplementAppleGenre("soul jazz", listOf(apple, mb), UiState.Loading))
        assertFalse(shouldSupplementAppleGenre("metal", listOf(apple), UiState.Loading))
        assertFalse(shouldSupplementAppleGenre("metal", listOf(mb, apple), UiState.Loading))
        assertFalse(shouldSupplementAppleGenre("invented tag", listOf(apple, mb), UiState.Loading))
    }

    @Test fun completedAppleMissRoutesToFullFallbackInsteadOfDuplicateSupplement() {
        assertFalse(shouldSupplementAppleGenre(
            "metal", listOf(apple, mb), UiState.Success(emptyList()),
        ))
        assertFalse(shouldSupplementAppleGenre(
            "metal", listOf(apple, mb), UiState.Error("Unavailable"),
        ))
    }

    @Test fun discogsAndAmsCanBothReceiveIndependentCommunitySupplement() {
        val discogs = BuiltInProviderKeys.DISCOGS
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        assertTrue(shouldSupplementCanonicalGenre("jazz", listOf(discogs, mb), null,
            null, UiState.Loading, null))
        assertTrue(shouldSupplementCanonicalGenre("jazz", listOf(ams, mb), null,
            null, null, UiState.Loading))
        assertFalse(shouldSupplementCanonicalGenre("jazz", listOf(discogs, mb), "jazz",
            null, UiState.Loading, null))
        assertFalse(shouldSupplementCanonicalGenre("jazz", listOf(discogs), null,
            null, UiState.Loading, null))
    }

    @Test fun settledMissAndNativeRouteDoNotTriggerDuplicateOrUnprovedCrosswalk() {
        val discogs = BuiltInProviderKeys.DISCOGS
        assertFalse(shouldSupplementCanonicalGenre("jazz", listOf(discogs, mb), null,
            null, UiState.Success(emptyList()), null))
        assertFalse(shouldSupplementCanonicalGenre("discogs-native:style:soul jazz",
            listOf(discogs, mb), null, null, UiState.Loading, null))
        assertFalse(shouldSupplementCanonicalGenre("jazz", listOf(mb, discogs), null,
            null, UiState.Loading, null))
        assertTrue(shouldSupplementCanonicalGenre("jazz", listOf(discogs, apple, mb), null,
            UiState.Loading, UiState.Error("Unavailable"), null))
    }

    @Test fun emptyShelfPlaceholdersDoNotCompeteWithFullMusicBrainzFallback() {
        val discogs = BuiltInProviderKeys.DISCOGS
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val miss = UiState.Success(listOf(com.music.aria.data.model.HomeShelf("Álbuns", emptyList())))
        assertFalse(shouldSupplementCanonicalGenre("jazz", listOf(discogs, mb), null,
            null, miss, null))
        assertFalse(shouldSupplementCanonicalGenre("jazz", listOf(ams, mb), null,
            null, null, miss))
    }

    @Test fun wrongSurfaceDoesNotStartSupplementAlongsideFullMusicBrainzFallback() {
        val discogs = BuiltInProviderKeys.DISCOGS
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val wrong = UiState.Success(listOf(HomeShelf(
            "Home releases", listOf(ShelfItem("Album", "Artist", null, null, "native:album:1")),
            catalogRole = CatalogShelfRole.HOME_RELEASES,
        )))
        val valid = UiState.Success(wrong.data.map { it.copy(catalogRole = CatalogShelfRole.GENRE_RELEASES) })
        assertFalse(shouldSupplementCanonicalGenre("jazz", listOf(discogs, mb), null,
            null, wrong, null))
        assertFalse(shouldSupplementCanonicalGenre("jazz", listOf(ams, mb), null,
            null, null, wrong))
        assertFalse(shouldSupplementCanonicalGenre("jazz", listOf(discogs, ams, mb), null,
            null, wrong, wrong))
        assertTrue(shouldSupplementCanonicalGenre("jazz", listOf(discogs, ams, mb), null,
            null, wrong, valid))
        assertTrue(shouldSupplementCanonicalGenre("jazz", listOf(discogs, mb), null,
            null, valid, null))
    }

    @Test fun signedIndexSupplementRequiresBothProvidersAndARealSharedAmsLanding() {
        val ams = BuiltInProviderKeys.APPLE_MUSIC_WEB
        val valid = UiState.Success(listOf(HomeShelf("Lançamentos",
            listOf(ShelfItem("Album", "Artist", null, null, "apple_music_web:br:album:1")),
            catalogRole = CatalogShelfRole.GENRE_RELEASES)))
        assertTrue(shouldSupplementAmsWithSignedIndex("death metal", listOf(ams, mb), valid))
        assertFalse(shouldSupplementAmsWithSignedIndex("death metal", listOf(ams), valid))
        assertFalse(shouldSupplementAmsWithSignedIndex("death metal", listOf(mb, ams), valid))
        assertFalse(shouldSupplementAmsWithSignedIndex("death metal", listOf(ams, mb), UiState.Loading))
        assertFalse(shouldSupplementAmsWithSignedIndex("death metal", listOf(ams, mb),
            UiState.Success(emptyList())))
        assertFalse(shouldSupplementAmsWithSignedIndex("death metal", listOf(ams, mb),
            UiState.Success(valid.data.map { it.copy(catalogRole = CatalogShelfRole.HOME_RELEASES) })))
        assertFalse(shouldSupplementAmsWithSignedIndex("ams-native:123", listOf(ams, mb), valid))
    }

    @Test fun incompleteSupplementRetriesWithoutExtendingCompleteCacheLifetime() {
        assertTrue(canonicalGenreSupplementFresh(29_999L,0L,false))
        assertFalse(canonicalGenreSupplementFresh(30_000L,0L,false))
        assertTrue(canonicalGenreSupplementFresh(30_000L,0L,true))
        assertFalse(canonicalGenreSupplementFresh(21_600_000L,0L,true))
        assertFalse(canonicalGenreSupplementFresh(1L,2L,true))
    }

}
