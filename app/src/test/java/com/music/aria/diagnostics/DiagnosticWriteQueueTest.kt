package com.music.aria.diagnostics

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticWriteQueueTest {

    @Test fun burstRejectionsKeepFlushWatermarkAndReportPressure() {
        val queue = DiagnosticWriteQueue(queueCapacity = 1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            assertTrue(queue.offer { entered.countDown(); release.await(10, TimeUnit.SECONDS) })
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertTrue(queue.offer {})
            repeat(25_000) { assertFalse(queue.offer { error("rejected") }) }
            assertEquals(25_002L, queue.offeredWrites)
            assertEquals(25_000L, queue.droppedWrites)
            assertEquals(1L, queue.peakObservedQueueDepth)
            assertFalse(queue.awaitWritesIssuedBeforeCall(1L))
            release.countDown()
            assertTrue(queue.awaitWritesIssuedBeforeCall(2_000L))
            assertEquals(0, queue.observedQueueDepth)
        } finally { release.countDown() }
    }


    @Test
    fun `flush does not skip earlier accepted writes when a later write is rejected`() {
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondFinished = CountDownLatch(1)
        val queue = DiagnosticWriteQueue(queueCapacity = 1)

        assertTrue(
            queue.offer {
                firstStarted.countDown()
                releaseFirst.await(2, TimeUnit.SECONDS)
            },
        )
        assertTrue(firstStarted.await(2, TimeUnit.SECONDS))

        assertTrue(queue.offer { secondFinished.countDown() })
        assertFalse(queue.offer { error("rejected write must never run") })
        assertEquals(1L, queue.droppedWrites)

        assertFalse(queue.awaitWritesIssuedBeforeCall(timeoutMillis = 25L))

        releaseFirst.countDown()

        assertTrue(queue.awaitWritesIssuedBeforeCall(timeoutMillis = 2_000L))
        assertTrue(secondFinished.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun `control operation is serialized and guaranteed when data queue is saturated`() {
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val controlFinished = CountDownLatch(1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        val queue = DiagnosticWriteQueue(queueCapacity = 1)

        assertTrue(
            queue.offer {
                firstStarted.countDown()
                releaseFirst.await(2, TimeUnit.SECONDS)
                order += "first"
            },
        )
        assertTrue(firstStarted.await(2, TimeUnit.SECONDS))

        assertTrue(queue.offer { order += "second" })
        assertFalse(queue.offer { order += "rejected" })

        val controlThread = Thread {
            queue.runControl {
                order += "control"
                controlFinished.countDown()
            }
        }
        controlThread.start()

        assertFalse(controlFinished.await(25, TimeUnit.MILLISECONDS))
        releaseFirst.countDown()

        controlThread.join(2_000L)
        assertFalse("control caller must finish", controlThread.isAlive)
        assertTrue(controlFinished.await(2, TimeUnit.SECONDS))
        assertEquals(listOf("first", "second", "control"), order.toList())
        assertEquals(1L, queue.droppedWrites)
    }
}
