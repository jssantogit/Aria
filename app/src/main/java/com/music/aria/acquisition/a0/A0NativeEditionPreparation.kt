package com.music.aria.acquisition.a0

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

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
        val nativeQueueSnapshot:(()->A0NativeQueueAdmission.Snapshot?)?=null,
        val evidenceCurrent:()->Boolean={true},
        val refresh:suspend ()->Boolean,
    ) {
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
    ):Preview? = prepareInternal(key,userRequested,quality,current,registerCancellation,false)?.preview

    /** Separate explicit V1 handoff; a generic read-only preview can never
     * turn itself into a download request. No legacy source fallback. */
    suspend fun prepareForQueue(
        key:String,userRequested:Boolean,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        current:()->Boolean,
        registerCancellation:(Job)->(()->Unit) = { {} },
    ):A0NativeQueueAdmission? =
        prepareInternal(key,userRequested,quality,current,registerCancellation,true)?.admission

    private data class Prepared(val preview:Preview,val admission:A0NativeQueueAdmission?)
    private suspend fun prepareInternal(
        key:String,userRequested:Boolean,
        quality:A0CanonicalAcquisitionIntent.QualityProfileSnapshot,
        current:()->Boolean,
        registerCancellation:(Job)->(()->Unit),
        queueRequested:Boolean,
    ):Prepared? {
        if(!userRequested)return null
        val target=parse(key) ?:return null
        val fence=Fence(current)
        return try {
            if(!fence.isCurrent())null
            else withCancellation(registerCancellation) {
                if(!fence.isCurrent())return@withCancellation null
                val result=observe(target,UUID.randomUUID().toString(),quality,fence::isCurrent)
                    ?:return@withCancellation null
                if(result.trackCount !in 1..64 || !fence.isCurrent() || !result.evidenceCurrent()) {
                    fence.revoke()
                    return@withCancellation null
                }
                val evidenceCurrent={fence.isCurrent() && result.evidenceCurrent()}
                val preview=Preview(result.trackCount,evidenceCurrent,fence::revoke,
                    registerCancellation,result.refresh)
                val admission=if(queueRequested) {
                    result.nativeQueueSnapshot?.invoke()?.bind(key,result.trackCount,quality,
                        evidenceCurrent,preview::revalidate) ?:return@withCancellation null
                } else null
                if(!evidenceCurrent())return@withCancellation null
                Prepared(preview,admission)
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
        private val refresh:suspend ()->Boolean,
    ) {
        private val lock=Mutex()
        private var revoked=false
        val authorizesTransfer:Boolean get()=false
        val authorizesPublication:Boolean get()=false

        suspend fun revalidate():Boolean = lock.withLock {
            if(revoked)return@withLock false
            try {
                val valid=current() && withCancellation(registerCancellation) {
                    current() && refresh() && current()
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
                        ?.let { Observation(it.trackCount,it::nativeQueueSnapshot,it::evidenceCurrent,it::revalidate) }
                    is Target.AppleMusic -> A0AppleMusicCatalogPreparation(reader,hydrateMissing=hydrateMissing)
                        .prepare(target.storefront,target.albumId,revision,current,quality)
                        ?.let { Observation(it.trackCount,it::nativeQueueSnapshot,it::evidenceCurrent,it::revalidate) }
                    is Target.Discogs -> A0DiscogsCatalogPreparation(reader,hydrateMissing=hydrateMissing)
                        .prepare(target.releaseId,revision,current,quality)
                        ?.let { Observation(it.trackCount,it::nativeQueueSnapshot,it::evidenceCurrent,it::revalidate) }
                }
            }

        private suspend fun <T> withCancellation(register:(Job)->(()->Unit),
            block:suspend ()->T):T = coroutineScope {
            val unregister=register(checkNotNull(currentCoroutineContext()[Job]))
            try { block() } finally { unregister() }
        }
    }
}
