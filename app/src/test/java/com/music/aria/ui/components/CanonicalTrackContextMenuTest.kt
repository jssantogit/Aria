package com.music.aria.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalTrackContextMenuTest {
    private fun List<TrackMenuEntry>.ids() = filterIsInstance<TrackMenuEntry.Action>().map { it.id }

    @Test fun metadataOnlyTrackDoesNotInventQueueOrAlbumNavigation() {
        val entries = catalogTrackMenuEntries(onEditRating = {}, onAddToPlaylist = {})
        assertEquals(listOf(ContextualActionId.ADD_TO_PLAYLIST, ContextualActionId.EDIT_RATING), entries.ids())
    }

    @Test fun verifiedCatalogTrackReceivesTheSameSemanticActionsAsLibraryTrack() {
        val catalog = catalogTrackMenuEntries(onPlayNext = {}, onAddToQueue = {}, onAddToPlaylist = {})
        val library = trackMenuEntries(
            ContextualActionId.PLAY_NEXT to {},
            ContextualActionId.ADD_TO_QUEUE to {},
            ContextualActionId.ADD_TO_PLAYLIST to {},
        )
        assertEquals(library.ids(), catalog.ids())
    }

    @Test fun navigationAndSourceAreSeparateCapabilities() {
        val calls = mutableListOf<String>()
        val entries = catalogTrackMenuEntries(
            onOpen = { calls.add("album") }, openAlbum = true,
            onViewSource = { calls.add("source") }, sourceLabel = "Abrir no Discogs",
        ).filterIsInstance<TrackMenuEntry.Action>()
        assertEquals(listOf(ContextualActionId.OPEN_ALBUM, ContextualActionId.VIEW_MUSICBRAINZ),
            entries.map { it.id })
        assertTrue(calls.isEmpty())
        entries.last().execute()
        assertEquals(listOf("source"), calls)
    }
}
