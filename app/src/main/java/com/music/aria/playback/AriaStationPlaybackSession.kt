package com.music.aria.playback

import com.music.aria.data.catalog.metadata.AriaStationCandidate
import com.music.aria.data.catalog.metadata.AriaStationWindow
import com.music.aria.ui.screens.CatalogLibraryTrackReference
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Process-local finite metadata iterator and committed canonical deduplication.
 * Never treats a signed metadata candidate as a playable media asset. */
internal class AriaStationPlaybackSession(
    private val authorized:()->Boolean,
    private val next:()->AriaStationWindow?,
    private val contains:(AriaStationCandidate)->Boolean,
    private val resolve:suspend (List<CatalogLibraryTrackReference>,CanonicalCollectionIntent)->CanonicalCollectionIntentPlan?,
){
    val id=UUID.randomUUID().toString()
    private val mutex=Mutex()
    private val seen=hashSetOf<String>()
    private var exhausted=false
    fun current()=runCatching{authorized()}.getOrDefault(false)

    /** Scan only a bounded number of signed windows at a use event. Preserve
     * order, skip absent local recordings, and never repeat an already
     * committed canonical recording even if two source IDs resolve to it. */
    suspend fun prepare(mode:AriaStationBatchMode):CanonicalCollectionIntentPlan?=mutex.withLock {
        if(!current()||exhausted)return@withLock null
        val intent=if(mode==AriaStationBatchMode.START)CanonicalCollectionIntent.PLAY_NOW else CanonicalCollectionIntent.ADD_TO_QUEUE
        repeat(4){
            if(!current()||exhausted)return@withLock null
            val window=next()?:return@withLock null
            exhausted=!window.hasMore
            if(!current()||window.candidates.size>20||
                window.candidates.any{!contains(it)}||
                window.candidates.map{it.recordingId}.distinct().size!=window.candidates.size)return@withLock null
            val refs=window.candidates.map{CatalogLibraryTrackReference("musicbrainz",it.recordingId)}
            if(refs.isNotEmpty()){
                val plan=resolve(refs,intent)
                if(!current()||window.candidates.any{!contains(it)})return@withLock null
                if(plan!=null){
                    val routes=refs.mapTo(hashSetOf()){ "catalog:RECORDING:"+it.externalId }
                    if(plan.intent!=intent||plan.rejected.isNotEmpty()||plan.amsPreviewSlots.isNotEmpty()||
                        plan.selections.any{it.identity.providerKey!=RoomCanonicalQueueResolver.LOCAL_PROVIDER||
                            it.catalogRecordingSourceId?.let(routes::contains)!=true}||
                        plan.selections.map{it.recordingId}.distinct().size!=plan.selections.size)return@withLock null
                    val previous=synchronized(seen){seen.toSet()}
                    val available=plan.selections.filter{it.recordingId !in previous}
                    if(available.isNotEmpty())return@withLock plan.copy(selections=available)
                }
            }
        }
        null
    }
    fun committed(plan:CanonicalCollectionIntentPlan){synchronized(seen){seen.addAll(plan.selections.map{it.recordingId})}}
    fun guard(mode:AriaStationBatchMode,explicit:()->Boolean={true})=
        AriaStationBatchGuard(id,mode,this){current()&&explicit()}
}
