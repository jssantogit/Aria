package com.music.aria.ui

import com.music.aria.data.catalog.metadata.MusicBrainzIndexAndroidRuntime
import com.music.aria.data.catalog.metadata.MusicBrainzShardLookupAdapter
import com.music.aria.data.catalog.metadata.MusicBrainzShardResolution
import com.music.aria.data.catalog.metadata.discoveryDescriptor
import com.music.aria.data.providers.ProviderRuntime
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
    ): MusicBrainzShardResolution? {
        if (!mutex.tryLock()) return null
        try {
            val visible = visibility
            fun routeCurrent() = visible.route == route && visibility == visible && isEditorialCurrent()
            if (!routeCurrent() || exactTag.isBlank()) return null
            val config = MusicBrainzIndexAndroidRuntime.current() ?: return null
            val owner = ProviderRuntime.gateOrNull() ?: return null
            val lease = acquireMusicBrainzIndexGenreDiscoveryLease(owner) ?: return null
            fun authorized() = routeCurrent() && ProviderRuntime.gateOrNull() === owner &&
                lease.isCurrent() && MusicBrainzIndexAndroidRuntime.current() === config
            if (!authorized()) return null

            val previous = published?.takeIf {
                it.visibility == visible && it.editorialGeneration == editorialGeneration
            }
            if (previous != null) {
                val current = previous.coordinator.currentResolution(
                    previous.session, previous.currentRequest, wallClock(), LIVE_PROOF_SECONDS,
                )
                if (!authorized()) return null
                if (current?.candidates?.isNotEmpty() == true) return current
            }
            published = null
            val now = monotonicClock()
            if (lastAttempt?.blocks(now, RETRY_MILLIS) == true) return null
            // Capture the old lease/owner/config/route closure. A revoked lease
            // can never delay an otherwise newly authorized index attempt.
            lastAttempt = MusicBrainzIndexRetryWindow(now, ::authorized)
            val job = currentCoroutineContext()[Job] ?: return null
            val unregister = lease.cancelJobOnRevoke(job)
            try {
                val prepared = withContext(Dispatchers.IO) {
                    if (!authorized()) return@withContext null
                    val manifest = config.prepareManifest(
                        wallClock(), MAX_SNAPSHOT_SECONDS, ::authorized,
                    ) ?: return@withContext null
                    val descriptor = manifest.discoveryDescriptor(exactTag, nativeGenreMbid) ?: return@withContext null
                    val coordinator = MusicBrainzInstalledIndexDiscoveryCoordinator(
                        config.store, MusicBrainzShardLookupAdapter(), clock = wallClock,
                        maxSnapshotAgeSeconds = MAX_SNAPSHOT_SECONDS,
                    )
                    coordinator to descriptor
                } ?: return null
                currentCoroutineContext().ensureActive()
                if (!authorized()) return null
                val (coordinator, descriptor) = prepared
                val request = MusicBrainzIndexGenreDiscoveryRequest(route, editorialGeneration, descriptor)
                fun activeRequest() = request.takeIf { authorized() }
                val session = coordinator.resolve(request, ::activeRequest) ?: return null
                val resolution = coordinator.currentResolution(
                    session, ::activeRequest, wallClock(), LIVE_PROOF_SECONDS,
                ) ?: return null
                currentCoroutineContext().ensureActive()
                if (!authorized()) return null
                published = Published(visible, editorialGeneration, coordinator, session, ::activeRequest)
                if (!authorized()) return null
                return resolution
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
