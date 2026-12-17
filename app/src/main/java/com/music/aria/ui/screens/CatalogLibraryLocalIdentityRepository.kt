package com.music.aria.ui.screens

import androidx.room.withTransaction
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.LocalRecordingIdentityEvidenceEntity
import com.music.aria.data.catalog.SpotifyCanonicalAssetCandidate
import com.music.aria.data.catalog.identity.IsrcNormalizer
import com.music.aria.data.stats.RatingLocalPathMetadata
import com.music.aria.playback.RoomCanonicalQueueResolver

/**
 * Resolves durable, typed links without a network request. File observations
 * are asset-scoped; source aliases are admitted only after independent
 * metadata corroboration. No text-only match becomes a canonical identity.
 */
internal class CatalogLibraryLocalIdentityRepository(
    private val database: CanonicalCatalogDatabase,
    private val trace: (String) -> Unit = {},
) {
    private val dao = database.catalogDao()

    suspend fun trustedRecordingId(reference: CatalogLibraryTrackReference): String? =
        database.withTransaction {
            val canonical = dao.entityIdForExternalIdentity(
                reference.providerKey, "recording", reference.externalId,
            )
            val verified = verifiedRows(reference)
            if (verified.size >= MAX_EVIDENCE_ROWS) {
                trace("verified_evidence_limit")
                return@withTransaction null
            }
            val verifiedIds = verified.mapNotNull {
                dao.mediaAssetById(it.mediaAssetId)?.recordingId
            }.distinct()
            if (verifiedIds.size > 1 || (verified.isNotEmpty() && verifiedIds.size != 1)) {
                trace("verified_evidence_conflict")
                return@withTransaction null
            }
            val selected = (listOfNotNull(canonical) + verifiedIds).distinct().singleOrNull()
                ?: return@withTransaction null

            // Even a canonical provider alias must agree with any exact ID
            // found in the current local files. A collision fails closed.
            val observed = sourceIdentityEvidence(reference)
            if (observed.size >= MAX_EVIDENCE_ROWS) {
                trace("source_evidence_limit")
                return@withTransaction null
            }
            val observedIds = observed.mapNotNull {
                dao.mediaAssetById(it.mediaAssetId)?.recordingId
            }.distinct()
            if (observedIds.size > 1 || observed.any {
                    dao.mediaAssetById(it.mediaAssetId) == null
                } || (observedIds.isNotEmpty() && observedIds.single() != selected)
            ) {
                trace("source_identity_conflict")
                return@withTransaction null
            }
            if (!localIdentityEvidenceAgrees(reference, selected)) {
                trace("trusted_identity_conflict")
                return@withTransaction null
            }
            if (!metadataAgrees(reference, selected)) {
                trace("trusted_metadata_conflict")
                return@withTransaction null
            }
            trace("trusted_identity_match")
            selected
        }

    /** Candidate windows only live inside a bounded Room transaction. A
     * second validation pass starts with a fresh cache and fresh evidence. */
    private class CandidateWindows {
        val durations = mutableMapOf<Long, List<SpotifyCanonicalAssetCandidate>>()
        val albums = mutableMapOf<Pair<String, Int?>, List<SpotifyCanonicalAssetCandidate>>()
    }

    suspend fun resolveCollection(references: List<CatalogLibraryTrackReference>): List<String?> =
        resolveCollection(references, ratingPathIndex = null)

    internal data class RatingIdentity(val recordingId: String?, val blocksPreparedRating: Boolean)

    /** A separate presentation-only fallback. Playback never calls this overload. */
    suspend fun resolveAmsRatingCollection(references: List<CatalogLibraryTrackReference>): List<String?> =
        resolveAmsRatingEvidence(references).map { it.recordingId }

    suspend fun resolveAmsRatingEvidence(references: List<CatalogLibraryTrackReference>): List<RatingIdentity> {
        var pathIndex: RatingLocalPathMetadata? = null
        val index: suspend () -> RatingLocalPathMetadata = {
            pathIndex ?: RatingLocalPathMetadata(dao.ratingBackupLocalRows()).also { pathIndex = it }
        }
        return references.chunked(16).flatMap { chunk ->
            database.withTransaction {
                val windows = CandidateWindows()
                chunk.map { reference ->
                    var disqualified = false
                    val scoped = CatalogLibraryLocalIdentityRepository(database) { reason ->
                        trace(reason)
                        // A missing local asset does not disqualify a prepared
                        // score. Positive incompatible/ambiguous evidence does.
                        if (reason.endsWith("_conflict") || reason.endsWith("_limit") ||
                            reason in setOf("claimed_identity_rejected", "isrc_metadata_unresolved",
                                "path_ambiguous", "path_blocked_by_metadata_ambiguity")
                        ) disqualified = true
                    }
                    val id = scoped.trustedRecordingId(reference)
                        ?: scoped.resolveLocalRecordingId(reference, windows, index)
                    RatingIdentity(id, id == null && disqualified)
                }
            }
        }
    }

    private suspend fun resolveCollection(
        references: List<CatalogLibraryTrackReference>,
        ratingPathIndex: (suspend () -> RatingLocalPathMetadata)?,
    ): List<String?> = references.chunked(16).flatMap { chunk ->
        database.withTransaction {
            val windows = CandidateWindows()
            chunk.map { reference ->
                trustedRecordingId(reference) ?: resolveLocalRecordingId(reference, windows, ratingPathIndex)
            }
        }
    }

    suspend fun resolveLocalRecordingId(reference: CatalogLibraryTrackReference): String? =
        resolveLocalRecordingId(reference, null)

    private suspend fun resolveLocalRecordingId(
        reference: CatalogLibraryTrackReference,
        windows: CandidateWindows?,
        ratingPathIndex: (suspend () -> RatingLocalPathMetadata)? = null,
    ): String? = database.withTransaction {
            // A canonical claim is handled by trustedRecordingId. A persisted
            // source alias that failed trust is a conflict, not permission to
            // select another title-matching recording.
            if (dao.entityIdForExternalIdentity(
                    reference.providerKey, "recording", reference.externalId,
                ) != null || verifiedRows(reference).isNotEmpty()
            ) {
                trace("claimed_identity_rejected")
                return@withTransaction null
            }

            if (reference.providerKey == "musicbrainz") {
                val mbidEvidence = dao.localRecordingIdentityEvidence(
                    "musicbrainz-recording", reference.externalId,
                )
                // Positive but contradictory embedded evidence must not fall
                // through to a weaker text match.
                if (mbidEvidence.isNotEmpty())
                    return@withTransaction verifyEmbeddedMusicBrainzInTransaction(reference)
            }

            val code = IsrcNormalizer.normalize(reference.isrc)
            if (code != null) {
                val rows = dao.localRecordingIdentityEvidence("isrc", code)
                if (rows.isNotEmpty()) {
                    if (rows.size >= MAX_EVIDENCE_ROWS) {
                        trace("isrc_evidence_limit")
                        return@withTransaction null
                    }
                    val candidates = rows.mapNotNull { row ->
                        val asset = dao.mediaAssetById(row.mediaAssetId) ?: return@mapNotNull null
                        val recording = dao.recordingById(asset.recordingId) ?: return@mapNotNull null
                        if (asset.provider != RoomCanonicalQueueResolver.LOCAL_PROVIDER)
                            return@mapNotNull null
                        SpotifyCanonicalAssetCandidate(
                            recording.id, asset.id, asset.provider, recording.title,
                            recording.artistDisplay, recording.durationMs,
                            asset.uri, asset.path, asset.artworkUri,
                        )
                    }
                    if (candidates.size != rows.size ||
                        candidates.map { it.recordingId }.distinct().size != 1
                    ) {
                        trace("isrc_evidence_conflict")
                        return@withTransaction null
                    }
                    val recordingId = uniqueCatalogLocalMetadataRecording(
                        reference, candidates, requireDuration = false,
                        allowMissingLocalDuration = true,
                    ) ?: run {
                        trace("isrc_metadata_unresolved")
                        return@withTransaction null
                    }

                    // Multiple local copies of one canonical Recording are
                    // fine; the queue resolver selects one asset. Different
                    // Recordings sharing an ISRC remain ambiguous.
                    val allObservations = candidates.flatMap {
                        dao.localRecordingIdentityEvidenceForAsset(it.mediaAssetId)
                    }
                    if (allObservations.filter { it.kind == "isrc" }
                            .map { it.externalId }.distinct() != listOf(code)
                    ) {
                        trace("isrc_identity_conflict")
                        return@withTransaction null
                    }
                    if (allObservations.filter { it.kind == "musicbrainz-recording" }
                            .map { it.externalId }.distinct().size > 1
                    ) {
                        trace("isrc_mbid_conflict")
                        return@withTransaction null
                    }

                    if (!localIdentityEvidenceAgrees(reference, recordingId)) {
                        trace("isrc_identity_conflict")
                        return@withTransaction null
                    }
                    // Persist only typed recording IDs with independent ISRC
                    // corroboration. iTunes may omit ISRC; those results must
                    // remain provisional and never manufacture a provider link.
                    val typedAlias = when (reference.providerKey) {
                        "apple_music_web" ->
                            com.music.aria.playback.AmsPreviewRoute.fromScopedId(reference.externalId) != null
                        "itunes" ->
                            com.music.aria.ui.AppleCatalogBrowseRoute.parse(reference.externalId)?.kind ==
                                com.music.aria.data.catalog.metadata.ItunesCatalogItemType.TRACK
                        "musicbrainz" -> MBID.matches(reference.externalId)
                        else -> false
                    }
                    if (typedAlias) {
                        val evidenceByAsset = rows.associateBy { it.mediaAssetId }
                        dao.insertLocalRecordingIdentityEvidence(candidates.mapNotNull { candidate ->
                            val source = evidenceByAsset[candidate.mediaAssetId]
                                ?: return@mapNotNull null
                            LocalRecordingIdentityEvidenceEntity(
                                candidate.mediaAssetId, verifiedKind(reference.providerKey),
                                reference.externalId, source.sourceFingerprint,
                            )
                        })
                    }
                    trace("isrc_match")
                    return@withTransaction recordingId
                }
            }

            // Prefer independently corroborated album membership when duration
            // is missing. No alias is written and explicit conflicts remain fatal.
            if (reference.title.isBlank() || reference.artist.isBlank()) {
                trace("metadata_missing")
                return@withTransaction null
            }
            val duration = reference.durationMs?.takeIf { it > 0 }
            val album = reference.albumTitle?.trim()?.takeIf { it.isNotEmpty() }
            val candidates = if (duration != null) {
                windows?.durations?.get(duration) ?: dao.catalogLibraryDurationCandidates(
                    (duration - 2_000L).coerceAtLeast(1L),
                    duration.coerceAtMost(Long.MAX_VALUE - 2_000L) + 2_000L,
                ).also { windows?.durations?.put(duration, it) }
            } else emptyList()
            val durationMatch = if (duration != null) uniqueCatalogLocalMetadataRecording(
                reference, candidates, candidateLimit = MAX_METADATA_CANDIDATES,
            ) else null
            val albumCandidates = if (durationMatch == null && album != null) {
                val key = album to reference.trackNumber
                windows?.albums?.get(key) ?: dao.catalogLibraryAlbumCandidates(album, reference.trackNumber)
                    .also { windows?.albums?.put(key, it) }
            } else emptyList()
            if (albumCandidates.size >= MAX_METADATA_CANDIDATES) {
                trace("album_candidate_limit")
                return@withTransaction null
            }
            val albumMatch = if (durationMatch == null && album != null)
                uniqueCatalogLocalMetadataRecording(
                    reference, albumCandidates,
                    requireDuration = false, candidateLimit = MAX_METADATA_CANDIDATES,
                    allowMissingLocalDuration = true,
                )
            else null
            if (durationMatch == null && album != null && albumMatch == null) {
                trace(if (albumCandidates.isEmpty()) "album_candidates_empty" else "album_metadata_unresolved")
            }
            val recordingId = durationMatch ?: albumMatch
            if (recordingId == null) {
                if (ratingPathIndex != null && (candidates.size >= MAX_METADATA_CANDIDATES ||
                    candidates.hasSeveralMatchingRecordings(reference, requireDuration = true) ||
                    albumCandidates.hasSeveralMatchingRecordings(reference, requireDuration = false))
                ) {
                    trace("path_blocked_by_metadata_ambiguity")
                    return@withTransaction null
                }
                if (duration == null && album == null) trace("corroboration_missing")
                else if (durationMatch == null && album == null) {
                    trace(if (candidates.isEmpty()) "duration_candidates_empty" else "duration_metadata_unresolved")
                }
                if (ratingPathIndex == null || reference.providerKey != "apple_music_web" ||
                    com.music.aria.playback.AmsPreviewRoute.fromScopedId(reference.externalId) == null ||
                    album == null
                ) return@withTransaction null
                val path = ratingPathIndex().resolve(
                    reference.title, reference.artist, album, duration, reference.trackNumber,
                )
                val pathId = path.recordingId
                if (pathId != null && !localIdentityEvidenceAgrees(reference, pathId)) {
                    trace("path_identity_conflict")
                    return@withTransaction null
                }
                trace(path.reason)
                return@withTransaction pathId
            }
            if (!localIdentityEvidenceAgrees(reference, recordingId)) {
                trace("identity_conflict")
                return@withTransaction null
            }
            trace(if (durationMatch != null) "duration_match" else "album_match")
            recordingId
        }

    private fun List<SpotifyCanonicalAssetCandidate>.hasSeveralMatchingRecordings(
        reference: CatalogLibraryTrackReference,
        requireDuration: Boolean,
    ): Boolean = groupBy { it.recordingId }.values.asSequence().filter {
        uniqueCatalogLocalMetadataRecording(
            reference, it, requireDuration = requireDuration, candidateLimit = MAX_METADATA_CANDIDATES,
            allowMissingLocalDuration = !requireDuration,
        ) != null
    }.take(2).count() > 1

    /** Public seam used by search and source-owned playlists after authorization. */
    suspend fun verifyEmbeddedMusicBrainz(reference: CatalogLibraryTrackReference): String? =
        database.withTransaction { verifyEmbeddedMusicBrainzInTransaction(reference) }

    private suspend fun verifyEmbeddedMusicBrainzInTransaction(
        reference: CatalogLibraryTrackReference,
    ): String? {
        if (reference.providerKey != "musicbrainz" ||
            !MBID.matches(reference.externalId) ||
            reference.title.isBlank() || reference.artist.isBlank()
        ) return null
        if (dao.entityIdForExternalIdentity("musicbrainz", "recording", reference.externalId) != null)
            return null
        val rows = dao.localRecordingIdentityEvidence(
            "musicbrainz-recording", reference.externalId,
        )
        if (rows.isEmpty()) { trace("embedded_mbid_evidence_missing"); return null }
        if (rows.size >= MAX_EVIDENCE_ROWS) { trace("embedded_mbid_evidence_limit"); return null }
        val candidates = rows.mapNotNull { row ->
            val asset = dao.mediaAssetById(row.mediaAssetId) ?: return@mapNotNull null
            val recording = dao.recordingById(asset.recordingId) ?: return@mapNotNull null
            if (asset.provider != RoomCanonicalQueueResolver.LOCAL_PROVIDER) return@mapNotNull null
            SpotifyCanonicalAssetCandidate(
                recording.id, asset.id, asset.provider, recording.title,
                recording.artistDisplay, recording.durationMs,
                asset.uri, asset.path, asset.artworkUri,
            )
        }
        if (candidates.size != rows.size ||
            candidates.map { it.recordingId }.distinct().size != 1
        ) { trace("embedded_mbid_evidence_conflict"); return null }
        val recordingId = uniqueCatalogLocalMetadataRecording(
            reference, candidates, requireDuration = false,
            allowMissingLocalDuration = true,
        ) ?: run { trace("embedded_mbid_metadata_unresolved"); return null }
        if (!localIdentityEvidenceAgrees(reference, recordingId)) {
            trace("embedded_mbid_identity_conflict")
            return null
        }

        // Persist only a verified provider alias, scoped to each exact asset
        // fingerprint. Never merge canonical Recording rows from an embedded tag.
        val evidenceByAsset = rows.associateBy { it.mediaAssetId }
        dao.insertLocalRecordingIdentityEvidence(candidates.mapNotNull { candidate ->
            val source = evidenceByAsset[candidate.mediaAssetId] ?: return@mapNotNull null
            LocalRecordingIdentityEvidenceEntity(
                candidate.mediaAssetId, verifiedKind("musicbrainz"),
                reference.externalId, source.sourceFingerprint,
            )
        })
        trace("embedded_mbid_match")
        return recordingId
    }

    /** Every current local copy of a Recording must agree on strong tags. */
    private suspend fun localIdentityEvidenceAgrees(
        reference: CatalogLibraryTrackReference,
        recordingId: String,
    ): Boolean {
        val observations = dao.localRecordingIdentityEvidenceForRecording(recordingId)
        if (observations.size >= MAX_EVIDENCE_ROWS) return false
        val localCodes = observations.filter { it.kind == "isrc" }
            .map { it.externalId }.distinct()
        val requestedCode = IsrcNormalizer.normalize(reference.isrc)
        if (localCodes.size > 1 ||
            (requestedCode != null && localCodes.isNotEmpty() && requestedCode !in localCodes)
        ) return false
        // An alias remains subject to collision checks even if the current
        // catalog response omits the identifier used to establish it.
        val codesToCheck = (localCodes + listOfNotNull(requestedCode)).distinct()
        for (code in codesToCheck) {
            if (!observationBelongsOnlyTo("isrc", code, recordingId)) return false
        }
        val localMbids = observations.filter { it.kind == "musicbrainz-recording" }
            .map { it.externalId }.distinct()
        if (localMbids.size > 1 ||
            (reference.providerKey == "musicbrainz" && localMbids.isNotEmpty() &&
                localMbids.single() != reference.externalId)
        ) return false
        for (mbid in localMbids) {
            if (!observationBelongsOnlyTo("musicbrainz-recording", mbid, recordingId)) return false
        }
        val providerAliases = observations.filter { it.kind == verifiedKind(reference.providerKey) }
            .map { it.externalId }.distinct()
        // Existing fingerprint-bound aliases can be used without a fresh
        // catalog ISRC, but only when they were already corroborated.
        fun isScopedTrackId(id: String): Boolean = when (reference.providerKey) {
            "apple_music_web" -> com.music.aria.playback.AmsPreviewRoute.fromScopedId(id) != null
            "itunes" -> com.music.aria.ui.AppleCatalogBrowseRoute.parse(id)?.kind ==
                com.music.aria.data.catalog.metadata.ItunesCatalogItemType.TRACK
            else -> false
        }
        val scopedAppleAliases = isScopedTrackId(reference.externalId) &&
            providerAliases.all(::isScopedTrackId) &&
            localCodes.size == 1 &&
            (requestedCode == localCodes.single() ||
                (requestedCode == null && reference.externalId in providerAliases))
        if (providerAliases.any { it != reference.externalId } && !scopedAppleAliases)
            return false
        // A global alias has no file fingerprint. Never let a matching ISRC
        // silently override a conflicting global claim unless that exact
        // alias has its own current asset-scoped corroboration.
        val contraryCanonicalAliases = dao.externalIdentitiesForEntity(
            reference.providerKey, "recording", recordingId,
        ).map { it.externalId }.filter { it != reference.externalId }
        if (contraryCanonicalAliases.any { !scopedAppleAliases || it !in providerAliases })
            return false
        return true
    }

    private suspend fun observationBelongsOnlyTo(
        kind: String, externalId: String, recordingId: String,
    ): Boolean {
        val rows = dao.localRecordingIdentityEvidence(kind, externalId)
        if (rows.size >= MAX_EVIDENCE_ROWS) return false
        return rows.all { dao.mediaAssetById(it.mediaAssetId)?.recordingId == recordingId }
    }

    private suspend fun metadataAgrees(
        reference: CatalogLibraryTrackReference,
        recordingId: String,
    ): Boolean {
        val hasAnyMetadata = reference.title.isNotBlank() ||
            reference.artist.isNotBlank() || reference.durationMs != null
        if (!hasAnyMetadata) return true
        val recording = dao.recordingById(recordingId) ?: return false
        fun normalized(value: String): String =
            Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
                .replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
        // Exact verified IDs can arrive with sparse metadata. Missing values
        // are not contradictory; supplied values still must agree.
        if ((reference.title.isNotBlank() && normalized(recording.title) != normalized(reference.title)) ||
            (reference.artist.isNotBlank() && normalized(recording.artistDisplay) != normalized(reference.artist))
        ) return false
        val expectedDuration = reference.durationMs?.takeIf { it > 0 }
        val observedDuration = recording.durationMs?.takeIf { it > 0 }
        return expectedDuration == null || observedDuration == null ||
            abs(observedDuration.toDouble() - expectedDuration.toDouble()) <= 2_000
    }

    private suspend fun sourceIdentityEvidence(
        reference: CatalogLibraryTrackReference,
    ): List<LocalRecordingIdentityEvidenceEntity> = when {
        reference.providerKey == "musicbrainz" ->
            dao.localRecordingIdentityEvidence("musicbrainz-recording", reference.externalId)
        else ->
            IsrcNormalizer.normalize(reference.isrc)?.let {
                dao.localRecordingIdentityEvidence("isrc", it)
            }.orEmpty()
    }

    private suspend fun verifiedRows(reference: CatalogLibraryTrackReference) =
        dao.localRecordingIdentityEvidence(verifiedKind(reference.providerKey), reference.externalId)

    private fun verifiedKind(providerKey: String): String = "verified-provider:$providerKey"

    private companion object {
        const val MAX_EVIDENCE_ROWS = 50
        const val MAX_METADATA_CANDIDATES = 500
        val MBID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
