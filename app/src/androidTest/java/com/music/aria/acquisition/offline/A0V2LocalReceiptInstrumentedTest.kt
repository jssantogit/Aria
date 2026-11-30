package com.music.aria.acquisition.offline

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.aria.acquisition.a0.A0AndroidAudioTechnicalProbe
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import com.music.aria.acquisition.a0.A0V2AndroidReceiptValidation
import com.music.aria.acquisition.a0.A0V2ReceiptIntegrity
import com.music.aria.acquisition.a0.A0V2AndroidReceivedTagProbe
import com.music.aria.acquisition.a0.A0V2PostTransferGate
import com.music.aria.acquisition.a0.A0V2ReceivedIdentityGate
import com.music.aria.acquisition.a0.A0VerifiedByteStager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files

/**
 * Actual Android media readers over locally generated, rights-free tones.
 * No peer sessions, accounts, catalog network, or MediaStore publication.
 * These are metadata/technical controls, NOT an acoustic identity test.
 */
@RunWith(AndroidJUnit4::class)
class A0V2LocalReceiptInstrumentedTest {
    private val intent=A0CanonicalAcquisitionIntent.manual(
        "Fixture Song",listOf("Fixture Artist"),"Fixture Album",
        expectedDurationSeconds=20,
        quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
            preset=A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,
            allowedCodecs=setOf(A0CanonicalAcquisitionIntent.Codec.MP3),
            minBitrateKbps=192,strict=true))

    private fun inspect(name:String,check:(A0VerifiedByteStager.Receipt,
        A0V2ReceivedIdentityGate.Tags?,A0V2PostTransferGate.Result)->Unit) {
        val instrument=InstrumentationRegistry.getInstrumentation()
        val root=Files.createTempDirectory(instrument.targetContext.cacheDir.canonicalFile.toPath(),
            "v2-offline-").toRealPath().toFile()
        try {
            val bytes=instrument.context.assets.open("v2-receipts/"+name+".mp3").use {
                it.readBytes()
            }
            assertTrue(bytes.size in 44..2_000_000)
            val receipt=bytes.inputStream().use {
                A0VerifiedByteStager.stageObserved(it,root,bytes.size.toLong())
            }
            val decoded=A0AndroidAudioTechnicalProbe.inspect(receipt.file,"mp3")
            assertNotNull("Local technical probe failed for "+name,decoded)
            assertTrue(checkNotNull(decoded).completed)
            val tags=A0V2AndroidReceivedTagProbe.read(receipt)
            val result=A0V2PostTransferGate.assess(intent,"mp3",receipt.byteCount,
                receipt.file.length(),decoded,tags)
            assertFalse(result.authorizesPublication)
            val integrity=A0V2ReceiptIntegrity.inspect(receipt,root)
            assertEquals("Initial integrity: "+integrity.detail.name,
                A0V2ReceiptIntegrity.Status.MATCH,integrity.status)
            val bound=A0V2AndroidReceiptValidation.inspect(intent,"mp3",receipt,root)
            assertEquals("Bound integrity: before="+bound.before+" after="+bound.after,
                A0V2AndroidReceiptValidation.Status.OBSERVED,bound.status)
            assertEquals(A0V2ReceiptIntegrity.Status.MATCH,bound.before)
            assertEquals(A0V2ReceiptIntegrity.Status.MATCH,bound.after)
            assertEquals(result.status,bound.verdict?.status)
            assertFalse(bound.authorizesPublication)
            val expected=if(result.status==A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE)
                A0V2AndroidReceiptValidation.Recheck.MATCH
            else A0V2AndroidReceiptValidation.Recheck.NOT_COMPATIBLE
            assertEquals(expected,bound.recheckBeforePublication(receipt))
            assertEquals(A0V2AndroidReceiptValidation.Recheck.CANCELLED,
                bound.recheckBeforePublication(receipt){true})
            check(receipt,tags,result)
        } finally {
            assertTrue("Private fixture cleanup failed",root.deleteRecursively())
        }
    }
    @Test fun compatibleEmbeddedMetadataAndAudioProperties() {
        inspect("correct") { receipt,tags,result ->
            assertEquals("Fixture Song",tags?.title)
            assertEquals("Fixture Artist",tags?.artist)
            assertEquals("Fixture Album",tags?.album)
            assertEquals(A0V2PostTransferGate.Status.PROVISIONALLY_COMPATIBLE,result.status)
            assertNull(A0V2AndroidReceivedTagProbe.read(receipt) { true })
            assertNull(A0V2AndroidReceivedTagProbe.read(receipt.copy(byteCount=receipt.byteCount+1)))
        }
    }
    @Test fun wrongArtistAndRemixCannotPassWithValidAudio() {
        inspect("wrong-artist") { _,tags,result ->
            assertEquals("Other Artist",tags?.artist)
            assertEquals(A0V2PostTransferGate.Status.REJECT,result.status)
            assertTrue(A0V2ReceivedIdentityGate.Reason.ARTIST_CONFLICT in result.identity.reasons)
        }
        inspect("remix") { _,tags,result ->
            assertEquals("Fixture Song (Remix)",tags?.title)
            assertEquals(A0V2PostTransferGate.Status.REJECT,result.status)
            assertTrue(A0V2ReceivedIdentityGate.Reason.TITLE_CONFLICT in result.identity.reasons)
        }
    }
    @Test fun missingTagsAndBelowProfileRemainDistinct() {
        inspect("untagged") { _,tags,result ->
            assertTrue(tags?.title.isNullOrBlank())
            assertTrue(tags?.artist.isNullOrBlank())
            assertEquals(A0V2PostTransferGate.Status.INCONCLUSIVE,result.status)
        }
        inspect("low-quality") { _,tags,result ->
            assertEquals("Fixture Song",tags?.title)
            assertEquals(A0V2PostTransferGate.Status.REJECT,result.status)
            assertEquals(A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED,result.identity.status)
        }
    }

    @Test fun sameSizeModifiedReceiptCannotReachProvisionalVerdict() {
        inspect("correct") { receipt,_,_ ->
            val previous=A0V2AndroidReceiptValidation.inspect(intent,"mp3",receipt,receipt.file.parentFile!!)
            assertEquals(A0V2AndroidReceiptValidation.Recheck.MATCH,previous.recheckBeforePublication(receipt))
            assertEquals(A0V2AndroidReceiptValidation.Recheck.RECEIPT_MISMATCH,
                previous.recheckBeforePublication(receipt.copy()))
            val timestamp=Files.getLastModifiedTime(receipt.file.toPath())
            java.io.RandomAccessFile(receipt.file,"rw").use {
                it.seek(receipt.byteCount-1)
                val previous=it.readUnsignedByte()
                it.seek(receipt.byteCount-1)
                it.writeByte(previous xor 1)
            }
            Files.setLastModifiedTime(receipt.file.toPath(),timestamp)
            assertEquals(receipt.byteCount,receipt.file.length())
            assertEquals(A0V2AndroidReceiptValidation.Recheck.INTEGRITY_FAILED,
                previous.recheckBeforePublication(receipt))
            val changed=A0V2AndroidReceiptValidation.inspect(intent,"mp3",receipt,receipt.file.parentFile!!)
            assertEquals(A0V2AndroidReceiptValidation.Status.INTEGRITY_FAILED,changed.status)
            assertEquals(A0V2ReceiptIntegrity.Status.CHANGED,changed.before)
            assertNull(changed.verdict)
            assertFalse(changed.authorizesPublication)
        }
    }
}
