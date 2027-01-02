package com.music.aria.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfHeadingTest {
    @Test fun chevronMirrorsAndKeepsItsRoundedCapInsideTheBounds() {
        assertEquals(8.5f, shelfChevronTipX(10f, 3f, false), 0.001f)
        assertEquals(1.5f, shelfChevronTipX(10f, 3f, true), 0.001f)
    }

    @Test fun suppressOnlyRedundantSupportingText() {
        assertEquals("", shelfSupportingText("Álbuns essenciais", "  ÁLBUNS  ESSENCIAIS "))
        assertEquals("", shelfSupportingText("Recentes", " "))
        assertEquals("Ao vivo", shelfSupportingText("Álbuns", " Ao vivo "))
        assertEquals("Rock alternativo", shelfSupportingText("Rock", "Rock alternativo"))
    }
}
