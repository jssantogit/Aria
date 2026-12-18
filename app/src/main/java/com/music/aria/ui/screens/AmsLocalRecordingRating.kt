package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.model.Song
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.playback.AmsPreviewRoute
import com.music.aria.ui.components.LocalCanonicalRatingDisplay
import com.music.aria.ui.components.CanonicalRatingDisplaySnapshot
import kotlinx.coroutines.Dispatchers
import com.music.aria.data.listening.PreparedCatalogRating
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence
import com.music.aria.ui.MainViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID
import com.music.aria.diagnostics.Diagnostics
import com.music.aria.diagnostics.DiagnosticCategory
import com.music.aria.ui.components.RatingDisplay
import com.music.aria.ui.components.visibleStarValues

private fun amsRatingDiagnostic(operationId: String, stage: String, reason: String, values: Map<String, String> = emptyMap()) {
    Diagnostics.event(
        category = DiagnosticCategory.CATALOG,
        name = "ams_local_rating_v1",
        metadata = mapOf("operationId" to operationId, "stage" to stage, "reason" to reason) + values,
    )
}

private fun amsProjectionDiagnostic(projectionRef: String, surface: String, state: String, counts: Map<String, String>) {
    Diagnostics.event(
        category = DiagnosticCategory.CATALOG,
        name = "ams_prepared_rating_projection_v1",
        metadata = mapOf("projectionRef" to projectionRef, "surface" to surface, "state" to state) + counts,
    )
}

internal data class AmsRatingPresentation(
    val recordingIds: Map<String, String> = emptyMap(),
    val preparedByExternalId: Map<String, RatingDisplay> = emptyMap(),
)

/** Source-specific ratings; neither the local nor prepared projection grants playback. */
@Composable
internal fun rememberAmsLocalRecordingIds(
    tracks: List<NativeMetadataTrack>,
    release: AmsPreparedReleaseRating? = null,
    hydration: AmsRatingAlbumHydration? = null,
    surface: String = "detail",
    individualRelease: AmsIndividualReleaseRating? = null,
): AmsRatingPresentation {
    val references = remember(tracks) { tracks.mapNotNull(::amsDetailRatingReference) }
    val claims = remember(tracks, hydration) {
        if (hydration == null) emptyList() else tracks.take(24).mapNotNull { track ->
            amsDetailRatingReference(track)?.let {
                amsRatingAlbumClaim(it, track.amsRatingAlbumRoute, null)
            }
        }
    }
    return rememberAmsRatingRecordingIds(references, surface, release, claims, hydration, individualRelease)
}

@Composable
internal fun rememberAmsSearchLocalRecordingIds(
    tracks: List<AppleEditorialTrackSearchRow>,
    viewModel: MainViewModel,
    visibleQuery: String,
    enabled: Boolean,
): AmsRatingPresentation {
    val search = viewModel.appleMusicWebSearchUi
    val visible by search.state.collectAsStateWithLifecycle()
    val policy = ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val owner = ProviderRuntime.gateOrNull()
    val query = visible.query
    val liveSearch = enabled && policy != null && visible.selected &&
        query != null && query == visibleQuery.trim() && search.current()
    // Do not reset the two-root budget for an unrelated policy publication.
    val hydration = remember(viewModel, owner, query, liveSearch) {
        if (!liveSearch) null
        else ProviderReadLease.acquire(owner, listOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
            ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.APPLE_MUSIC_WEB,
        ))?.let { lease ->
            AmsRatingAlbumHydration(
                current = { lease.isCurrent() && search.current() && search.state.value.selected &&
                    search.state.value.query == query },
                onRevoked = lease::cancelJobOnRevoke, read = viewModel.appleMusicWebNativeCatalog::ratingAlbumProof,
            )
        }
    }
    val references = remember(tracks) { tracks.mapNotNull(::amsSearchRatingReference) }
    val claims = remember(tracks, hydration) {
        if (hydration == null) emptyList() else tracks.take(24).mapNotNull { track ->
            amsSearchRatingReference(track)?.let {
                amsRatingAlbumClaim(it, track.albumBrowseId, track.appleStoreUrl)
            }
        }
    }
    return rememberAmsRatingRecordingIds(references, "search", claims = claims, hydration = hydration)
}

/** Exact source references shared by the production screens and integration tests. */
internal fun amsDetailRatingReference(track: NativeMetadataTrack): CatalogLibraryTrackReference? {
    if (AmsPreviewRoute.fromScopedId(track.key) == null) return null
    val evidence = track.amsRatingEvidence
    return CatalogLibraryTrackReference(
        providerKey = "apple_music_web", externalId = track.key,
        title = track.title, artist = track.credit.orEmpty(), durationMs = track.durationMs,
        isrc = track.recordingIsrc,
        albumTitle = if (evidence == null) track.albumTitle else evidence.albumTitle,
        trackNumber = if (evidence == null) track.trackNumber else evidence.trackNumber,
        discNumber = if (evidence == null) track.discNumber else evidence.discNumber,
    )
}

internal fun amsSearchRatingReference(track: AppleEditorialTrackSearchRow): CatalogLibraryTrackReference? {
    if (AmsPreviewRoute.fromScopedId(track.key) == null) return null
    val evidence = track.amsRatingEvidence
    return CatalogLibraryTrackReference(
        providerKey = "apple_music_web", externalId = track.key,
        title = track.title, artist = track.artistName, durationMs = track.durationMs,
        isrc = track.recordingIsrc,
        albumTitle = if (evidence == null) track.albumTitle else evidence.albumTitle,
        trackNumber = if (evidence == null) track.trackNumber else evidence.trackNumber,
        discNumber = evidence?.discNumber,
    )
}

internal fun unambiguousAmsRatingReferences(references: List<CatalogLibraryTrackReference>) =
    references.groupBy { it.externalId }.values.mapNotNull { it.distinct().singleOrNull() }

private fun <T> Flow<T>.ratingOutcome(): Flow<Result<T>> =
    map { Result.success(it) }.catch { failure ->
        if (failure is kotlinx.coroutines.CancellationException) throw failure
        if (failure !is Exception) throw failure
        emit(Result.failure(failure))
    }

@Composable
private fun rememberAmsRatingRecordingIds(
    references: List<CatalogLibraryTrackReference>,
    surface: String,
    release: AmsPreparedReleaseRating? = null,
    claims: List<AmsRatingAlbumClaim> = emptyList(),
    hydration: AmsRatingAlbumHydration? = null,
    individualRelease: AmsIndividualReleaseRating? = null,
    playbackFocusId: String? = null,
): AmsRatingPresentation {
    if (references.isEmpty()) return AmsRatingPresentation()
    val context = LocalContext.current.applicationContext
    val ratingSnapshot = LocalCanonicalRatingDisplay.current
    val localIdentities = ratingSnapshot.recordingIdBySongKey
    val explicitIds = ratingSnapshot.explicitRecordingIds
    val refs = remember(references) { unambiguousAmsRatingReferences(references) }
    // A re-used provider ID with changed metadata cannot flash the former result.
    return key(context, references, localIdentities, release, individualRelease) {
        val projectionRef = remember { "run_" + UUID.randomUUID().toString().replace("-", "").take(12) }
        val listening = remember(context) { ListeningEventDatabase.get(context) }
        val pendingFlow = remember(listening, refs) {
            PreparedAmsRatingProjection.observe(refs, listening.preparedCatalogRatingDao()::observe).ratingOutcome()
        }
        val fallbackFlow = remember(listening, release, refs, individualRelease) {
            val folderTitle = release?.folderTitle ?: individualRelease?.folderTitle
            if (folderTitle == null) flowOf(null) else {
                val albumDao = listening.preparedCatalogReleaseDao()
                val proof = release?.vocalPrefix
                val folders = if (release == null) flowOf(AmsPreparedReleaseFolders(emptyList(), emptyList()))
                    else combine(
                        albumDao.observe(release.lookupKey), albumDao.observe(release.exactLookupKey),
                        proof?.let { albumDao.observe(it.lookupKey) } ?: flowOf(emptyList()),
                        proof?.let { albumDao.observe(it.exactLookupKey) } ?: flowOf(emptyList()),
                    ) { full, exactFull, vocals, exactVocals ->
                        AmsPreparedReleaseFolders(full, exactFull, vocals, exactVocals)
                    }
                val drafts = refs.map { it.copy(albumTitle = folderTitle) } + individualRelease?.portable?.drafts.orEmpty()
                combine(folders, PreparedAmsRatingProjection.observe(drafts, listening.preparedCatalogRatingDao()::observe),
                ) { proofs, rows -> proofs to rows }.ratingOutcome()
            }
        }
        val fallback = fallbackFlow.collectAsStateWithLifecycle(initialValue = null).value
        val pending = pendingFlow.collectAsStateWithLifecycle(initialValue = null).value
        val preparedRows = pending?.getOrNull()
        val identityOutcome = produceState<Result<Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>>?>(
            initialValue = null, key1 = playbackFocusId, key2 = preparedRows.takeIf { playbackFocusId != null },
        ) {
            try {
                value = Result.success(withContext(Dispatchers.IO) {
                    val catalog = CanonicalCatalogDatabase.get(context)
                    if (playbackFocusId == null) {
                        val resolved = CatalogLibraryLocalIdentityRepository(catalog).resolveAmsRatingEvidence(refs)
                        refs.map { it.externalId }.zip(resolved).toMap()
                    } else resolveAmsQueueRatingEvidence(catalog, listening, refs, playbackFocusId, preparedRows.orEmpty())
                })
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                value = Result.failure(failure)
            }
        }.value
        val matches = identityOutcome?.getOrNull()
        val projection = remember(references, matches, preparedRows, explicitIds) {
            if (matches == null || preparedRows == null || explicitIds == null) null
            else PreparedAmsRatingProjection.project(references, matches, preparedRows, explicitIds)
        }
        val aliasRatings = remember(release, references, matches, preparedRows, explicitIds, fallback) {
            val stored = fallback?.getOrNull()
            if (release == null || stored == null || matches == null || preparedRows == null || explicitIds == null)
                emptyMap()
            else release.project(references, stored.first.full, stored.first.exactFull,
                preparedRows, stored.second, matches, explicitIds, stored.first.vocals, stored.first.exactVocals)
        }
        val individualRatings = remember(individualRelease, references, matches, preparedRows, explicitIds, fallback) {
            val stored = fallback?.getOrNull()
            if (individualRelease == null || stored == null || stored.first.hasEditionEvidence ||
                matches == null || preparedRows == null || explicitIds == null) emptyMap()
            else individualRelease.project(references, preparedRows, stored.second, matches, explicitIds)
        }
        val portableRatings = remember(individualRelease, references, matches, preparedRows, explicitIds, fallback) {
            val stored = fallback?.getOrNull()
            val proof = individualRelease?.portable
            if (proof == null || stored == null || stored.first.hasEditionEvidence ||
                matches == null || preparedRows == null || explicitIds == null) emptyMap()
            else proof.project(references, preparedRows, stored.second, matches, explicitIds)
        }
        val hydrated = rememberHydratedAmsRatings(hydration, claims, listening, matches, preparedRows, explicitIds)
        val result = remember(matches, projection, aliasRatings, individualRatings, portableRatings, hydrated) {
            AmsRatingPresentation(
                matches.orEmpty().mapNotNull { (key, identity) -> identity.recordingId?.let { key to it } }.toMap(),
                (hydrated.ratings + portableRatings + individualRatings + aliasRatings + projection?.ratings.orEmpty()).mapValues { (_, score) -> RatingDisplay(localValue = score) },
            )
        }
        val failure = when {
            pending?.isFailure == true -> "prepared_query_failed"
            identityOutcome?.isFailure == true -> "identity_resolution_failed"
            else -> null
        }
        val counts = projection?.diagnosticCounts().orEmpty() + mapOf(
            "verifiedReleaseAliases" to (aliasRatings.size + (individualRatings + portableRatings).size + hydrated.ratings.size).toString(),
            "releaseAliasEligible" to if (release != null || individualRelease != null) "1" else "0",
            "releaseAliasQueryFailed" to if (fallback?.isFailure == true || hydrated.failed) "1" else "0",
            "albumProofClaims" to claims.size.toString(),
            "albumProofConsidered" to hydrated.considered.toString(),
            "albumProofVerified" to hydrated.verified.toString(),
            "releaseAliasFolders" to (fallback?.getOrNull()?.first?.full?.size ?: 0).toString(),
            "releaseAliasVocalFolders" to (fallback?.getOrNull()?.first?.vocals?.size ?: 0).toString(),
            "releaseAliasIndividualStars" to ((individualRatings + portableRatings).size + hydrated.individualStars).toString(),
            "releaseAliasVocalStars" to (hydrated.vocalStars + if (fallback?.getOrNull()?.first?.usesVocalPrefix == true)
                aliasRatings.size else 0).toString(),
            "releaseAliasReady" to if (fallback != null || (release == null && individualRelease == null)) "1" else "0",
        )
        val candidates = preparedRows?.size ?: 0
        val projectedStars = result.preparedByExternalId.values.count { it.visibleStarValues().isNotEmpty() }
        LaunchedEffect(projectionRef) {
            amsProjectionDiagnostic(projectionRef, surface, "projection_started", mapOf(
                "inputRows" to references.size.toString(),
                "distinctReferences" to references.distinctBy { it.externalId }.size.toString(),
            ))
        }
        LaunchedEffect(projectionRef, failure, projection != null, counts, candidates, projectedStars, result.recordingIds.size) {
            if (failure != null || projection != null) {
                amsProjectionDiagnostic(projectionRef, surface, failure ?: "projection_complete", mapOf(
                    "inputRows" to references.size.toString(),
                    "localResolved" to result.recordingIds.size.toString(),
                    "preparedCandidates" to candidates.toString(),
                    "projectedStarRows" to projectedStars.toString(),
                ) + counts)
            }
        }
        result
    }
}

internal data class HydratedAmsRatings(
    val ratings: Map<String, Double> = emptyMap(),
    val considered: Int = 0,
    val verified: Int = 0,
    val vocalStars: Int = 0,
    val individualStars: Int = 0,
    val failed: Boolean = false,
)

@Composable
private fun rememberHydratedAmsRatings(
    hydration: AmsRatingAlbumHydration?,
    claims: List<AmsRatingAlbumClaim>,
    listening: ListeningEventDatabase,
    identities: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>?,
    exactRows: List<PreparedCatalogRating>?,
    explicit: Set<String>?,
): HydratedAmsRatings {
    if (hydration == null || claims.isEmpty() || identities == null || exactRows == null || explicit == null) return HydratedAmsRatings()
    val scoreDao = listening.preparedCatalogRatingDao()
    val albumDao = listening.preparedCatalogReleaseDao()
    val draftsFlow = remember(scoreDao, claims) {
        PreparedAmsRatingProjection.observe(claims.map { it.draft }, scoreDao::observe).ratingOutcome()
    }
    val drafts = draftsFlow.collectAsStateWithLifecycle(initialValue = null).value
    if (drafts?.isFailure == true) return HydratedAmsRatings(failed = true)
    val draftRows = drafts?.getOrNull() ?: return HydratedAmsRatings()
    // Reset visible hydrated scores immediately when an explicit note/clear or source claim changes.
    return key(hydration, claims, draftRows, identities, exactRows, explicit) {
        val result = produceState(HydratedAmsRatings()) {
            try {
                value = hydrateAmsPreparedRatings(
                    hydration, claims, draftRows, identities, exactRows, explicit.toSet(),
                    scores = { PreparedAmsRatingProjection.observe(it, scoreDao::observe).first() },
                    folders = { albumDao.observe(it).first() },
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                value = HydratedAmsRatings(failed = true)
            }
        }.value
        if (hydration.active()) result else HydratedAmsRatings()
    }
}

internal suspend fun hydrateAmsPreparedRatings(
    hydration: AmsRatingAlbumHydration,
    claims: List<AmsRatingAlbumClaim>,
    draftRows: List<PreparedCatalogRating>,
    identities: Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity>,
    exactRows: List<PreparedCatalogRating>,
    explicit: Set<String>,
    scores: suspend (List<CatalogLibraryTrackReference>) -> List<PreparedCatalogRating>,
    folders: suspend (String) -> List<com.music.aria.data.listening.PreparedCatalogRelease>,
): HydratedAmsRatings {
    val exact = exactRows.mapTo(hashSetOf()) { it.matchKey }
    val eligible = amsHydrationCandidates(claims, draftRows)
    // Multiple provider IDs competing for the same canonical draft are
    // ambiguous for individual mode, even if only one is within budget.
    val collisions = eligible.groupBy { claim ->
        SymfoniumCatalogRatingEvidence.matchKey(claim.reference.title, claim.reference.artist, claim.folderTitle)
    }.values.filter { group -> group.map { it.reference.externalId }.distinct().size > 1 }
        .flatten().mapTo(hashSetOf()) { it.reference.externalId }
    val candidates = eligible.filter { claim ->
        val ref = claim.reference
        val identity = identities[ref.externalId] ?: return@filter false
        val key = SymfoniumCatalogRatingEvidence.matchKey(ref.title, ref.artist, ref.albumTitle)
        !identity.blocksPreparedRating && ref.externalId !in explicit &&
            identity.recordingId?.let(explicit::contains) != true && (key == null || key !in exact)
    }.groupBy { it.albumRoute }.entries.sortedByDescending { it.value.size }.take(2)
    var verified = 0
    var vocalStars = 0
    var individualStars = 0
    val ratings = linkedMapOf<String, Double>()
    for ((album, rows) in candidates) {
        val page = hydration.load(album) ?: continue
        val proof = page.amsPreparedReleaseRating
        val individual = page.amsIndividualReleaseRating
        val family = proof?.folderTitle ?: individual?.folderTitle ?: continue
        val full = page.metadataTracks.mapNotNull(::amsDetailRatingReference)
        val byId = full.associateBy { it.externalId }
        val allowed = rows.mapNotNull { claim ->
            val member = byId[claim.reference.externalId] ?: return@mapNotNull null
            member.externalId.takeIf { SymfoniumCatalogRatingEvidence.identityText(family) ==
                SymfoniumCatalogRatingEvidence.identityText(claim.folderTitle) && amsProvenVisibleMember(claim, member) }
        }.toSet()
        if (allowed.isEmpty()) continue
        verified++
        val fullExact = scores(full)
        val fullAlias = scores(full.map { it.copy(albumTitle = family) })
        val stored = if (proof == null) AmsPreparedReleaseFolders(emptyList(), emptyList())
            else AmsPreparedReleaseFolders(
                folders(proof.lookupKey), folders(proof.exactLookupKey),
                proof.vocalPrefix?.let { folders(it.lookupKey) }.orEmpty(),
                proof.vocalPrefix?.let { folders(it.exactLookupKey) }.orEmpty(),
            )
        val selected = identities.filterKeys { it in allowed }
        val projected = if (stored.hasEditionEvidence) proof?.project(
            full, stored.full, stored.exactFull, fullExact, fullAlias, selected, explicit,
            stored.vocals, stored.exactVocals,
        ).orEmpty() else individual?.project(
            full, fullExact, fullAlias, selected.filterKeys { it !in collisions }, explicit,
        ).orEmpty()
        if (stored.usesVocalPrefix) vocalStars += projected.size
        if (!stored.hasEditionEvidence) individualStars += projected.size
        ratings += projected
    }
    return if (hydration.active()) HydratedAmsRatings(ratings, candidates.size, verified, vocalStars, individualStars) else HydratedAmsRatings()
}

private const val AMS_PLAYBACK_RATING_BATCH = 400
private const val MAX_AMS_PLAYBACK_RATING_REFS = 500

/** Indexed reads first; no provider discovery or per-row observation from
 * the queue. Reuse the verified rating resolver only for viable candidates. */
private suspend fun resolveAmsQueueRatingEvidence(
    catalog: CanonicalCatalogDatabase,
    listening: ListeningEventDatabase,
    refs: List<CatalogLibraryTrackReference>,
    focused: String,
    pending: List<PreparedCatalogRating>,
): Map<String, CatalogLibraryLocalIdentityRepository.RatingIdentity> {
    val dao = catalog.catalogDao()
    val ids = refs.map { it.externalId }.chunked(AMS_PLAYBACK_RATING_BATCH)
    val aliases = ids.flatMap {
        dao.linkedAmsRecordingIds(it) +
            dao.knownLocalRecordingEvidenceValues("verified-provider:apple_music_web", it)
    }.toSet()
    val anchored = ids.flatMap { listening.amsRatedCatalogTrackDao().existing(it) }
        .filter { it.sourceId != it.ratingId }.mapTo(hashSetOf()) { it.sourceId }
    val nativeIsrcs = refs.mapNotNull { it.isrc }.distinct().chunked(AMS_PLAYBACK_RATING_BATCH)
        .flatMap { dao.knownLocalRecordingEvidenceValues("isrc", it) }.toSet()
    val candidates = amsQueueRatingCandidates(
        refs, focused, aliases + anchored, nativeIsrcs, pending.mapTo(hashSetOf()) { it.matchKey },
    )
    val verified = CatalogLibraryLocalIdentityRepository(catalog).resolveAmsRatingEvidence(candidates)
    return candidates.map { it.externalId }.zip(verified).toMap()
}

/** Complete-looking metadata does not justify a library resolver call.
 * In particular a nonempty MediaStore must not make every queued preview
 * eligible; unproven scopes keep only their exact first-party note. */
internal fun amsQueueRatingCandidates(
    refs: List<CatalogLibraryTrackReference>,
    focused: String,
    positiveScopeIds: Set<String>,
    positiveIsrcs: Set<String>,
    preparedKeys: Set<String>,
): List<CatalogLibraryTrackReference> = refs.filter { ref ->
    ref.externalId == focused || ref.externalId in positiveScopeIds || ref.isrc in positiveIsrcs ||
        (preparedKeys.isNotEmpty() &&
            SymfoniumCatalogRatingEvidence.matchKey(ref.title, ref.artist, ref.albumTitle) in preparedKeys)
}

internal fun Song.amsPlaybackRatingReference(): CatalogLibraryTrackReference? {
    val evidence = amsPreviewRatingEvidence
    if (!isAudioPreview || AmsPreviewRoute.fromScopedId(videoId) == null) return null
    return CatalogLibraryTrackReference(
        providerKey = "apple_music_web", externalId = videoId,
        title = title, artist = artist, albumTitle = evidence?.albumTitle,
        durationMs = evidence?.recordingDurationMs, isrc = evidence?.recordingIsrc,
        trackNumber = evidence?.trackNumber, discNumber = evidence?.discNumber,
    )
}

/** Use the same rule for the playing entry and every verified queue entry. */
internal fun overlayAmsPlaybackRatings(
    snapshot: CanonicalRatingDisplaySnapshot,
    references: List<CatalogLibraryTrackReference>,
    projection: AmsRatingPresentation,
): CanonicalRatingDisplaySnapshot {
    if (references.isEmpty()) return snapshot
    val updated = snapshot.bySongKey.toMutableMap()
    for (ref in unambiguousAmsRatingReferences(references)) {
        val id = ref.externalId
        if (AmsPreviewRoute.fromScopedId(id) == null || ref.providerKey != "apple_music_web") continue
        val canonical = projection.recordingIds[id]
        val rating = snapshot.forVerifiedAmsRecording(id, canonical, projection.preparedByExternalId[id])
        if (rating != null) updated[id] = rating
        else if (canonical in snapshot.clearedRecordingIds || id in snapshot.clearedRecordingIds) updated.remove(id)
    }
    return if (updated == snapshot.bySongKey) snapshot else snapshot.copy(bySongKey = updated)
}

internal fun amsPlaybackRatingWindow(song: Song, queue: List<Song>, queueIndex: Int): List<CatalogLibraryTrackReference> =
    (sequenceOf(song) + queue.asSequence().drop(queueIndex.coerceIn(0, queue.size)))
        .mapNotNull { it.amsPlaybackRatingReference() }.distinct()
        .take(MAX_AMS_PLAYBACK_RATING_REFS).toList()

@Composable
internal fun rememberAmsPlaybackRatings(
    song: Song,
    queue: List<Song>,
    queueIndex: Int,
): CanonicalRatingDisplaySnapshot {
    val snapshot = LocalCanonicalRatingDisplay.current
    val references = remember(song, queue, queueIndex) {
        // Never spend the native admission budget on hidden played history.
        amsPlaybackRatingWindow(song, queue, queueIndex)
    }
    val projection = rememberAmsRatingRecordingIds(references, "player", playbackFocusId = song.videoId)
    return remember(snapshot, references, projection) {
        overlayAmsPlaybackRatings(snapshot, references, projection)
    }
}

/** Counts aggregate evidence without retaining or logging catalog identifiers. */
internal data class AmsRatingPresentationCounts(
    val references: Int,
    val localResolved: Int,
    val ratingsFound: Int,
    val ratedRows: Int,
    val unratedLocalResolved: Int,
    val unmatched: Int,
)

internal fun amsRatingPresentationCounts(
    references: Int,
    recordingIds: Map<String, String>,
    byRecordingId: Map<String, RatingDisplay>,
): AmsRatingPresentationCounts {
    val resolvedIds = recordingIds.values
    val visible = resolvedIds.count { byRecordingId[it]?.visibleStarValues()?.isNotEmpty() == true }
    val found = visible
    return AmsRatingPresentationCounts(
        references.coerceAtLeast(0), recordingIds.size, found, visible,
        recordingIds.size - found, (references - recordingIds.size).coerceAtLeast(0),
    )
}

internal fun reportAmsRatingPresentation(
    operationId: String,
    references: Int,
    recordingIds: Map<String, String>,
    byRecordingId: Map<String, RatingDisplay>,
) {
    val counts = amsRatingPresentationCounts(references, recordingIds, byRecordingId)
    amsRatingDiagnostic(operationId, "rating_presentation", "complete", mapOf(
        "references" to counts.references.toString(),
        "localResolved" to counts.localResolved.toString(),
        "ratingsFound" to counts.ratingsFound.toString(),
        "ratedRows" to counts.ratedRows.toString(),
        "unratedLocalResolved" to counts.unratedLocalResolved.toString(),
        "unmatched" to counts.unmatched.toString(),
    ))
}
