package com.music.aria.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfHeadingTest {
    @Test fun noActionWithoutDestination() {
        for (chevron in listOf(true, false)) {
            assertEquals(ShelfHeadingAction.NONE, shelfHeadingAction(chevron, false))
        }
    }

    @Test fun expansionAndTextActionStayExclusive() {
        assertEquals(ShelfHeadingAction.EXPAND, shelfHeadingAction(true, true))
        assertEquals(ShelfHeadingAction.SHOW_ALL, shelfHeadingAction(false, true))
    }

    @Test fun suppressOnlyRedundantSupportingText() {
        assertEquals("", shelfSupportingText("Álbuns essenciais", "  ÁLBUNS  ESSENCIAIS "))
        assertEquals("", shelfSupportingText("Recentes", " "))
        assertEquals("Ao vivo", shelfSupportingText("Álbuns", " Ao vivo "))
        assertEquals("Rock alternativo", shelfSupportingText("Rock", "Rock alternativo"))
    }
}
