package com.music.aria.download

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class A4PublishedAudioReceiptTest {
    private fun ledger()=A3AcquisitionLedger(object:A3AcquisitionLedger.Store {
        private var value:String?=null
        override fun read()=value
        override fun commit(raw:String):Boolean { value=raw;return true }
    })
    private val uri="content://media/external/audio/media/42"
    private val bytes=byteArrayOf(1,2,3,4)
    private val hash=MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun publish(ledger:A3AcquisitionLedger,digest:String?=hash):A3AcquisitionLedger.Entry {
        val id=UUID.randomUUID().toString()
        ledger.create(id)
        ledger.advance(id,A3AcquisitionLedger.Phase.SEARCHING)
        ledger.advance(id,A3AcquisitionLedger.Phase.AWAITING_SELECTION)
        ledger.advance(id,A3AcquisitionLedger.Phase.SELECTED)
        ledger.advance(id,A3AcquisitionLedger.Phase.TRANSFERRING)
        ledger.advance(id,A3AcquisitionLedger.Phase.STAGED)
        ledger.advance(id,A3AcquisitionLedger.Phase.PUBLISHING)
        return ledger.available(id,uri,bytes.size.toLong(),digest)
    }

    @Test fun requiresExactDurableBytesAndUri()=runBlocking {
        val l=ledger()
        val e=publish(l)
        val token=A4PublishedAudioReceipt.verify(l,e) { requested ->
            assertEquals(uri,requested)
            ByteArrayInputStream(bytes)
        }
        assertNotNull(token)
        assertTrue(token!!.stillMatches(l))
        assertNull(A4PublishedAudioReceipt.verify(l,e) { ByteArrayInputStream(byteArrayOf(4,3,2,1)) })
        assertNull(A4PublishedAudioReceipt.verify(l,e) { ByteArrayInputStream(bytes.copyOf(3)) })
        assertNull(A4PublishedAudioReceipt.verify(l,e) { ByteArrayInputStream(bytes.copyOf(5)) })
        assertNull(A4PublishedAudioReceipt.verify(l,e.copy(contentUri="content://wrong/file")) {
            fail("Forged receipt must not open a URI");null
        })
    }

    @Test fun aMappedIndexedUriStillRequiresTheExactPublishedBytes()=runBlocking {
        val l=ledger()
        val e=publish(l)
        val alias="content://media/external_primary/audio/media/42"
        assertNull(A4PublishedAudioReceipt.verify(l,e,indexedUri=alias) {
            fail("Unproven alias must not open a file");null
        })
        val token=A4PublishedAudioReceipt.verify(l,e,indexedUri=alias,
            samePhysicalSource={ a,b -> a==uri && b==alias }) { requested ->
            assertEquals(alias,requested)
            ByteArrayInputStream(bytes)
        }
        assertEquals(uri,token?.contentUri)
        assertEquals(alias,token?.assetUri)
        assertNull(A4PublishedAudioReceipt.verify(l,e,indexedUri=alias,
            samePhysicalSource={ _,_ -> true }) { ByteArrayInputStream(bytes.copyOf(3)) })
        var checks=0
        assertNull(A4PublishedAudioReceipt.verify(l,e,indexedUri=alias,
            samePhysicalSource={ _,_ -> ++checks==1 }) { ByteArrayInputStream(bytes) })
    }

    @Test fun oldDigestlessOrUncommittedRowsAreNotEnrichmentAuthority()=runBlocking {
        val l=ledger()
        val old=publish(l,null)
        assertNull(A4PublishedAudioReceipt.verify(l,old) { fail("No digest");null })
        val id=UUID.randomUUID().toString()
        val pending=l.create(id)
        assertNull(A4PublishedAudioReceipt.verify(l,pending) { fail("Not published");null })
    }
}
