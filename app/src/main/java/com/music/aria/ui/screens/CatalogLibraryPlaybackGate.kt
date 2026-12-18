package com.music.aria.ui.screens

import com.music.aria.data.catalog.CanonicalBrowseLibrary
import com.music.aria.data.catalog.SpotifyCanonicalAssetCandidate
import com.music.aria.playback.CanonicalCollectionIntent
import com.music.aria.playback.CanonicalAmsPreviewSlot
import com.music.aria.playback.CanonicalCollectionSelection
import com.music.aria.playback.AmsPreviewRoute
import com.music.aria.data.model.Song
import com.music.aria.playback.CanonicalCollectionIntentPlan
import com.music.aria.playback.CanonicalCollectionIntentPlanner
import com.music.aria.playback.CollectionIntentRejection
import com.music.aria.playback.RoomCanonicalQueueResolver
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** A provider-scoped recording reference. It is not a MediaAsset or playback grant. */
internal data class CatalogLibraryTrackReference(
    val providerKey: String,
    val externalId: String,
    val title: String = "",
    val artist: String = "",
    val durationMs: Long? = null,
    val isrc: String? = null,
    val albumTitle: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
)

/**
 * Reuse a bounded local candidate projection. Textual resolution
 * is provisional: it never merges recordings or persists an external alias.
 * Preserve version qualifiers, reject partial/ambiguous results and demand
 * positive duration evidence. Only a unique local rendition may be selected.
 */
internal fun uniqueCatalogLocalMetadataRecording(
    reference: CatalogLibraryTrackReference,
    candidates: List<SpotifyCanonicalAssetCandidate>,
    requireDuration: Boolean = true,
    candidateLimit: Int = 50,
    allowMissingLocalDuration: Boolean = false,
): String? {
    val duration = reference.durationMs?.takeIf { it > 0 }
    if ((requireDuration && duration == null) || reference.title.isBlank() ||
        reference.artist.isBlank() || candidateLimit <= 0 || candidates.size >= candidateLimit) return null
    fun normalized(raw: String): String = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
        .replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
    val expectedTitle = normalized(reference.title)
    val expectedArtist = normalized(reference.artist)
    val matches = candidates.filter { row ->
        row.providerKey == RoomCanonicalQueueResolver.LOCAL_PROVIDER &&
            row.recordingId.isNotBlank() && row.mediaAssetId.isNotBlank() &&
            normalized(row.title) == expectedTitle &&
            normalized(row.artistDisplay) == expectedArtist &&
            (duration == null || (allowMissingLocalDuration && (row.durationMs ?: 0L) <= 0L) || row.durationMs?.let {
                it > 0 && abs(it.toDouble() - duration.toDouble()) <= 2_000
            } == true) &&
            (row.uri.startsWith("content://", ignoreCase = true) ||
                row.uri.startsWith("file://", ignoreCase = true))
    }.distinctBy { it.recordingId to it.mediaAssetId }
    // Multiple local assets may be copies of the same canonical Recording.
    // Identity is ambiguous only when more than one Recording survives.
    return matches.map { it.recordingId }.distinct().singleOrNull()
}

/**
 * Local-first bridge from a provider-owned recording to the existing
 * canonical queue planner. A claimed identity always outranks text.
 * A linked but unavailable recording must not fall through to a different one.
 * Callers own source membership and permission checks; playback is revalidated
 * by the existing canonical session command.
 */
internal class CatalogLibraryPlaybackGate(
    private val trustedRecordingId: suspend (CatalogLibraryTrackReference) -> String?,
    private val browseSelected: suspend (List<String>) -> CanonicalBrowseLibrary,
    private val planner: CanonicalCollectionIntentPlanner,
    private val provisionalLocalRecordingId: suspend (CatalogLibraryTrackReference) -> String? = { null },
    private val traceOutcome: (String) -> Unit = {},
    private val resolveBatch: (suspend (List<CatalogLibraryTrackReference>) -> List<String?>)? = null,
) {
    suspend fun plan(
        reference: CatalogLibraryTrackReference,
        intent: CanonicalCollectionIntent,
    ): CanonicalCollectionIntentPlan? {
        if (!safePart(reference.providerKey) || !safePart(reference.externalId)) {
            traceOutcome("invalid_reference")
            return null
        }
        val recordingId = resolve(reference) ?: run {
            traceOutcome("unlinked_recording")
            return null
        }
        val snapshot = browseSelected(listOf(recordingId))
        // This bridge exists specifically for full audio owned by the local
        // library. A canonical provider link must never silently choose a
        // remote/server asset when the local copy is missing.
        val library = CanonicalBrowseLibrary(snapshot.tracks.map { row ->
            row.copy(availableAssets = row.availableAssets.filter {
                it.providerKey == RoomCanonicalQueueResolver.LOCAL_PROVIDER
            })
        })
        val plan = planner.preview(
            recordingIds = listOf(recordingId),
            intent = intent,
            library = library,
            preferSingleLocalCopy = true,
        )
        val allowed = plan.rejected.isEmpty() && plan.selections.size == 1
        if (allowed && resolve(reference) != recordingId) {
            traceOutcome("identity_changed")
            return null
        }
        val reason = if (allowed) "ready" else when (plan.rejected.firstOrNull()?.reason) {
            CollectionIntentRejection.AMBIGUOUS_ASSET -> "ambiguous_asset"
            CollectionIntentRejection.NO_ASSET -> "no_asset"
            CollectionIntentRejection.RECORDING_UNAVAILABLE -> "recording_unavailable"
            CollectionIntentRejection.AMBIGUOUS_RECORDING -> "ambiguous_recording"
            CollectionIntentRejection.INVALID_ASSET -> "invalid_asset"
            CollectionIntentRejection.RESOLUTION_MISMATCH -> "resolution_mismatch"
            else -> "not_ready"
        }
        traceOutcome(reason)
        return plan.takeIf { allowed }?.let { accepted ->
            accepted.copy(selections = accepted.selections.map {
                it.copy(catalogRecordingSourceId = reference.sourceRecordingRoute())
            })
        }
    }

    /** Resolve an explicitly requested available subset in one canonical
     * browse and planner batch. A tapped occurrence must itself resolve. */
    suspend fun planCollection(
        references: List<CatalogLibraryTrackReference>,
        intent: CanonicalCollectionIntent,
        requireFirst: Boolean,
        shuffle: Boolean = false,
        selectedIndex: Int? = if (requireFirst) 0 else null,
        amsPreviews: List<Song> = emptyList(),
    ): CatalogLibraryCollectionPlan? {
        if (references.isEmpty() || references.size > CanonicalCollectionIntentPlanner.MAX_INPUT_SIZE) return null
        // Only exact AMS source rows may supply their own preview. Other
        // providers remain local-only; no cross-catalog or title fallback.
        val previewsById = amsPreviews.filter {
            it.isAudioPreview && AmsPreviewRoute.fromScopedId(it.videoId) != null &&
                it.localUri == null && it.localPath == null && it.title.isNotBlank()
        }.groupBy { it.videoId }.mapValues { (_, rows) -> rows.distinct().singleOrNull() }
        fun previewAt(index: Int): Song? = references[index].let { reference ->
            if (reference.providerKey != "apple_music_web") null
            else previewsById[reference.externalId]?.takeIf {
                it.title == reference.title && it.artist == reference.artist
            }
        }
        val memo = resolveDistinct(references)
        val resolved = references.map { memo[it] }
        if (selectedIndex != null && (selectedIndex !in resolved.indices ||
                (resolved[selectedIndex] == null && previewAt(selectedIndex) == null))) {
            traceOutcome("selected_unlinked")
            return null
        }
        val ids = resolved.filterNotNull().distinct()
        if (ids.isEmpty() && references.indices.none { previewAt(it) != null }) return null
        val snapshot = if (ids.isEmpty()) CanonicalBrowseLibrary.EMPTY else browseSelected(ids)
        val library = CanonicalBrowseLibrary(snapshot.tracks.map { row ->
            row.copy(availableAssets = row.availableAssets.filter {
                it.providerKey == RoomCanonicalQueueResolver.LOCAL_PROVIDER
            })
        })
        val planned = planner.preview(ids, intent, library, preferSingleLocalCopy = true)
        val selected = planned.selections
        if (selected.isEmpty() && references.indices.none { previewAt(it) != null }) {
            traceOutcome("collection_unavailable"); return null
        }
        val selectedById = selected.associateBy { it.recordingId }
        if (selectedIndex != null && resolved[selectedIndex]?.let { it in selectedById } != true &&
            previewAt(selectedIndex) == null) {
            traceOutcome("selected_unavailable")
            return null
        }
        // A scan or another reference in this collection may have invalidated
        // an earlier identity while we were planning the queue. Never submit
        // a stale selection, even if its audio asset still exists.
        val selectedIds = selected.mapTo(HashSet()) { it.recordingId }
        val recheck = memo.filterValues { it != null && it in selectedIds }
        val verified = resolveDistinct(recheck.keys.toList())
        if (recheck.any { (reference, id) -> verified[reference] != id }) {
            traceOutcome("identity_changed")
            return null
        }
        // Only the suffix is inserted after the selected song in the existing queue.
        // The availability count, however, always describes the complete source membership.
        val availableOccurrences = resolved.count { it != null && it in selectedById }
        val previewOccurrences = references.indices.count {
            resolved[it]?.let(selectedById::containsKey) != true && previewAt(it) != null
        }
        if (previewOccurrences > 0) {
            val seenLocal = HashSet<String>()
            val queue = references.indices.drop(selectedIndex ?: 0).mapNotNull { index ->
                val local = resolved[index]?.let(selectedById::get)
                if (local != null) {
                    if (!seenLocal.add(local.recordingId)) null
                    else MixedOccurrence(local.copy(catalogRecordingSourceId = references[index].sourceRecordingRoute()), null)
                } else previewAt(index)?.let { MixedOccurrence(null, it) }
            }.let { if (shuffle && selectedIndex == null) it.shuffled() else it }
            if (queue.isEmpty()) return null
            val localSelections = queue.mapNotNull { it.local }
            val slots = queue.mapIndexedNotNull { index, occurrence ->
                occurrence.preview?.let { CanonicalAmsPreviewSlot(index, it) }
            }
            traceOutcome("collection_mixed_ready")
            return CatalogLibraryCollectionPlan(
                plan = planned.copy(selections = localSelections, rejected = emptyList(), amsPreviewSlots = slots),
                omittedOccurrences = references.size - availableOccurrences - previewOccurrences,
                availableCount = availableOccurrences,
                previewCount = previewOccurrences,
            )
        }
        val ordered = when {
            selectedIndex != null -> resolved.drop(selectedIndex).filterNotNull().distinct()
                .mapNotNull(selectedById::get)
            shuffle -> selected.shuffled()
            else -> selected
        }
        val sourceByRecording = mutableMapOf<String, String>()
        val start = selectedIndex ?: 0
        for (index in start until references.size) {
            val recordingId = resolved[index] ?: continue
            sourceByRecording.putIfAbsent(recordingId, references[index].sourceRecordingRoute())
        }
        traceOutcome("collection_ready")
        return CatalogLibraryCollectionPlan(
            plan = planned.copy(selections = ordered.map {
                it.copy(catalogRecordingSourceId = sourceByRecording[it.recordingId])
            }, rejected = emptyList()),
            omittedOccurrences = references.size - availableOccurrences,
            availableCount = availableOccurrences,
        )
    }

    private data class MixedOccurrence(val local: CanonicalCollectionSelection?, val preview: Song?)

    private suspend fun resolveDistinct(references: List<CatalogLibraryTrackReference>): Map<CatalogLibraryTrackReference, String?> {
        val distinct = references.distinct()
        val valid = distinct.filter { safePart(it.providerKey) && safePart(it.externalId) }
        val batch = resolveBatch
        val resolved = if (batch != null && valid.isNotEmpty()) batch(valid) else valid.map { resolve(it) }
        // A malformed batch cannot grant playback to another reference.
        if (resolved.size != valid.size) return emptyMap()
        return valid.zip(resolved.map { it?.takeIf(::safePart) }).toMap()
    }

    private suspend fun resolve(reference: CatalogLibraryTrackReference): String? {
        if (!safePart(reference.providerKey) || !safePart(reference.externalId)) return null
        return (trustedRecordingId(reference) ?: provisionalLocalRecordingId(reference))
            ?.takeIf(::safePart)
    }

    private fun CatalogLibraryTrackReference.sourceRecordingRoute(): String =
        when (providerKey) {
            "musicbrainz" -> "catalog:RECORDING:$externalId"
            "apple_music_web", "itunes", "discogs" -> externalId
            else -> "$providerKey:$externalId"
        }

    private fun safePart(value: String): Boolean =
        value.isNotBlank() && value == value.trim() && value.length <= 256 &&
            value.none { it.isISOControl() }
}

/** The caller reports omissions; the session receives a complete verified subset. */
internal data class CatalogLibraryCollectionPlan(
    val plan: CanonicalCollectionIntentPlan,
    val omittedOccurrences: Int,
    val availableCount: Int = plan.selections.size,
    val previewCount: Int = 0,
)

/** A current source-owned collection snapshot; previews fill unresolved occurrences. */
internal data class AmsCatalogCollectionPlayback(
    val references: List<CatalogLibraryTrackReference>,
    val previews: List<com.music.aria.data.model.Song>,
    val isCurrent: () -> Boolean,
    val sourceDeclaredTrackCount: Int? = null,
)

/** Report evaluated membership, never count unexamined rows as unavailable. */
internal fun catalogCollectionAvailabilitySummary(
    loaded: Int,
    declared: Int?,
    local: Int,
    previews: Int,
    unavailable: Int,
): String = buildString {
    append("$local locais")
    if (previews > 0) append(" + $previews prévias")
    append(" / $loaded faixas carregadas")
    if (declared != null && declared > loaded)
        append(" de $declared informadas pelo catálogo")
    if (unavailable > 0) append(" ($unavailable indisponíveis entre as carregadas)")
    append(".")
}

/** Explicitly acquired catalog collection, bound to its source read lease. */
internal data class CatalogCollectionPlaybackSnapshot(
    val references: List<CatalogLibraryTrackReference>,
    val isCurrent: () -> Boolean,
)
