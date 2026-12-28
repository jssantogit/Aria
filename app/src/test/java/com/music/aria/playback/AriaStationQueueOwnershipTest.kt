package com.music.aria.playback

import com.music.aria.data.model.QueueTier
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class AriaStationQueueOwnershipTest {
    private fun id(n:Long)=UUID(0,n).toString()
    private fun plan(intent:CanonicalCollectionIntent,n:Long)=CanonicalCollectionIntentPlan(
        intent,listOf(CanonicalCollectionSelection(CanonicalQueueIdentity("canonical-$n","asset-$n",RoomCanonicalQueueResolver.LOCAL_PROVIDER),
            "Track","Artist",catalogRecordingSourceId="catalog:RECORDING:"+id(n))),emptyList())
    private fun state(index:Int,vararg keys:String)=CanonicalBatchQueueSnapshot(index,1,keys.toList(),keys.map{QueueTier.USER_QUEUE},false)
    @Test fun stationOwnsOnlyInsertedEntriesAndPreservesExistingPendingQueue(){
        val owner=AriaStationQueueOwnership()
        val g=AriaStationBatchGuard(id(20),AriaStationBatchMode.START){true}
        val p=plan(CanonicalCollectionIntent.PLAY_NOW,1)
        val initial=state(0,"history","pending")
        assertTrue(owner.admit(g,p,initial))
        val first=state(1,"history",id(101),"pending")
        assertTrue(owner.committed(g,p,initial,first,1,listOf(id(101))))
        val r=g.copy(mode=AriaStationBatchMode.REFILL)
        val next=plan(CanonicalCollectionIntent.ADD_TO_QUEUE,2)
        assertTrue(owner.admit(r,next,first))
        assertEquals(2,owner.refillInsertion(r,first))
        val second=state(1,"history",id(101),id(102),"pending")
        assertTrue(owner.committed(r,next,first,second,2,listOf(id(102))))
        assertFalse(owner.admit(r,next,second))
        val progressed=second.copy(currentIndex=2)
        assertTrue(owner.admit(r,plan(CanonicalCollectionIntent.ADD_TO_QUEUE,3),progressed))
        assertFalse(owner.admit(r,plan(CanonicalCollectionIntent.ADD_TO_QUEUE,3),second.copy(currentIndex=3)))
        assertFalse(owner.admit(r,plan(CanonicalCollectionIntent.ADD_TO_QUEUE,3),second.copy(queueKeys=listOf("history",id(102),id(101),"pending"))))
        assertFalse(owner.admit(r,plan(CanonicalCollectionIntent.ADD_TO_QUEUE,3),second.copy(contextGeneration=2)))
        assertFalse(owner.admit(r.copy(sessionId=id(21)),plan(CanonicalCollectionIntent.ADD_TO_QUEUE,3),second))
        owner.clear()
        assertFalse(owner.admit(r,plan(CanonicalCollectionIntent.ADD_TO_QUEUE,3),second))
    }
    @Test fun rejectsRevokedOrNonlocalOrWrongModeAndUncertainMutation(){
        var authorized=true
        val owner=AriaStationQueueOwnership()
        val start=AriaStationBatchGuard(id(30),AriaStationBatchMode.START){authorized}
        val p=plan(CanonicalCollectionIntent.PLAY_NOW,1)
        val a=state(-1)
        assertFalse(owner.admit(start,p.copy(intent=CanonicalCollectionIntent.ADD_TO_QUEUE),a))
        assertFalse(owner.admit(start,p.copy(selections=p.selections.map{it.copy(identity=it.identity.copy(providerKey="remote"))}),a))
        authorized=false;assertFalse(owner.admit(start,p,a))
        authorized=true;assertTrue(owner.admit(start,p,a))
        assertFalse(owner.committed(start,p,a,state(0,id(999)),0,listOf(id(123))))
        assertFalse(owner.admit(start.copy(mode=AriaStationBatchMode.REFILL),plan(CanonicalCollectionIntent.ADD_TO_QUEUE,2),state(0,id(999))))
    }
}
