package com.music.aria.ui

import com.music.aria.data.catalog.metadata.LISTENBRAINZ_PUBLIC_TTL_MS
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRange
import com.music.aria.data.catalog.metadata.ListenBrainzSitewideRecording
import com.music.aria.data.catalog.metadata.listenBrainzSitewideSnapshotIsCurrent
import com.music.aria.data.catalog.metadata.RecordingMetadataEnrichment
import com.music.aria.data.catalog.metadata.canonicalStreamingTitleIsSafe
import com.music.aria.ui.screens.CanonicalCatalogSearchRow
import com.music.aria.ui.screens.CanonicalSearchKind
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Current public week-window chart; never mixed with personal listening. */
internal data class CanonicalSitewideDiscoveryState(
    val range: ListenBrainzSitewideRange = ListenBrainzSitewideRange.WEEK,
    val recordings: List<ListenBrainzSitewideRecording> = emptyList(),
    val verifiedRows: List<CanonicalCatalogSearchRow> = emptyList(),
    val fetchedAtMs: Long? = null,
    val upstreamUpdatedAtSeconds: Long? = null,
    /** Independently corroborated credits of exact ranked recordings. */
    val verifiedArtistRows: List<CanonicalCatalogSearchRow> = emptyList(),
    val independentArtists: com.music.aria.data.catalog.metadata.ListenBrainzWeeklyArtistChart? = null,
    val independentArtistRows: List<CanonicalCatalogSearchRow> = emptyList(),
)

/** Do not present expired community windows as new weekly trends. */
internal fun canonicalSitewideDiscoveryIsFresh(
    state: CanonicalSitewideDiscoveryState,
    nowMs: Long,
): Boolean {
    val fetched = state.fetchedAtMs ?: return false
    return state.range in setOf(ListenBrainzSitewideRange.WEEK, ListenBrainzSitewideRange.ALL_TIME) &&
        nowMs >= fetched && nowMs - fetched < LISTENBRAINZ_PUBLIC_TTL_MS &&
        listenBrainzSitewideSnapshotIsCurrent(
            state.range, state.upstreamUpdatedAtSeconds, nowMs,
        )
}

/**
 * Exact point at which a weekly badge must be reconsidered on a long-lived
 * Explore screen. A Compose remember block must not freeze System.currentTimeMillis()
 * at initial composition and continue showing an expired chart indefinitely.
 * The caller ticks after this deadline and can request a fresh snapshot.
 */
internal fun canonicalSitewideDiscoveryExpiresAtMs(
    state: CanonicalSitewideDiscoveryState,
): Long? {
    if (state.range !in setOf(ListenBrainzSitewideRange.WEEK, ListenBrainzSitewideRange.ALL_TIME)) return null
    val ttl = LISTENBRAINZ_PUBLIC_TTL_MS
    val maxUpstreamAge = (if (state.range == ListenBrainzSitewideRange.WEEK) 14L else 60L) * 24L * 60L * 60L * 1_000L
    val fetched = state.fetchedAtMs
        ?.takeIf { it >= 0L && it <= Long.MAX_VALUE - ttl } ?: return null
    val updatedSeconds = state.upstreamUpdatedAtSeconds
        ?.takeIf { it > 0L && it <= (Long.MAX_VALUE - maxUpstreamAge) / 1_000L }
        ?: return null
    return minOf(fetched + ttl, updatedSeconds * 1_000L + maxUpstreamAge)
}

/**
 * Public sitewide counts supply only a position and recording MBID.
 * Titles, credits and durations come from a direct MusicBrainz Recording
 * lookup. A metadata-only chart row MUST NOT imply a playable asset.
 */
internal fun canonicalVerifiedSitewideRows(
    rankings: List<ListenBrainzSitewideRecording>,
    musicBrainzMetadata: Map<String, RecordingMetadataEnrichment>,
    limit: Int = 12,
): List<CanonicalCatalogSearchRow> {
    if (limit <= 0) return emptyList()
    val verifiedById = musicBrainzMetadata.entries.associate {
        it.key.lowercase(Locale.ROOT) to it.value
    }
    val validMbid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    return rankings.asSequence()
        .filter { it.listenCount > 0L }
        .sortedWith(compareByDescending<ListenBrainzSitewideRecording> { it.listenCount }
            .thenBy { it.recordingMbid })
        .distinctBy { it.recordingMbid.lowercase(Locale.ROOT) }
        .mapNotNull { ranking ->
            val id = ranking.recordingMbid.lowercase(Locale.ROOT)
            if (!validMbid.matches(id)) return@mapNotNull null
            val metadata = verifiedById[id] ?: return@mapNotNull null
            if (!metadata.musicBrainzId.equals(id, ignoreCase = true) ||
                metadata.artistCredits.orEmpty().none {
                    it.musicBrainzArtistId?.lowercase(Locale.ROOT)
                        ?.let(validMbid::matches) == true
                }
            ) return@mapNotNull null
            val title = metadata.title?.trim()
                ?.takeIf { canonicalStreamingTitleIsSafe(it) } ?: return@mapNotNull null
            val artist = metadata.artistDisplay?.trim()?.takeIf(String::isNotEmpty)
                ?: return@mapNotNull null
            CanonicalCatalogSearchRow(
                musicBrainzId = id,
                kind = CanonicalSearchKind.RECORDING,
                title = title,
                subtitle = artist,
                durationMs = metadata.durationMs?.takeIf { it > 0L },
                coverReleaseMbid = metadata.officialAudioReleaseMbid?.lowercase(Locale.ROOT)
                    ?.takeIf(validMbid::matches),
            )
        }.take(limit.coerceAtMost(12)).toList()
}

/** Reuse the very same independently verified Recording metadata.
 * A ListenBrainz artist ID must occur on the SAME recording's MusicBrainz
 * credits; an aggregate artist list or display-name match is not sufficient.
 * Keep ambiguous credited names out rather than inventing an artist identity.
 */
internal fun canonicalVerifiedSitewideArtistRows(
    rankings: List<ListenBrainzSitewideRecording>,
    musicBrainzMetadata: Map<String, RecordingMetadataEnrichment>,
): List<CanonicalCatalogSearchRow> {
    val verifiedRecordingIds = canonicalVerifiedSitewideRows(rankings, musicBrainzMetadata)
        .map { it.musicBrainzId }.toSet()
    val metadata = musicBrainzMetadata.entries.associate { it.key.lowercase(Locale.ROOT) to it.value }
    val validMbid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    val credits = rankings.asSequence().filter { it.listenCount > 0L }
        .sortedWith(compareByDescending<ListenBrainzSitewideRecording> { it.listenCount }
            .thenBy { it.recordingMbid })
        .flatMap { ranking ->
            val recordingId = ranking.recordingMbid.lowercase(Locale.ROOT)
            if (recordingId !in verifiedRecordingIds) return@flatMap emptySequence()
            val independentlyKnown = metadata[recordingId] ?: return@flatMap emptySequence()
            val rankedArtists = ranking.artistMbids.map { it.lowercase(Locale.ROOT) }.toSet()
            independentlyKnown.artistCredits.orEmpty().asSequence().mapNotNull { credit ->
                val id = credit.musicBrainzArtistId.lowercase(Locale.ROOT)
                val name = credit.name.trim()
                if (id !in rankedArtists || !validMbid.matches(id)) return@mapNotNull null
                CanonicalCatalogSearchRow(id, CanonicalSearchKind.ARTIST, name, null)
                    .takeIf(::canonicalGenreArtistIsDisplayable)
            }
        }.toList()
    return credits.groupBy { it.musicBrainzId }.values.mapNotNull { rows ->
        rows.firstOrNull()?.takeIf { first -> rows.all { it.title == first.title } }
    }.take(16)
}

/** Known recording IDs alone do not establish an edition or a usable image.
 * Within the existing bounded metadata scan, revisit such rows for exact
 * artwork evidence. Never interpret a missing cover as a different recording. */
internal fun canonicalSitewideKnownArtworkIds(rows: List<CanonicalCatalogSearchRow>): Set<String> {
    val editionId = Regex("^[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$")
    return canonicalPublicPopularityCandidates(
        rows.filter { !it.artworkUri.isNullOrBlank() || it.coverReleaseMbid?.let(editionId::matches) == true },
        limit = 100,
    ).toSet()
}

/** A bounded batch of exact public MBIDs, excluding already catalogued rows.
 * Ranking remains public; no title, cover or audio is inferred from counts. */
internal fun canonicalSitewideMissingRecordingIds(
    rankings: List<ListenBrainzSitewideRecording>,
    knownRecordingMbids: Set<String>,
    limit: Int = 16,
): List<String> = rankings.asSequence()
    .filter { it.listenCount > 0L }
    .map { it.recordingMbid.lowercase(Locale.ROOT) }
    .filter { it !in knownRecordingMbids }
    .distinct()
    .take(limit.coerceIn(0, 25))
    .toList()

/** Shared bounded recording-identity acquisition. The caller owns permission
 * and cache; this scanner never grants either. Android and live CI use the
 * same per-ID timeout, candidate count and concurrency. Only a settled exact
 * MBID can enter the snapshot. */
internal data class CanonicalSitewideMetadataScan(
    val requested: Int,
    val verified: Map<String, RecordingMetadataEnrichment>,
)

internal suspend fun scanCanonicalSitewideMetadata(
    rankings: List<ListenBrainzSitewideRecording>,
    knownRecordingMbids: Set<String>,
    stillCurrent: () -> Boolean = { true },
    lookup: suspend (String) -> RecordingMetadataEnrichment?,
    onProgress: (Map<String, RecordingMetadataEnrichment>) -> Unit = {},
): CanonicalSitewideMetadataScan {
    val ids = canonicalSitewideMissingRecordingIds(rankings, knownRecordingMbids, limit = 16)
    val verified = linkedMapOf<String, RecordingMetadataEnrichment>()
    val permits = Semaphore(2)
    coroutineScope {
        ids.forEach { mbid ->
            launch {
                permits.withPermit {
                    if (!stillCurrent()) return@withPermit
                    val metadata = try {
                        withTimeoutOrNull(12_000L) { lookup(mbid) }
                    } catch (cancelled: CancellationException) { throw cancelled }
                      catch (_: Exception) { null }
                    if (metadata == null || !metadata.musicBrainzId.equals(mbid, ignoreCase = true) ||
                        !stillCurrent()) return@withPermit
                    synchronized(verified) {
                        if (stillCurrent()) {
                            verified[mbid] = metadata
                            onProgress(verified.toMap())
                        }
                    }
                }
            }
        }
    }
    return CanonicalSitewideMetadataScan(ids.size, verified.toMap().takeIf { stillCurrent() }.orEmpty())
}

/** Independent artist ranking: exact MB Artist lookup, no inferred credit or title. */
internal suspend fun scanCanonicalWeeklyArtists(
    chart: com.music.aria.data.catalog.metadata.ListenBrainzWeeklyArtistChart,
    stillCurrent: () -> Boolean = { true },
    lookup: suspend (String) -> com.music.aria.data.catalog.metadata.ArtistMetadataEnrichment?,
): List<CanonicalCatalogSearchRow> {
    val permits=Semaphore(2)
    val verified=linkedMapOf<String,CanonicalCatalogSearchRow>()
    coroutineScope {
        chart.artists.take(12).forEach { rank ->
            launch {
                permits.withPermit {
                    if (!stillCurrent()) return@withPermit
                    val metadata=try { withTimeoutOrNull(12_000L) { lookup(rank.artistMbid) } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    val name=metadata?.name?.trim()
                    if (metadata == null || !metadata.musicBrainzId.equals(rank.artistMbid,true) ||
                        name.isNullOrBlank() || !stillCurrent()) return@withPermit
                    val row=CanonicalCatalogSearchRow(rank.artistMbid,CanonicalSearchKind.ARTIST,name,null)
                    if (canonicalGenreArtistIsDisplayable(row)) synchronized(verified) {
                        if (stillCurrent()) verified[rank.artistMbid]=row
                    }
                }
            }
        }
    }
    return if (stillCurrent()) chart.artists.mapNotNull { verified[it.artistMbid] }.take(12) else emptyList()
}
