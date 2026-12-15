package com.music.aria.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class A4AcquiredDocumentObservationTest {
    @Test fun missingTimestampOrSizeNeverProducesAnEnrichmentFingerprint() {
        assertNull(acquiredDocumentObservation(0,100))
        assertNull(acquiredDocumentObservation(999,100))
        assertNull(acquiredDocumentObservation(1000,0))
        assertNull(acquiredDocumentObservation(1000,-1))
    }

    @Test fun metadataMustRemainStableAcrossTheRead() {
        val original = acquiredDocumentObservation(1234567,8192)
        assertEquals(original,stableAcquiredDocumentObservation(original,original))
        assertEquals(1234L,original?.modifiedSeconds)
        assertNull(stableAcquiredDocumentObservation(original,acquiredDocumentObservation(1234568,8192)))
        assertNull(stableAcquiredDocumentObservation(original,acquiredDocumentObservation(1234567,8193)))
        assertNull(stableAcquiredDocumentObservation(original,null))
        assertNull(stableAcquiredDocumentObservation(null,original))
    }
}
