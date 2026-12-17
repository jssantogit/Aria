package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.metadata.ItunesCatalogResult
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.music.aria.data.providers.ProviderReadLease
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Link between the native provider session and the canonical Room reader.
 * By default read-only. Explicit preparation may import missing verified
 * metadata via the supplied hydrator; revalidation never writes. No queue
 * entries or P/F authority. Fresh observations belong to the native owner.
 */
internal object A0ItunesRoomEditionPreparation {
    suspend fun prepare(
        session: A0ItunesNativeEditionProof,
        reader: A0MusicBrainzAcquisitionCatalogReader,
        storefront: String,
        albumId: Long,
        lookup: ItunesCatalogResult,
        candidates: List<MusicBrainzCatalogReleaseDetail>,
        candidateObservationComplete: Boolean,
        quality: A0CanonicalAcquisitionIntent.QualityProfileSnapshot =
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
        verifiedReverseUpc: String? = null,
        hydrateMissing: A0VerifiedEditionCacheHydrator? = null,
    ): Preview? = try {
        withLease(session) {
            val proof = session.project(storefront, albumId, lookup, candidates,
                candidateObservationComplete, verifiedReverseUpc) ?: return@withLease null
            val batch = if (hydrateMissing == null) {
                reader.prepareProviderEditionBatch(proof, quality, session::isCurrent)
            } else {
                val graph = candidates.filter {
                    it.musicBrainzId.trim().equals(proof.canonical.releaseMbid, ignoreCase = true)
                }.distinct().singleOrNull() ?: return@withLease null
                hydrateMissing.prepare(proof, graph, quality, session::isCurrent)
            } ?: return@withLease null
            if (!session.isCurrent()) return@withLease null
            Preview(session, reader, batch, storefront, albumId)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    class Preview internal constructor(
        private val session: A0ItunesNativeEditionProof,
        private val reader: A0MusicBrainzAcquisitionCatalogReader,
        private val batch: A0MusicBrainzAcquisitionCatalogReader.PreparedProviderEditionBatch,
        private val storefront: String,
        private val albumId: Long,
    ) {
        private val revoked = AtomicBoolean(false)
        private val checkpoint = Mutex()
        val trackCount: Int get() = batch.trackCount
        val authorizesTransfer: Boolean get() = false
        val authorizesPublication: Boolean get() = false

        /** No generic or local-only checkpoint. Retain the original market,
         * album and native session even if the caller changes its selection. */
        suspend fun revalidate(
            lookup: ItunesCatalogResult,
            candidates: List<MusicBrainzCatalogReleaseDetail>,
            candidateObservationComplete: Boolean,
            verifiedReverseUpc: String? = null,
        ): Boolean = try {
            checkpoint.withLock {
                if (revoked.get()) return@withLock false
                val valid = withLease(session) {
                    val fresh = session.project(storefront, albumId, lookup, candidates,
                        candidateObservationComplete, verifiedReverseUpc) ?: return@withLease false
                    reader.revalidateProviderEditionBatch(batch, fresh, session::isCurrent) &&
                        session.isCurrent()
                }
                if (!valid) revoked.set(true)
                valid && !revoked.get()
            }
        } catch (cancelled: CancellationException) {
            revoked.set(true)
            throw cancelled
        } catch (_: Exception) {
            revoked.set(true)
            false
        }

        /**
         * Worker-owned refresh after queue admission. It deliberately bypasses
         * the menu preview's consumed bit, but still requires the same live
         * provider lease, storefront, album and exact prepared Room batch.
         */
        internal suspend fun revalidateForWorker(
            lookup:ItunesCatalogResult,
            candidates:List<MusicBrainzCatalogReleaseDetail>,
            candidateObservationComplete:Boolean,
            verifiedReverseUpc:String?,
        ):Boolean = try {
            checkpoint.withLock {
                withLease(session) {
                    val fresh=session.project(storefront,albumId,lookup,candidates,
                        candidateObservationComplete,verifiedReverseUpc) ?: return@withLease false
                    batch.withRevalidatedEntries(reader,fresh,session::isCurrent) { true } &&
                        session.isCurrent()
                }
            }
        } catch(cancelled:CancellationException) {
            throw cancelled
        } catch(_:Exception) { false }

        /**
         * Re-observe the same native iTunes album, revalidate every canonical
         * slot and Room fact, then commit the existing queue while both source
         * and DOWNLOAD tickets are still current. No entries escape the callback.
         */
        internal suspend fun submit(
            lookup: ItunesCatalogResult,
            candidates: List<MusicBrainzCatalogReleaseDetail>,
            candidateObservationComplete: Boolean,
            verifiedReverseUpc: String?,
            downloadLease: ProviderReadLease,
            expectedDownloadGeneration:Long,
            current: () -> Boolean,
            queue: A0NativeEditionQueueCommit,
        ): Boolean = try {
            checkpoint.withLock {
                if (revoked.get()) return@withLock false
                val committed = withLease(session) {
                    val fresh = session.project(storefront, albumId, lookup, candidates,
                        candidateObservationComplete, verifiedReverseUpc) ?: return@withLease false
                    batch.withRevalidatedEntries(reader, fresh, session::isCurrent) { entries ->
                        SoulseekActiveSession.commitIfCurrentResult(expectedDownloadGeneration) {
                            session.commitWith(downloadLease) {
                                session.isCurrent() && current() && queue(entries)
                            }
                        }
                    }
                }
                // A submit attempt is one-shot even when queue admission refuses.
                revoked.set(true)
                committed
            }
        } catch (cancelled: CancellationException) {
            revoked.set(true)
            throw cancelled
        } catch (_: Exception) {
            revoked.set(true)
            false
        }

        override fun toString() = "ItunesRoomEditionPreview(redacted)"
    }

    // Register the child job only for the lifetime of this local read.
    // Revocation is allowed to cancel the suspension, not just reject its
    // eventual result. Unregister even when the native session was stale.
    private suspend fun <T> withLease(
        session: A0ItunesNativeEditionProof,
        block: suspend () -> T,
    ): T = coroutineScope {
        val job = checkNotNull(currentCoroutineContext()[Job])
        val unregister = session.cancelJobOnRevoke(job)
        try {
            block()
        } finally {
            unregister()
        }
    }
}
