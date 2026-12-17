package com.music.aria.download

import com.music.aria.acquisition.a0.A0V2ReceivedIdentityGate.Tags
import org.junit.Assert.*
import org.junit.Test

class A4CatalogReceiptCompatibilityTest {
    private val id="11111111-1111-4111-8111-111111111111"
    private val ref=A4CatalogAcquisitionReference("Magnetic","ILLIT","SUPER REAL ME","ILLIT",
        160000,2,1,false,"EP","2024",null)
    @Test fun missingOrNoisyTagsDoNotRefuseCatalogAcquisition() {
        assertTrue(A4CatalogReceiptCompatibility.conflicts(ref,id,null).isEmpty())
        assertTrue(A4CatalogReceiptCompatibility.conflicts(ref,id,
            Tags("Illit - Magnetic MP3 320kbps",null,null,null,null)).isEmpty())
        assertTrue(A4CatalogReceiptCompatibility.conflicts(ref,id,
            Tags("Magnetic","illit","Different compilation",null,null)).isEmpty())
    }
    @Test fun directNativeEditionRejectsOnlyExplicitContraryAlbumAndPositions() {
        val policy=A4CatalogReceiptCompatibility
        assertTrue(policy.conflicts(ref,null,null,exactSourceEdition=true).isEmpty())
        assertTrue(policy.conflicts(ref,null,Tags("Magnetic","ILLIT","SUPER REAL ME - EP","2/4","1/1"),
            exactSourceEdition=true).isEmpty())
        val conflicts=policy.conflicts(ref,null,Tags("Magnetic","ILLIT","Other album","3","2"),
            exactSourceEdition=true)
        assertTrue(A4CatalogReceiptCompatibility.Conflict.ALBUM in conflicts)
        assertTrue(A4CatalogReceiptCompatibility.Conflict.TRACK_POSITION in conflicts)
        assertTrue(A4CatalogReceiptCompatibility.Conflict.DISC_POSITION in conflicts)
        assertTrue(policy.conflicts(ref,null,null,expectedIsrc="USABC2412345",
            embeddedIsrcs=listOf("USABC2412346")).contains(A4CatalogReceiptCompatibility.Conflict.RECORDING_ID))
    }
    @Test fun explicitMaterialContradictionsAreRejected() {
        assertTrue(A4CatalogReceiptCompatibility.Conflict.RECORDING_ID in
            A4CatalogReceiptCompatibility.conflicts(ref,id,null,listOf("22222222-2222-4222-8222-222222222222")))
        assertTrue(A4CatalogReceiptCompatibility.Conflict.VERSION in
            A4CatalogReceiptCompatibility.conflicts(ref,id,Tags("Magnetic (Live)","ILLIT",null,null,null)))
        assertTrue(A4CatalogReceiptCompatibility.Conflict.TITLE in
            A4CatalogReceiptCompatibility.conflicts(ref,id,Tags("Other song","ILLIT",null,null,null)))
        assertTrue(A4CatalogReceiptCompatibility.Conflict.ARTIST in
            A4CatalogReceiptCompatibility.conflicts(ref,id,Tags("Magnetic","Other Artist",null,null,null)))
        assertTrue(A4CatalogReceiptCompatibility.Conflict.DURATION in
            A4CatalogReceiptCompatibility.conflicts(ref,id,null,durationMs=200000))
    }
}
