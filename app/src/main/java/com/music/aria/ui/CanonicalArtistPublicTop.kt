package com.music.aria.ui

import com.music.aria.data.catalog.metadata.ListenBrainzArtistTopRecording
import com.music.aria.data.catalog.metadata.MusicBrainzRecordingHit
import com.music.aria.data.catalog.metadata.isCuratedMusicBrainzRecording
import com.music.aria.data.model.UiState
import com.music.aria.ui.screens.CanonicalCatalogDetailPage
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRecording
import com.music.aria.data.catalog.metadata.ListenBrainzPopularityEvidence
import com.music.aria.data.catalog.metadata.publicListenBrainzRecordingRanking
import com.music.aria.data.catalog.metadata.RecordingMetadataEnrichment
import com.music.aria.data.catalog.metadata.canonicalStreamingTitleIsSafe
import com.music.aria.data.catalog.metadata.safeAppleArtwork
import com.music.aria.data.catalog.metadata.appleApprovedBadgeForStoreUrl
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import java.util.Locale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderRequestTicket
import com.music.aria.data.settings.AppSettings
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Short-lived, exact MusicBrainz recording evidence shared by the public
 * artist chart, sitewide charts and personal recommendations. The underlying
 * MusicBrainzClient already coalesces concurrent identical HTTP requests.
 * This memo also avoids repeated completed reads, without letting a basic
 * lookup certify an official edition or a previous policy epoch authorize data.
 * Apple artwork is deliberately not stored here; it has its own proof/gates.
 */
internal class CanonicalRecordingMetadataMemo(
    private val fetch: suspend (String, Boolean) -> RecordingMetadataEnrichment?,
    private val gateProvider: () -> ProviderPolicyGate? = { ProviderRuntime.gateOrNull() },
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val ttlMs: Long = 15L * 60_000L,
    private val capacity: Int = 64,
) {
    private data class Key(val gate: ProviderPolicyGate, val revision: Long, val mbid: String)
    private data class Entry(val data: RecordingMetadataEnrichment, val observedAt: Long)
    private val entries = LinkedHashMap<Key, Entry>(16, 0.75f, true)

    init { require(ttlMs > 0 && capacity > 0) }

    suspend fun lookup(
        rawMbid: String, requireOfficialAudio: Boolean,
        allowBasicFallback: Boolean = false,
    ): RecordingMetadataEnrichment? {
        val mbid = rawMbid.lowercase(Locale.ROOT)
        if (!PUBLIC_ARTIST_MBID.matches(mbid)) return null
        val gate = gateProvider() ?: return null
        val ticket = gate.open(ProviderCapability.IDENTITY, BuiltInProviderKeys.MUSICBRAINZ) ?: return null
        fun authorized() = gateProvider() === gate && gate.accept(ticket)
        if (!authorized()) return null
        val key = Key(gate, ticket.revision, mbid)
        fun cached(): RecordingMetadataEnrichment? = synchronized(entries) {
            val entry = entries[key] ?: return@synchronized null
            val age = clock() - entry.observedAt
            if (age < 0 || age >= ttlMs) {
                entries.remove(key)
                null
            } else entry.data
        }
        val known = cached()
        if (known != null && (!requireOfficialAudio || known.officialAudioReleaseMbid != null)) {
            CatalogDecisionTrace.currentDecision("recording_memo", "hit")
            return known.takeIf { authorized() }
        }
        CatalogDecisionTrace.currentDecision("recording_memo",
            if (known == null) "miss" else "requires_edition_proof")
        val result = fetch(mbid, requireOfficialAudio)
        currentCoroutineContext().ensureActive()
        if (!authorized()) return null
        val exact = result?.takeIf { it.musicBrainzId.equals(mbid, ignoreCase = true) }
        if (exact != null) {
            // A weaker result must not replace an already verified edition.
            synchronized(entries) {
                val old = cached()
                if (authorized() && (old?.officialAudioReleaseMbid == null ||
                    exact.officialAudioReleaseMbid != null)) {
                    entries[key] = Entry(exact, clock())
                    while (entries.size > capacity) entries.remove(entries.keys.first())
                }
            }
            if (!authorized()) return null
            return exact
        }
        return if (allowBasicFallback && authorized()) cached() else null
    }
}

/** Rank authorization is an epoch, not just an artist MBID. The token itself
 * never enters a presentation snapshot. Public fallback remains available. */
internal data class ArtistPublicTopAccess(
    val gate: ProviderPolicyGate?,
    val editorial: ProviderRequestTicket?,
    val chart: ProviderRequestTicket?,
    val credentialRevision: Long,
)

internal fun currentArtistPublicTopAccess(): ArtistPublicTopAccess {
    val gate = ProviderRuntime.gateOrNull()
    return ArtistPublicTopAccess(
        gate,
        gate?.open(ProviderCapability.EDITORIAL_DISCOGRAPHY, BuiltInProviderKeys.MUSICBRAINZ),
        gate?.open(ProviderCapability.CHART_MOST_PLAYED, BuiltInProviderKeys.LISTENBRAINZ),
        AppSettings.listenBrainzArtistChartRevision.get(),
    )
}

@Composable
internal fun rememberArtistPublicTop(
    viewModel: MainViewModel, artistMbid: String?,
): CanonicalArtistPublicTopState {
    // Subscribe to authorization and credential consent independently.
    ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    AppSettings.listenBrainzAuthenticatedArtistCharts.collectAsStateWithLifecycle().value
    val access = currentArtistPublicTopAccess()
    val state = viewModel.canonicalArtistPublicTop.collectAsStateWithLifecycle().value
    LaunchedEffect(viewModel, artistMbid, access) {
        if (artistMbid != null) viewModel.loadCanonicalArtistPublicTop(artistMbid)
    }
    return state.takeIf {
        it.artistMbid == artistMbid && it.access == access && access.editorial != null
    }?.let {
        if (access.chart != null) it else it.copy(rows = emptyList(), sampled = false)
    } ?: CanonicalArtistPublicTopState(artistMbid = artistMbid, access = access)
}

/** UI may only render a rank for the exact currently opened artist identity. */
internal data class CanonicalArtistPublicTopState(
    val artistMbid: String? = null,
    val rows: List<CanonicalCatalogSearchRow> = emptyList(),
    /** Membership evidence only. No popularity or owned-audio claims. */
    val fallbackRows: List<CanonicalCatalogSearchRow> = emptyList(),
    /** Successful public fetch time, including a verified empty upstream chart. */
    val fetchedAtMs: Long? = null,
    /** True for a bounded sitewide or MusicBrainz candidate sample, not a complete chart. */
    val sampled: Boolean = false,
    val access: ArtistPublicTopAccess? = null,
)

/** A visible artist rank cannot outlive the shared public popularity TTL. */
internal fun canonicalArtistPublicTopIsFresh(
    artistMbid: String,
    state: CanonicalArtistPublicTopState,
    nowMs: Long,
): Boolean {
    val fetched = state.fetchedAtMs ?: return false
    val ttl = if (state.rows.isEmpty() && state.fallbackRows.isNotEmpty()) 90_000L
        else com.music.aria.data.catalog.metadata.LISTENBRAINZ_PUBLIC_TTL_MS
    return artistMbid.equals(state.artistMbid, ignoreCase = true) &&
        nowMs >= fetched && nowMs - fetched < ttl
}

private val PUBLIC_ARTIST_MBID =
    Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

/** The chart favors official studio recordings, not practice, live or fan
 * versions, even when MusicBrainz has a separate Recording for them. */
private val PUBLIC_ARTIST_CHART_NON_STUDIO = Regex(
    """(?i)(?:\s[-–—]\s*(?:live|karaoke|demo|rehearsal|fan[- ]?edit|bootleg)(?:\b|$)|\((?:live|karaoke|demo|rehearsal|fan[- ]?edit|bootleg)(?:\W|$))"""
)


/**
 * A Recording returned by an exact artist-MBID MusicBrainz query is a valid
 * metadata row even when ListenBrainz has no usable rank (401 or no sample).
 * No listen counts, playback or artist identity are invented.
 */
internal fun canonicalUnrankedArtistRecordingRows(
    artistMbid: String,
    hits: List<MusicBrainzRecordingHit>,
): List<CanonicalCatalogSearchRow> {
    val artist = artistMbid.lowercase(Locale.ROOT)
    if (!PUBLIC_ARTIST_MBID.matches(artist)) return emptyList()
    return hits.asSequence()
        .filter(::isCuratedMusicBrainzRecording)
        .filter { hit -> hit.artistCreditMbids?.any { it.equals(artist, ignoreCase = true) } != false }
        .filter { PUBLIC_ARTIST_MBID.matches(it.musicBrainzId.lowercase(Locale.ROOT)) }
        .distinctBy { it.musicBrainzId.lowercase(Locale.ROOT) }
        .take(8)
        .map { hit ->
            CanonicalCatalogSearchRow(
                musicBrainzId = hit.musicBrainzId,
                kind = CanonicalSearchKind.RECORDING,
                title = hit.title,
                subtitle = hit.artistDisplay,
                artistScopeMbid = artist,
                hasCatalogedAsset = false,
                coverReleaseMbid = hit.coverReleaseMbid?.lowercase(Locale.ROOT)
                    ?.takeIf(PUBLIC_ARTIST_MBID::matches),
                coverGroupMbid = hit.coverGroupMbid?.lowercase(Locale.ROOT)
                    ?.takeIf(PUBLIC_ARTIST_MBID::matches),
                durationMs = hit.durationMs?.takeIf { it > 0L },
                artistCreditMbids = hit.artistCreditMbids,
            )
        }
        .toList()
}

/** Only the open artist may receive its own unranked fallback rows. */
internal fun canonicalNativeDetailTracksForPage(
    browseId: String,
    artistTop: CanonicalArtistPublicTopState,
    catalogDetail: UiState<CanonicalCatalogDetailPage>?,
): List<CanonicalCatalogSearchRow> = when {
    browseId.startsWith("catalog:ARTIST:") &&
        artistTop.artistMbid?.equals(
            browseId.removePrefix("catalog:ARTIST:"), ignoreCase = true,
        ) == true -> artistTop.fallbackRows
    browseId.startsWith("catalog:RELEASE:") ||
        browseId.startsWith("catalog:RELEASE_GROUP:") ->
        (catalogDetail as? UiState.Success)?.data?.rows.orEmpty()
    else -> emptyList()
}

/**
 * When the per-artist popularity endpoint is temporarily unavailable (401),
 * use the public all-time sitewide ranking *only* for recordings whose source
 * row explicitly credits the exact MusicBrainz artist ID. The candidate
 * set is globally bounded: it is stronger than arbitrary first-page search,
 * but it is not equivalent to Spotify's full all-time artist chart.
 *
 * Sitewide provides listens, not unique listeners. Preserve that unknown.
 * Official studio edition proof is still required independently by
 * canonicalVerifiedArtistTopRows before any card becomes visible.
 */
internal fun canonicalArtistSitewideAllTimeRanking(
    artistMbid: String,
    observations: List<ListenBrainzSitewideRecording>,
    limit: Int = 20,
): List<ListenBrainzArtistTopRecording> {
    val artist = artistMbid.lowercase(Locale.ROOT)
    if (!PUBLIC_ARTIST_MBID.matches(artist) || limit <= 0) return emptyList()
    return observations.asSequence()
        .filter { it.listenCount > 0L && it.artistMbids.any { id ->
            id.equals(artist, ignoreCase = true)
        } }
        .filter { PUBLIC_ARTIST_MBID.matches(it.recordingMbid.lowercase(Locale.ROOT)) }
        // A duplicated MBID must retain its strongest observed count rather
        // than whichever page arrived first. Otherwise the rank is incorrect.
        .sortedWith(compareByDescending<ListenBrainzSitewideRecording> { it.listenCount }
            .thenBy { it.recordingMbid })
        .distinctBy { it.recordingMbid.lowercase(Locale.ROOT) }
        .take(limit.coerceAtMost(20))
        .map { ListenBrainzArtistTopRecording(
            it.recordingMbid.lowercase(Locale.ROOT), it.listenCount, listeners = null,
        ) }
        .toList()
}

/**
 * Publish all independently verified recording metadata before starting
 * optional cover proof. Cover proof itself uses MusicBrainz edition reads
 * and would otherwise compete with the next recording for the same limiter.
 * Titles remain progressively visible during verification.
 *
 * Cover workers are structured children of the artist request. Cancellation
 * propagates to them, and no more than three covers load concurrently.
 * Callers own the identity checks and synchronized state publication.
 */
internal suspend fun <T> canonicalProcessArtistTopInParallel(
    candidates: List<T>,
    maxConcurrentCovers: Int = 3,
    verifyAndPublish: suspend (T) -> Boolean,
    enrichCoverAndPublish: suspend (T) -> Unit,
    onMetadataComplete: () -> Unit = {},
) = coroutineScope {
    require(maxConcurrentCovers in 1..8)
    val artworkCandidates = mutableListOf<T>()
    for (candidate in candidates) {
        currentCoroutineContext().ensureActive()
        if (verifyAndPublish(candidate)) artworkCandidates += candidate
    }
    currentCoroutineContext().ensureActive()
    onMetadataComplete()
    val slots = Semaphore(maxConcurrentCovers)
    for (candidate in artworkCandidates) {
        launch {
            slots.withPermit { enrichCoverAndPublish(candidate) }
        }
    }
}

/**
 * ListenBrainz supplies popularity order and scope. MusicBrainz must
 * independently prove BOTH recording identity and exact artist credit.
 *
 * All cards are read-only catalog metadata: no synthesized Song, stream,
 * thumbnail, audio entitlement or local rating ID. Rankings can be hidden
 * entirely when the authoritative metadata is missing.
 */
internal fun canonicalVerifiedArtistTopRows(
    artistMbid: String,
    ranked: List<ListenBrainzArtistTopRecording>,
    musicBrainzMetadata: Map<String, RecordingMetadataEnrichment>,
    limit: Int = 12,
): List<CanonicalCatalogSearchRow> {
    val artist = artistMbid.lowercase(Locale.ROOT)
    if (!PUBLIC_ARTIST_MBID.matches(artist) || limit <= 0) return emptyList()
    val verifiedByMbid = musicBrainzMetadata.entries.associate { (id, data) ->
        id.lowercase(Locale.ROOT) to data
    }
    return ranked.asSequence()
        .filter { it.listens > 0L && (it.listeners?.let { n -> n > 0L && it.listens >= n } ?: true) }
        // Reassert numeric order at the UI boundary, even when the caller
        // supplies paged or partially enriched candidates in search order.
        .sortedWith(compareByDescending<ListenBrainzArtistTopRecording> { it.listens }
            .thenByDescending { it.listeners ?: -1L }.thenBy { it.recordingMbid })
        .distinctBy { it.recordingMbid.lowercase(Locale.ROOT) }
        .mapNotNull { rankedRecording ->
            val id = rankedRecording.recordingMbid.lowercase(Locale.ROOT)
            if (!PUBLIC_ARTIST_MBID.matches(id)) return@mapNotNull null
            val verified = verifiedByMbid[id] ?: return@mapNotNull null
            if (!verified.musicBrainzId.equals(id, ignoreCase = true) ||
                verified.officialAudioReleaseMbid == null
            ) return@mapNotNull null
            if (verified.artistCredits.orEmpty().none {
                    it.musicBrainzArtistId.equals(artist, ignoreCase = true)
                }
            ) return@mapNotNull null
            val title = verified.title?.trim()
                ?.takeIf { canonicalStreamingTitleIsSafe(it) &&
                    !PUBLIC_ARTIST_CHART_NON_STUDIO.containsMatchIn(it) }
                ?: return@mapNotNull null
            // ListenBrainz CAA hints do not certify a storefront edition.
            // Only our separate Apple UPC + complete tracklist proof can add
            // promotional artwork, paired with its official product badge.
            val officialEdition = verified.officialAudioReleaseMbid
            val store = verified.officialAudioAppleStoreUrl
            val badge = appleApprovedBadgeForStoreUrl(store)
            val cover = verified.officialAudioArtworkUri?.takeIf {
                badge != null && safeAppleArtwork(it) != null
            }
            CanonicalCatalogSearchRow(
                musicBrainzId = id,
                kind = CanonicalSearchKind.RECORDING,
                title = title,
                subtitle = verified.artistDisplay.orEmpty(),
                artistScopeMbid = artist,
                artworkUri = cover,
                // Preserve the exact Recording -> Official audio edition
                // proof for the artist row subtitle; it is NOT a playback ID.
                coverReleaseMbid = officialEdition,
                appleStoreUrl = store?.takeIf { cover != null },
                appleStoreBadgeUrl = badge?.takeIf { cover != null },
                officialReleaseTitle = verified.officialAudioReleaseTitle,
                releaseDate = verified.officialAudioReleaseDate,
                durationMs = verified.durationMs?.takeIf { it > 0L },
            )
        }
        .take(limit.coerceAtMost(20))
        .toList()
}

/** Only a MusicBrainz Recording MBID with an independently attached
 * canonical MediaAsset may offer playback. This presentation evidence never
 * creates an asset or bypasses the playback executor's authorization checks. */
internal fun canonicalArtistTopPlaybackDecoration(
    rows: List<CanonicalCatalogSearchRow>,
    assetRecordingMbids: Set<String>,
): List<CanonicalCatalogSearchRow> {
    val available = assetRecordingMbids.map { it.lowercase(Locale.ROOT) }.toSet()
    return rows.map { row ->
        if (row.kind == CanonicalSearchKind.RECORDING &&
            row.musicBrainzId.lowercase(Locale.ROOT) in available
        ) row.copy(hasCatalogedAsset = true) else row
    }
}

/**
 * When artist-top is unavailable, a bounded MusicBrainz sample can be
 * ordered by ACTUAL ListenBrainz counts from /popularity/recording.
 * It is not a comprehensive artist chart and the UI must label it as such.
 * Exact MusicBrainz credit checks still run before any candidate is visible.
 */
internal fun canonicalArtistSampledPopularityRanking(
    recordingMbids: List<String>,
    observations: List<ListenBrainzPopularityEvidence>,
): List<ListenBrainzArtistTopRecording> {
    val eligible = recordingMbids.take(100).map { it.lowercase(Locale.ROOT) }.toSet()
    return observations.filterIsInstance<ListenBrainzPopularityEvidence.Known>()
        .filter { it.recordingMbid.lowercase(Locale.ROOT) in eligible &&
            it.listeners > 0L && it.listens >= it.listeners }
        // "Mais tocadas" means listen counts, not number of unique listeners.
        .sortedWith(compareByDescending<ListenBrainzPopularityEvidence.Known> { it.listens }
            .thenByDescending { it.listeners }.thenBy { it.recordingMbid })
        .map { ListenBrainzArtistTopRecording(it.recordingMbid, it.listens, it.listeners) }
        .take(8)
}
