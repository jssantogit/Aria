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
            val itunes=provider==A0ProviderEditionProof.Provider.ITUNES
            val apple=provider==A0ProviderEditionProof.Provider.APPLE_MUSIC
            val key=A0ProviderEditionProof.Key(provider,if(itunes||apple)"br" else "release-position",
                when {
                    itunes -> "itunes:br:album:123"
                    apple -> "apple_music_web:br:album:123"
                    else -> "discogs:release:123"
                })
            fun trackKey(n:Int)=when {
                itunes -> "itunes:br:track:$n"
                apple -> "apple_music_web:br:song:$n"
                else -> "discogs:release:123:position:$n"
            }
            val slots=(1..4).map { canonical(it) }
            val source=A0ProviderEditionProof.Source(key,"revision-1",true,
                slots.map { A0ProviderEditionProof.SourceSlot(trackKey(it.track),it.disc,it.track) })
            val canon=A0ProviderEditionProof.Canonical(release,group,slots)
            val cross=A0ProviderEditionProof.Crosswalk(key,"revision-1",release,group,
                slots.map { A0ProviderEditionProof.Claim(trackKey(it.track),it,
                    A0ProviderEditionProof.Evidence.VERIFIED_EDITION_AND_SLOT) })
            fun check(s:A0ProviderEditionProof.Source=source,
                c:A0ProviderEditionProof.Canonical=canon,
                x:A0ProviderEditionProof.Crosswalk=cross)=A0ProviderEditionProof.evaluate(s,c,x)
            val preview=check()!!
            if(itunes) {
                // Mutually consistent source and crosswalk must still refuse
                // foreign storefronts, provider namespaces and malformed IDs.
                for(badKey in listOf("itunes:us:album:123","apple_music_web:br:album:123","itunes:br:album:0123")) {
                    val wrong=key.copy(releaseKey=badKey)
                    assertNull(check(s=source.copy(key=wrong),x=cross.copy(key=wrong)))
                }
                for(badTrack in listOf("itunes:us:track:1","apple_music_web:br:song:1","itunes:br:track:01")) {
                    val wrongSlots=source.slots.toMutableList().apply { this[0]=this[0].copy(key=badTrack) }
                    val wrongClaims=cross.claims.toMutableList().apply { this[0]=this[0].copy(sourceKey=badTrack) }
                    assertNull(check(s=source.copy(slots=wrongSlots),x=cross.copy(claims=wrongClaims)))
                }
            }
            if(apple) {
                for(badKey in listOf("apple_music_web:us:album:123","itunes:br:album:123",
                    "apple_music_web:br:playlist:123","apple_music_web:br:album:0",
                    "apple_music_web:br:album:0123","apple_music_web:br:album:1234567890123")) {
                    val wrong=key.copy(releaseKey=badKey)
                    assertNull(check(s=source.copy(key=wrong),x=cross.copy(key=wrong)))
                }
                for(badTrack in listOf("apple_music_web:us:song:1","itunes:br:track:1",
                    "apple_music_web:br:music_video:1","apple_music_web:br:track:1",
                    "apple_music_web:br:song:0","apple_music_web:br:song:01",
                    "apple_music_web:br:song:1234567890123")) {
                    val wrongSlots=source.slots.toMutableList().apply { this[0]=this[0].copy(key=badTrack) }
                    val wrongClaims=cross.claims.toMutableList().apply { this[0]=this[0].copy(sourceKey=badTrack) }
                    assertNull(check(s=source.copy(slots=wrongSlots),x=cross.copy(claims=wrongClaims)))
                }
            }
            if(!itunes && !apple) {
                for(badKey in listOf("release","discogs:master:123","discogs:release:0123")) {
                    val wrong=key.copy(releaseKey=badKey)
                    assertNull(check(s=source.copy(key=wrong),x=cross.copy(key=wrong)))
                }
                for(badTrack in listOf("source-1","discogs:release:456:position:1",
                    "discogs:release:123:position:A1","discogs:release:123:position:2-1",
                    "discogs:release:123:position:01","discogs:release:123:position:2")) {
                    val wrongSlots=source.slots.toMutableList().apply { this[0]=this[0].copy(key=badTrack) }
                    val wrongClaims=cross.claims.toMutableList().apply { this[0]=this[0].copy(sourceKey=badTrack) }
                    assertNull(check(s=source.copy(slots=wrongSlots),x=cross.copy(claims=wrongClaims)))
                }
                val multiSlots=source.slots.map { it.copy(key="discogs:release:123:position:1-"+it.track) }
                val multiClaims=cross.claims.zip(multiSlots).map { (claim,slot) -> claim.copy(sourceKey=slot.key) }
                assertNotNull(check(s=source.copy(slots=multiSlots),x=cross.copy(claims=multiClaims)))
            }
            fun prepared(slot:A0ProviderEditionProof.CanonicalSlot,
                releaseId:String=release,track:Int=slot.track):A0MusicBrainzAcquisitionCatalogReader.PreparedTrack {
                val intent=A0CanonicalAcquisitionIntent.confirmedCatalog(
                    "Fixture",A0CanonicalAcquisitionIntent.CanonicalIds(slot.recordingMbid,releaseId,group),
                    listOf("Artist"),"Album",strictExactRelease=true,expectedDurationSeconds=180)
                return A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(slot.trackMbid,
                    "Artist - Fixture",intent,"local-catalog-owner",
                    mediumNumber=slot.disc,trackNumber=track)
            }
            val target=prepared(slots[1])
            val identity=A0ProviderEditionProof.CatalogSlotIdentity.from(preview,target)!!
            assertEquals(key.releaseKey,identity.sourceReleaseKey)
            assertEquals(trackKey(2),identity.sourceSlotKey)
            assertEquals(slots[1].trackMbid,identity.trackMbid)
            assertEquals(slots[1].recordingMbid,identity.recordingMbid)
            assertEquals(if(itunes||apple)trackKey(2) else null,identity.sourceRecordingKey)
            val queueEntry=com.music.aria.download.SoulseekBatchPlan.fromPrepared(target)!!
                .copy(sourceIdentity=identity)
            assertTrue(queueEntry.canonicalMetadataMatches())
            assertFalse(queueEntry.copy(prepared=prepared(slots[0])).canonicalMetadataMatches())
            assertFalse(queueEntry.copy(prepared=null).canonicalMetadataMatches())
            assertNull(A0ProviderEditionProof.CatalogSlotIdentity.from(preview,prepared(slots[1],group)))
            assertNull(A0ProviderEditionProof.CatalogSlotIdentity.from(preview,prepared(slots[1],track=3)))
            assertNull(A0ProviderEditionProof.CatalogSlotIdentity.from(preview,prepared(canonical(5))))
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
    @Test fun itunesVerifiedProjectionRequiresScopedOrderedTrackLinksAndExactEdition() {
        val slots=(1..3).map { canonical(it) }
        val key=A0ProviderEditionProof.Key(A0ProviderEditionProof.Provider.ITUNES,
            "br","itunes:br:album:123")
        val source=A0ProviderEditionProof.Source(key,"revision-1",true,
            slots.map { A0ProviderEditionProof.SourceSlot("itunes:br:track:"+it.track,1,it.track) })
        val canon=A0ProviderEditionProof.Canonical(release,group,slots)
        val links=source.slots.zip(slots).map { (s,c) ->
            A0ProviderEditionProof.ItunesVerifiedLink(s.key,c.recordingMbid)
        }
        val match=A0ProviderEditionProof.ItunesVerifiedEdition(key.releaseKey,release,group,links)
        fun check(s:A0ProviderEditionProof.Source=source,
            m:A0ProviderEditionProof.ItunesVerifiedEdition=match)=
            A0ProviderEditionProof.fromItunesVerified(s,canon,m)
        assertNotNull(check())
        assertNull(check(m=match.copy(links=links.reversed())))
        assertNull(check(m=match.copy(links=links.dropLast(1))))
        assertNull(check(m=match.copy(links=listOf(links[0],links[0],links[2]))))
        assertNull(check(m=match.copy(releaseMbid=group)))
        assertNull(check(m=match.copy(scopedAlbumId="itunes:us:album:123")))
        assertNull(check(s=source.copy(key=key.copy(provider=A0ProviderEditionProof.Provider.APPLE_MUSIC))))
        assertNull(check(s=source.copy(key=key.copy(namespace="us"))))
        assertNull(check(s=source.copy(complete=false)))
        assertNull(check(s=source.copy(slots=source.slots.map { it.copy(key="apple_music_web:br:song:"+it.track) })))
        assertNull(check(m=match.copy(links=links.map { it.copy(recordingMbid=slots[0].recordingMbid) })))
        val invalid=source.slots.mapIndexed { i,slot ->
            if(i==0)slot.copy(key="itunes:br:track:01") else slot
        }
        assertNull(check(s=source.copy(slots=invalid),m=match.copy(links=links.mapIndexed { i,link ->
            if(i==0)link.copy(scopedTrackId=invalid[0].key) else link
        })))
    }

}
