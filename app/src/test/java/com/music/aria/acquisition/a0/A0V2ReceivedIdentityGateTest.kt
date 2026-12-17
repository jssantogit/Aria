package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test
import com.music.aria.acquisition.a0.A0V2ReceivedIdentityGate.Status
import com.music.aria.acquisition.a0.A0V2ReceivedIdentityGate.Reason
import com.music.aria.acquisition.a0.A0V2ReceivedIdentityGate.Tags

class A0V2ReceivedIdentityGateTest {
    private val intent=A0CanonicalAcquisitionIntent.manual("Magnetic",listOf("ILLIT"),"SUPER REAL ME",
        expectedDurationSeconds=161)
    @Test fun correctTagsSupportButNeverProveRecording() {
        val result=A0V2ReceivedIdentityGate.assess(intent,Tags("Magnetic","ILLIT","SUPER REAL ME"))
        assertEquals(Status.COMPATIBLE_TAGS_UNVERIFIED,result.status)
        assertFalse(result.authorizesPublication)
        assertFalse(result.provesRecordingIdentity)
        // Ordinary noncanonical requests do not acquire an invented slot.
        assertEquals(Status.COMPATIBLE_TAGS_UNVERIFIED,A0V2ReceivedIdentityGate.assess(
            intent,Tags("Magnetic","ILLIT","SUPER REAL ME","2/4","1")).status)
    }
    @Test fun validAudioCanStillHaveWrongMusicalIdentity() {
        val wrong=listOf(
            Tags("Other","ILLIT","SUPER REAL ME") to Reason.TITLE_CONFLICT,
            Tags("Magnetic","Other","SUPER REAL ME") to Reason.ARTIST_CONFLICT,
            Tags("Magnetic (Remix)","ILLIT","SUPER REAL ME") to Reason.TITLE_CONFLICT,
            Tags("Magnetic","ILLIT","Other Album") to Reason.ALBUM_CONFLICT,
            Tags("Magnetic","ILLIT feat. Other","SUPER REAL ME") to Reason.ARTIST_CONFLICT)
        for((tags,reason) in wrong) {
            val result=A0V2ReceivedIdentityGate.assess(intent,tags)
            assertEquals(Status.REJECT,result.status)
            assertTrue(reason in result.reasons)
        }
    }
    @Test fun absentTagsAreNotContradictionsOrMatches() {
        assertEquals(Status.INCONCLUSIVE,A0V2ReceivedIdentityGate.assess(intent,null).status)
        val result=A0V2ReceivedIdentityGate.assess(intent,Tags("Magnetic",null,null))
        assertEquals(Status.INCONCLUSIVE,result.status)
        assertEquals(setOf(Reason.ARTIST_MISSING,Reason.ALBUM_MISSING),result.reasons)
        assertFalse(result.toString().contains("Magnetic"))
        assertEquals(Status.REJECT,A0V2ReceivedIdentityGate.assess(intent,
            Tags("Magnetic\u202E","ILLIT","SUPER REAL ME")).status)
    }
    @Test fun explicitCanonicalAliasAndExactEditionAreSeparate() {
        val bilingual=A0CanonicalAcquisitionIntent.manual("상남자 (Boy In Luv)",listOf("BTS"),"Album")
        assertEquals(Status.COMPATIBLE_TAGS_UNVERIFIED,A0V2ReceivedIdentityGate.assess(
            bilingual,Tags("Boy In Luv","BTS","Album")).status)
        val exact=A0CanonicalAcquisitionIntent.confirmedCatalog("Magnetic",
            A0CanonicalAcquisitionIntent.CanonicalIds(
                "11111111-1111-4111-8111-111111111111","22222222-2222-4222-8222-222222222222"),
            listOf("ILLIT"),"SUPER REAL ME",strictExactRelease=true)
        val result=A0V2ReceivedIdentityGate.assess(exact,Tags("Magnetic","ILLIT","SUPER REAL ME"))
        assertEquals(Status.INCONCLUSIVE,result.status)
        assertTrue(Reason.EXACT_EDITION_UNPROVEN in result.reasons)
    }
}
