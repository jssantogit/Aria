package com.music.aria.playback

import java.util.UUID

/** These are process-local request guards, never provider or media credentials.
 * Only an explicit station start can establish a session; a refill cannot
 * start playback, replace the queue, or claim a different session. */
internal enum class AriaStationBatchMode { START, REFILL }
internal data class AriaStationBatchGuard(
    val sessionId:String,
    val mode:AriaStationBatchMode,
    val continuation:AriaStationPlaybackSession?=null,
    val isAuthorized:()->Boolean,
)

internal class AriaStationQueueOwnership {
    private data class Owner(
        val session:String,
        val contextGeneration:Long,
        val queueKeys:List<String>,
        val tiers:List<com.music.aria.data.model.QueueTier>,
        val owned:List<String>,
        val seen:Set<String>,
        val seenRoutes:Set<String>,
        val lastIndex:Int,
    )
    private var owner:Owner?=null

    fun clear(){owner=null}
    private fun uuid(s:String)=runCatching{UUID.fromString(s).toString()==s}.getOrDefault(false)
    private fun valid(g:AriaStationBatchGuard,p:CanonicalCollectionIntentPlan):Boolean =
        uuid(g.sessionId)&&runCatching{g.isAuthorized()}.getOrDefault(false)&&
        (g.continuation==null||g.continuation.id==g.sessionId&&g.continuation.current())&&
        p.rejected.isEmpty()&&p.amsPreviewSlots.isEmpty()&&p.entryCount in 1..20&&
        p.selections.size==p.entryCount&&p.selections.map{it.recordingId}.distinct().size==p.entryCount&&
        p.selections.map{it.catalogRecordingSourceId}.distinct().size==p.entryCount&&
        p.selections.all{
            val route=it.catalogRecordingSourceId.orEmpty()
            it.identity.providerKey==RoomCanonicalQueueResolver.LOCAL_PROVIDER&&
                route.startsWith("catalog:RECORDING:")&&uuid(route.removePrefix("catalog:RECORDING:"))
        }

    /** Validate both before and after asset resolution. At most five untouched
     * station entries remain; natural forward playback is permitted, but a
     * changed generation, reordered timeline, new session or duplicate ends it. */
    fun admit(g:AriaStationBatchGuard,p:CanonicalCollectionIntentPlan,s:CanonicalBatchQueueSnapshot):Boolean {
        if(!valid(g,p)||s.transitioning)return false
        if(g.mode==AriaStationBatchMode.START)
            return p.intent==CanonicalCollectionIntent.PLAY_NOW&&owner?.session!=g.sessionId
        if(p.intent!=CanonicalCollectionIntent.ADD_TO_QUEUE)return false
        val o=owner?:return false
        if(o.session!=g.sessionId||o.contextGeneration!=s.contextGeneration||
            o.queueKeys!=s.queueKeys||o.tiers!=s.tiers||s.currentIndex<o.lastIndex||
            s.queueKeys.getOrNull(s.currentIndex) !in o.owned||
            p.selections.any{it.recordingId in o.seen || it.catalogRecordingSourceId.orEmpty() in o.seenRoutes})return false
        val tail=s.queueKeys.indexOf(o.owned.last())
        return tail>=s.currentIndex&&tail-s.currentIndex<=5
    }

    /** Observe owner-side current position. Natural forward progression
     * does not cancel, but any changed timeline, context, backwards seek
     * across entries or move into unrelated pending entries ends refill. */
    fun remaining(session:String,s:CanonicalBatchQueueSnapshot):Int?{
        val o=owner?:return null
        if(o.session!=session)return null
        if(o.contextGeneration!=s.contextGeneration||o.queueKeys!=s.queueKeys||o.tiers!=s.tiers||
            s.currentIndex<o.lastIndex||s.queueKeys.getOrNull(s.currentIndex) !in o.owned){clear();return null}
        val tail=s.queueKeys.indexOf(o.owned.last())
        if(tail<s.currentIndex){clear();return null}
        owner=o.copy(lastIndex=s.currentIndex)
        return tail-s.currentIndex
    }

    /** The station tail is distinct from any pre-existing user queue. Never
     * append beyond unrelated pending tracks, and never move those tracks. */
    fun refillInsertion(g:AriaStationBatchGuard,s:CanonicalBatchQueueSnapshot):Int? {
        val o=owner?.takeIf{g.mode==AriaStationBatchMode.REFILL&&it.session==g.sessionId&&it.queueKeys==s.queueKeys}
            ?:return null
        return s.queueKeys.indexOf(o.owned.last()).takeIf{it>=s.currentIndex}?.plus(1)
    }

    /** Capture precisely the Media3 entry IDs created by the accepted command.
     * An uncertain or changed timeline revokes ownership rather than retrying. */
    fun committed(
        g:AriaStationBatchGuard,p:CanonicalCollectionIntentPlan,before:CanonicalBatchQueueSnapshot,
        after:CanonicalBatchQueueSnapshot,insertion:Int,newKeys:List<String>,
    ):Boolean {
        val previous=owner
        val expected=before.queueKeys.toMutableList()
        if(insertion !in 0..expected.size||newKeys.size!=p.entryCount||
            newKeys.distinct().size!=newKeys.size||newKeys.any{!uuid(it)||it in before.queueKeys}||
            !admit(g,p,before)){
            clear();return false
        }
        expected.addAll(insertion,newKeys)
        if(after.queueKeys!=expected||after.queueKeys.size!=after.tiers.size||
            after.contextGeneration!=before.contextGeneration){
            clear();return false
        }
        val owned=if(g.mode==AriaStationBatchMode.START)newKeys
            else (previous?.takeIf{it.session==g.sessionId}?.owned?:run{clear();return false})+newKeys
        val seen=(if(g.mode==AriaStationBatchMode.START)emptySet() else previous?.seen.orEmpty())+
            p.selections.map{it.recordingId}
        val seenRoutes=(if(g.mode==AriaStationBatchMode.START)emptySet() else previous?.seenRoutes.orEmpty())+
            p.selections.mapNotNull{it.catalogRecordingSourceId}
        val indices=owned.map{after.queueKeys.indexOf(it)}
        if(indices.any{it<0}||indices.zipWithNext().any{(a,b)->b!=a+1}||
            after.queueKeys.getOrNull(after.currentIndex) !in owned){
            clear();return false
        }
        owner=Owner(g.sessionId,after.contextGeneration,after.queueKeys.toList(),after.tiers.toList(),owned.toList(),seen,seenRoutes,after.currentIndex)
        return true
    }
}
