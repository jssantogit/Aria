package com.music.aria.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class CanonicalDownloadMenuRowTest {
    @Test fun unexpandedCollectionCannotClaimItIsSaved() {
        assertEquals(DownloadMenuStatus.Available, collectionDownloadMenuStatus(false, emptySet(), setOf("a")))
    }

    @Test fun onlyAllKnownSavedTracksMarkCollectionSaved() {
        val tracks = setOf("a", "b")
        assertEquals(DownloadMenuStatus.Available, collectionDownloadMenuStatus(false, tracks, setOf("a", "other")))
        assertEquals(DownloadMenuStatus.Saved, collectionDownloadMenuStatus(false, tracks, setOf("a", "b", "other")))
    }

    @Test fun waitingTakesPrecedenceOverSavedState() {
        assertEquals(DownloadMenuStatus.Waiting, collectionDownloadMenuStatus(true, setOf("a"), setOf("a")))
    }
}
