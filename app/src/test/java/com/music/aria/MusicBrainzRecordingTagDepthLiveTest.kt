package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Locale

/** Read-only, fixed corpus. Only aggregate counts leave this process. */
class MusicBrainzRecordingTagDepthLiveTest {
    private val corpus = listOf(
        "indie pop", "alternative rock", "trap", "house", "neo soul", "jazz fusion",
        "death metal", "black metal", "baroque", "indie folk", "dark ambient", "post-punk",
    )

    @Test fun compareDepthAndAudioFilter() = runBlocking {
        assumeTrue(System.getenv("ARIA_MB_RECORDING_TAG_DEPTH_LIVE") == "1")
        val cap = ProviderCapability.EDITORIAL_DISCOGRAPHY
        val mb = BuiltInProviderKeys.MUSICBRAINZ
        val gate = ProviderPolicyGate(ProviderCapabilityPolicy(
            descriptors = listOf(ProviderDescriptor(mb, setOf(cap), ProviderReadiness.READY)),
            choices = mapOf(cap to listOf(ProviderChoice(mb, true, 0))),
        ))
        val source = MusicBrainzCatalogSearch(MusicBrainzClient(admission = { gate }), capability = cap)
        var invalidSelections = 0
        var partialObservations = 0
        var completeObservations = 0
        for (tag in corpus) {
            // Alternate arm order to reduce systematic temporal bias.
            val arms = if (corpus.indexOf(tag) % 2 == 0) listOf(false, true) else listOf(true, false)
            for (filtered in arms) {
                val rows = mutableListOf<MusicBrainzRecordingHit>()
                var offset: Int? = 0
                var total: Int? = null
                var raw = 0
                var pages = 0
                var error = "none"
                val checkpoints = if (filtered) listOf(1, 2) else listOf(1, 2, 4, 6)
                for (checkpoint in checkpoints) {
                    while (pages < checkpoint && offset != null && error == "none") {
                        val start = offset ?: break
                        val result = withTimeoutOrNull(65_000L) {
                            if (filtered) source.searchRecordingsForTagAudioAudit(tag, 50, start)
                            else source.searchRecordingsForTag(tag, 50, start)
                        }
                        delay(2_500L)
                        val page = (result as? MusicBrainzCatalogSearchResult.Success<MusicBrainzRecordingHit>)?.page
                        if (page == null) {
                            error = if (result == null) "timeout" else "source_unavailable"
                            break
                        }
                        if (page.offset != start || page.total < start ||
                            (total != null && total != page.total) ||
                            page.consumedCount > minOf(50, page.total - start) ||
                            (page.consumedCount == 0 && start < page.total) ||
                            (page.nextOffset != null && page.nextOffset != start + page.consumedCount) ||
                            (page.nextOffset == null && start + page.consumedCount < page.total)) {
                            error = "inconsistent_page"
                            break
                        }
                        total = page.total
                        rows.addAll(page.items)
                        raw += page.consumedCount
                        pages++
                        offset = page.nextOffset
                    }
                    val grouped = rows.groupBy { it.musicBrainzId.lowercase(Locale.ROOT) }
                    val unique = grouped.values.mapNotNull { it.singleOrNull() }
                    val exact = unique.filter { it.recordingTagEvidence?.netVotes?.let { n -> n > 0 } == true }
                    val eligible = unique.mapNotNull {
                        rankMusicBrainzRecordingTagSample(tag, listOf(it), 1).singleOrNull()
                    }
                    val ranked = rankMusicBrainzRecordingTagSample(tag, rows)
                    val diversified = rankMusicBrainzRecordingTagSampleWithDiversity(tag, rows)
                    val baseline = eligible.take(12)
                    fun votes(items: List<MusicBrainzRecordingHit>) =
                        items.sumOf { it.recordingTagEvidence?.netVotes?.toLong() ?: 0L }
                    fun distinctArtists(items: List<MusicBrainzRecordingHit>) =
                        items.flatMap { it.artistCreditMbids.orEmpty() }.toSet().size
                    fun maxArtistAppearances(items: List<MusicBrainzRecordingHit>) =
                        items.flatMap { it.artistCreditMbids.orEmpty() }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0
                    val diverseInvariant = diversified.size == baseline.size &&
                        diversified.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == diversified.size &&
                        diversified.all { r -> eligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                        votes(diversified) <= votes(ranked)
                    val invariant = ranked.size == baseline.size &&
                        ranked.all { r -> eligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                        ranked.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == ranked.size &&
                        votes(ranked) >= votes(baseline) &&
                        ranked.zipWithNext().all { (a,b) ->
                            a.recordingTagEvidence!!.netVotes >= b.recordingTagEvidence!!.netVotes
                        }
                    val status = when {
                        !invariant || !diverseInvariant -> "invalid_selection"
                        error != "none" -> "partial"
                        pages < checkpoint && offset != null -> "partial"
                        offset == null -> "source_exhausted"
                        else -> "observed"
                    }
                    println("MB_DEPTH|tag=$tag|arm=${if (filtered) "audio_filter" else "standard"}" +
                        "|budget=${checkpoint * 50}|status=$status|error=$error|pages=$pages|raw=$raw" +
                        "|total=${total ?: -1}|decoded=${rows.size}|unique=${unique.size}|exact=${exact.size}" +
                        "|eligible=${eligible.size}|selected=${ranked.size}|baseline_votes=${votes(baseline)}" +
                        "|ranked_votes=${votes(ranked)}|ranked_multi=${ranked.count { it.recordingTagEvidence!!.netVotes >= 2 }}" +
                        "|ranked_artists=${distinctArtists(ranked)}|baseline_artists=${distinctArtists(baseline)}" +
                        "|diverse_votes=${votes(diversified)}|diverse_multi=${diversified.count { it.recordingTagEvidence!!.netVotes >= 2 }}" +
                        "|diverse_artists=${distinctArtists(diversified)}|diverse_max_artist_count=${maxArtistAppearances(diversified)}" +
                        "|diverse_cutoff=${diversified.lastOrNull()?.recordingTagEvidence?.netVotes ?: 0}" +
                        "|diverse_invariant=$diverseInvariant|cutoff=${ranked.lastOrNull()?.recordingTagEvidence?.netVotes ?: 0}|invariant=$invariant")
                    if (status == "invalid_selection") invalidSelections++
                    else if (status == "partial") partialObservations++
                    else completeObservations++
                }
            }
        }
        println("MB_DEPTH_SUMMARY|complete=$completeObservations|partial=$partialObservations|invalid=$invalidSelections")
        assertTrue("Invalid selector outcomes: $invalidSelections; partial source observations: $partialObservations", invalidSelections == 0)
    }
}
