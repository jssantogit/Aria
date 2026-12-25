package com.music.aria.ui

import com.music.aria.data.catalog.metadata.MusicBrainzDurableBundleStore
import com.music.aria.data.catalog.metadata.MusicBrainzManifestFloor
import com.music.aria.data.catalog.metadata.MusicBrainzShardLookupAdapter
import com.music.aria.data.catalog.metadata.MusicBrainzShardResolution
import com.music.aria.data.catalog.metadata.MusicBrainzSignedShardSessionResult
import com.music.aria.data.catalog.metadata.resolveInstalledMusicBrainzShard
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** A completed index read retains its own independent community/search lease. */
internal data class MusicBrainzIndexGenreDiscoveryLeaseSession(
    val session: MusicBrainzIndexGenreDiscoverySession,
    val lease: ProviderReadLease,
    /** The exact gate instance that issued the lease; replacing the gate invalidates the session. */
    val owner: ProviderPolicyGate,
)

/**
 * Orchestrates only the installed signed index. It cannot enroll a key, install
 * payloads, or advance the generation floor. Community permission is distinct
 * from Last.fm; the provider registry requires independent configuration
 * and the runtime gate requires explicit permission.
 */
internal class MusicBrainzInstalledIndexDiscoveryCoordinator(
    private val store: MusicBrainzDurableBundleStore,
    private val lookupAdapter: MusicBrainzShardLookupAdapter,
    private val gate: () -> ProviderPolicyGate? = { ProviderRuntime.gateOrNull() },
    private val clock: () -> Long = { System.currentTimeMillis() / 1000L },
    private val maxSnapshotAgeSeconds: Long,
) {
    private val mutex = Mutex()

    init {
        require(maxSnapshotAgeSeconds >= 0L)
    }

    suspend fun resolve(
        request: MusicBrainzIndexGenreDiscoveryRequest,
        activeRequest: () -> MusicBrainzIndexGenreDiscoveryRequest?,
        limit: Int = 12,
        maxLookups: Int = 24,
        onProgress: (suspend (MusicBrainzIndexGenreDiscoveryLeaseSession) -> Unit)? = null,
    ): MusicBrainzIndexGenreDiscoveryLeaseSession? {
        if (request.route.isBlank() || request.generation < 0L ||
            !mutex.tryLock()
        ) return null
        try {
            val owner = gate() ?: return null
            val lease = acquireMusicBrainzIndexGenreDiscoveryLease(owner) ?: return null
            if (gate() !== owner || !lease.isCurrent() || activeRequest() != request) return null
            val job = currentCoroutineContext()[Job] ?: return null
            val unregister = lease.cancelJobOnRevoke(job)
            try {
                val expectedFloor = withContext(Dispatchers.IO) { store.currentFloor() }
                    ?: return null
                fun authorized() = gate() === owner && lease.isCurrent()
                fun currentRequest() = activeRequest() == request
                fun current() = authorized() && currentRequest()
                if (!current() || !store.isCurrent(expectedFloor)) return null
                val signed = withContext(Dispatchers.IO) {
                    resolveInstalledMusicBrainzShard(
                        store = store,
                        expectedFloor = expectedFloor,
                        expectedDescriptor = request.descriptor,
                        limit = limit,
                        maxLookups = maxLookups,
                        maxAgeSeconds = maxSnapshotAgeSeconds,
                        clock = clock,
                        isAuthorized = ::authorized,
                        isRequestCurrent = ::currentRequest,
                        onProgress = if (onProgress == null) null else { partial ->
                            if (current() && store.isCurrent(expectedFloor) &&
                                partial.floor == expectedFloor && partial.descriptor == request.descriptor) {
                                onProgress(MusicBrainzIndexGenreDiscoveryLeaseSession(
                                    MusicBrainzIndexGenreDiscoverySession(request, partial), lease, owner))
                            }
                        },
                        supplementalRecordingMbids = ariaIndexV2SupplementalMbids(
                            request.route, request.descriptor.exactTag,
                        ),
                        lookup = { recording ->
                            lookupAdapter.lookup(recording, request.descriptor.exactTag, ::current)
                        },
                    )
                }
                currentCoroutineContext().ensureActive()
                if (!current() || !store.isCurrent(expectedFloor)) return null
                val resolved = signed as? MusicBrainzSignedShardSessionResult.Resolved ?: return null
                if (resolved.floor != expectedFloor || resolved.descriptor != request.descriptor)
                    return null
                return MusicBrainzIndexGenreDiscoveryLeaseSession(
                    MusicBrainzIndexGenreDiscoverySession(request, signed),
                    lease,
                    owner,
                )
            } finally {
                unregister()
            }
        } finally {
            mutex.unlock()
        }
    }

    /**
     * Re-read the floor and request supplier before and after projection. The
     * caller must supply a live route/generation lookup, not a captured value;
     * invoke this again before a card action is dispatched.
     */
    suspend fun currentResolution(
        state: MusicBrainzIndexGenreDiscoveryLeaseSession,
        activeRequest: () -> MusicBrainzIndexGenreDiscoveryRequest?,
        nowEpochSeconds: Long = clock(),
        maxLiveProofAgeSeconds: Long,
    ): MusicBrainzShardResolution? = withContext(Dispatchers.IO) {
        val request = state.session.request
        fun authorized() = gate() === state.owner && state.lease.isCurrent()
        if (activeRequest() != request || !authorized()) return@withContext null
        val floor: MusicBrainzManifestFloor = store.currentFloor() ?: return@withContext null
        if (activeRequest() != request || !authorized() || !store.isCurrent(floor))
            return@withContext null
        val resolution = currentMusicBrainzIndexGenreDiscoveryResolution(
            state.session,
            activeRequest(),
            floor,
            nowEpochSeconds,
            maxSnapshotAgeSeconds,
            maxLiveProofAgeSeconds,
            authorized(),
        ) ?: return@withContext null
        if (activeRequest() != request || !authorized() || !store.isCurrent(floor))
            return@withContext null
        resolution
    }
    /** Action-time check without waiting on the installer or doing network I/O. */
    fun currentResolutionForAction(
        state: MusicBrainzIndexGenreDiscoveryLeaseSession,
        activeRequest: () -> MusicBrainzIndexGenreDiscoveryRequest?,
        maxLiveProofAgeSeconds: Long,
    ): MusicBrainzShardResolution? {
        val request = state.session.request
        fun authorized() = gate() === state.owner && state.lease.isCurrent()
        if (activeRequest() != request || !authorized()) return null
        val floor = store.tryCurrentFloor() ?: return null
        val resolution = currentMusicBrainzIndexGenreDiscoveryResolution(
            state.session, activeRequest(), floor, clock(),
            maxSnapshotAgeSeconds, maxLiveProofAgeSeconds, authorized(),
        ) ?: return null
        if (activeRequest() != request || !authorized() || store.tryCurrentFloor() != floor) return null
        return resolution
    }

}
