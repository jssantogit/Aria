package com.music.aria.ui

import com.music.aria.data.catalog.metadata.discogs.*
import kotlinx.coroutines.CancellationException

/** The same bounded gesture drives the Android session and CI observations. */
internal data class DiscogsEditorialGesture<T>(
    val state: T,
    val consumedCandidates: Int,
    val chunksAttempted: Int,
    val transportException: Boolean,
)

private fun consumedDiscogsPositions(
    read: DiscogsGranularRead, cursor: DiscogsEditorialCursor,
): Int = when (read) {
    is DiscogsGranularRead.Page -> read.consumedCandidates
    is DiscogsGranularRead.Interrupted -> if (read.retryCursor.page == cursor.page)
        (read.retryCursor.candidatePosition - cursor.candidatePosition).coerceAtLeast(0)
    else 0
}

internal suspend fun scanDiscogsHomeGesture(
    initial: DiscogsHomePageSnapshot,
    queries: List<DiscogsEditorialQuery>,
    scanner: DiscogsNativeGenreEditorial,
    stillCurrent: () -> Boolean = { true },
    onVerified: suspend (DiscogsEditorialCandidate) -> Unit = {},
): DiscogsEditorialGesture<DiscogsHomePageSnapshot>? {
    if (queries.size != initial.cursors.size || !stillCurrent()) return null
    var state = initial
    var consumed = 0
    var chunks = 0
    var transportException = false
    for (batch in 1..3) {
        if (!stillCurrent()) return null
        val remainingTarget = DISCOGS_SCROLL_VERIFIED_TARGET -
            (state.releases.size - initial.releases.size)
        if (remainingTarget <= 0) break
        val index = state.nextQueryIndex ?: break
        val cursor = state.cursors.getOrNull(index) ?: break
        val query = queries.getOrNull(index) ?: break
        val read = try {
            scanner.discoverGranular(
                query = query, cursor = cursor,
                knownMasterIds = state.knownMasterIds,
                maxCandidates = 4,
                maxVerifiedReleases = minOf(4, remainingTarget),
                onVerified = { if (stillCurrent()) onVerified(it) },
            )
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) {
              transportException = true
              DiscogsGranularRead.Interrupted(
                  emptyList(), cursor, DiscogsEditorialResult.Unavailable,
              )
          }
        if (!stillCurrent()) return null
        chunks++
        consumed += consumedDiscogsPositions(read, cursor)
        state = advanceDiscogsHomePage(state, index, read)
            ?: state.copy(loading = false, failed = true)
        if (state.failed || !state.hasMore ||
            state.releases.size - initial.releases.size >= DISCOGS_SCROLL_VERIFIED_TARGET
        ) break
    }
    return DiscogsEditorialGesture(
        state.copy(loading = false), consumed, chunks, transportException,
    )
}

internal suspend fun scanDiscogsGenreGesture(
    initial: DiscogsGenrePageSnapshot,
    tag: String,
    queries: List<DiscogsEditorialQuery>,
    scanner: DiscogsNativeGenreEditorial,
    stillCurrent: () -> Boolean = { true },
    onVerified: suspend (DiscogsEditorialCandidate) -> Unit = {},
): DiscogsEditorialGesture<DiscogsGenrePageSnapshot>? {
    if (initial.tag != tag || !stillCurrent()) return null
    var state = initial
    var consumed = 0
    var chunks = 0
    var transportException = false
    for (batch in 1..3) {
        if (!stillCurrent()) return null
        val remaining = 12 - consumed
        val remainingTarget = DISCOGS_SCROLL_VERIFIED_TARGET -
            (state.releases.size - initial.releases.size)
        if (remaining <= 0 || remainingTarget <= 0) break
        val cursor = state.cursor ?: break
        val query = queries.getOrNull(state.queryIndex) ?: break
        val read = try {
            scanner.discoverGranular(
                query = query, cursor = cursor,
                knownMasterIds = state.knownMasterIds,
                maxCandidates = remaining,
                maxVerifiedReleases = minOf(remaining, remainingTarget),
                onVerified = { if (stillCurrent()) onVerified(it) },
            )
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) {
              transportException = true
              DiscogsGranularRead.Interrupted(
                  emptyList(), cursor, DiscogsEditorialResult.Unavailable,
              )
          }
        if (!stillCurrent()) return null
        chunks++
        val progressed = consumedDiscogsPositions(read, cursor)
        consumed += progressed
        val previousQueryIndex = state.queryIndex
        state = advanceDiscogsGenrePage(state, tag, queries.size, read)
            ?: state.copy(loading = false, failed = true)
        if (state.failed || !state.hasMore ||
            state.releases.size - initial.releases.size >= DISCOGS_SCROLL_VERIFIED_TARGET ||
            consumed >= 12 ||
            (progressed == 0 && state.cursor == cursor &&
                state.queryIndex == previousQueryIndex)
        ) break
    }
    return DiscogsEditorialGesture(
        state.copy(loading = false), consumed, chunks, transportException,
    )
}

/** The exact initial Discogs genre sampler, shared with the parity matrix. */
internal data class DiscogsGenreLanding(
    val releases: List<DiscogsEditorialCandidate>,
    val checkpoints: Map<Int, DiscogsEditorialCursor>,
    val failure: DiscogsEditorialResult?,
    val queriesAttempted: Int,
) {
    fun paging(tag: String) = DiscogsGenrePageSnapshot(
        tag = tag, cursor = checkpoints[0] ?: DiscogsEditorialCursor(),
        knownMasterIds = releases.map { it.masterId }.toSet(),
        pendingLandingCursors = checkpoints,
    )
}

internal suspend fun scanDiscogsGenreLanding(
    queries: List<DiscogsEditorialQuery>,
    scanner: DiscogsNativeGenreEditorial,
    stillCurrent: () -> Boolean = { true },
    onProgress: suspend (List<DiscogsEditorialCandidate>) -> Unit = {},
    recentDate: java.time.LocalDate? = null,
): DiscogsGenreLanding? {
    if (!stillCurrent()) return null
    val verified = linkedMapOf<Long, DiscogsEditorialCandidate>()
    val checkpoints = mutableMapOf<Int, DiscogsEditorialCursor>()
    var failure: DiscogsEditorialResult? = null
    var attempted = 0
    val acquisition = DiscogsLandingBudget()
    for ((index, query) in queries.withIndex()) {
        if (!stillCurrent()) return null
        if (verified.size >= DISCOGS_GENRE_LANDING_TARGET || !acquisition.canStart(queries.size - index - 1)) break
        val budget = discogsMultiStylePageBudget(verified.size, queries.size - index - 1,
            DISCOGS_GENRE_LANDING_TARGET)
        attempted++
        val result = try {
            scanner.discoverDistinct(
                query, maxReleases = budget, knownMasterIds = verified.keys.toSet(),
                onCheckpoint = { checkpoints[index] = it },
                landingBudget = acquisition, laterPredicates = queries.size - index - 1,
                onVerified = { candidate ->
                    if (stillCurrent() && verified.putIfAbsent(candidate.masterId, candidate) == null)
                        onProgress(verified.values.toList())
                },
            )
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { DiscogsEditorialResult.Unavailable }
        if (!stillCurrent()) return null
        when (result) {
            is DiscogsEditorialResult.Verified -> {
                result.releases.forEach { verified.putIfAbsent(it.masterId, it) }
                // A signed checkpoint now survives an interruption. Do not
                // infer success from its presence or start another predicate.
                if (result.interruption != null || index !in checkpoints) {
                    failure = result.interruption ?: DiscogsEditorialResult.Unavailable
                    break
                }
            }
            DiscogsEditorialResult.Unauthorized, DiscogsEditorialResult.Disabled,
            is DiscogsEditorialResult.Throttled -> {
                failure = result
                break
            }
            else -> failure = result
        }
    }
    // A normal search sample can be dominated by historical albums. Probe
    // a single exact source predicate per year only when it has a valid
    // baseline but fewer than four independently dated recent editions.
    // Keep the unfiltered paging checkpoint: year-scoped indexes are not
    // interchangeable with the historical continuation.
    if (recentDate != null && failure == null && queries.size == 1 && verified.isNotEmpty()) {
        fun recent(row: DiscogsEditorialCandidate): Boolean {
            val date = row.mainEditionDate?.let {
                runCatching { java.time.LocalDate.parse(it) }.getOrNull()
            } ?: return false
            return date >= recentDate.minusDays(180) && date <= recentDate
        }
        val years = listOf(recentDate.year, recentDate.minusDays(180).year).distinct()
        for (year in years) {
            if (!stillCurrent()) return null
            val missing = 4 - verified.values.count(::recent)
            if (missing <= 0) break
            val allowance = acquisition.reserveRecentProbe()
            if (allowance == 0) break
            val probe = try {
                scanner.discoverGranular(
                    query = queries.single().copy(releaseYear = year),
                    knownMasterIds = verified.keys.toSet(),
                    maxCandidates = allowance,
                    // Stop at the missing coverage, not at the end of the
                    // entire reserved raw-position allowance.
                    maxVerifiedReleases = minOf(missing, allowance),
                    includeCandidate = ::recent,
                    onVerified = { candidate ->
                        if (stillCurrent() && verified.putIfAbsent(candidate.masterId, candidate) == null)
                            onProgress(verified.values.toList())
                    },
                )
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) {
                  failure = DiscogsEditorialResult.Unavailable
                  break
              }
            if (!stillCurrent()) return null
            val candidates = when (probe) {
                is DiscogsGranularRead.Page -> probe.releases
                is DiscogsGranularRead.Interrupted -> {
                    failure = probe.failure
                    probe.releases
                }
            }
            val denied = failure == DiscogsEditorialResult.Unauthorized ||
                failure == DiscogsEditorialResult.Disabled
            if (!denied) {
                // Normally every accepted identity was streamed above.
                // Keep the settled result authoritative without publishing
                // an identical progress snapshot a second time.
                var changed = false
                candidates.filter(::recent).take(missing).forEach {
                    if (verified.putIfAbsent(it.masterId, it) == null) changed = true
                }
                if (changed) onProgress(verified.values.toList())
            }
            if (failure != null) break
        }
    }
    return DiscogsGenreLanding(verified.values.toList(), checkpoints.toMap(), failure, attempted)
}
