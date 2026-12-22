package com.music.aria.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalContextActionsTest {
    @Test fun capabilitiesAreOrderedAndMissingActionsNeverAppear() {
        val actions = contextualActions(
            ContextualActionId.EDIT_RATING to {},
            ContextualActionId.ADD_TO_QUEUE to null,
            ContextualActionId.PLAY_NEXT to {},
            ContextualActionId.ADD_TO_PLAYLIST to {},
        )
        assertEquals(listOf(ContextualActionId.PLAY_NEXT,
            ContextualActionId.ADD_TO_PLAYLIST, ContextualActionId.EDIT_RATING),
            actions.map { it.id })
    }

    @Test fun noCapabilitiesProduceNoRows() {
        assertTrue(contextualActions(ContextualActionId.PLAY to null).isEmpty())
    }

    @Test fun executesOnlyTheSelectedContextualCallback() {
        val called = mutableListOf<String>()
        val actions = contextualActions(
            ContextualActionId.REMOVE_TRACK to { called.add("remove"); Unit },
            ContextualActionId.PLAY_NEXT to { called.add("next"); Unit },
        )
        assertTrue(called.isEmpty())
        actions.first().execute()
        assertEquals(listOf("next"), called)
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicateSemanticActionsAreRejected() {
        contextualActions(ContextualActionId.PLAY to {},
            ContextualActionId.PLAY to {})
    }
}
