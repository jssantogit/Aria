package com.music.aria.acquisition.a0

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.download.SoulseekBatchPlan
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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
        data class MusicBrainz(val releaseMbid:String):Target {
            override fun toString()="MusicBrainzEdition(redacted)"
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
        private val workerRefresh:suspend ()->Boolean,
        private val revokeSource:()->Unit,
    ) {
        enum class ClaimRefusal {
            ALREADY_CLAIMED_OR_REVOKED, INVALID_TICKET, REQUEST_INVALIDATED,
            SOURCE_REFRESH_TIMEOUT, SOURCE_REFRESH_REJECTED, SOURCE_REFRESH_FAILED, CANCELLED,
        }
        private enum class State { ARMED, CLAIMING, CLAIMED, REVOKED }
        private val state=AtomicReference(State.ARMED)
        private val sourceClosed=AtomicBoolean(false)
        @Volatile private var lastClaimRefusal:ClaimRefusal?=null
        val claimRefusal:ClaimRefusal? get()=lastClaimRefusal
        // The same prepared objects are retained by Downloads' defensive
        // Entry.copy(); an independently rebuilt or reordered batch is not
        // the batch actually observed at this admission boundary.
        private val slots=entries.toList()

        private fun matches(
            key:String?,gate:ProviderPolicyGate?,entries:List<SoulseekBatchPlan.Entry>,
            expectedGeneration:Long?,expectedConsent:A0AndroidAutoConsent.Ticket?,
        ):Boolean = key==sourceKey && slots.isNotEmpty() && slots==entries &&
            generation==expectedGeneration && expectedGeneration!=null &&
            consent!=null && consent==expectedConsent && lease.isCurrentFor(gate)

        /** Queue admission may only consume an unclaimed, freshly issued ticket. */
        fun isCurrentFor(
            key:String?,gate:ProviderPolicyGate?,entries:List<SoulseekBatchPlan.Entry>,
            expectedGeneration:Long?,expectedConsent:A0AndroidAutoConsent.Ticket?,
        ):Boolean = state.get()==State.ARMED &&
            matches(key,gate,entries,expectedGeneration,expectedConsent)

        /** The actual worker must prove that its one-shot provider refresh succeeded. */
        fun isClaimedFor(
            key:String?,gate:ProviderPolicyGate?,entries:List<SoulseekBatchPlan.Entry>,
            expectedGeneration:Long?,expectedConsent:A0AndroidAutoConsent.Ticket?,
        ):Boolean = state.get()==State.CLAIMED &&
            matches(key,gate,entries,expectedGeneration,expectedConsent)

        /** Fresh native-provider and exact Room checkpoint before A3 or sockets. */
        suspend fun claim(
            key:String?,gate:ProviderPolicyGate?,entries:List<SoulseekBatchPlan.Entry>,
            expectedGeneration:Long?,expectedConsent:A0AndroidAutoConsent.Ticket?,
            current:()->Boolean,
        ):Boolean {
            if(!state.compareAndSet(State.ARMED,State.CLAIMING)) {
                lastClaimRefusal=ClaimRefusal.ALREADY_CLAIMED_OR_REVOKED
                return false
            }
            return try {
                if(!matches(key,gate,entries,expectedGeneration,expectedConsent)) {
                    lastClaimRefusal=ClaimRefusal.INVALID_TICKET
                    revoke()
                    false
                } else if(!current()) {
                    lastClaimRefusal=ClaimRefusal.REQUEST_INVALIDATED
                    revoke()
                    false
                } else {
                    val refreshed=withTimeoutOrNull(45_000L) { workerRefresh() }
                    when {
                        refreshed==null -> {
                            lastClaimRefusal=ClaimRefusal.SOURCE_REFRESH_TIMEOUT
                            revoke()
                            false
                        }
                        !refreshed -> {
                            lastClaimRefusal=ClaimRefusal.SOURCE_REFRESH_REJECTED
                            revoke()
                            false
                        }
                        !current() -> {
                            lastClaimRefusal=ClaimRefusal.REQUEST_INVALIDATED
                            revoke()
                            false
                        }
                        !matches(key,gate,entries,expectedGeneration,expectedConsent) -> {
                            lastClaimRefusal=ClaimRefusal.INVALID_TICKET
                            revoke()
                            false
                        }
                        !state.compareAndSet(State.CLAIMING,State.CLAIMED) -> {
                            lastClaimRefusal=ClaimRefusal.ALREADY_CLAIMED_OR_REVOKED
                            revoke()
                            false
                        }
                        else -> {
                            lastClaimRefusal=null
                            closeSource()
                            true
                        }
                    }
                }
            }catch(cancelled:CancellationException) {
                lastClaimRefusal=ClaimRefusal.CANCELLED
                revoke()
                throw cancelled
            }catch(_:Exception) {
                lastClaimRefusal=ClaimRefusal.SOURCE_REFRESH_FAILED
                revoke()
                false
            }
        }

        private fun closeSource() {
            if(sourceClosed.compareAndSet(false,true))revokeSource()
        }
        fun revoke() {
            state.set(State.REVOKED)
            closeSource()
        }
        override fun toString()="NativeEditionEvidenceTicket(redacted)"
    }

    class Observation(
        val trackCount:Int,
        val refresh:suspend ()->Boolean,
        internal val evidenceLease:ProviderReadLease?=null,
        internal val workerRefresh:suspend ()->Boolean=refresh,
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

    private class Fence(current:()->Boolean) {
        private val revoked=AtomicBoolean(false)
        private val routeDetached=AtomicBoolean(false)
        // Drop the Compose/UI closure as soon as the explicit queue commit
        // transfers authority to the worker; do not retain an Activity.
        private val current=AtomicReference<(() -> Boolean)?>(current)
        fun revoke() { revoked.set(true) }
        fun detachRoute() {
            if(!revoked.get()) {
                current.set(null)
                routeDetached.set(true)
            }
        }
        fun isCurrent():Boolean {
            if(revoked.get())return false
            val check=current.get()
            val result=if(routeDetached.get() || check==null)true else try {
                check()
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
        diagnosticScope:Int=0,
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
                Preview(key,result.trackCount,fence::isCurrent,fence::revoke,fence::detachRoute,
                    registerCancellation,result,commitLease,expectedDownloadGeneration,expectedConsent,diagnosticScope)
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
        private val detachRoute:()->Unit,
        private val registerCancellation:(Job)->(()->Unit),
        private val observation:Observation,
        private val downloadLease:ProviderReadLease?,
        private val expectedDownloadGeneration:Long?,
        internal val expectedConsent:A0AndroidAutoConsent.Ticket?,
        internal val diagnosticScope:Int=0,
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
            submitBound { entries,generation,key,ticket ->
                try { queue(entries,generation,key) } finally { ticket?.revoke() }
            }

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
                val callbackUsed=AtomicBoolean(false)
                val queueAccepted=AtomicBoolean(false)
                try {
                    withCancellation(registerCancellation) {
                        current() && observation.submit(lease,generation,current) { entries ->
                            // A provider adapter may not call the admission
                            // callback twice, even if its first call refused.
                            if(!callbackUsed.compareAndSet(false,true) || !current() ||
                                (observation.evidenceLease!=null && entries.size!=trackCount))
                                false
                            else {
                                val ticket=observation.evidenceLease?.let {
                                    EvidenceTicket(sourceKey,it,entries,generation,expectedConsent,
                                        observation.workerRefresh,revoke)
                                }
                                // Detach only after the provider adapter has refreshed
                                // and revalidated the exact Room batch at queue commit.
                                if(ticket!=null)detachRoute() else revoke()
                                val accepted=try {
                                    queue(entries,generation,sourceKey,ticket)
                                }catch(error:Exception) {
                                    ticket?.revoke()
                                    throw error
                                }
                                if(accepted)queueAccepted.set(true) else ticket?.revoke()
                                accepted
                            }
                        }
                    }
                    revoked=true
                    if(!queueAccepted.get())invalidate()
                    // The queue callback, not the adapter's Boolean, is the
                    // authority for whether a worker request was actually admitted.
                    queueAccepted.get()
                }catch(cancelled:CancellationException) {
                    if(queueAccepted.get()) {
                        revoked=true
                        detachRoute()
                    } else invalidate()
                    throw cancelled
                }catch(_:Exception) {
                    if(queueAccepted.get()) {
                        revoked=true
                        detachRoute()
                        true
                    } else {
                        invalidate()
                        false
                    }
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
        private val musicBrainz=Regex("^musicbrainz:release:([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})$")
        private val discogs=Regex("^discogs:release:([1-9][0-9]{0,11})$")

        fun parse(key:String):Target? {
            if(key.length !in 1..180)return null
            itunes.matchEntire(key)?.let {
                val id=it.groupValues[2].toLongOrNull() ?:return null
                return Target.Itunes(it.groupValues[1],id)
            }
            apple.matchEntire(key)?.let { return Target.AppleMusic(it.groupValues[1],it.groupValues[2]) }
            musicBrainz.matchEntire(key)?.let { return Target.MusicBrainz(it.groupValues[1]) }
            discogs.matchEntire(key)?.let {
                return Target.Discogs(it.groupValues[1].toLong())
            }
            return null
        }

        fun forReader(reader:A0MusicBrainzAcquisitionCatalogReader,
            hydrateMissing:A0VerifiedEditionCacheHydrator?=null,diagnosticScope:Int=0):A0NativeEditionPreparation =
            A0NativeEditionPreparation { target,revision,quality,current ->
                when(target) {
                    is Target.Itunes -> A0ItunesCatalogPreparation(reader,hydrateMissing=hydrateMissing)
                        .prepare(target.storefront,target.albumId,revision,current,quality)
                        ?.let { preview ->
                            Observation(trackCount=preview.trackCount,refresh=preview::revalidate,
                                evidenceLease=preview.evidenceLease,workerRefresh=preview::refreshForWorker) { lease,expectedGeneration,queueCurrent,queue ->
                                    preview.submit(lease,expectedGeneration,queueCurrent,queue)
                                }
                        }
                    is Target.AppleMusic -> observeNativeApple(target,quality,current,diagnosticScope)
                    is Target.MusicBrainz -> observeDirectMusicBrainz(target,reader,hydrateMissing,quality,current,diagnosticScope)
                    is Target.Discogs -> A0DiscogsCatalogPreparation(reader,hydrateMissing=hydrateMissing)
                        .prepare(target.releaseId,revision,current,quality)
                        ?.let { preview ->
                            Observation(trackCount=preview.trackCount,refresh=preview::revalidate,
                                evidenceLease=preview.evidenceLease,workerRefresh=preview::refreshForWorker) { lease,expectedGeneration,queueCurrent,queue ->
                                    preview.submit(lease,expectedGeneration,queueCurrent,queue)
                                }
                        }
                }
            }

        private suspend fun observeDirectMusicBrainz(
            target:Target.MusicBrainz,reader:A0MusicBrainzAcquisitionCatalogReader,
            hydrator:A0VerifiedEditionCacheHydrator?,
            quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
            current:()->Boolean,diagnosticScope:Int,
        ):Observation? {
            fun report(reason:Enum<*>,count:Int=-1) {
                A0AcquisitionDiagnostics.emit(diagnosticScope,A0AcquisitionDiagnostics.Phase.SOURCE_READ_RESULT,
                    reason,count=count)
            }
            val gate=com.music.aria.data.providers.ProviderRuntime.gateOrNull()
            val lease=ProviderReadLease.acquire(gate,listOf(
                com.music.aria.data.providers.ProviderCapability.EDITORIAL_DISCOGRAPHY to
                    com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ,
                com.music.aria.data.providers.ProviderCapability.IDENTITY to
                    com.music.aria.data.providers.BuiltInProviderKeys.MUSICBRAINZ,
            )) ?:run { report(A0AcquisitionDiagnostics.AdmissionReason.SOURCE_PROVIDER_DISABLED); return null }
            fun valid()=current() && lease.isCurrent()
            suspend fun observe():List<A0MusicBrainzAcquisitionCatalogReader.PreparedTrack>? =
                withCancellation(lease::cancelJobOnRevoke) {
                    if(!valid()) {
                        report(A0AcquisitionDiagnostics.AdmissionReason.AUTHORIZATION_REVOKED)
                        return@withCancellation null
                    }
                    A0AcquisitionDiagnostics.emit(diagnosticScope,A0AcquisitionDiagnostics.Phase.SOURCE_READ_START)
                    val result=com.music.aria.data.catalog.metadata.MusicBrainzCatalogGraph().lookupRelease(target.releaseMbid)
                    val graph=(result as? com.music.aria.data.catalog.metadata.MusicBrainzCatalogGraphResult.Success)?.value
                    if(graph==null || graph.musicBrainzId!=target.releaseMbid) {
                        report(A0AcquisitionDiagnostics.AdmissionReason.SOURCE_READ_FAILED)
                        return@withCancellation null
                    }
                    if(!A0MusicBrainzAcquisitionCatalogReader.directEditionComplete(graph)) {
                        report(A0AcquisitionDiagnostics.AdmissionReason.SOURCE_INCOMPLETE,graph.tracks.size)
                        return@withCancellation null
                    }
                    val prepared=if(hydrator!=null)hydrator.prepareDirectMusicBrainz(graph,quality,::valid)
                        else reader.prepareDirectEdition(graph,quality)
                    if(prepared==null || !valid()) {
                        report(A0AcquisitionDiagnostics.AdmissionReason.CATALOG_PREPARATION_UNAVAILABLE)
                        return@withCancellation null
                    }
                    val preflight=reader.preflight(prepared)
                    report(preflight,prepared.size)
                    prepared.takeIf { preflight==A0MusicBrainzAcquisitionCatalogReader.Preflight.READY && valid() }
                }
            val prepared=observe() ?:return null
            val entries=prepared.map { SoulseekBatchPlan.fromPrepared(it)?.copy(directMusicBrainzSource=true) ?:return null }
            if(!SoulseekBatchPlan.scopesMatchBatch(entries))return null
            suspend fun refresh():Boolean {
                val fresh=observe()
                val ok=fresh!=null && fresh.size==prepared.size && prepared.zip(fresh).all { (a,b) -> a.matchesFresh(b) }
                A0AcquisitionDiagnostics.emit(diagnosticScope,A0AcquisitionDiagnostics.Phase.SOURCE_REFRESH,
                    if(ok)A0AcquisitionDiagnostics.AdmissionReason.READY else A0AcquisitionDiagnostics.AdmissionReason.SOURCE_CHANGED)
                return ok
            }
            return Observation(entries.size,refresh=::refresh,evidenceLease=lease,workerRefresh=::refresh) {
                    downloadLease,generation,queueCurrent,queue ->
                refresh() && SoulseekActiveSession.commitIfCurrentResult(generation) {
                    lease.commitWith(downloadLease) { valid() && queueCurrent() && queue(entries) }
                }
            }
        }

        /** AMS is authoritative for its own slots. MB crosswalk is optional
         * enrichment, never a condition of native acquisition admission. */
        private suspend fun observeNativeApple(
            target:Target.AppleMusic,quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
            current:()->Boolean,diagnosticScope:Int,
        ):Observation? {
            fun reject(reason:A0AcquisitionDiagnostics.AdmissionReason):Observation? {
                A0AcquisitionDiagnostics.emit(diagnosticScope,A0AcquisitionDiagnostics.Phase.SOURCE_READ_RESULT,reason)
                return null
            }
            val gate=com.music.aria.data.providers.ProviderRuntime.gateForCacheReadOrNull()
                ?:return reject(A0AcquisitionDiagnostics.AdmissionReason.PROVIDER_GATE_MISSING)
            val proof=A0AppleMusicSourceEditionProof.open(gate,current)
                ?:return reject(A0AcquisitionDiagnostics.AdmissionReason.SOURCE_PROVIDER_DISABLED)
            val catalog=com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCatalog(
                com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebPolicyTransport())
            val gateway=com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebEditorialGateway(catalog,gate)
            suspend fun observe()=withCancellation(proof.evidenceLease::cancelJobOnRevoke) {
                proof.observe(gateway,target.storefront,target.albumId,diagnosticScope)
            }
            val edition=observe() ?:return null
            val entries=SoulseekBatchPlan.fromNativeEdition(edition,quality)
                ?:return reject(A0AcquisitionDiagnostics.AdmissionReason.SOURCE_INVALID_SLOT)
            suspend fun refresh():Boolean {
                val ok=observe()==edition && proof.isCurrent()
                A0AcquisitionDiagnostics.emit(diagnosticScope,A0AcquisitionDiagnostics.Phase.SOURCE_REFRESH,
                    if(ok) A0AcquisitionDiagnostics.AdmissionReason.READY else A0AcquisitionDiagnostics.AdmissionReason.SOURCE_CHANGED,
                    count=entries.size)
                return ok
            }
            return Observation(entries.size,refresh=::refresh,evidenceLease=proof.evidenceLease,
                workerRefresh=::refresh) { lease,generation,queueCurrent,queue ->
                refresh() && SoulseekActiveSession.commitIfCurrentResult(generation) {
                    proof.evidenceLease.commitWith(lease) {
                        proof.isCurrent() && queueCurrent() && queue(entries)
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
