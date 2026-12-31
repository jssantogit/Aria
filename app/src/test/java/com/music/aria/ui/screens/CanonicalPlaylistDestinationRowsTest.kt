package com.music.aria.ui.screens

import com.music.aria.data.listening.SavedCanonicalStaticPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalPlaylistDestinationRowsTest {
    private val first = SavedCanonicalStaticPlaylist("one", "Daily Mix", listOf("r1"))
    private val second = SavedCanonicalStaticPlaylist("two", "Daily Mix", listOf("r2"))
    private val third = SavedCanonicalStaticPlaylist("three", "Favorites", emptyList())
    private val playlists = listOf(first, second, third)

    @Test fun searchPreservesOrderAndExactDestinationIdentity() {
        assertEquals(listOf(first, second), filterCanonicalPlaylistDestinations(playlists, "  MIX "))
        assertEquals(playlists, filterCanonicalPlaylistDestinations(playlists, ""))
        assertEquals(emptyList<SavedCanonicalStaticPlaylist>(), filterCanonicalPlaylistDestinations(playlists, "missing"))
    }

    @Test fun confirmationRequiresDestinationStillPresent() {
        assertFalse(canonicalPlaylistDestinationAvailable(null, "one"))
        assertFalse(canonicalPlaylistDestinationAvailable(playlists, null))
        assertFalse(canonicalPlaylistDestinationAvailable(listOf(second), "one"))
        assertTrue(canonicalPlaylistDestinationAvailable(playlists, "two"))
    }
}
