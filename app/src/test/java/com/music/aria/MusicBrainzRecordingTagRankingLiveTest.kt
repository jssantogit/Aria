package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Fixed-public-corpus audit only. No source payloads, names or IDs retained. */
class MusicBrainzRecordingTagRankingLiveTest {
    private val corpus = listOf(
        "indie pop", "alternative rock", "trap", "house", "neo soul", "jazz fusion",
        "death metal", "black metal", "baroque", "indie folk", "dark ambient", "post-punk",
    )

    @Test fun compareNativeOrderWithVoteTiers() = runBlocking {
        assumeTrue(System.getenv("ARIA_MB_RECORDING_TAG_RANK_LIVE") == "1")
        val cap = ProviderCapability.EDITORIAL_DISCOGRAPHY
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors = listOf(ProviderDescriptor(mb, setOf(cap), ProviderReadiness.READY)),
            choices = mapOf(cap to listOf(ProviderChoice(mb, true, 0))),
        ))
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(admission = { gate }), capability = cap)
        val incomplete = mutableListOf<String>()
        val minimumPages = 2
        val maximumPages = 6
        for (tag in corpus) {
            val rows = mutableListOf<MusicBrainzRecordingHit>()
            var pages = 0
            var raw = 0
            var offset: Int? = 0
            var total: Int? = null
            var error = "none"
            fun eligibleRows(): List<MusicBrainzRecordingHit> = rows.groupBy { it.musicBrainzId.lowercase(java.util.Locale.ROOT) }.values.mapNotNull { group ->
                group.singleOrNull()?.let {
                    rankMusicBrainzRecordingTagSample(tag, group, limit = 1).singleOrNull()
                }
            }
            var initialEligible = 0
            var initialRaw = 0
            while (pages < maximumPages && error == "none") {
                val start = offset ?: break
                if (pages >= minimumPages && eligibleRows().size >= 12) break
                val result = withTimeoutOrNull(65_000L) {
                    source.searchRecordingsForTag(tag, limit = 50, offset = start)
                }
                delay(2_500L)
                val page = (result as? MusicBrainzCatalogSearchResult.Success<MusicBrainzRecordingHit>)?.page
                if (page == null) {
                    error = if (result == null) "timeout" else "source_unavailable"
                    break
                }
                if (total != null && total != page.total) {
                    error = "changed_total"
                    break
                }
                total = page.total
                if (page.consumedCount > page.total - page.offset ||
                    (page.consumedCount == 0 && page.offset < page.total)) {
                    error = "inconsistent_page"
                    break
                }
                pages++
                raw += page.consumedCount
                rows.addAll(page.items)
                offset = page.nextOffset
                if (offset != null && offset <= start) {
                    error = "nonadvancing_cursor"
                    break
                }
                if (pages <= minimumPages) {
                    initialEligible = eligibleRows().size
                    initialRaw = raw
                }
            }
            // Exactly the same unique, eligible candidate set for both arms.
            // Singleton admission uses the real ranker; cross-page duplicates
            // are quarantined before comparing the raw-order baseline.
            val eligible = eligibleRows()
            val baseline = eligible.take(12)
            val ranked = rankMusicBrainzRecordingTagSample(tag, rows)
            fun voteSum(items: List<MusicBrainzRecordingHit>) =
                items.sumOf { it.recordingTagEvidence?.netVotes?.toLong() ?: 0L }
            fun multiple(items: List<MusicBrainzRecordingHit>) =
                items.count { (it.recordingTagEvidence?.netVotes ?: 0) >= 2 }
            fun credits(items: List<MusicBrainzRecordingHit>) =
                items.mapNotNull { it.artistCreditMbids }.distinct().size
            val invariant = ranked.size == baseline.size &&
                ranked.map { it.musicBrainzId }.distinct().size == ranked.size &&
                ranked.all { r -> eligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                voteSum(ranked) >= voteSum(baseline) &&
                ranked.zipWithNext().all { (a, b) ->
                    a.recordingTagEvidence!!.netVotes >= b.recordingTagEvidence!!.netVotes
                }
            val status = when {
                !invariant -> "invalid_selection"
                pages == 0 -> "unavailable"
                error != "none" -> "partial"
                ranked.size < 12 && offset != null -> "budget_exhausted"
                ranked.size < 12 -> "source_exhausted"
                else -> "observed"
            }
            println("MB_RANK_SAMPLE|tag=$tag|status=$status|error=$error|pages=$pages|raw=$raw" +
                "|initial_raw=$initialRaw|initial_eligible=$initialEligible|eligible=${eligible.size}|selected=${ranked.size}|baseline_votes=${voteSum(baseline)}" +
                "|ranked_votes=${voteSum(ranked)}|baseline_multi=${multiple(baseline)}|ranked_multi=${multiple(ranked)}" +
                "|baseline_credits=${credits(baseline)}|ranked_credits=${credits(ranked)}|invariant=$invariant")
            if (status != "observed" || ranked.size < 12) incomplete += tag
        }
        assertTrue("Incomplete sample or target: " + incomplete.joinToString(", "), incomplete.isEmpty())
    }
}
