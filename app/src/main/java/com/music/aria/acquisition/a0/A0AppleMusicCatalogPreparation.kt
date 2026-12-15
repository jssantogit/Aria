package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.metadata.MusicBrainzCatalogGraph
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogGraphResult
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearch
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchResult
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseHit
import com.music.aria.data.catalog.metadata.collectCompleteMusicBrainzEditionCandidates
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebCatalog
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebEditorialGateway
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebEditorialResult
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebOutcome
import com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebPolicyTransport
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCallResult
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

/** Explicit Apple Music native read + existing MusicBrainz barcode pager + Room.
 * No iTunes request, inferred barcode or queue authority. Default read-only;
 * explicit preparation may import a missing, independently verified graph.
 * Bounded complete barcode discovery followed by exact edition/slot proof.
 */
internal class A0AppleMusicCatalogPreparation(
    private val reader: A0MusicBrainzAcquisitionCatalogReader,
    private val catalog: AppleMusicWebCatalog = AppleMusicWebCatalog(AppleMusicWebPolicyTransport()),
    private val searchPage: suspend (String, Int, Int) -> MusicBrainzCatalogSearchResult<MusicBrainzReleaseHit> =
        MusicBrainzCatalogSearch(capability = ProviderCapability.EDITORIAL_DISCOGRAPHY)::searchReleasesByBarcode,
    private val lookupRelease: suspend (String) -> MusicBrainzCatalogGraphResult<MusicBrainzCatalogReleaseDetail> =
        MusicBrainzCatalogGraph()::lookupRelease,
    private val gate: () -> ProviderPolicyGate? = ProviderRuntime::gateForCacheReadOrNull,
    private val hydrateMissing: A0VerifiedEditionCacheHydrator? = null,
) {
    private data class Observation(val proof: A0ProviderEditionProof.Preview,
        val graph: MusicBrainzCatalogReleaseDetail)

    suspend fun prepare(
        storefront: String,
        albumId: String,
        revision: String,
        current: () -> Boolean,
        quality: A0CanonicalAcquisitionIntent.QualityProfileSnapshot =
            A0CanonicalAcquisitionIntent.QualityProfileSnapshot(),
    ): Preview? = try {
        val policy = gate()
        val session = A0AppleMusicNativeEditionProof.open(policy, revision, current)
        if (policy == null || session == null ||
            !Regex("^[a-z]{2}$").matches(storefront) || !Regex("^[1-9][0-9]{0,11}$").matches(albumId)
        ) null else {
            val gateway = AppleMusicWebEditorialGateway(catalog, policy)
            withLease(session) {
                val observed = observe(session, gateway, storefront, albumId) ?: return@withLease null
                val batch = if (hydrateMissing == null) {
                    reader.prepareProviderEditionBatch(observed.proof, quality, session::isCurrent)
                } else hydrateMissing.prepare(observed.proof, observed.graph, quality, session::isCurrent)
                val ready = batch ?: run {
                    A0AcquisitionDiagnostics.emit(A0AcquisitionDiagnostics.newScope(),
                        A0AcquisitionDiagnostics.Phase.ACTION_REFUSED,ObservationRefusal.CANONICAL_CACHE_NOT_READY)
                    return@withLease null
                }
                if (!session.isCurrent()) return@withLease null
                Preview(
                    session, ready,
                    refresh = {
                        val fresh = observe(session, gateway, storefront, albumId)
                        fresh != null && reader.revalidateProviderEditionBatch(ready, fresh.proof, session::isCurrent)
                    },
                    commit = { downloadLease, expectedGeneration, queueCurrent, queue ->
                        val fresh = observe(session, gateway, storefront, albumId)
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

    private enum class ObservationRefusal {
        AUTHORIZATION_CHANGED, NATIVE_ALBUM_READ_FAILED, NATIVE_RESPONSE_MISMATCH,
        NATIVE_ALBUM_EVIDENCE_INCOMPLETE, BARCODE_ENUMERATION_INCOMPLETE,
        BARCODE_NOT_FOUND, CANONICAL_RELEASE_READ_FAILED, CANONICAL_RELEASE_MISMATCH,
        EDITION_PROOF_UNRESOLVED, CANONICAL_CACHE_NOT_READY,
    }

    private suspend fun observe(
        session: A0AppleMusicNativeEditionProof,
        gateway: AppleMusicWebEditorialGateway,
        storefront: String,
        albumId: String,
    ): Observation? {
        val scope=A0AcquisitionDiagnostics.newScope()
        fun reject(reason:ObservationRefusal):Observation? {
            A0AcquisitionDiagnostics.emit(scope,A0AcquisitionDiagnostics.Phase.ACTION_REFUSED,reason)
            return null
        }
        if (!session.isCurrent()) return reject(ObservationRefusal.AUTHORIZATION_CHANGED)
        val result: AppleMusicWebEditorialResult<AppleMusicWebAlbum> =
            (gateway.album(albumId, storefront) as? ProviderCallResult.Success)?.value
                ?: return reject(ObservationRefusal.NATIVE_ALBUM_READ_FAILED)
        if (!session.isCurrent() || result.provider != BuiltInProviderKeys.APPLE_MUSIC_WEB ||
            result.capability != ProviderCapability.EDITORIAL_DISCOGRAPHY || result.storefront != storefront
        ) return reject(ObservationRefusal.NATIVE_RESPONSE_MISMATCH)
        val album = session.exactAlbum(storefront, albumId, result.outcome)
            ?: return reject(ObservationRefusal.NATIVE_ALBUM_EVIDENCE_INCOMPLETE)
        val barcode = album.identity.upc ?: return reject(ObservationRefusal.NATIVE_ALBUM_EVIDENCE_INCOMPLETE)
        val hits = collectCompleteMusicBrainzEditionCandidates(
            maxRelevant = 12,
            isRelevant = { true },
            searchPage = { limit, offset ->
                if (!session.isCurrent()) {
                    MusicBrainzCatalogSearchResult.Failure(
                        com.music.aria.data.catalog.metadata.MusicBrainzCatalogSearchFailure.UNAVAILABLE)
                } else searchPage(barcode, limit, offset)
            },
        ) ?: return reject(ObservationRefusal.BARCODE_ENUMERATION_INCOMPLETE)
        if(hits.isEmpty())return reject(ObservationRefusal.BARCODE_NOT_FOUND)
        val details=mutableListOf<MusicBrainzCatalogReleaseDetail>()
        for(hit in hits) {
            if(!session.isCurrent())return reject(ObservationRefusal.AUTHORIZATION_CHANGED)
            val detail=(lookupRelease(hit.musicBrainzId) as? MusicBrainzCatalogGraphResult.Success)
                ?.value ?:return reject(ObservationRefusal.CANONICAL_RELEASE_READ_FAILED)
            if(!session.isCurrent() || detail.musicBrainzId!=hit.musicBrainzId ||
                hit.releaseGroupMbid?.let { it!=detail.groupMbid }==true)
                return reject(ObservationRefusal.CANONICAL_RELEASE_MISMATCH)
            details.add(detail)
        }
        val proof=session.project(storefront,albumId,AppleMusicWebOutcome.Complete(album),
            details,candidateObservationComplete=true) ?:return reject(ObservationRefusal.EDITION_PROOF_UNRESOLVED)
        val selected=details.singleOrNull { it.musicBrainzId==proof.canonical.releaseMbid }
            ?:return reject(ObservationRefusal.EDITION_PROOF_UNRESOLVED)
        A0AcquisitionDiagnostics.emit(scope,A0AcquisitionDiagnostics.Phase.ACTION_READY,count=details.size)
        return Observation(proof,selected)
    }

    class Preview internal constructor(
        private val session: A0AppleMusicNativeEditionProof,
        private val batch: A0MusicBrainzAcquisitionCatalogReader.PreparedProviderEditionBatch,
        private val refresh: suspend () -> Boolean,
        private val commit: suspend (ProviderReadLease, Long, () -> Boolean, A0NativeEditionQueueCommit) -> Boolean,
    ) {
        private val mutex = Mutex()
        private var revoked = false
        val trackCount: Int get() = batch.trackCount
        internal val evidenceLease: ProviderReadLease get() = session.evidenceLease
        val authorizesTransfer: Boolean get() = false
        val authorizesPublication: Boolean get() = false

        suspend fun revalidate(): Boolean = mutex.withLock {
            if (revoked) return@withLock false
            try {
                val valid = session.isCurrent() && withLease(session) { refresh() } &&
                    session.isCurrent()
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
        internal suspend fun refreshForWorker():Boolean = mutex.withLock {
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
        ): Boolean = mutex.withLock {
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

        override fun toString() = "AppleMusicCatalogPreparationPreview(redacted)"
    }

    companion object {
        private suspend fun <T> withLease(
            session: A0AppleMusicNativeEditionProof,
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
