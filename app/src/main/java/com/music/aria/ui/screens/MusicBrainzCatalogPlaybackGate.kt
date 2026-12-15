package com.music.aria.ui.screens

import com.music.aria.data.catalog.CanonicalBrowseLibrary
import com.music.aria.playback.CanonicalCollectionIntent
import com.music.aria.playback.CanonicalCollectionIntentPlan
import com.music.aria.playback.CanonicalCollectionIntentPlanner
import java.util.Locale

/** Typed MusicBrainz adapter for the shared catalog-to-library playback gate. */
internal class MusicBrainzCatalogPlaybackGate(
    trustedRecordingId: suspend (String) -> String?,
    browse: suspend () -> CanonicalBrowseLibrary,
    planner: CanonicalCollectionIntentPlanner,
    /** Privacy-safe reason only; no MBIDs, provider URLs or user-entered titles. */
    private val traceOutcome: (String) -> Unit = {},
    /** Production fetches just the trusted RecordingId; legacy callers retain browse(). */
    browseSelected: suspend (List<String>) -> CanonicalBrowseLibrary = { browse() },
) {
    private val shared = CatalogLibraryPlaybackGate(
        trustedRecordingId = { reference -> trustedRecordingId(reference.externalId) },
        browseSelected = browseSelected,
        planner = planner,
        traceOutcome = traceOutcome,
    )

    suspend fun plan(mbid: String, intent: CanonicalCollectionIntent): CanonicalCollectionIntentPlan? {
        val id = mbid.trim().lowercase(Locale.ROOT).takeIf(MBID::matches) ?: run {
            traceOutcome("invalid_mbid")
            return null
        }
        return shared.plan(CatalogLibraryTrackReference("musicbrainz", id), intent)
    }

    private companion object {
        val MBID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
