package com.music.aria.ui.screens

import androidx.room.withTransaction
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.LocalRecordingIdentityEvidenceEntity
import com.music.aria.data.catalog.SpotifyCanonicalAssetCandidate
import com.music.aria.data.catalog.identity.IsrcNormalizer
import com.music.aria.playback.RoomCanonicalQueueResolver

/**
 * Resolves durable, typed links without a network request. Existing canonical
 * external identities remain authoritative. New local links require a source
 * recording code plus concordant current-file evidence and metadata.
 *
 * A verified local link is scoped to an asset's exact scan fingerprint; it
 * does not merge RecordingIds or overwrite a canonical external identity.
 */
internal class CatalogLibraryLocalIdentityRepository(
    private val database: CanonicalCatalogDatabase,
) {
    private val dao = database.catalogDao()

    suspend fun trustedRecordingId(reference: CatalogLibraryTrackReference): String? =
        database.withTransaction {
            val canonical = dao.entityIdForExternalIdentity(reference.providerKey, "recording", reference.externalId)
            val verified = verifiedRows(reference)
            if (verified.size >= 50) return@withTransaction null
            val code = IsrcNormalizer.normalize(reference.isrc)
            if (code != null && verified.any { row ->
                    val codes = dao.localRecordingIdentityEvidenceForAsset(row.mediaAssetId)
                        .filter { it.kind == "isrc" }.map { it.externalId }.distinct()
                    codes.size > 1 || (codes.isNotEmpty() && code !in codes)
                }) return@withTransaction null
            val localIds = verified.mapNotNull { row -> dao.mediaAssetById(row.mediaAssetId)?.recordingId }.distinct()
            (listOfNotNull(canonical) + localIds).distinct().singleOrNull()
        }

    suspend fun resolveLocalRecordingId(reference: CatalogLibraryTrackReference): String? =
        database.withTransaction {
            // An existing exact-but-conflicting claim is not permission to
            // silently choose a similar title.
            if (dao.entityIdForExternalIdentity(reference.providerKey, "recording", reference.externalId) != null ||
                verifiedRows(reference).isNotEmpty()) return@withTransaction null

            val code = IsrcNormalizer.normalize(reference.isrc)
            if (code != null) {
                val rows = dao.localRecordingIdentityEvidence("isrc", code)
                if (rows.isNotEmpty()) {
                    // Do not fall back to text when positive ID evidence is
                    // ambiguous or contradicts the provider's metadata.
                    if (rows.size >= 50) return@withTransaction null
                    val candidates = rows.mapNotNull { row ->
                        val asset = dao.mediaAssetById(row.mediaAssetId) ?: return@mapNotNull null
                        val recording = dao.recordingById(asset.recordingId) ?: return@mapNotNull null
                        if (asset.provider != RoomCanonicalQueueResolver.LOCAL_PROVIDER) return@mapNotNull null
                        SpotifyCanonicalAssetCandidate(recording.id, asset.id, asset.provider,
                            recording.title, recording.artistDisplay, recording.durationMs,
                            asset.uri, asset.path, asset.artworkUri)
                    }
                    // A positive ISRC shared by two local files remains
                    // ambiguous, even if only one has matching display text.
                    if (candidates.size != 1 || rows.size != 1) return@withTransaction null
                    val candidate = candidates.single()
                    val recordingId = uniqueCatalogLocalMetadataRecording(reference, candidates)
                        ?: return@withTransaction null
                    if (hasContraryCanonicalAlias(reference, recordingId)) return@withTransaction null
                    val observations = dao.localRecordingIdentityEvidenceForAsset(candidate.mediaAssetId)
                    if (observations.filter { it.kind == "isrc" }.map { it.externalId }.distinct() != listOf(code))
                        return@withTransaction null
                    if (observations.filter { it.kind == "musicbrainz-recording" }.map { it.externalId }.distinct().size > 1)
                        return@withTransaction null

                    // Only the admitted AMS native song identity has a
                    // source-owned ISRC contract at this stage. Extend by
                    // provider adapters, never by treating arbitrary IDs alike.
                    if (reference.providerKey == "apple_music_web" &&
                        com.music.aria.playback.AmsPreviewRoute.fromScopedId(reference.externalId) != null) {
                        val source = rows.single()
                        dao.insertLocalRecordingIdentityEvidence(listOf(
                            LocalRecordingIdentityEvidenceEntity(
                                candidate.mediaAssetId, verifiedKind(reference.providerKey),
                                reference.externalId, source.sourceFingerprint,
                            ),
                        ))
                    }
                    return@withTransaction recordingId
                }
            }

            val candidates = dao.spotifyCanonicalAssetCandidates(
                reference.title, listOf(RoomCanonicalQueueResolver.LOCAL_PROVIDER),
            )
            val recordingId = uniqueCatalogLocalMetadataRecording(reference, candidates)
                ?: return@withTransaction null
            if (hasContraryCanonicalAlias(reference, recordingId)) return@withTransaction null
            val asset = candidates.filter { it.recordingId == recordingId }.singleOrNull()
                ?: return@withTransaction null
            val observations = dao.localRecordingIdentityEvidenceForAsset(asset.mediaAssetId)
            val localCodes = observations.filter { it.kind == "isrc" }.map { it.externalId }.distinct()
            if (localCodes.size > 1 || (code != null && localCodes.isNotEmpty() && code !in localCodes))
                return@withTransaction null
            if (observations.any { it.kind == verifiedKind(reference.providerKey) && it.externalId != reference.externalId })
                return@withTransaction null
            // Text is a playback hypothesis only, never a persisted alias.
            recordingId
        }

    /** A catalog-owned MBID and concordant file metadata can corroborate
     * a Picard Recording tag. Never accept a release-track ID or a text-only
     * match as durable MusicBrainz identity evidence. */
    suspend fun verifyEmbeddedMusicBrainz(reference: CatalogLibraryTrackReference): String? =
        database.withTransaction {
            if (reference.providerKey != "musicbrainz" ||
                !reference.externalId.matches(Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")))
                return@withTransaction null
            if (dao.entityIdForExternalIdentity("musicbrainz", "recording", reference.externalId) != null)
                return@withTransaction null
            val verified = verifiedRows(reference)
            if (verified.isNotEmpty()) {
                return@withTransaction verified.singleOrNull()?.let { dao.mediaAssetById(it.mediaAssetId)?.recordingId }
            }
            val evidence = dao.localRecordingIdentityEvidence("musicbrainz-recording", reference.externalId)
                .singleOrNull() ?: return@withTransaction null
            val asset = dao.mediaAssetById(evidence.mediaAssetId) ?: return@withTransaction null
            val recording = dao.recordingById(asset.recordingId) ?: return@withTransaction null
            val candidate = SpotifyCanonicalAssetCandidate(recording.id, asset.id, asset.provider,
                recording.title, recording.artistDisplay, recording.durationMs, asset.uri, asset.path, asset.artworkUri)
            val matched = uniqueCatalogLocalMetadataRecording(reference, listOf(candidate))
                ?: return@withTransaction null
            if (hasContraryCanonicalAlias(reference, matched)) return@withTransaction null
            val observations = dao.localRecordingIdentityEvidenceForAsset(asset.id)
            if (observations.filter { it.kind == "musicbrainz-recording" }.map { it.externalId }.distinct() !=
                listOf(reference.externalId)) return@withTransaction null
            if (observations.any { it.kind == verifiedKind("musicbrainz") && it.externalId != reference.externalId })
                return@withTransaction null
            dao.insertLocalRecordingIdentityEvidence(listOf(
                LocalRecordingIdentityEvidenceEntity(asset.id, verifiedKind("musicbrainz"),
                    reference.externalId, evidence.sourceFingerprint),
            ))
            matched
        }

    private suspend fun verifiedRows(reference: CatalogLibraryTrackReference) =
        dao.localRecordingIdentityEvidence(verifiedKind(reference.providerKey), reference.externalId)

    private suspend fun hasContraryCanonicalAlias(reference: CatalogLibraryTrackReference, recordingId: String): Boolean =
        dao.externalIdentitiesForEntity(reference.providerKey, "recording", recordingId)
            .any { it.externalId != reference.externalId }

    private fun verifiedKind(providerKey: String): String = "verified-provider:$providerKey"
}
