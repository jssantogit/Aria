package com.music.aria.acquisition.a0

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.download.SoulseekBatchPlan
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Queue entries remain callback-scoped and cannot be retained by a preview. */
internal typealias A0NativeEditionQueueCommit =
    (List<SoulseekBatchPlan.Entry>) -> Boolean

/**
 * The explicit acquisition entry for native edition keys. Dispatch exactly one
 * source, preserving storefront and release identity; never use titles, bare
 * IDs, group/master/playlist keys or another provider as a fallback.
 *
 * The result remains an opaque read-only V2 preview. Even a complete edition
 * does NOT grant an executor, queue admission, P/F or publication authority.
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

    class Observation(
        val trackCount:Int,
        val refresh:suspend ()->Boolean,
        private val commit:suspend (
            ProviderReadLease,()->Boolean,A0NativeEditionQueueCommit,
        )->Boolean = { _,_,_ -> false },
    ) {
        internal suspend fun submit(
            downloadLease:ProviderReadLease,current:()->Boolean,queue:A0NativeEditionQueueCommit,
        ):Boolean = commit(downloadLease,current,queue)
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
        registerCancellation:(Job)->(()->Unit) = { {} },
        commitLease:ProviderReadLease?=null,
        expectedDownloadGeneration:Long?=null,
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
                Preview(result.trackCount,fence::isCurrent,fence::revoke,
                    registerCancellation,result,commitLease,expectedDownloadGeneration)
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
        val trackCount:Int,
        private val current:()->Boolean,
        private val revoke:()->Unit,
        private val registerCancellation:(Job)->(()->Unit),
        private val observation:Observation,
        private val downloadLease:ProviderReadLease?,
        private val expectedDownloadGeneration:Long?,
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
        internal suspend fun submit(queue:(List<SoulseekBatchPlan.Entry>,Long)->Boolean):Boolean =
            lock.withLock {
                if(revoked)return@withLock false
                val lease=downloadLease
                val generation=expectedDownloadGeneration
                if(lease==null || generation==null) {
                    invalidate()
                    return@withLock false
                }
                try {
                    val committed=withCancellation(registerCancellation) {
                        current() && observation.submit(lease,current) { entries ->
                            entries.size==trackCount && entries.isNotEmpty() &&
                                entries.all { entry ->
                                    val prepared=entry.prepared
                                    prepared!=null && prepared.scope==
                                        A0MusicBrainzAcquisitionCatalogReader.Scope.EXACT_EDITION &&
                                        prepared.scopeMatchesIntent
                                } && SoulseekBatchPlan.scopesMatchBatch(entries) &&
                                current() && queue(entries,generation)
                        }
                    }
                    invalidate()
                    committed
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
                            Observation(preview.trackCount,preview::revalidate) { lease,queueCurrent,queue ->
                                preview.submit(lease,queueCurrent,queue)
                            }
                        }
                    is Target.AppleMusic -> A0AppleMusicCatalogPreparation(reader,hydrateMissing=hydrateMissing)
                        .prepare(target.storefront,target.albumId,revision,current,quality)
                        ?.let { preview ->
                            Observation(preview.trackCount,preview::revalidate) { lease,queueCurrent,queue ->
                                preview.submit(lease,queueCurrent,queue)
                            }
                        }
                    is Target.Discogs -> A0DiscogsCatalogPreparation(reader,hydrateMissing=hydrateMissing)
                        .prepare(target.releaseId,revision,current,quality)
                        ?.let { preview ->
                            Observation(preview.trackCount,preview::revalidate) { lease,queueCurrent,queue ->
                                preview.submit(lease,queueCurrent,queue)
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
