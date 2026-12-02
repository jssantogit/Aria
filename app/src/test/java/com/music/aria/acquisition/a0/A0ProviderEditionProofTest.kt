package com.music.aria.acquisition.a0

import org.junit.Assert.*
import org.junit.Test

class A0ProviderEditionProofTest {
    private val release="22222222-2222-4222-8222-222222222222"
    private val group="33333333-3333-4333-8333-333333333333"
    private fun canonical(n:Int)=A0ProviderEditionProof.CanonicalSlot(
        "44444444-4444-4444-8444-"+n.toString().padStart(12,'0'),
        "11111111-1111-4111-8111-"+n.toString().padStart(12,'0'),1,n)
    @Test fun completeCrosswalkRefusesInsufficientOrChangedEvidenceAcrossProviders() {
        for(provider in A0ProviderEditionProof.Provider.values()) {
            val key=A0ProviderEditionProof.Key(provider,"fixture-store","release")
            val slots=(1..4).map { canonical(it) }
            val source=A0ProviderEditionProof.Source(key,"revision-1",true,
                slots.map { A0ProviderEditionProof.SourceSlot("source-"+it.track,it.disc,it.track) })
            val canon=A0ProviderEditionProof.Canonical(release,group,slots)
            val cross=A0ProviderEditionProof.Crosswalk(key,"revision-1",release,group,
                slots.map { A0ProviderEditionProof.Claim("source-"+it.track,it,
                    A0ProviderEditionProof.Evidence.VERIFIED_EDITION_AND_SLOT) })
            fun check(s:A0ProviderEditionProof.Source=source,
                c:A0ProviderEditionProof.Canonical=canon,
                x:A0ProviderEditionProof.Crosswalk=cross)=A0ProviderEditionProof.evaluate(s,c,x)
            val preview=check()!!
            assertFalse(preview.authorizesTransfer)
            assertFalse(preview.authorizesPublication)
            assertNull(check(s=source.copy(complete=false)))
            assertNull(check(s=source.copy(slots=source.slots.dropLast(1))))
            assertNull(check(s=source.copy(key=key.copy(namespace="other"))))
            assertNull(check(s=source.copy(revision="revision-2")))
            assertNull(check(s=source.copy(slots=source.slots.reversed())))
            assertNull(check(s=source.copy(slots=source.slots.map { it.copy(key="duplicate") })))
            assertNull(check(c=canon.copy(slots=slots.map { it.copy(recordingMbid=slots[0].recordingMbid) })))
            assertNull(check(x=cross.copy(claims=cross.claims.reversed())))
            assertNull(check(x=cross.copy(releaseMbid=group)))
            for(e in A0ProviderEditionProof.Evidence.values().filter {
                it!=A0ProviderEditionProof.Evidence.VERIFIED_EDITION_AND_SLOT
            })assertNull(check(x=cross.copy(claims=cross.claims.map { it.copy(evidence=e) })))
            val retained=A0ProviderEditionProof.Retained(preview)
            assertTrue(retained.revalidate(source,canon,cross,true))
            assertFalse(retained.revalidate(source,canon,cross,false))
            assertFalse(retained.revalidate(source,canon,cross,true))
            val changed=A0ProviderEditionProof.Retained(preview)
            assertFalse(changed.revalidate(source.copy(revision="revision-2"),canon,
                cross.copy(revision="revision-2"),true))
            assertFalse(changed.revalidate(source,canon,cross,true))
            val mutable=source.slots.toMutableList()
            val frozen=check(s=source.copy(slots=mutable))!!
            mutable.clear()
            assertEquals(4,frozen.source.slots.size)
        }
    }
}
