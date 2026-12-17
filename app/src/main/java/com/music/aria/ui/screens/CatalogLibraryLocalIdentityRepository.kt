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
import com.music.aria.download.A3AcquisitionLedger
import com.music.aria.download.A4PublishedAudioReceipt
import com.music.aria.download.A4AcquiredRequestHint
import com.music.aria.download.A4AcquiredNativeRequestHint
import com.music.aria.data.catalog.RecordingEntity
import kotlinx.coroutines.CancellationException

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
                ?: verifiedIds.singleOrNull()?.takeIf { local ->
                    canonical != null && acquiredAliasBridgesCatalogOwner(reference,local,canonical)
                } ?: return@withTransaction null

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
            // Receipt-backed cross-provider aliases depend on the same current
            // MB anchor, even if this provider has no global canonical owner.
            // All checks below are Room-only; disabling MB network access does
            // not invalidate a previously corroborated alias.
            if(reference.providerKey!="musicbrainz" &&
                !acquiredAnchorStillCurrent(reference,selected)) {
                trace("acquired_anchor_conflict")
                return@withTransaction null
            }
            val catalogReceipt=hasCatalogReceiptAlias(reference,selected)
            if (!metadataAgrees(reference, selected,if(catalogReceipt)8_000L else 2_000L)) {
                trace("trusted_metadata_conflict")
                return@withTransaction null
            }
            trace("trusted_identity_match")
            selected
        }

    /**
     * A catalog-only Recording and a scanned local Recording need not share
     * their Room primary key. Only the receipt-backed enrichment path may
     * bridge that split. Ordinary tags, text matches and existing global
     * aliases alone cannot override a contrary canonical claim.
     */
    private suspend fun nativeReceiptAliasCurrent(reference:CatalogLibraryTrackReference,
        recordingId:String):Boolean {
        if(reference.providerKey!="apple_music_web")return false
        val markers=dao.localRecordingIdentityEvidence("acquired-native-request:apple_music_web",reference.externalId)
        if(markers.isEmpty() || markers.size>=MAX_EVIDENCE_ROWS)return false
        val verified=verifiedRows(reference)
        return markers.all { marker ->
            marker.sourceFingerprint.startsWith("a4-receipt:") &&
                dao.mediaAssetById(marker.mediaAssetId)?.recordingId==recordingId &&
                verified.any { it.mediaAssetId==marker.mediaAssetId &&
                    it.sourceFingerprint==marker.sourceFingerprint }
        }
    }

    private suspend fun acquiredAnchorStillCurrent(
        reference:CatalogLibraryTrackReference,recordingId:String,
    ):Boolean {
        val markers=dao.localRecordingIdentityEvidence(acquiredKind(reference.providerKey),reference.externalId)
        if(markers.isEmpty())return true // ordinary pre-existing resolver path
        if(nativeReceiptAliasCurrent(reference,recordingId))return markers.all {
            dao.mediaAssetById(it.mediaAssetId)?.recordingId==recordingId
        }
        if(markers.size>=MAX_EVIDENCE_ROWS ||
            markers.any { dao.mediaAssetById(it.mediaAssetId)?.recordingId!=recordingId })return false
        val mbids=mutableSetOf<String>()
        for(marker in markers) {
            val ids=dao.localRecordingIdentityEvidenceForAsset(marker.mediaAssetId)
                .filter { it.kind==acquiredKind("musicbrainz") &&
                    it.sourceFingerprint==marker.sourceFingerprint }
                .map { it.externalId }.distinct()
            val id=ids.singleOrNull()?.takeIf(MBID::matches) ?:return false
            mbids.add(id)
        }
        val mbid=mbids.singleOrNull() ?:return false
        return trustedRecordingId(CatalogLibraryTrackReference("musicbrainz",mbid))==recordingId
    }

    private suspend fun hasCatalogReceiptAlias(reference:CatalogLibraryTrackReference,recordingId:String):Boolean {
        if(nativeReceiptAliasCurrent(reference,recordingId))return true
        val markers=dao.localRecordingIdentityEvidence(acquiredKind(reference.providerKey),reference.externalId)
        if(markers.isEmpty() || markers.size>=MAX_EVIDENCE_ROWS)return false
        return markers.all { row ->
            dao.mediaAssetById(row.mediaAssetId)?.recordingId==recordingId &&
                dao.localRecordingIdentityEvidenceForAsset(row.mediaAssetId).any {
                    it.kind=="acquired-catalog-request:musicbrainz" &&
                        it.sourceFingerprint==row.sourceFingerprint
                }
        }
    }

    private suspend fun acquiredAliasBridgesCatalogOwner(
        reference:CatalogLibraryTrackReference, local:String, owner:String,
    ):Boolean {
        if(local==owner)return true
        if(nativeReceiptAliasCurrent(reference,local)) {
            if(dao.browseAssetsForRecordingIds(listOf(RoomCanonicalQueueResolver.LOCAL_PROVIDER),listOf(owner)).isNotEmpty())
                return false
            val canonical=dao.recordingById(owner) ?:return false
            val recording=dao.recordingById(local) ?:return false
            return acquiredMetadataAgrees(canonical,recording,8_000L) && metadataAgrees(reference,owner,8_000L)
        }
        val markers=dao.localRecordingIdentityEvidence(acquiredKind(reference.providerKey),reference.externalId)
        if(markers.isEmpty() || markers.size>=MAX_EVIDENCE_ROWS ||
            markers.any { dao.mediaAssetById(it.mediaAssetId)?.recordingId!=local })return false
        val mbids=dao.externalIdentitiesForEntity("musicbrainz","recording",owner)
            .map { it.externalId }.distinct()
        val mbid=mbids.singleOrNull()?.takeIf(MBID::matches) ?:return false
        if(reference.providerKey=="musicbrainz" && reference.externalId!=mbid)return false
        val mbMarkers=dao.localRecordingIdentityEvidence(acquiredKind("musicbrainz"),mbid)
        val verifiedMb=dao.localRecordingIdentityEvidence(verifiedKind("musicbrainz"),mbid)
        if(mbMarkers.isEmpty() || mbMarkers.size>=MAX_EVIDENCE_ROWS ||
            verifiedMb.isEmpty() || verifiedMb.size>=MAX_EVIDENCE_ROWS ||
            (mbMarkers+verifiedMb).any { dao.mediaAssetById(it.mediaAssetId)?.recordingId!=local } ||
            markers.any { marker -> mbMarkers.none { it.mediaAssetId==marker.mediaAssetId &&
                it.sourceFingerprint==marker.sourceFingerprint } })return false
        if(dao.browseAssetsForRecordingIds(listOf(RoomCanonicalQueueResolver.LOCAL_PROVIDER),listOf(owner)).isNotEmpty())
            return false
        val canonical=dao.recordingById(owner) ?:return false
        val recording=dao.recordingById(local) ?:return false
        val inherited=hasCatalogReceiptAlias(reference,local)
        val tolerance=if(inherited)8_000L else 2_000L
        return acquiredMetadataAgrees(canonical,recording,tolerance) &&
            metadataAgrees(reference,owner,tolerance)
    }

    /**
     * Catalog downloads use their admitted, durable request as primary
     * identity; legacy requests still require independent strong file tags.
     * Cross-provider aliases must originate in a verified catalog observation.
     * Recheck receipt, asset, fingerprint, contradictions and owner fences.
     * Never merge or rewrite catalog Recording/ExternalIdentity rows.
     */
    internal suspend fun persistAcquiredAlias(
        ledger:A3AcquisitionLedger,
        receipt:A4PublishedAudioReceipt,
        assetId:String,
        fingerprint:String,
        observedRecording:RecordingEntity,
        anchorMbid:String,
        reference:CatalogLibraryTrackReference,
        requestHint:A4AcquiredRequestHint?=null,
        providerObservation:com.music.aria.download.A4ProviderIdentityObservation?=null,
        current:()->Boolean,
    ):Boolean = try {
        database.withTransaction {
            fun requireCurrent() {
                if(!current() || !receipt.stillMatches(ledger))throw AcquiredAliasRejected()
            }
            requireCurrent()
            val asset=dao.mediaAssetById(assetId) ?:throw AcquiredAliasRejected()
            val tags=dao.mediaAssetTagsById(assetId) ?:throw AcquiredAliasRejected()
            val recording=dao.recordingById(asset.recordingId) ?:throw AcquiredAliasRejected()
            if(asset.provider!=RoomCanonicalQueueResolver.LOCAL_PROVIDER ||
                asset.uri!=receipt.assetUri || recording!=observedRecording ||
                fingerprint.isBlank() || tags.localSourceFingerprint!=fingerprint ||
                tags.localParsedFingerprint!=fingerprint || !MBID.matches(anchorMbid) ||
                !typedAcquiredReference(reference))throw AcquiredAliasRejected()

            val durableRequest=ledger.get(receipt.jobId)
            val catalog=requestHint?.catalog
            val inherited=requestHint!=null && catalog!=null && durableRequest!=null &&
                requestHint.recordingMbid==anchorMbid && requestHint.matches(ledger,durableRequest) &&
                fingerprint==receipt.assetFingerprint &&
                catalog.title==recording.title && catalog.artist==recording.artistDisplay
            if(requestHint!=null && !inherited)throw AcquiredAliasRejected()
            if(!acquiredMetadataAgrees(recording,RecordingEntity(recording.id,reference.title,
                    reference.artist,reference.durationMs),if(inherited)8_000L else 2_000L))
                throw AcquiredAliasRejected()
            val observations=dao.localRecordingIdentityEvidenceForAsset(assetId)
            val mbids=observations.filter { it.kind=="musicbrainz-recording" }.map { it.externalId }.distinct()
            val codes=observations.filter { it.kind=="isrc" }.map { it.externalId }.distinct()
            val code=IsrcNormalizer.normalize(reference.isrc)
            // Catalog downloads inherit the admitted reference after byte
            // publication. Missing strong tags do not block that inheritance.
            // An explicit contradiction still vetoes it. Legacy/manual
            // requests retain the independently corroborated tag requirement.
            if(mbids.size>1 || codes.size>1 ||
                (mbids.isNotEmpty() && mbids.single()!=anchorMbid) ||
                (code!=null && codes.isNotEmpty() && codes.single()!=code) ||
                (!inherited && mbids.singleOrNull()!=anchorMbid &&
                    (code==null || codes.singleOrNull()!=code)) ||
                !localIdentityEvidenceAgrees(reference,recording.id))throw AcquiredAliasRejected()
            if(reference.providerKey=="musicbrainz") {
                if(reference.externalId!=anchorMbid)throw AcquiredAliasRejected()
            } else {
                val mbMarkers=observations.filter { it.kind==acquiredKind("musicbrainz") }
                if(mbMarkers.map { it.externalId }.distinct()!=listOf(anchorMbid) ||
                    observations.none { it.kind==verifiedKind("musicbrainz") && it.externalId==anchorMbid })
                    throw AcquiredAliasRejected()
            }

            for(kind in listOf(verifiedKind(reference.providerKey),acquiredKind(reference.providerKey))) {
                if(!observationBelongsOnlyTo(kind,reference.externalId,recording.id))throw AcquiredAliasRejected()
            }
            requireCurrent()
            val rows=mutableListOf(
                LocalRecordingIdentityEvidenceEntity(assetId,verifiedKind(reference.providerKey),
                    reference.externalId,fingerprint),
                LocalRecordingIdentityEvidenceEntity(assetId,acquiredKind(reference.providerKey),
                    reference.externalId,fingerprint),
            )
            if(inherited && reference.providerKey=="musicbrainz") {
                rows.add(LocalRecordingIdentityEvidenceEntity(assetId,
                    "acquired-catalog-request:musicbrainz",anchorMbid,fingerprint))
                rows.addAll(com.music.aria.download.A4AcquiredBibliographicEvidence.rows(
                    assetId,fingerprint,checkNotNull(requestHint)))
            }
            if(providerObservation!=null) {
                if(providerObservation.reference!=reference)throw AcquiredAliasRejected()
                rows.addAll(com.music.aria.download.A4AcquiredBibliographicEvidence.providerRows(
                    assetId,fingerprint,providerObservation))
            }
            dao.insertLocalRecordingIdentityEvidence(rows)
            // Reuse exactly the same conflict/metadata checks that playback uses.
            // A failing alias rolls back both rows in the enclosing transaction.
            if(trustedRecordingId(reference)!=recording.id)throw AcquiredAliasRejected()
            requireCurrent()
            true
        }
    } catch(cancelled:CancellationException) {
        throw cancelled
    } catch(_:AcquiredAliasRejected) {
        false
    }

    /** Native-origin receipt inheritance does not depend on an MB anchor or
     * on a provider being enabled after the authorized publication. */
    internal suspend fun persistNativeAcquiredAlias(
        ledger:A3AcquisitionLedger,receipt:A4PublishedAudioReceipt,
        assetId:String,observedRecording:RecordingEntity,hint:A4AcquiredNativeRequestHint,
    ):Boolean = try {
        database.withTransaction {
            val row=ledger.get(receipt.jobId) ?:throw AcquiredAliasRejected()
            val asset=dao.mediaAssetById(assetId) ?:throw AcquiredAliasRejected()
            val tags=dao.mediaAssetTagsById(assetId) ?:throw AcquiredAliasRejected()
            val recording=dao.recordingById(asset.recordingId) ?:throw AcquiredAliasRejected()
            val fp=receipt.assetFingerprint
            val catalog=hint.catalog
            val reference=CatalogLibraryTrackReference("apple_music_web",hint.slotKey,
                catalog.title,catalog.artist,catalog.durationMs,isrc=hint.isrc)
            if(!hint.matches(ledger,row) || !receipt.stillMatches(ledger) ||
                asset.provider!=RoomCanonicalQueueResolver.LOCAL_PROVIDER || asset.uri!=receipt.assetUri ||
                tags.localSourceFingerprint!=fp || tags.localParsedFingerprint!=fp ||
                recording!=observedRecording || !typedAcquiredReference(reference) ||
                !acquiredMetadataAgrees(recording,RecordingEntity(recording.id,catalog.title,
                    catalog.artist,catalog.durationMs),8_000L) ||
                !localIdentityEvidenceAgrees(reference,recording.id))throw AcquiredAliasRejected()
            val kinds=listOf(verifiedKind(reference.providerKey),acquiredKind(reference.providerKey),
                "acquired-native-request:apple_music_web")
            for(kind in kinds) {
                if(!observationBelongsOnlyTo(kind,hint.slotKey,recording.id))throw AcquiredAliasRejected()
            }
            val rows=kinds.map { LocalRecordingIdentityEvidenceEntity(assetId,it,hint.slotKey,fp) }+
                com.music.aria.download.A4AcquiredBibliographicEvidence.nativeRows(assetId,fp,hint)
            dao.insertLocalRecordingIdentityEvidence(rows)
            if(trustedRecordingId(reference)!=recording.id || !receipt.stillMatches(ledger))
                throw AcquiredAliasRejected()
            true
        }
    } catch(cancelled:CancellationException) { throw cancelled }
    catch(_:AcquiredAliasRejected) { false }

    private class AcquiredAliasRejected:RuntimeException()

    private fun typedAcquiredReference(reference:CatalogLibraryTrackReference):Boolean =
        when(reference.providerKey) {
            "musicbrainz" -> MBID.matches(reference.externalId)
            "apple_music_web" -> com.music.aria.playback.AmsPreviewRoute.fromScopedId(reference.externalId)!=null
            "itunes" -> com.music.aria.ui.AppleCatalogBrowseRoute.parse(reference.externalId)?.kind==
                com.music.aria.data.catalog.metadata.ItunesCatalogItemType.TRACK
            else -> false
        }

    private fun acquiredMetadataAgrees(a:RecordingEntity,b:RecordingEntity,toleranceMs:Long=2_000L):Boolean {
        fun text(s:String)=Normalizer.normalize(s.trim(),Normalizer.Form.NFKC)
            .replace(Regex("\\s+")," ").lowercase(Locale.ROOT)
        val ad=a.durationMs ?:return false
        val bd=b.durationMs ?:return false
        return a.title.isNotBlank() && a.artistDisplay.isNotBlank() &&
            b.title.isNotBlank() && b.artistDisplay.isNotBlank() &&
            ad>0L && bd>0L && text(a.title)==text(b.title) &&
            text(a.artistDisplay)==text(b.artistDisplay) && abs(ad.toDouble()-bd.toDouble())<=toleranceMs
    }

    private fun acquiredKind(providerKey:String):String="acquired-verified-provider:$providerKey"

    /** Candidate windows only live inside a bounded Room transaction. A
     * second validation pass starts with a fresh cache and fresh evidence. */
    private class CandidateWindows {
        val durations = mutableMapOf<Long, List<SpotifyCanonicalAssetCandidate>>()
        val albums = mutableMapOf<Pair<String, Int?>, List<SpotifyCanonicalAssetCandidate>>()
    }

    suspend fun resolveCollection(references: List<CatalogLibraryTrackReference>): List<String?> =
        references.chunked(16).flatMap { chunk ->
            database.withTransaction {
                val windows = CandidateWindows()
                chunk.map { reference ->
                    trustedRecordingId(reference) ?: resolveLocalRecordingId(reference, windows)
                }
            }
        }

    suspend fun resolveLocalRecordingId(reference: CatalogLibraryTrackReference): String? =
        resolveLocalRecordingId(reference, null)

    private suspend fun resolveLocalRecordingId(
        reference: CatalogLibraryTrackReference,
        windows: CandidateWindows?,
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
                if (duration == null && album == null) trace("corroboration_missing")
                else if (durationMatch == null && album == null) {
                    trace(if (candidates.isEmpty()) "duration_candidates_empty" else "duration_metadata_unresolved")
                }
                return@withTransaction null
            }
            if (!localIdentityEvidenceAgrees(reference, recordingId)) {
                trace("identity_conflict")
                return@withTransaction null
            }
            trace(if (durationMatch != null) "duration_match" else "album_match")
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
            .filterNot { it.kind.startsWith("acquired-bibliography:") }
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
        toleranceMs:Long=2_000L,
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
            abs(observedDuration.toDouble() - expectedDuration.toDouble()) <= toleranceMs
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
