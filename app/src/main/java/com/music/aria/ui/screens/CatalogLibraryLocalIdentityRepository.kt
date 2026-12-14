package com.music.aria.ui.screens

import androidx.room.withTransaction
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.LocalRecordingIdentityEvidenceEntity
import com.music.aria.data.catalog.SpotifyCanonicalAssetCandidate
import com.music.aria.data.catalog.identity.IsrcNormalizer
import com.music.aria.playback.RoomCanonicalQueueResolver

/**
 * Resolves durable, typed links without a network request. File observations
 * are asset-scoped; source aliases are admitted only after independent
 * metadata corroboration. No text-only match becomes a canonical identity.
 */
internal class CatalogLibraryLocalIdentityRepository(
    private val database: CanonicalCatalogDatabase,
) {
    private val dao = database.catalogDao()

    suspend fun trustedRecordingId(reference: CatalogLibraryTrackReference): String? =
        database.withTransaction {
            val canonical = dao.entityIdForExternalIdentity(
                reference.providerKey, "recording", reference.externalId,
            )
            val verified = verifiedRows(reference)
            if (verified.size >= MAX_EVIDENCE_ROWS) return@withTransaction null
            val verifiedIds = verified.mapNotNull {
                dao.mediaAssetById(it.mediaAssetId)?.recordingId
            }.distinct()
            if (verifiedIds.size > 1 || (verified.isNotEmpty() && verifiedIds.size != 1))
                return@withTransaction null
            val selected = (listOfNotNull(canonical) + verifiedIds).distinct().singleOrNull()
                ?: return@withTransaction null

            // Even a canonical provider alias must agree with any exact ID
            // found in the current local files. A collision fails closed.
            val observed = sourceIdentityEvidence(reference)
            if (observed.size >= MAX_EVIDENCE_ROWS) return@withTransaction null
            val observedIds = observed.mapNotNull {
                dao.mediaAssetById(it.mediaAssetId)?.recordingId
            }.distinct()
            if (observedIds.size > 1 || observed.any {
                    dao.mediaAssetById(it.mediaAssetId) == null
                } || (observedIds.isNotEmpty() && observedIds.single() != selected)
            ) return@withTransaction null
            val evidenceAssetIds = (verified + observed).map { it.mediaAssetId }.distinct()
            val assetObservations = evidenceAssetIds.flatMap {
                dao.localRecordingIdentityEvidenceForAsset(it)
            }
            val existingProviderAliases = assetObservations
                .filter { it.kind == verifiedKind(reference.providerKey) }
                .map { it.externalId }.distinct()
            val sameIsrcScopedProvider = reference.providerKey in setOf("apple_music_web", "itunes") &&
                IsrcNormalizer.normalize(reference.isrc) != null && observed.isNotEmpty()
            if (existingProviderAliases.any { it != reference.externalId } && !sameIsrcScopedProvider)
                return@withTransaction null
            if (reference.providerKey != "apple_music_web" &&
                !sameIsrcScopedProvider && hasContraryCanonicalAlias(reference, selected)
            ) return@withTransaction null
            if (!metadataAgrees(reference, selected)) return@withTransaction null
            selected
        }

    suspend fun resolveLocalRecordingId(reference: CatalogLibraryTrackReference): String? =
        database.withTransaction {
            // A canonical claim is handled by trustedRecordingId. A persisted
            // source alias that failed trust is a conflict, not permission to
            // select another title-matching recording.
            if (dao.entityIdForExternalIdentity(
                    reference.providerKey, "recording", reference.externalId,
                ) != null || verifiedRows(reference).isNotEmpty()
            ) return@withTransaction null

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
                    if (rows.size >= MAX_EVIDENCE_ROWS) return@withTransaction null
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
                    ) return@withTransaction null
                    val recordingId = uniqueCatalogLocalMetadataRecording(
                        reference, candidates, requireDuration = false,
                    ) ?: return@withTransaction null

                    // Multiple local copies of one canonical Recording are
                    // fine; the queue resolver selects one asset. Different
                    // Recordings sharing an ISRC remain ambiguous.
                    val allObservations = candidates.flatMap {
                        dao.localRecordingIdentityEvidenceForAsset(it.mediaAssetId)
                    }
                    if (allObservations.filter { it.kind == "isrc" }
                            .map { it.externalId }.distinct() != listOf(code)
                    ) return@withTransaction null
                    if (allObservations.filter { it.kind == "musicbrainz-recording" }
                            .map { it.externalId }.distinct().size > 1
                    ) return@withTransaction null

                    // Apple Music's source contract supplies a recording ISRC.
                    // A second storefront-scoped Apple song ID with the same
                    // ISRC is another alias of this Recording, not a conflict.
                    if (reference.providerKey == "apple_music_web" &&
                        com.music.aria.playback.AmsPreviewRoute.fromScopedId(reference.externalId) != null
                    ) {
                        val evidenceByAsset = rows.associateBy { it.mediaAssetId }
                        dao.insertLocalRecordingIdentityEvidence(candidates.mapNotNull { candidate ->
                            val source = evidenceByAsset[candidate.mediaAssetId]
                                ?: return@mapNotNull null
                            LocalRecordingIdentityEvidenceEntity(
                                candidate.mediaAssetId, verifiedKind(reference.providerKey),
                                reference.externalId, source.sourceFingerprint,
                            )
                        })
                    } else if (reference.providerKey !in setOf("apple_music_web", "itunes") &&
                        hasContraryCanonicalAlias(reference, recordingId)
                    ) {
                        return@withTransaction null
                    }
                    return@withTransaction recordingId
                }
            }

            val candidates = dao.spotifyCanonicalAssetCandidates(
                reference.title, listOf(RoomCanonicalQueueResolver.LOCAL_PROVIDER),
            )
            val recordingId = uniqueCatalogLocalMetadataRecording(reference, candidates)
                ?: return@withTransaction null
            if (hasContraryCanonicalAlias(reference, recordingId))
                return@withTransaction null
            val matchedAssets = candidates.filter { it.recordingId == recordingId }
            if (matchedAssets.isEmpty()) return@withTransaction null
            val observations = matchedAssets.flatMap {
                dao.localRecordingIdentityEvidenceForAsset(it.mediaAssetId)
            }
            val localCodes = observations.filter { it.kind == "isrc" }
                .map { it.externalId }.distinct()
            if (localCodes.size > 1 || (code != null && localCodes.isNotEmpty() && code !in localCodes))
                return@withTransaction null
            if (observations.any {
                    it.kind == verifiedKind(reference.providerKey) &&
                        it.externalId != reference.externalId
                }
            ) return@withTransaction null
            // Text is a provisional playback hypothesis only; no alias is written.
            recordingId
        }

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
        if (rows.isEmpty() || rows.size >= MAX_EVIDENCE_ROWS) return null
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
        ) return null
        val recordingId = uniqueCatalogLocalMetadataRecording(
            reference, candidates, requireDuration = false,
        ) ?: return null
        if (hasContraryCanonicalAlias(reference, recordingId)) return null

        val observations = candidates.flatMap {
            dao.localRecordingIdentityEvidenceForAsset(it.mediaAssetId)
        }
        if (observations.filter { it.kind == "musicbrainz-recording" }
                .map { it.externalId }.distinct() != listOf(reference.externalId)
        ) return null
        if (observations.filter { it.kind == verifiedKind("musicbrainz") }
                .map { it.externalId }.distinct().any { it != reference.externalId }
        ) return null
        val localCodes = observations.filter { it.kind == "isrc" }
            .map { it.externalId }.distinct()
        val expectedCode = IsrcNormalizer.normalize(reference.isrc)
        if (localCodes.size > 1 ||
            (expectedCode != null && localCodes.isNotEmpty() && expectedCode !in localCodes)
        ) return null
        localCodes.singleOrNull()?.let { code ->
            val shared = dao.localRecordingIdentityEvidence("isrc", code)
            if (shared.size >= MAX_EVIDENCE_ROWS) return null
            val sharedIds = shared.mapNotNull {
                dao.mediaAssetById(it.mediaAssetId)?.recordingId
            }.distinct()
            if (sharedIds != listOf(recordingId)) return null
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
        return recordingId
    }

    private suspend fun metadataAgrees(
        reference: CatalogLibraryTrackReference,
        recordingId: String,
    ): Boolean {
        val hasAnyMetadata = reference.title.isNotBlank() ||
            reference.artist.isNotBlank() || reference.durationMs != null
        if (!hasAnyMetadata) return true
        if (reference.title.isBlank() || reference.artist.isBlank()) return false
        val recording = dao.recordingById(recordingId) ?: return false
        fun normalized(value: String): String =
            Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
                .replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
        if (normalized(recording.title) != normalized(reference.title) ||
            normalized(recording.artistDisplay) != normalized(reference.artist)
        ) return false
        val expectedDuration = reference.durationMs?.takeIf { it > 0 }
        return expectedDuration == null || recording.durationMs?.let {
            it > 0 && abs(it.toDouble() - expectedDuration.toDouble()) <= 2_000
        } == true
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

    private suspend fun hasContraryCanonicalAlias(
        reference: CatalogLibraryTrackReference, recordingId: String,
    ): Boolean = dao.externalIdentitiesForEntity(
        reference.providerKey, "recording", recordingId,
    ).any { it.externalId != reference.externalId }

    private fun verifiedKind(providerKey: String): String = "verified-provider:$providerKey"

    private companion object {
        const val MAX_EVIDENCE_ROWS = 50
        val MBID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
