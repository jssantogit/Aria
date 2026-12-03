package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.metadata.MusicBrainzCatalogGraph
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogGraphResult
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearch
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchFailure
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchResult
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseHit
import com.music.aria.data.catalog.metadata.collectCompleteMusicBrainzEditionCandidates
import com.music.aria.data.catalog.metadata.discogs.DiscogsClient
import com.music.aria.data.catalog.metadata.discogs.DiscogsEditionAccess
import com.music.aria.data.catalog.metadata.discogs.DiscogsLookupResult
import com.music.aria.data.catalog.metadata.discogs.DiscogsMusicBrainzLinks
import com.music.aria.data.catalog.metadata.discogs.DiscogsRelationResult
import com.music.aria.data.providers.ProviderCapability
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
 * Explicit native Discogs release preparation; uses the existing metadata
 * client (EDITION_METADATA, not memoized browse or search), existing complete
 * MB barcode pager and typed MB Release URL relation lookup. No Master
 * fallback, source scraping or transfer authorization. Default read-only;
 * explicit preparation may import a missing, independently verified graph.
 */
internal class A0DiscogsCatalogPreparation(
    private val reader: A0MusicBrainzAcquisitionCatalogReader,
    private val lookup: suspend (Long) -> DiscogsLookupResult = DiscogsClient(
        enabled = DiscogsEditionAccess.ENABLED, capability = ProviderCapability.EDITION_METADATA,
    )::fetchRelease,
    private val searchPage: suspend (String, Int, Int) -> MusicBrainzCatalogSearchResult<MusicBrainzReleaseHit> =
        MusicBrainzCatalogSearch(capability = ProviderCapability.EDITORIAL_DISCOGRAPHY)::searchReleasesByBarcode,
    private val lookupRelease: suspend (String) -> MusicBrainzCatalogGraphResult<MusicBrainzCatalogReleaseDetail> =
        MusicBrainzCatalogGraph()::lookupRelease,
    private val relation: suspend (String) -> DiscogsRelationResult = DiscogsMusicBrainzLinks()::findRelease,
    private val gate: () -> ProviderPolicyGate? = ProviderRuntime::gateForCacheReadOrNull,
    private val hydrateMissing: A0VerifiedEditionCacheHydrator? = null,
) {
    private data class Observation(val proof: A0ProviderEditionProof.Preview,
        val graph: MusicBrainzCatalogReleaseDetail)

    suspend fun prepare(
        releaseId: Long,
        revision: String,
        current: () -> Boolean,
        quality: A0CanonicalAcquisitionIntent.QualityProfileSnapshot =
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ): Preview? = try {
        if (releaseId !in 1..999_999_999_999L) null else {
            val session = A0DiscogsNativeEditionProof.open(gate(), revision, current)
            if (session == null) null else withLease(session) {
                val observed = observe(session, releaseId) ?: return@withLease null
                val batch = if (hydrateMissing == null) {
                    reader.prepareProviderEditionBatch(observed.proof, quality, session::isCurrent)
                } else hydrateMissing.prepare(observed.proof, observed.graph, quality, session::isCurrent)
                val ready = batch ?: return@withLease null
                if (!session.isCurrent()) return@withLease null
                Preview(
                    session, ready,
                    refresh = {
                        val fresh = observe(session, releaseId)
                        fresh != null && reader.revalidateProviderEditionBatch(ready, fresh.proof, session::isCurrent)
                    },
                    commit = { downloadLease, expectedGeneration, queueCurrent, queue ->
                        val fresh = observe(session, releaseId)
                        fresh != null && ready.withRevalidatedEntries(reader,fresh.proof,session::isCurrent) { entries ->
                            SoulseekActiveSession.commitIfCurrentResult(expectedGeneration) {
                                session.commitWith(downloadLease) {
                                    session.isCurrent() && queueCurrent() && queue(entries)
                                }
                            }
                        }
                    },
                )
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private suspend fun observe(session: A0DiscogsNativeEditionProof,
        releaseId: Long): Observation? {
        if (!session.isCurrent()) return null
        val native = (lookup(releaseId) as? DiscogsLookupResult.Found)?.record ?: return null
        if (!session.isCurrent()) return null
        val record = session.exactRecord(releaseId, native) ?: return null
        val barcode = record.barcodes.singleOrNull() ?: return null
        val hits = collectCompleteMusicBrainzEditionCandidates(
            maxRelevant = 1,
            isRelevant = { true },
            searchPage = { limit, offset ->
                if (session.isCurrent()) searchPage(barcode, limit, offset)
                else MusicBrainzCatalogSearchResult.Failure(MusicBrainzCatalogSearchFailure.UNAVAILABLE)
            },
        ) ?: return null
        val hit = hits.singleOrNull() ?: return null
        if (!session.isCurrent()) return null
        val detail = (lookupRelease(hit.musicBrainzId) as? MusicBrainzCatalogGraphResult.Success)
            ?.value ?: return null
        if (!session.isCurrent() || detail.musicBrainzId != hit.musicBrainzId ||
            hit.releaseGroupMbid?.let { it != detail.groupMbid } == true
        ) return null
        val linked = relation(detail.musicBrainzId)
        if (!session.isCurrent()) return null
        return session.project(releaseId, record, listOf(detail),
            candidateObservationComplete = true, directReleaseRelation = linked)?.let { Observation(it,detail) }
    }

    class Preview internal constructor(
        private val session: A0DiscogsNativeEditionProof,
        private val batch: A0MusicBrainzAcquisitionCatalogReader.PreparedProviderEditionBatch,
        private val refresh: suspend () -> Boolean,
        private val commit: suspend (ProviderReadLease, Long, () -> Boolean, A0NativeEditionQueueCommit) -> Boolean,
    ) {
        private val lock = Mutex()
        private var revoked = false
        val trackCount: Int get() = batch.trackCount
        internal val evidenceLease: ProviderReadLease get() = session.evidenceLease
        val authorizesTransfer: Boolean get() = false
        val authorizesPublication: Boolean get() = false

        suspend fun revalidate(): Boolean = lock.withLock {
            if (revoked) return@withLock false
            try {
                val valid = session.isCurrent() && withLease(session) { refresh() } && session.isCurrent()
                if (!valid) revoked = true
                valid
            } catch (cancelled: CancellationException) {
                revoked = true
                throw cancelled
            } catch (_: Exception) {
                revoked = true
                false
            }
        }

        /** Fresh native/Room checkpoint for the queued worker; independent of the consumed menu preview. */
        internal suspend fun refreshForWorker():Boolean = lock.withLock {
            try {
                session.isCurrent() && withLease(session) { refresh() } && session.isCurrent()
            } catch(cancelled:CancellationException) {
                throw cancelled
            } catch(_:Exception) { false }
        }

        /** Fresh native observation + exact Room proof + atomic source/download queue commit. */
        internal suspend fun submit(
            downloadLease: ProviderReadLease,
            expectedDownloadGeneration:Long,
            current: () -> Boolean,
            queue: A0NativeEditionQueueCommit,
        ): Boolean = lock.withLock {
            if (revoked) return@withLock false
            try {
                val committed = session.isCurrent() && withLease(session) {
                    session.isCurrent() && commit(downloadLease,expectedDownloadGeneration,current,queue)
                }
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

        override fun toString() = "DiscogsCatalogPreparationPreview(redacted)"
    }

    companion object {
        private suspend fun <T> withLease(
            session: A0DiscogsNativeEditionProof, block: suspend () -> T,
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
