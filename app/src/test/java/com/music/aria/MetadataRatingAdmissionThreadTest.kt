package com.music.aria

import com.music.aria.ui.screens.writeMetadataRatingAfterAdmission
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MetadataRatingAdmissionThreadTest {
    @Test fun revalidateOnOwnerThreadBeforeBothWrites() = runBlocking {
        val ownerThread = java.util.concurrent.atomic.AtomicReference<Thread>()
        Executors.newSingleThreadExecutor { task -> Thread(task,"rating-owner").also { ownerThread.set(it) } }.asCoroutineDispatcher().use { owner ->
            var checks = 0
            var writes = 0
            val saved = writeMetadataRatingAfterAdmission(
                isCurrent = { assertSame(ownerThread.get(),Thread.currentThread()); checks++; true },
                persistLabel = { assertNotSame(ownerThread.get(),Thread.currentThread()); true },
                writeRating = { assertNotSame(ownerThread.get(),Thread.currentThread()); writes++ },
                admissionDispatcher = owner)
            assertTrue(saved)
            assertEquals(2,checks)
            assertEquals(1,writes)
        }
    }
    @Test fun revocationAfterLabelPreventsRatingWrite() = runBlocking {
        val ownerThread = java.util.concurrent.atomic.AtomicReference<Thread>()
        Executors.newSingleThreadExecutor { task -> Thread(task,"rating-owner").also { ownerThread.set(it) } }.asCoroutineDispatcher().use { owner ->
            var checks = 0
            var writes = 0
            val saved = writeMetadataRatingAfterAdmission(
                isCurrent = { assertSame(ownerThread.get(),Thread.currentThread()); ++checks == 1 },
                persistLabel = { true },
                writeRating = { writes++ },
                admissionDispatcher = owner)
            assertFalse(saved)
            assertEquals(2,checks)
            assertEquals(0,writes)
        }
    }
}
