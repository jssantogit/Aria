package com.music.aria.ui.screens

import com.music.aria.playback.CanonicalCollectionIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CanonicalCatalogMenuActionsTest {
    @Test fun unsupportedCommandsNeverBecomeNoOpActions() {
        val actions = catalogCollectionPlaybackActions { command ->
            if (command == CollectionMenuCommand.QUEUE) ({}) else null
        }
        assertNull(actions.play)
        assertNull(actions.shuffle)
        assertNull(actions.playNext)
        actions.queue?.invoke()
    }

    @Test fun shuffleAndQueueUseTheirExactCollectionIntent() {
        val calls = mutableListOf<Pair<CanonicalCollectionIntent, Boolean>>()
        val actions = catalogCollectionPlaybackActions { command ->
            { calls.add(command.intent to command.shuffle) }
        }
        actions.shuffle?.invoke()
        actions.playNext?.invoke()
        actions.queue?.invoke()
        assertEquals(listOf(
            CanonicalCollectionIntent.PLAY_NOW to true,
            CanonicalCollectionIntent.ADD_NEXT to false,
            CanonicalCollectionIntent.ADD_TO_QUEUE to false,
        ), calls)
    }

    @Test fun shareOmitsMissingSourceAndBlankCredit() {
        assertEquals("Album", catalogShareText("Album", "", null))
        assertEquals("Album — Artist\nhttps://musicbrainz.org/release/id",
            catalogShareText("Album", "Artist", "https://musicbrainz.org/release/id"))
    }

    @Test fun sourceLinkRequiresAdmittedUrlAndCurrentHostAtTapTime() {
        val calls = mutableListOf<String>()
        var current = true
        val url = "https://musicbrainz.org/recording/id"
        assertNull(catalogSourceViewAction(null, { true }, { calls.add("dismiss") }) { calls.add(it) })
        val action = requireNotNull(catalogSourceViewAction(url, { current }, { calls.add("dismiss") }) {
            calls.add(it)
        })
        current = false
        action()
        assertEquals(emptyList<String>(), calls)
        current = true
        action()
        assertEquals(listOf("dismiss", url), calls)
    }

    @Test fun unavailableExternalHandlerDoesNotCrashTheMenu() {
        var dismissed = false
        val action = requireNotNull(catalogSourceViewAction("https://listenbrainz.org/playlist/id",
            { true }, { dismissed = true }) { error("No handler") })
        action()
        assertEquals(true, dismissed)
    }
}
