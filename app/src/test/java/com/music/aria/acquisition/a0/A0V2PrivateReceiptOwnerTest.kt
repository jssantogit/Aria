package com.music.aria.acquisition.a0

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class A0V2PrivateReceiptOwnerTest {
    @get:Rule val temp=TemporaryFolder()
    private val bytes=ByteArray(128*1024) { (it%251).toByte() }
    private fun owner()=checkNotNull(A0V2PrivateReceiptOwner.create(temp.root.canonicalFile))

    @Test fun freshOwnerStagesOnceAndExcludesCleanupUntilLeaseReleased() {
        val owner=owner()
        assertTrue(owner.stage(bytes.inputStream(),bytes.size.toLong()))
        assertFalse(owner.stage(bytes.inputStream(),bytes.size.toLong()))
        val lease=checkNotNull(owner.acquire())
        assertNull(owner.acquire())
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.BUSY,owner.discard())
        assertEquals(A0V2ReceiptIntegrity.Status.MATCH,
            A0V2ReceiptIntegrity.verify(lease.receipt,lease.directory))
        lease.close()
        lease.close()
        assertEquals(A0V2PrivateReceiptOwner.State.RETIRED,owner.status)
        assertNull(owner.acquire())
        assertNull(lease.pin())
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.DISCARDED,owner.discard())
        assertFalse(lease.directory.exists())
        assertNull(owner.acquire())
    }

    @Test fun closingLeaseDoesNotReleasePinnedWork() {
        val owner=owner()
        assertTrue(owner.stage(bytes.inputStream(),bytes.size.toLong()))
        val lease=checkNotNull(owner.acquire())
        val pin=checkNotNull(lease.pin())
        assertNull(lease.pin())
        lease.close()
        assertNull(lease.pin())
        assertNull(owner.acquire())
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.BUSY,owner.discard())
        assertTrue(lease.receipt.file.exists())
        pin.close()
        pin.close()
        assertEquals(A0V2PrivateReceiptOwner.State.RETIRED,owner.status)
        assertNull(owner.acquire())
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.DISCARDED,owner.discard())
    }

    @Test fun workerTimeoutKeepsClosedLeasePinnedUntilNativeWorkReturns() {
        val owner=owner()
        assertTrue(owner.stage(bytes.inputStream(),bytes.size.toLong()))
        val lease=checkNotNull(owner.acquire())
        val worker=A0V2BoundedLocalWorker()
        val entered=java.util.concurrent.CountDownLatch(1)
        val release=java.util.concurrent.CountDownLatch(1)
        val ticket=checkNotNull(worker.submitOwned(lease) {
            entered.countDown()
            check(release.await(10,java.util.concurrent.TimeUnit.SECONDS))
        })
        try {
            assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(A0V2BoundedLocalWorker.Outcome.DRAINING,ticket.await(10))
            lease.close()
            assertEquals(A0V2PrivateReceiptOwner.Cleanup.BUSY,owner.discard())
            assertTrue(lease.receipt.file.exists())
            assertNull(owner.acquire())
            release.countDown()
            assertEquals(A0V2BoundedLocalWorker.Outcome.CANCELLED,ticket.await(5_000))
            assertEquals(A0V2PrivateReceiptOwner.Cleanup.DISCARDED,owner.discard())
        } finally {
            release.countDown()
            worker.close()
            ticket.await(5_000)
            lease.close()
            owner.discard()
        }
    }

    @Test fun refusedWorkDoesNotLeakLeasePin() {
        val owner=owner()
        assertTrue(owner.stage(bytes.inputStream(),bytes.size.toLong()))
        val lease=checkNotNull(owner.acquire())
        val worker=A0V2BoundedLocalWorker()
        worker.close()
        assertNull(worker.submitOwned(lease) {})
        lease.close()
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.DISCARDED,owner.discard())
    }

    @Test fun ownersDoNotShareDirectoriesOrReceipts() {
        val first=owner()
        val second=owner()
        assertTrue(first.stage(bytes.inputStream(),bytes.size.toLong()))
        assertTrue(second.stage(bytes.inputStream(),bytes.size.toLong()))
        val a=checkNotNull(first.acquire())
        val b=checkNotNull(second.acquire())
        assertNotEquals(a.directory,b.directory)
        a.close()
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.DISCARDED,first.discard())
        assertTrue(b.receipt.file.exists())
        b.close()
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.DISCARDED,second.discard())
    }

    @Test fun unknownChildrenAreNeverRecursivelyRemoved() {
        val owner=owner()
        assertTrue(owner.stage(bytes.inputStream(),bytes.size.toLong()))
        val lease=checkNotNull(owner.acquire())
        val unknown=java.io.File(lease.directory,"unrelated").apply { writeText("preserve") }
        lease.close()
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.FAILED,owner.discard())
        assertTrue(unknown.exists())
        assertTrue(lease.receipt.file.exists())
        assertNull(owner.acquire())
    }

    @Test fun substitutedDirectoryIsNotAdoptedOrDeleted() {
        val owner=owner()
        assertTrue(owner.stage(bytes.inputStream(),bytes.size.toLong()))
        val lease=checkNotNull(owner.acquire())
        val root=lease.directory.toPath()
        lease.close()
        val original=root.resolveSibling("original-owned")
        Files.move(root,original)
        Files.createDirectory(root)
        val unrelated=Files.write(root.resolve("unrelated"),byteArrayOf(1))
        assertNull(owner.acquire())
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.FAILED,owner.discard())
        assertTrue(Files.exists(unrelated))
        assertTrue(Files.exists(original.resolve(lease.receipt.file.name)))
    }

    @Test fun replacementAtSameFileNameIsNotDeletedEvenWithIdenticalBytes() {
        val owner=owner()
        assertTrue(owner.stage(bytes.inputStream(),bytes.size.toLong()))
        val lease=checkNotNull(owner.acquire())
        val path=lease.receipt.file.toPath()
        val original=path.resolveSibling("original")
        Files.move(path,original)
        Files.write(path,bytes)
        assertFalse(lease.isOpen)
        assertNull(lease.pin())
        lease.close()
        // Move original away so the cleanup check cannot rely on an
        // extra directory entry to detect the substituted receipt.
        Files.move(original,temp.root.toPath().resolve("original-bytes"))
        assertNull(owner.acquire())
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.FAILED,owner.discard())
        assertTrue(Files.exists(path))
        assertArrayEquals(bytes,Files.readAllBytes(path))
    }

    @Test fun cleanupAndSecondStagingAreBlockedWhileStreamIsActive() {
        val owner=owner()
        val entered=java.util.concurrent.CountDownLatch(1)
        val release=java.util.concurrent.CountDownLatch(1)
        val pool=java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val source=object:java.io.ByteArrayInputStream(bytes) {
                override fun read(buffer:ByteArray,offset:Int,length:Int):Int {
                    entered.countDown()
                    check(release.await(10,java.util.concurrent.TimeUnit.SECONDS))
                    return super.read(buffer,offset,length)
                }
            }
            val staging=pool.submit(java.util.concurrent.Callable {
                owner.stage(source,bytes.size.toLong())
            })
            assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(A0V2PrivateReceiptOwner.State.STAGING,owner.status)
            assertEquals(A0V2PrivateReceiptOwner.Cleanup.BUSY,owner.discard())
            assertFalse(owner.stage(bytes.inputStream(),bytes.size.toLong()))
            assertNull(owner.acquire())
            release.countDown()
            assertTrue(staging.get(10,java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(A0V2PrivateReceiptOwner.State.SEALED,owner.status)
            assertEquals(A0V2PrivateReceiptOwner.Cleanup.DISCARDED,owner.discard())
        } finally {
            release.countDown()
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(15,java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    @Test fun symlinkReplacingReceiptIsNeverFollowedOrDeleted() {
        val owner=owner()
        assertTrue(owner.stage(bytes.inputStream(),bytes.size.toLong()))
        val lease=checkNotNull(owner.acquire())
        val outside=Files.write(temp.root.toPath().resolve("outside"),bytes)
        val path=lease.receipt.file.toPath()
        Files.delete(path)
        Files.createSymbolicLink(path,outside)
        assertNull(lease.pin())
        lease.close()
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.FAILED,owner.discard())
        assertTrue(Files.isSymbolicLink(path))
        assertArrayEquals(bytes,Files.readAllBytes(outside))
        Files.delete(path)
    }

    @Test fun failedStagingCannotYieldLease() {
        val owner=owner()
        assertFalse(owner.stage(bytes.copyOf(50).inputStream(),bytes.size.toLong()))
        assertNull(owner.acquire())
        assertEquals(A0V2PrivateReceiptOwner.Cleanup.DISCARDED,owner.discard())
    }

    @Test fun symlinkedCacheIsRejectedBeforeCreatingChild() {
        val actual=temp.newFolder("actual")
        val link=Files.createSymbolicLink(temp.root.toPath().resolve("redirect"),actual.toPath())
        assertNull(A0V2PrivateReceiptOwner.create(link.toFile()))
        assertTrue(actual.listFiles().orEmpty().isEmpty())
        Files.delete(link)
    }
}
