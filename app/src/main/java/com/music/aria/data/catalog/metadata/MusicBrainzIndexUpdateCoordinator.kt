package com.music.aria.data.catalog.metadata

import java.security.PublicKey

/** One bounded update attempt per day after success; transient failures retry sooner.
 * The committed store remains authoritative; a network failure never resets its floor.
 */
internal class MusicBrainzIndexUpdateCoordinator(
    private val store: MusicBrainzDurableBundleStore,
    private val pinnedKey: PublicKey,
) {
    private var credentialRevision: Long? = null
    private var nextCheckAt: Long = 0L

    @Synchronized
    fun refresh(
        now: Long,
        maxAge: Long,
        elapsedMillis: Long,
        revision: Long,
        isAuthorized: () -> Boolean,
        discover: () -> AriaIndexReleaseClient.Release?,
    ): MusicBrainzVerifiedManifest? {
        if (!isAuthorized() || elapsedMillis < 0L) return null
        if (credentialRevision != revision) {
            credentialRevision = revision
            nextCheckAt = 0L
        }
        if (elapsedMillis < nextCheckAt) return null
        nextCheckAt = elapsedMillis + RETRY_MILLIS
        val release = discover() ?: return null
        if (!isAuthorized()) return null
        val floor = store.currentFloor()
        if (floor != null && release.generation < floor.generation) return null
        val result = MusicBrainzIndexPackageProvisioner(
            store, pinnedKey, release.source, expectedGeneration = release.generation,
            expectedEntries = release.entryCount, allowFallback = false, reuseInstalledShards = true,
        ).currentManifest(now, maxAge, isAuthorized)
        if (result == null || !isAuthorized() || !store.isCurrent(result.floor)) return null
        nextCheckAt = elapsedMillis + SUCCESS_MILLIS
        // Orphan cleanup is never required to make the just committed floor usable.
        if (isAuthorized()) store.cleanupUnreferencedBundles()
        return result.takeIf { isAuthorized() && store.isCurrent(it.floor) }
    }

    private companion object {
        const val RETRY_MILLIS = 15L * 60 * 1000
        const val SUCCESS_MILLIS = 24L * 60 * 60 * 1000
    }
}
