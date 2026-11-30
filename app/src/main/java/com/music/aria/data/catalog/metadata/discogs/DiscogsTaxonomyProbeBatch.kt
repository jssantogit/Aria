package com.music.aria.data.catalog.metadata.discogs

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.BuiltInProviderKeys
import kotlinx.coroutines.CancellationException

internal fun interface DiscogsTaxonomyProbeSource {
    suspend fun read(query: DiscogsEditorialQuery, cursor: DiscogsEditorialCursor,
                     knownMasterIds: Set<Long>): DiscogsGranularRead
}

/** A frontier is a bounded sample, not a complete taxonomy or a chart.
 * A sampled key without a cursor has no further scheduled probe;
 * a cursor in continuations can be resumed on a subsequent batch.
 */
internal data class DiscogsTaxonomyProbeBatch(
    val evidence: List<DiscogsEditorialCandidate> = emptyList(),
    val observations: List<NativeGenreObservation> = emptyList(),
    val sampled: Set<NativeGenreKey> = emptySet(),
    val continuations: Map<NativeGenreKey, DiscogsEditorialCursor> = emptyMap(),
    val interruption: DiscogsEditorialResult? = null,
)

/** Probe only labels from native taxonomy or hydrated Discogs products.
 * Community data may order those probes, never synthesize a genre/style,
 * claim a hierarchy, or supply a master identity.
 */
internal suspend fun probeDiscogsGenreTaxonomy(
    source: DiscogsTaxonomyProbeSource,
    seeds: List<NativeGenreObservation>,
    initial: DiscogsTaxonomyProbeBatch = DiscogsTaxonomyProbeBatch(),
    communityHints: List<LastFmCommunityGenreEvidence> = emptyList(),
    requestBudget: Int = 2,
    communityHintsNow: () -> List<LastFmCommunityGenreEvidence> = { communityHints },
): DiscogsTaxonomyProbeBatch {
    require(requestBudget in 1..2)
    val provider = BuiltInProviderKeys.DISCOGS
    val rows = initial.evidence.toMutableList()
    val sampled = initial.sampled.toMutableSet()
    val cursors = initial.continuations.toMutableMap()
    val attempted = mutableSetOf<NativeGenreKey>()
    fun observations() = dynamicNativeGenres(
        seeds + observedDiscogsGenres(rows), setOf(provider),
    ).filter { it.key.kind in setOf(NativeGenreKind.GENRE, NativeGenreKind.STYLE) &&
        it.key.storefront == null && discogsNativeLabelKey(it.title) == it.key.nativeId }
    fun snapshot(failure: DiscogsEditorialResult? = null) = DiscogsTaxonomyProbeBatch(
        rows.distinct(), observations(), sampled.toSet(), cursors.toMap(), failure,
    )
    repeat(requestBudget) {
        val observed = observations()
        val hints = lastFmCommunityHintsForNativeGenres(observed, communityHintsNow())
        // Prefer unexplored labels, then resume existing cursors.
        val candidate = observed.filter { it.key !in attempted &&
            (it.key !in sampled || it.key in cursors) }
            .sortedWith(compareBy<NativeGenreObservation> { it.key in sampled }
                .thenByDescending { hints[it.key] ?: 0L }).firstOrNull()
            ?: return snapshot()
        val key = candidate.key
        val query = observedDiscogsGenreQuery(discogsNativeGenreTag(candidate), observed)
            ?: return snapshot(DiscogsEditorialResult.InvalidQuery)
        attempted += key
        val cursor = cursors[key] ?: DiscogsEditorialCursor()
        val read = try {
            source.read(query, cursor, rows.map { it.masterId }.toSet())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return snapshot(DiscogsEditorialResult.Unavailable)
        }
        when (read) {
            is DiscogsGranularRead.Page -> {
                rows += read.releases
                sampled += key
                val next = read.nextCursor
                if (read.stoppedByPageLimit) {
                    cursors.remove(key)
                    return snapshot()
                }
                if (next == null) cursors.remove(key)
                else if (next == cursor || !next.isValid()) {
                    cursors.remove(key)
                    return snapshot(DiscogsEditorialResult.Unavailable)
                } else cursors[key] = next
            }
            is DiscogsGranularRead.Interrupted -> {
                rows += read.releases
                if (read.retryCursor.isValid()) cursors[key] = read.retryCursor
                return snapshot(read.failure)
            }
        }
    }
    return snapshot()
}
