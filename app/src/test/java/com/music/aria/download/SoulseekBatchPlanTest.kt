package com.music.aria.download

import org.junit.Assert.*
import org.junit.Test

class SoulseekBatchPlanTest {
    private fun song(id:String,title:String,album:String?=null)=
        SoulseekBatchPlan.SourceTrack(id, "ILLIT",title,listOf("ILLIT"),album,160)

    @Test fun releaseWithFourTracksBecomesOneBoundedManualBatchInDiscOrder() {
        val plan=SoulseekBatchPlan.prepare(listOf(
            song("1","My World"),song("2","Magnetic"),song("3","Midnight Fiction"),song("4","Lucky Girl Syndrome")),
            "SUPER REAL ME",isRelease=true,pilotAvailable=true,providerAuthorized=true)
        assertNotNull(plan)
        assertEquals(4,plan!!.size)
        assertEquals(listOf("ILLIT - My World","ILLIT - Magnetic",
            "ILLIT - Midnight Fiction","ILLIT - Lucky Girl Syndrome"),plan.map{it.query})
        assertTrue(plan.all{it.album=="SUPER REAL ME"})
        assertEquals(listOf("1","2","3","4"),plan.map{it.trackId})
    }

    @Test fun singlesWithMultipleTracksAndReprisesArePreserved() {
        val plan=SoulseekBatchPlan.prepare(listOf(
            song("1","Title", "Single"),
            song("2","Title", "Single"),
            song("3","Instrumental", "Single")
        ),"Single",true,true,providerAuthorized=true)
        assertEquals(3,plan!!.size)
        assertEquals(listOf("1","2","3"),plan.map{it.trackId})
    }

    @Test fun failsClosedForPlaylistMissingTracksAndUnboundedInput() {
        val valid=listOf(song("1","Magnetic"),song("2","Midnight Fiction"))
        assertNull(SoulseekBatchPlan.prepare(valid,"playlist",false,true))
        assertNull(SoulseekBatchPlan.prepare(valid,"album",true,false))
        assertNull(SoulseekBatchPlan.prepare(valid+song("3",""),"album",true,true,providerAuthorized=true))
        assertNull(SoulseekBatchPlan.prepare((1..65).map{song("$it","Track $it")},"album",true,true))
        assertNull(SoulseekBatchPlan.prepare(listOf(song("1","One")),"album",true,true))
    }

    @Test fun batchProgressRequiresOneExplicitDecisionPerTrack() {
        val plan=SoulseekBatchPlan.prepare(listOf(song("1","One"),song("2","Two"),
            song("3","Three")),"Album",true,true,providerAuthorized=true)!!
        val session=SoulseekBatchSession(plan)
        assertEquals(0,session.index)
        assertEquals(0,session.succeeded)
        assertTrue(session.markSaved())
        assertFalse(session.markSaved()) // no double credit
        assertTrue(session.advance())
        assertEquals("ILLIT - Two",session.current!!.query)
        assertTrue(session.advance()) // explicit skip
        assertEquals(1,session.skipped)
        assertTrue(session.markSaved())
        assertFalse(session.advance())
        assertTrue(session.isComplete)
        assertEquals(2,session.succeeded)
        assertEquals(1,session.skipped)
    }
    @Test fun choosingAReviewSlotDoesNotSkipOrRepeatOtherPendingTracks() {
        val entries=(0 until 23).map { i ->
            SoulseekBatchPlan.Entry("id-$i","BTS - Song $i","Proof",180)
        }
        val session=SoulseekBatchSession(entries)
        assertTrue(session.selectPending(12))
        assertEquals("BTS - Song 12",session.current?.query)
        assertEquals(0,session.skipped)
        assertEquals(23,session.pendingIndices.size)
        assertTrue(session.markSaved())
        assertEquals(22,session.pendingIndices.size)
        assertFalse(session.selectPending(12)) // A3-published slot never revisited
        assertTrue(session.selectPending(3))
        assertEquals("BTS - Song 3",session.current?.query)
        assertEquals(0,session.skipped)
        assertTrue(session.advance()) // only the deliberately skipped slot 3
        assertEquals(1,session.skipped)
        assertEquals(4,session.index)
        assertFalse(session.selectPending(3))
        assertTrue(session.selectPending(0))
        assertTrue(session.markSaved())
        assertTrue(session.advance())
        assertEquals(1,session.index)
        assertEquals(2,session.succeeded)
    }

    @Test fun reviewNextSkipsAlreadyPublishedAndWrapsWithoutDuplicating() {
        val entries=(0 until 3).map { i ->
            SoulseekBatchPlan.Entry("id-$i","BTS - Song $i","Proof",180)
        }
        val session=SoulseekBatchSession(entries)
        assertTrue(session.selectPending(2))
        assertTrue(session.markSaved())
        assertTrue(session.advance())
        assertEquals(0,session.index)
        assertFalse(session.selectPending(2))
        assertTrue(session.advance())
        assertEquals(1,session.index)
        assertTrue(session.markSaved())
        assertFalse(session.advance())
        assertTrue(session.isComplete)
        assertEquals(2,session.succeeded)
        assertEquals(1,session.skipped)
    }

    @Test fun editingWireQueryDoesNotChangeAlbumTrackIdentityForRanking() {
        val entry=SoulseekBatchPlan.Entry("2","ILLIT - Magnetic","SUPER REAL ME",161)
        assertEquals("ILLIT - Magnetic",
            SoulseekBatchPlan.identityQuery(entry,"Magnetic 320"))
        assertEquals("Magnetic 320",
            SoulseekBatchPlan.identityQuery(null,"Magnetic 320"))
    }


    @Test fun batchExpectedDurationAlwaysComesFromCurrentCanonicalSlot() {
        val entries=listOf(
            SoulseekBatchPlan.Entry("1","ILLIT - Intro","BREAK EVEN",126),
            SoulseekBatchPlan.Entry("2","ILLIT - More","BREAK EVEN",183),
            SoulseekBatchPlan.Entry("3","ILLIT - Another","BREAK EVEN",null)
        )
        val session=SoulseekBatchSession(entries)
        assertEquals(126,SoulseekBatchPlan.expectedDuration(session.current,126))
        assertTrue(session.advance())
        // A stale single-song Intent from the first track cannot override
        // the second track's true duration or poison its preflight.
        assertEquals(183,SoulseekBatchPlan.expectedDuration(session.current,126))
        assertTrue(session.advance())
        // Missing canonical duration must abstain, not inherit a prior slot.
        assertNull(SoulseekBatchPlan.expectedDuration(session.current,126))
        assertEquals(199,SoulseekBatchPlan.expectedDuration(null,199))
        assertNull(SoulseekBatchPlan.expectedDuration(null,0))
        assertNull(SoulseekBatchPlan.expectedDuration(null,9000))
    }

    @Test fun nativeKeysRefuseWholeLegacyBatchRegardlessOfSearchMode() {
        val nativeKeys=listOf("musicbrainz:release:abc","catalog:RELEASE:abc",
            "itunes:br:track:123","apple_music_web:br:song:123","discogs:release:123",
            "aria://canonical?recordingId=abc"," BITCHORD://CANONICAL ")
        for(key in nativeKeys) {
            val mixed=listOf(song("legacy","First"),song(key,"Second"))
            assertNull(SoulseekBatchPlan.prepare(mixed,"Album",true,true,
                automatic=true,providerAuthorized=true))
            assertNull(SoulseekBatchPlan.prepare(mixed,"Album",true,true,
                automatic=false,providerAuthorized=true))
        }
        val legacy=listOf(song("src:provider::track","First"),song("2","Second"))
        assertNotNull(SoulseekBatchPlan.prepare(legacy,"Album",true,true,automatic=true))
        assertNotNull(SoulseekBatchPlan.prepare(legacy,"Album",true,true,providerAuthorized=true))
        assertNull(SoulseekBatchPlan.prepare(legacy,"Album",true,true,providerAuthorized=false))
    }

    @Test fun automaticBatchPreservesIdentityOrRefusesEntireMalformedPlan() {
        val title="A descriptive song title with enough words to exceed sixty characters (Live)"
        val tracks=listOf(song("1",title),song("2","Second"))
        val plan=SoulseekBatchPlan.prepare(tracks,"Album",true,true,automatic=true)
        assertEquals("ILLIT - $title",plan!!.first().query)
        assertNull(SoulseekBatchPlan.prepare(tracks+song("3","X".repeat(121)),
            "Album",true,true,automatic=true))
        assertNull(SoulseekBatchPlan.prepare(tracks+song("3","---"),
            "Album",true,true,automatic=true))
    }


    @Test fun automaticBatchPreservesAlbumQualifierForQueueAdmission() {
        val album="A".repeat(120)+" (Live)"
        val plan=SoulseekBatchPlan.prepare(listOf(song("1","One",album),
            song("2","Two",album)),"Different",true,true,automatic=true)!!
        assertTrue(plan.all { it.album==album })
        assertFalse(SoulseekAutoQueueAdmission.allows(plan,true,true,true,true))
    }

}
