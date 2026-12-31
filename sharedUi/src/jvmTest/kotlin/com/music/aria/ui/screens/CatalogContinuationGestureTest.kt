package com.music.aria.ui.screens

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CatalogContinuationGestureTest {
    @Test fun onlyForwardUserGestureAtEndCanContinue() {
        assertTrue(catalogForwardEndDrag(-1f,true,true,true,false))
        assertFalse(catalogForwardEndDrag(0f,true,true,true,false))
        assertFalse(catalogForwardEndDrag(1f,true,true,true,false))
        assertFalse(catalogForwardEndDrag(-1f,false,true,true,false))
        assertFalse(catalogForwardEndDrag(-1f,true,false,true,false))
        assertFalse(catalogForwardEndDrag(-1f,true,true,false,false))
        assertFalse(catalogForwardEndDrag(-1f,true,true,true,true))
    }
}
