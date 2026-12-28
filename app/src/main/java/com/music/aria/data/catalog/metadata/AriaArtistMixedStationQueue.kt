package com.music.aria.data.catalog.metadata

/** A 3:2 seed/related selection policy, with one dedup set across lanes.
 * Related candidates are already verified exact collaborator solo recordings.
 * If either finite lane exhausts, the other may continue; no audio grant. */
internal class AriaArtistMixedStationQueue(
    val descriptor:AriaSignedStationDescriptor,
    private val direct:AriaStationQueue,
    related:List<AriaStationCandidate>,
    private val authorized:()->Boolean,
){
    private val seed=ArrayDeque<AriaStationCandidate>()
    private val neighbors=ArrayDeque(related)
    private val seen=hashSetOf<String>()
    private var seedMore=true
    private var position=0
    private var issued=emptyList<AriaStationCandidate>()
    fun current()=authorized()&&direct.current()
    @Synchronized fun contains(candidate:AriaStationCandidate)=current()&&candidate in issued
    @Synchronized fun next():AriaStationWindow?{
        if(!current())return null
        val result=mutableListOf<AriaStationCandidate>()
        var refills=0
        fun take(q:ArrayDeque<AriaStationCandidate>):AriaStationCandidate?{
            while(q.isNotEmpty()){
                val c=q.removeFirst()
                if(c.recordingId !in seen)return c
            }
            return null
        }
        fun directCandidate():AriaStationCandidate?{
            take(seed)?.let{return it}
            if(!seedMore||refills>=2)return null
            refills++
            val window=direct.next()?:return null
            seedMore=window.hasMore
            seed.addAll(window.candidates)
            return take(seed)
        }
        while(result.size<20&&current()){
            // 3 seed then 2 related. An exhausted lane does not stall.
            val c=if(position%5<3)directCandidate()?:take(neighbors)
            else take(neighbors)?:directCandidate()
            if(c==null)break
            seen.add(c.recordingId);result+=c;position++
        }
        if(!current())return null
        issued=result.toList()
        return AriaStationWindow(issued,seedMore||seed.any{it.recordingId !in seen}||neighbors.any{it.recordingId !in seen})
    }
}
