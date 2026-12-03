package com.music.aria.acquisition.a0

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.download.SoulseekBatchPlan
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One-shot worker claim; a failed or timed-out claim can never be revived. */
internal class A0NativeWorkerClaimState {
    enum class State { ARMED, CLAIMING, CLAIMED, REVOKED }
    private val state=AtomicReference(State.ARMED)
    fun begin():Boolean=state.compareAndSet(State.ARMED,State.CLAIMING)
    fun finish(valid:Boolean):Boolean {
        if(!valid) { state.set(State.REVOKED); return false }
        return state.compareAndSet(State.CLAIMING,State.CLAIMED)
    }
    fun isClaimed():Boolean=state.get()==State.CLAIMED
    fun revoke() { state.set(State.REVOKED) }
    fun snapshot():State=state.get()
}

/** Queue entries remain callback-scoped and cannot be retained by a preview. */
internal typealias A0NativeEditionQueueCommit =
    (List<SoulseekBatchPlan.Entry>) -> Boolean

/**
 * The explicit acquisition entry for native edition keys. Dispatch exactly one
 * source, preserving storefront and release identity; never use titles, bare
 * IDs, group/master/playlist keys or another provider as a fallback.
 *
 * The result remains opaque: track entries never escape the preview. Its
 * one-shot submit may only enter the existing queue while the original native
 * evidence and Soulseek DOWNLOAD tickets are atomically current. It grants no
 * standalone executor, P/F or publication authority.
 */
internal class A0NativeEditionPreparation(
    private val observe: suspend (Target, String, A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        () -> Boolean) -> Observation?,
) {
    sealed interface Target {
        data class Itunes(val storefront:String,val albumId:Long):Target {
            override fun toString()="ItunesEdition(redacted)"
        }
        data class AppleMusic(val storefront:String,val albumId:String):Target {
            override fun toString()="AppleMusicEdition(redacted)"
        }
        data class Discogs(val releaseId:Long):Target {
            override fun toString()="DiscogsEdition(redacted)"
        }
    }

    /**
     * The original source-policy evidence survives menu disposal but cannot
     * become another route or be reacquired after revocation. This is only
     * a permission fence; the worker still checks local canonical facts.
     */
    class EvidenceTicket internal constructor(
        private val sourceKey:String,
        private val lease:ProviderReadLease,
        entries:List<SoulseekBatchPlan.Entry>,
        private val generation:Long,
        private val consent:A0AndroidAutoConsent.Ticket?,
        private val workerRevalidate:suspend ()->Boolean,
    ) {
        private val claim=A0NativeWorkerClaimState()
        // The same prepared objects are retained by Downloads' defensive
        // Entry.copy(); an independently rebuilt or reordered batch is not
        // the batch actually observed at this admission boundary.
        private val slots=entries.toList()
        internal fun isBoundForWorker(
            key:String?,gate:ProviderPolicyGate?,entries:List<SoulseekBatchPlan.Entry>,
            expectedGeneration:Long?,expectedConsent:A0AndroidAutoConsent.Ticket?,
        ):Boolean = key==sourceKey && slots.isNotEmpty() && slots==entries &&
            generation==expectedGeneration && consent==expectedConsent && lease.isCurrentFor(gate)

        /** Claim exactly once, re-observing the original provider edition and Room crosswalk. */
        fun claimForWorker(
            key:String?,gate:ProviderPolicyGate?,entries:List<SoulseekBatchPlan.Entry>,
            expectedGeneration:Long?,expectedConsent:A0AndroidAutoConsent.Ticket?,
        ):Boolean {
            if(!isBoundForWorker(key,gate,entries,expectedGeneration,expectedConsent)) {
                claim.revoke()
                return false
            }
            if(!claim.begin())return false
            val refreshed=try {
                runBlocking {
                    withTimeoutOrNull(45_000L) { workerRevalidate() } == true
                }
            }catch(_:Exception) { false }
            val valid=refreshed &&
                isBoundForWorker(key,gate,entries,expectedGeneration,expectedConsent)
            return claim.finish(valid)
        }

        fun isCurrentFor(
            key:String?,gate:ProviderPolicyGate?,entries:List<SoulseekBatchPlan.Entry>,
            expectedGeneration:Long?,expectedConsent:A0AndroidAutoConsent.Ticket?,
        ):Boolean {
            if(!claim.isClaimed())return false
            val valid=isBoundForWorker(key,gate,entries,expectedGeneration,expectedConsent)
            if(!valid)claim.revoke()
            return valid && claim.isClaimed()
        }

        internal fun claimState():A0NativeWorkerClaimState.State=claim.snapshot()

        override fun toString()="NativeEditionEvidenceTicket(redacted)"
    }

    class Observation(
        val trackCount:Int,
        val refresh:suspend ()->Boolean,
        internal val evidenceLease:ProviderReadLease?=null,
        internal val workerRevalidate:suspend ()->Boolean = { false },
        private val commit:suspend (
            ProviderReadLease,Long,()->Boolean,A0NativeEditionQueueCommit,
        )->Boolean = { _,_,_,_ -> false },
    ) {
        internal suspend fun submit(
            downloadLease:ProviderReadLease,expectedGeneration:Long,current:()->Boolean,
            queue:A0NativeEditionQueueCommit,
        ):Boolean = commit(downloadLease,expectedGeneration,current,queue)
        override fun toString()="NativeEditionObservation(redacted)"
    }

    private class Fence(private val current:()->Boolean) {
        private val revoked=AtomicBoolean(false)
        fun revoke() { revoked.set(true) }
        fun isCurrent():Boolean {
            if(revoked.get())return false
            val result=try {
                current()
            }catch(cancelled:CancellationException) {
                revoke()
                throw cancelled
            }catch(_:Exception) { false }
            if(!result)revoke()
            return result && !revoked.get()
        }
    }

    suspend fun prepare(
        key:String,userRequested:Boolean,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        current:()->Boolean,
        commitLease:ProviderReadLease?=null,
        expectedDownloadGeneration:Long?=null,
        expectedConsent:A0AndroidAutoConsent.Ticket?=null,
        registerCancellation:(Job)->(()->Unit) = { {} },
    ):Preview? {
        if(!userRequested)return null
        val target=parse(key) ?:return null
        val fence=Fence(current)
        return try {
            if(!fence.isCurrent())null
            else withCancellation(registerCancellation) {
                if(!fence.isCurrent())return@withCancellation null
                val result=observe(target,UUID.randomUUID().toString(),quality,fence::isCurrent)
                    ?:return@withCancellation null
                if(result.trackCount !in 1..64 || !fence.isCurrent()) {
                    fence.revoke()
                    return@withCancellation null
                }
                Preview(key,result.trackCount,fence::isCurrent,fence::revoke,
                    registerCancellation,result,commitLease,expectedDownloadGeneration,expectedConsent)
            }
        }catch(cancelled:CancellationException) {
            fence.revoke()
            throw cancelled
        }catch(_:Exception) {
            fence.revoke()
            null
        }
    }

    class Preview internal constructor(
        private val sourceKey:String,
        val trackCount:Int,
        private val current:()->Boolean,
        private val revoke:()->Unit,
        private val registerCancellation:(Job)->(()->Unit),
        private val observation:Observation,
        private val downloadLease:ProviderReadLease?,
        private val expectedDownloadGeneration:Long?,
        internal val expectedConsent:A0AndroidAutoConsent.Ticket?,
    ) {
        private val lock=Mutex()
        private var revoked=false
        val authorizesTransfer:Boolean get()=false
        val authorizesPublication:Boolean get()=false

        suspend fun revalidate():Boolean = lock.withLock {
            if(revoked)return@withLock false
            try {
                val valid=current() && withCancellation(registerCancellation) {
                    current() && observation.refresh() && current()
                } && current()
                if(!valid)invalidate()
                valid
            }catch(cancelled:CancellationException) {
                invalidate()
                throw cancelled
            }catch(_:Exception) {
                invalidate()
                false
            }
        }

        /**
         * One-shot bridge into the existing queue. The exact provider proof,
         * local Room facts, download ticket, account generation and current
         * quality/consent are rechecked at the synchronous queue commit.
         */
        internal suspend fun submit(queue:(List<SoulseekBatchPlan.Entry>,Long,String)->Boolean):Boolean =
            submitBound { entries,generation,key,_ -> queue(entries,generation,key) }

        /** Evidence may only be emitted with the exact freshly observed batch. */
        internal suspend fun submitBound(
            queue:(List<SoulseekBatchPlan.Entry>,Long,String,EvidenceTicket?)->Boolean,
        ):Boolean =
            lock.withLock {
                if(revoked)return@withLock false
                val lease=downloadLease
                val generation=expectedDownloadGeneration
                if(lease==null || generation==null) {
                    invalidate()
                    return@withLock false
                }
                try {
                    val callbackUsed=AtomicBoolean(false)
                    val queueAccepted=AtomicBoolean(false)
                    withCancellation(registerCancellation) {
                        current() && observation.submit(lease,generation,current) { entries ->
                            // A provider adapter may not call the admission
                            // callback twice, even if its first call refused.
                            if(!callbackUsed.compareAndSet(false,true) || !current() ||
                                (observation.evidenceLease!=null && entries.size!=trackCount))
                                false
                            else {
                                val accepted=queue(entries,generation,sourceKey,
                                    observation.evidenceLease?.let {
                                        EvidenceTicket(sourceKey,it,entries,generation,expectedConsent,
                                            observation.workerRevalidate)
                                    })
                                if(accepted)queueAccepted.set(true)
                                accepted
                            }
                        }
                    }
                    invalidate()
                    // Report only the actual queue admission, not an
                    // adapter's Boolean claim without invoking the callback.
                    queueAccepted.get()
                }catch(cancelled:CancellationException) {
                    invalidate()
                    throw cancelled
                }catch(_:Exception) {
                    invalidate()
                    false
                }
            }

        private fun invalidate() {
            revoked=true
            revoke()
        }
        override fun toString()="NativeEditionPreparationPreview(redacted)"
    }

    companion object {
        private val itunes=Regex("^itunes:([a-z]{2}):album:([1-9][0-9]{0,18})$")
        private val apple=Regex("^apple_music_web:([a-z]{2}):album:([1-9][0-9]{0,11})$")
        private val discogs=Regex("^discogs:release:([1-9][0-9]{0,11})$")

        fun parse(key:String):Target? {
            if(key.length !in 1..180)return null
            itunes.matchEntire(key)?.let {
                val id=it.groupValues[2].toLongOrNull() ?:return null
                return Target.Itunes(it.groupValues[1],id)
            }
            apple.matchEntire(key)?.let { return Target.AppleMusic(it.groupValues[1],it.groupValues[2]) }
            discogs.matchEntire(key)?.let {
                return Target.Discogs(it.groupValues[1].toLong())
            }
            return null
        }

        fun forReader(reader:A0MusicBrainzAcquisitionCatalogReader,
            hydrateMissing:A0VerifiedEditionCacheHydrator?=null):A0NativeEditionPreparation =
            A0NativeEditionPreparation { target,revision,quality,current ->
                when(target) {
                    is Target.Itunes -> A0ItunesCatalogPreparation(reader,hydrateMissing=hydrateMissing)
                        .prepare(target.storefront,target.albumId,revision,current,quality)
                        ?.let { preview ->
                            Observation(preview.trackCount,preview::revalidate,preview.evidenceLease,
                                workerRevalidate=preview::revalidateForWorker) { lease,expectedGeneration,queueCurrent,queue ->
                                preview.submit(lease,expectedGeneration,queueCurrent,queue)
                            }
                        }
                    is Target.AppleMusic -> A0AppleMusicCatalogPreparation(reader,hydrateMissing=hydrateMissing)
                        .prepare(target.storefront,target.albumId,revision,current,quality)
                        ?.let { preview ->
                            Observation(preview.trackCount,preview::revalidate,preview.evidenceLease,
                                workerRevalidate=preview::revalidateForWorker) { lease,expectedGeneration,queueCurrent,queue ->
                                preview.submit(lease,expectedGeneration,queueCurrent,queue)
                            }
                        }
                    is Target.Discogs -> A0DiscogsCatalogPreparation(reader,hydrateMissing=hydrateMissing)
                        .prepare(target.releaseId,revision,current,quality)
                        ?.let { preview ->
                            Observation(preview.trackCount,preview::revalidate,preview.evidenceLease,
                                workerRevalidate=preview::revalidateForWorker) { lease,expectedGeneration,queueCurrent,queue ->
                                preview.submit(lease,expectedGeneration,queueCurrent,queue)
                            }
                        }
                }
            }

        private suspend fun <T> withCancellation(register:(Job)->(()->Unit),
            block:suspend ()->T):T = coroutineScope {
            val unregister=register(checkNotNull(currentCoroutineContext()[Job]))
            try { block() } finally { unregister() }
        }
    }
}
