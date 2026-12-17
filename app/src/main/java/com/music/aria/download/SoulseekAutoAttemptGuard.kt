package com.music.aria.download

import java.util.Locale

/**
 * Session-local fence against duplicate *automatic* acquisitions.
 *
 * A UI report can be cleared, evicted or dismissed while its source audio
 * remains published in A3. None of those UI operations is permission to start
 * a second P/F for the same canonical slot. We conservatively match by both
 * source recording ID and artist/title + release hint: different providers
 * may use different IDs for identical audio. This is NOT a durable media
 * catalog deduplicator or proof of audio identity.
 *
 * Entries are never evicted for capacity. Explicit rollback is allowed only
 * with independent evidence that no destination was committed (service
 * rejected before claim, or A3 durably removed a FAILED reservation with no
 * URI/digest). At capacity, automatic requests fail closed until restart;
 * durable A3/local-library preflight still prevents physical duplicates.
 */
internal class SoulseekAutoAttemptGuard(
    private val maxSlots:Int=4096,
) {
    init { require(maxSlots in 1..65536) }
    private data class Fingerprint(val query:String,val album:String?)
    private val slots=LinkedHashSet<String>()
    private val hints=LinkedHashSet<Fingerprint>()
    private val publishedSlots=LinkedHashSet<String>()
    private data class Reservation(val hint:Fingerprint,val keys:Set<String>)
    private val reservations=LinkedHashMap<Fingerprint,Reservation>()
    private fun normalize(id:String)=id.trim().lowercase(Locale.ROOT)
        .replace(Regex("\\s+")," ")
    private fun keys(e:SoulseekBatchPlan.Entry):Set<String> =
        (listOf(e.recordingIdentity)+e.prepared?.compatibilityRecordingIds.orEmpty())
            .map(::normalize).toSet()
    val slotCount:Int get()=reservations.size

    private fun fingerprint(e:SoulseekBatchPlan.Entry)=Fingerprint(
        e.query.trim().lowercase(Locale.ROOT).replace(Regex("\\s+")," "),
        e.album?.trim()?.lowercase(Locale.ROOT)?.replace(Regex("\\s+")," "),
    )

    enum class Refusal {
        INVALID_BATCH, DUPLICATE_IN_REQUEST, CAPACITY_REACHED,
        SOURCE_ID_PREVIOUSLY_ATTEMPTED, RELEASE_HINT_PREVIOUSLY_ATTEMPTED,
    }
    /** Read-only classification, called under Downloads.lock. No identifiers
     * are persisted or logged; returning null does not reserve anything. */
    fun refusal(
        entries:List<SoulseekBatchPlan.Entry>,
        coalescibleRecordingIds:Set<String> = emptySet(),
    ):Refusal? {
        val coalescible=coalescibleRecordingIds.mapTo(HashSet(),::normalize)
        if(entries.size !in 1..SoulseekBatchPlan.MAX_TRACKS ||
            entries.any { it.trackId.isBlank() || it.query.isBlank() })
            return Refusal.INVALID_BATCH
        val requested=entries.flatMap { keys(it) }
        if(requested.distinct().size!=requested.size)
            return Refusal.DUPLICATE_IN_REQUEST
        if(reservations.size+entries.size>maxSlots)return Refusal.CAPACITY_REACHED
        val newHints=entries.map(::fingerprint)
        if(newHints.distinct().size!=newHints.size)
            return Refusal.DUPLICATE_IN_REQUEST
        if(requested.any { it in slots && it !in coalescible })
            return Refusal.SOURCE_ID_PREVIOUSLY_ATTEMPTED
        if(newHints.any { it in hints })
            return Refusal.RELEASE_HINT_PREVIOUSLY_ATTEMPTED
        return null
    }

    /** Caller must hold Downloads.lock; false never modifies the fence. */
    fun reserve(
        entries:List<SoulseekBatchPlan.Entry>,
        coalescibleRecordingIds:Set<String> = emptySet(),
    ):Boolean {
        val coalescible=coalescibleRecordingIds.mapTo(HashSet(),::normalize)
        if(refusal(entries,coalescible)!=null)return false
        val newHints=entries.map(::fingerprint)
        entries.zip(newHints).forEach { (entry,hint) ->
            val identities=keys(entry).filterNot { it in coalescible }.toSet()
            slots.addAll(identities)
            hints.add(hint)
            reservations[hint]=Reservation(hint,identities)
        }
        return true
    }

    fun coalescibleTrackIds(
        entries:List<SoulseekBatchPlan.Entry>,
        coalescibleRecordingIds:Set<String>,
    ):Set<String> {
        val coalescible=coalescibleRecordingIds.mapTo(HashSet(),::normalize)
        return entries.filter { entry -> keys(entry).any { it in coalescible } }
            .mapTo(LinkedHashSet()) { it.trackId }
    }

    /** Mark only slots whose worker callback follows a durable A3 publication. */
    fun markPublished(entries:List<SoulseekBatchPlan.Entry>) {
        entries.forEach { publishedSlots.addAll(keys(it)) }
    }

    /** IDs in this process backed by a completed PUBLISHED callback. */
    fun publishedRecordingIds(entries:List<SoulseekBatchPlan.Entry>):Set<String> =
        entries.flatMap(::keys).filterTo(LinkedHashSet()) { it in publishedSlots }

    /** Stable identities already present in an earlier queued or active batch. */
    fun recordingIds(entries:List<SoulseekBatchPlan.Entry>):Set<String> =
        entries.flatMapTo(LinkedHashSet(),::keys)

    /** Roll back only with a caller-specific durable proof that no destination
     * is committed or uncertain. A3 transfers must first be removed by its
     * retry-safe FAILED-slot transition; cancellation, timeout, manual review
     * and RECONCILE remain fenced.
     */
    fun rollback(entries:List<SoulseekBatchPlan.Entry>) {
        entries.forEach { entry ->
            val hint=fingerprint(entry)
            val reservation=Reservation(hint,keys(entry))
            val stored=reservations[hint]
            if(stored!=null && stored.hint==hint &&
                stored.keys.all { it in reservation.keys }) {
                reservations.remove(hint)
                slots.removeAll(stored.keys)
                hints.remove(hint)
            }
        }
    }

    override fun toString()="SoulseekAutoAttemptGuard(redacted)"
}
