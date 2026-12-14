package com.music.aria.ui

import com.music.aria.data.providers.BuiltInProviderKeys
import org.junit.Assert.*
import org.junit.Test

class ContextualPlaylistGenreQueryTest {
    @Test fun canonicalSubgenresAreNotLimitedToMainGenres() {
        assertEquals("death metal", contextualPlaylistGenreQuery("death metal", emptyList(), emptyList()))
        assertEquals("rnb", contextualPlaylistGenreQuery("rnb", emptyList(), emptyList()))
    }

    @Test fun nativeGenreUsesCurrentLabelNeverOpaqueRouteId() {
        val route = CanonicalExploreGenre("ams-native:123", "Soul Jazz")
        val providers = listOf(BuiltInProviderKeys.APPLE_MUSIC_WEB)
        assertEquals("soul jazz", contextualPlaylistGenreQuery(route.tag, listOf(route), providers))
        assertNull(contextualPlaylistGenreQuery(route.tag, emptyList(), providers))
        assertNull(contextualPlaylistGenreQuery(route.tag, listOf(route), emptyList()))
        assertNull(contextualPlaylistGenreQuery("unverified", listOf(route), providers))
    }
}
