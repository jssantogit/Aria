package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

class A0V2ReceiptIntegrityTest {
    private fun fixture(check:(File,A0VerifiedByteStager.Receipt)->Unit) {
        val root=Files.createTempDirectory("aria-receipt-").toRealPath().toFile()
        try {
            val bytes=ByteArray(128*1024) { (it%251).toByte() }
            val receipt=bytes.inputStream().use {
                A0VerifiedByteStager.stageObserved(it,root,bytes.size.toLong())
            }
            check(root,receipt)
        } finally { root.deleteRecursively() }
    }
    @Test fun sameLengthAndRestoredTimestampDoNotHideChangedBytes()=fixture { root,receipt ->
        assertEquals(A0V2ReceiptIntegrity.Status.MATCH,A0V2ReceiptIntegrity.verify(receipt,root))
        val stamp=Files.getLastModifiedTime(receipt.file.toPath())
        RandomAccessFile(receipt.file,"rw").use { it.seek(65536); it.writeByte(255) }
        Files.setLastModifiedTime(receipt.file.toPath(),stamp)
        assertEquals(receipt.byteCount,receipt.file.length())
        assertEquals(stamp,Files.getLastModifiedTime(receipt.file.toPath()))
        assertEquals(A0V2ReceiptIntegrity.Status.CHANGED,A0V2ReceiptIntegrity.verify(receipt,root))
    }
    @Test fun invalidRootSymlinkAndCancellationNeverMatch()=fixture { root,receipt ->
        assertEquals(A0V2ReceiptIntegrity.Status.INVALID_SOURCE,
            A0V2ReceiptIntegrity.verify(receipt,root.parentFile))
        val target=File(root,"original")
        Files.move(receipt.file.toPath(),target.toPath())
        Files.createSymbolicLink(receipt.file.toPath(),target.toPath())
        assertEquals(A0V2ReceiptIntegrity.Status.INVALID_SOURCE,A0V2ReceiptIntegrity.verify(receipt,root))
        assertEquals(A0V2ReceiptIntegrity.Status.CANCELLED,A0V2ReceiptIntegrity.verify(receipt,root){true})
    }
    @Test fun lexicalParentSegmentsCannotRedirectNativeReaders()=fixture { root,receipt ->
        val outside=Files.createTempDirectory("aria-receipt-other-").toRealPath()
        try {
            val child=Files.createDirectory(outside.resolve("child"))
            val link=Files.createSymbolicLink(root.toPath().resolve("redirect"),child)
            val different=outside.resolve(receipt.file.name)
            Files.write(different,ByteArray(receipt.byteCount.toInt()) { 42 })
            val redirected=link.resolve("..").resolve(receipt.file.name)
            assertEquals(receipt.file.toPath(),redirected.normalize())
            assertEquals(different,redirected.toRealPath())
            val result=A0V2ReceiptIntegrity.inspect(receipt.copy(file=redirected.toFile()),root)
            assertEquals(A0V2ReceiptIntegrity.Status.INVALID_SOURCE,result.status)
            assertEquals(A0V2ReceiptIntegrity.Detail.INVALID_PATH,result.detail)
            val nonCanonicalRoot=File(root,".")
            assertEquals(A0V2ReceiptIntegrity.Status.INVALID_SOURCE,
                A0V2ReceiptIntegrity.verify(receipt,nonCanonicalRoot))
            assertEquals(A0V2ReceiptIntegrity.Status.MATCH,A0V2ReceiptIntegrity.verify(receipt,root))
            Files.delete(link)
        } finally { outside.toFile().deleteRecursively() }
    }

    @Test fun forgedLengthDigestAndMidReadCancellationAreRejected()=fixture { root,receipt ->
        assertEquals(A0V2ReceiptIntegrity.Status.CHANGED,
            A0V2ReceiptIntegrity.verify(receipt.copy(byteCount=receipt.byteCount+1),root))
        assertEquals(A0V2ReceiptIntegrity.Status.CHANGED,
            A0V2ReceiptIntegrity.verify(receipt.copy(sha256Hex="0".repeat(64)),root))
        var polls=0
        assertEquals(A0V2ReceiptIntegrity.Status.CANCELLED,
            A0V2ReceiptIntegrity.verify(receipt,root){++polls>=3})
    }
}
