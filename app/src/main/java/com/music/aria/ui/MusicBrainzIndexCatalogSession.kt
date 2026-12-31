package com.music.aria.ui

import com.music.aria.data.catalog.metadata.MusicBrainzIndexAndroidRuntime
import com.music.aria.data.catalog.metadata.MusicBrainzShardLookupAdapter
import com.music.aria.data.catalog.metadata.MusicBrainzShardResolution
import com.music.aria.data.catalog.metadata.discoveryDescriptor
import com.music.aria.data.catalog.metadata.discoveryDescriptorMiss
import kotlinx.coroutines.CancellationException
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.BuiltInProviderKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.util.UUID

/** Retry suppression belongs to the exact authorization/runtime epoch that
 * performed the attempt, not just a genre label or editorial generation. */
internal class MusicBrainzIndexRetryWindow(
    private val attemptedAt: Long,
    private val scopeIsCurrent: () -> Boolean,
) {
    fun blocks(now: Long, intervalMs: Long): Boolean =
        scopeIsCurrent() && now - attemptedAt in 0L until intervalMs
}

/**
 * ViewModel-owned optional MusicBrainz index reader. Visibility, editorial
 * generation, the actual provider gate and the installed floor are independent
 * guards. Last.fm and ListenBrainz neither enable nor populate this session.
 */
internal class MusicBrainzIndexCatalogSession(
    private val wallClock: () -> Long = { System.currentTimeMillis() / 1000L },
    private val monotonicClock: () -> Long = android.os.SystemClock::elapsedRealtime,
) {
    private data class Visibility(val route: String?, val generation: Long)
    private data class Published(
        val visibility: Visibility,
        val editorialGeneration: Long,
        val coordinator: MusicBrainzInstalledIndexDiscoveryCoordinator,
        val session: MusicBrainzIndexGenreDiscoveryLeaseSession,
        val currentRequest: () -> MusicBrainzIndexGenreDiscoveryRequest?,
    )
    @Volatile private var visibility = Visibility(null, 0)
    @Volatile private var published: Published? = null
    private val mutex = Mutex()
    private var lastAttempt: MusicBrainzIndexRetryWindow? = null
    // Accessed under refresh mutex; retain only completed, lease-checked proofs.
    private val retained = LinkedHashMap<String, Published>()
    private var retainedRuntime: Any? = null

    /** Called by the mounted genre surface, not by every background source. */
    @Synchronized fun setVisibleRoute(route: String?) {
        if (visibility.route == route) return
        visibility = Visibility(route, visibility.generation + 1)
        published = null
    }

    @Synchronized fun clearVisibleRoute(route: String) {
        if (visibility.route == route) setVisibleRoute(null)
    }

    suspend fun refresh(
        route: String, exactTag: String, nativeGenreMbid: UUID?, editorialGeneration: Long,
        isEditorialCurrent: () -> Boolean,
        onProgress: (suspend (MusicBrainzShardResolution) -> Unit)? = null,
    ): MusicBrainzShardResolution? {
        val trace = CatalogDecisionTrace.begin(BuiltInProviderKeys.MUSICBRAINZ, CatalogEditorialSurface.GENRE, "index_refresh", exactTag)
        trace?.event("index", "requested")
        fun miss(reason: String): MusicBrainzShardResolution? {
            trace?.event("index", reason)
            return null
        }
        // Capture the visibility epoch BEFORE waiting. An A → B → A navigation
        // must not revive a queued request for the first A.
        val visible = visibility
        fun routeCurrent() = visible.route == route && visibility == visible && isEditorialCurrent()
        if (!routeCurrent() || exactTag.isBlank()) return miss("stale_route_or_empty_tag")
        // Waiting remains cancellable and must not consume the retry budget.
        try {
            mutex.lock()
        } catch (cancelled: CancellationException) {
            trace?.event("index", "cancelled_waiting_for_session")
            throw cancelled
        }
        fun observed(reason: String, resolution: MusicBrainzShardResolution) {
            trace?.event("index", reason, resolution.attemptedLookups, resolution.candidates.size,
                counts = mapOf("unavailableLookups" to resolution.unavailableLookups,
                    "rejectedEvidence" to resolution.rejectedEvidence))
            trace?.event("index_status", resolution.status.name)
        }
        try {
            if (!routeCurrent()) return miss("stale_route_after_wait")
            val config = MusicBrainzIndexAndroidRuntime.current() ?: return miss("runtime_unavailable")
            val owner = ProviderRuntime.gateOrNull() ?: return miss("gate_unavailable")
            val lease = acquireMusicBrainzIndexGenreDiscoveryLease(owner) ?: return miss("lease_denied")
            fun authorized() = routeCurrent() && ProviderRuntime.gateOrNull() === owner &&
                lease.isCurrent() && MusicBrainzIndexAndroidRuntime.current() === config
            if (!authorized()) return miss("authorization_or_generation_changed")

            if (retainedRuntime !== config) {
                retained.clear()
                retainedRuntime = config
            }
            val previous = (published?.takeIf { it.visibility == visible } ?: retained[route])?.takeIf {
                it.editorialGeneration == editorialGeneration &&
                    it.session.session.request.descriptor.exactTag == exactTag &&
                    (nativeGenreMbid == null || it.session.session.request.descriptor.genreMbid == nativeGenreMbid)
            }
            if (previous != null) {
                val request = previous.session.session.request
                fun activeRetainedRequest() = request.takeIf { authorized() }
                val current = previous.coordinator.currentResolution(
                    previous.session, ::activeRetainedRequest, wallClock(), LIVE_PROOF_SECONDS,
                )
                if (!authorized()) return miss("authorization_or_generation_changed")
                if (current?.candidates?.isNotEmpty() == true) {
                    published = previous.copy(visibility = visible, currentRequest = ::activeRetainedRequest)
                    observed("reused_current_resolution", current)
                    return current
                }
                retained.remove(route)
            }
            published = null
            val now = monotonicClock()
            if (lastAttempt?.blocks(now, RETRY_MILLIS) == true) return miss("retry_suppressed")
            // Capture the old lease/owner/config/route closure. A revoked lease
            // can never delay an otherwise newly authorized index attempt.
            lastAttempt = MusicBrainzIndexRetryWindow(now, ::authorized)
            val job = currentCoroutineContext()[Job] ?: return null
            val unregister = lease.cancelJobOnRevoke(job)
            try {
                val prepared = withContext(Dispatchers.IO) {
                    if (!authorized()) { miss("authorization_or_generation_changed"); return@withContext null }
                    val manifest = CatalogDecisionTrace.within(trace) {
                        config.prepareManifest(
                            wallClock(), MAX_SNAPSHOT_SECONDS, ::authorized,
                        )
                    }
                    if (manifest == null) { miss("manifest_unavailable"); return@withContext null }
                    trace?.event("index", "manifest_ready", counts = mapOf("count_entries" to manifest.entries.size))
                    val descriptor = manifest.discoveryDescriptor(exactTag, nativeGenreMbid)
                    if (descriptor == null) {
                        miss(manifest.discoveryDescriptorMiss(exactTag, nativeGenreMbid))
                        return@withContext null
                    }
                    val coordinator = MusicBrainzInstalledIndexDiscoveryCoordinator(
                        config.store, MusicBrainzShardLookupAdapter(), clock = wallClock,
                        maxSnapshotAgeSeconds = MAX_SNAPSHOT_SECONDS,
                    )
                    coordinator to descriptor
                } ?: return null
                trace?.event("index", "descriptor_ready")
                currentCoroutineContext().ensureActive()
                if (!authorized()) return miss("authorization_or_generation_changed")
                val (coordinator, descriptor) = prepared
                val request = MusicBrainzIndexGenreDiscoveryRequest(route, editorialGeneration, descriptor)
                fun activeRequest() = request.takeIf { authorized() }
                val session = CatalogDecisionTrace.within(trace) {
                    coordinator.resolve(request, ::activeRequest, onProgress = if (onProgress == null) null else { partial ->
                        val resolution = coordinator.currentResolution(partial, ::activeRequest, wallClock(), LIVE_PROOF_SECONDS)
                        if (resolution != null && resolution.candidates.isNotEmpty() && authorized()) {
                            published = Published(visible, editorialGeneration, coordinator, partial, ::activeRequest)
                            if (authorized()) {
                                observed("published_progress", resolution)
                                onProgress(resolution)
                            }
                        }
                    })
                } ?: return miss("shard_resolution_unavailable")
                val resolution = coordinator.currentResolution(
                    session, ::activeRequest, wallClock(), LIVE_PROOF_SECONDS,
                ) ?: return miss("live_resolution_unavailable")
                currentCoroutineContext().ensureActive()
                if (!authorized()) return miss("authorization_or_generation_changed")
                val completed = Published(visible, editorialGeneration, coordinator, session, ::activeRequest)
                published = completed
                if (!authorized()) return miss("authorization_or_generation_changed")
                if (resolution.candidates.isNotEmpty()) {
                    retained.remove(route)
                    retained[route] = completed
                    while (retained.size > 12) retained.remove(retained.keys.first())
                }
                observed("published", resolution)
                return resolution
            } catch (cancelled: CancellationException) {
                trace?.event("index", "cancelled")
                throw cancelled
            } finally {
                unregister()
            }
        } finally {
            mutex.unlock()
        }
    }

    /** No network, stale display state or alternate source can authorize this action. */
    fun currentResolutionForAction(route: String): MusicBrainzShardResolution? {
        val current = published ?: return null
        if (current.visibility.route != route || current.visibility != visibility) return null
        val resolution = current.coordinator.currentResolutionForAction(
            current.session, current.currentRequest, LIVE_PROOF_SECONDS,
        )
        return resolution?.takeIf { published === current && current.visibility == visibility }
    }

    private companion object {
        // A signed snapshot is a candidate seed; only live evidence has a time budget.
        const val MAX_SNAPSHOT_SECONDS = Long.MAX_VALUE
        const val LIVE_PROOF_SECONDS = 15L * 60
        const val RETRY_MILLIS = 15L * 60 * 1000
    }
}
