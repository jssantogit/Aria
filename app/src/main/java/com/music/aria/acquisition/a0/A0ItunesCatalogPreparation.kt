package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.metadata.AppleAlbumEditionEvidenceSource
import com.music.aria.data.catalog.metadata.ItunesCatalogClient
import com.music.aria.data.catalog.metadata.ItunesCatalogResult
import com.music.aria.data.catalog.metadata.MusicBrainzBarcodeEditionEvidenceSource
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.ProviderReadLease
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Explicit native read path, independent of UI and transfer. Reuse IDM's
 * exact album lookup and bounded complete edition discovery, including its
 * independent reverse-UPC verifier. Default read-only; explicit preparation
 * may import missing verified metadata. Never enqueue from here.
 * No caller-supplied assertion that candidate discovery was complete.
 */
internal class A0ItunesCatalogPreparation(
    private val reader: A0MusicBrainzAcquisitionCatalogReader,
    private val lookupAlbum: suspend (Long, String) -> ItunesCatalogResult =
        ItunesCatalogClient()::lookupAlbum,
    private val evidenceSource: AppleAlbumEditionEvidenceSource =
        MusicBrainzBarcodeEditionEvidenceSource(),
    private val gate: () -> ProviderPolicyGate? = ProviderRuntime::gateForCacheReadOrNull,
    private val hydrateMissing: A0VerifiedEditionCacheHydrator? = null,
) {
    private data class Observation(
        val lookup: ItunesCatalogResult.Success,
        val candidates: List<MusicBrainzCatalogReleaseDetail>,
        val verifiedReverseUpc: String?,
    )

    suspend fun prepare(
        storefront: String,
        albumId: Long,
        revision: String,
        current: () -> Boolean,
        quality: A0CanonicalAcquisitionIntent.QualityProfileSnapshot =
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ): Preview? = try {
        if (!Regex("^[a-z]{2}$").matches(storefront) || albumId <= 0L) null
        else {
            val session = A0ItunesNativeEditionProof.open(gate(), revision, current)
            if (session == null) null
            else withLease(session) {
                val observed = observe(session, storefront, albumId) ?: return@withLease null
                val local = A0ItunesRoomEditionPreparation.prepare(
                    session, reader, storefront, albumId, observed.lookup, observed.candidates,
                    candidateObservationComplete = true, quality = quality,
                    verifiedReverseUpc = observed.verifiedReverseUpc,
                    hydrateMissing = hydrateMissing,
                ) ?: return@withLease null
                if (!session.isCurrent()) return@withLease null
                Preview(
                    session, local,
                    refresh = {
                        observe(session, storefront, albumId)?.let {
                            local.revalidate(it.lookup, it.candidates, true, it.verifiedReverseUpc)
                        } ?: false
                    },
                    workerRefresh = {
                        observe(session, storefront, albumId)?.let {
                            local.revalidateForWorker(it.lookup,it.candidates,true,it.verifiedReverseUpc)
                        } ?: false
                    },
                    commit = { downloadLease, expectedGeneration, queueCurrent, queue ->
                        val fresh = observe(session, storefront, albumId)
                        fresh != null && local.submit(fresh.lookup, fresh.candidates, true,
                            fresh.verifiedReverseUpc, downloadLease, expectedGeneration, queueCurrent, queue)
                    },
                )
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private suspend fun observe(
        session: A0ItunesNativeEditionProof,
        storefront: String,
        albumId: Long,
    ): Observation? {
        if (!session.isCurrent()) return null
        val response = lookupAlbum(albumId, storefront) as? ItunesCatalogResult.Success ?: return null
        // Freeze the same native rows before discovery and Room projection.
        val lookup = response.copy(items = response.items.toList())
        if (!session.isCurrent()) return null
        val album = session.exactAlbum(storefront, albumId, lookup) ?: return null
        val evidence = evidenceSource.discover(album) ?: return null
        if (!session.isCurrent()) return null
        return Observation(lookup, evidence.editions.toList(), evidence.verifiedAppleUpc)
    }

    class Preview internal constructor(
        private val session: A0ItunesNativeEditionProof,
        private val local: A0ItunesRoomEditionPreparation.Preview,
        private val refresh: suspend () -> Boolean,
        private val workerRefresh: suspend () -> Boolean,
        private val commit: suspend (ProviderReadLease, Long, () -> Boolean, A0NativeEditionQueueCommit) -> Boolean,
    ) {
        private val mutex = Mutex()
        private var revoked = false
        val trackCount: Int get() = local.trackCount
        internal val evidenceLease: ProviderReadLease get() = session.evidenceLease
        val authorizesTransfer: Boolean get() = false
        val authorizesPublication: Boolean get() = false

        /**
         * Explicit refresh only. No background requests, no retry, no new
         * lease after revocation. The original source/edition stays bound.
         */
        suspend fun revalidate(): Boolean = mutex.withLock {
            if (revoked) return@withLock false
            try {
                val result = session.isCurrent() && withLease(session) { refresh() } &&
                    session.isCurrent()
                if (!result) revoked = true
                result
            } catch (cancelled: CancellationException) {
                revoked = true
                throw cancelled
            } catch (_: Exception) {
                revoked = true
                false
            }
        }

        /** Fresh source/Room checkpoint owned by the queued worker, not the disposed menu. */
        internal suspend fun refreshForWorker():Boolean = mutex.withLock {
            try {
                session.isCurrent() && withLease(session) { workerRefresh() } && session.isCurrent()
            } catch(cancelled:CancellationException) {
                throw cancelled
            } catch(_:Exception) { false }
        }

        /** Fresh native observation + exact Room proof + atomic provider/download queue commit. */
        internal suspend fun submit(
            downloadLease: ProviderReadLease,
            expectedDownloadGeneration:Long,
            current: () -> Boolean,
            queue: A0NativeEditionQueueCommit,
        ): Boolean = mutex.withLock {
            if (revoked) return@withLock false
            try {
                val committed = session.isCurrent() && withLease(session) {
                    session.isCurrent() && commit(downloadLease, expectedDownloadGeneration, current, queue)
                }
                // Submission is one-shot; a refused queue requires a new explicit preparation.
                revoked = true
                committed
            } catch (cancelled: CancellationException) {
                revoked = true
                throw cancelled
            } catch (_: Exception) {
                revoked = true
                false
            }
        }

        override fun toString() = "ItunesCatalogPreparationPreview(redacted)"
    }

    companion object {
        private suspend fun <T> withLease(
            session: A0ItunesNativeEditionProof,
            block: suspend () -> T,
        ): T = coroutineScope {
            val unregister = session.cancelJobOnRevoke(checkNotNull(currentCoroutineContext()[Job]))
            try {
                block()
            } finally {
                unregister()
            }
        }
    }
}
