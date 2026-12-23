package com.music.aria.ui.screens

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalRatingEditorTest {
    @Test fun staleEntityCannotPersistRating() = runBlocking {
        var writes = 0
        assertFalse(persistAdmittedRating({ false }, { writes++; true }))
        assertEquals(0, writes)
        assertTrue(persistAdmittedRating({ true }, { writes++; true }))
        assertEquals(1, writes)
    }

    @Test fun failureIsReportedWithoutClaimingSuccess() = runBlocking {
        var failures = 0
        assertFalse(persistAdmittedRating({ true }, { error("write failed") }, { failures++ }))
        assertEquals(1, failures)
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNotConvertedToDeniedSave() = runBlocking {
        persistAdmittedRating({ true }, { throw CancellationException("closed") })
        Unit
    }
}
