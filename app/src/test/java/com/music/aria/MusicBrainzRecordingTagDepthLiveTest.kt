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
        var unionInvalid = 0
        var unionPartial = 0
        var unionComplete = 0
        var offsetInvalid = 0
        var offsetPartial = 0
        var offsetObserved = 0
        var offsetExhausted = 0
        for (tag in corpus) {
            val rowsByArm = mutableMapOf<String, List<MusicBrainzRecordingHit>>()
            val errorsByArm = mutableMapOf<String, String>()
            val pagesByArm = mutableMapOf<String, Int>()
            val rawByArm = mutableMapOf<String, Int>()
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
                        val result = withTimeoutOrNull(15_000L) {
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
                    val deduplication = deduplicateIdenticalMusicBrainzRecordingHits(rows)
                    val unique = deduplication.candidates
                    val exact = unique.filter { row ->
                        row.recordingTagEvidence?.let { it.tag == tag.trim().lowercase(Locale.ROOT) && it.netVotes > 0 } == true
                    }
                    val eligible = unique.mapNotNull {
                        rankMusicBrainzRecordingTagSample(tag, listOf(it), 1).singleOrNull()
                    }
                    val ranked = rankMusicBrainzRecordingTagSample(tag, rows)
                    val diversified = rankMusicBrainzRecordingTagSampleWithDiversity(tag, rows)
                    val leadDiversified = rankMusicBrainzRecordingTagSampleWithLeadArtistDiversity(tag, rows)
                    val leadTieDiversified = rankMusicBrainzRecordingTagSampleWithLeadArtistDiversity(tag, rows, voteSlack = 0)
                    val baseline = eligible.take(12)
                    fun votes(items: List<MusicBrainzRecordingHit>) =
                        items.sumOf { it.recordingTagEvidence?.netVotes?.toLong() ?: 0L }
                    fun distinctArtists(items: List<MusicBrainzRecordingHit>) =
                        items.flatMap { it.artistCreditMbids.orEmpty() }.toSet().size
                    fun maxArtistAppearances(items: List<MusicBrainzRecordingHit>) =
                        items.flatMap { it.artistCreditMbids.orEmpty() }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0
                    fun distinctLeadArtists(items: List<MusicBrainzRecordingHit>) =
                        items.mapNotNull { it.artistCreditMbids?.firstOrNull() }.toSet().size
                    fun maxLeadAppearances(items: List<MusicBrainzRecordingHit>) =
                        items.mapNotNull { it.artistCreditMbids?.firstOrNull() }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0
                    val diverseInvariant = diversified.size == baseline.size &&
                        diversified.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == diversified.size &&
                        diversified.all { r -> eligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                        votes(diversified) <= votes(ranked) && votes(diversified) >= votes(ranked) - 12
                    val leadDiverseInvariant = leadDiversified.size == baseline.size &&
                        leadDiversified.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == leadDiversified.size &&
                        leadDiversified.all { r -> eligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                        votes(leadDiversified) <= votes(ranked) && votes(leadDiversified) >= votes(ranked) - 12
                    val leadTieInvariant = leadTieDiversified.size == baseline.size &&
                        leadTieDiversified.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == leadTieDiversified.size &&
                        leadTieDiversified.all { r -> eligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                        votes(leadTieDiversified) == votes(ranked) &&
                        leadTieDiversified.zipWithNext().all { (a,b) ->
                            a.recordingTagEvidence!!.netVotes >= b.recordingTagEvidence!!.netVotes
                        }
                    val invariant = ranked.size == baseline.size &&
                        ranked.all { r -> eligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                        ranked.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == ranked.size &&
                        votes(ranked) >= votes(baseline) &&
                        ranked.zipWithNext().all { (a,b) ->
                            a.recordingTagEvidence!!.netVotes >= b.recordingTagEvidence!!.netVotes
                        }
                    val status = when {
                        !invariant || !diverseInvariant || !leadDiverseInvariant || !leadTieInvariant -> "invalid_selection"
                        error != "none" -> "partial"
                        pages < checkpoint && offset != null -> "partial"
                        deduplication.conflictingDuplicateGroups > 0 -> "partial"
                        offset == null -> "source_exhausted"
                        else -> "observed"
                    }
                    println("MB_DEPTH|tag=$tag|arm=${if (filtered) "audio_filter" else "standard"}" +
                        "|budget=${checkpoint * 50}|status=$status|error=$error|pages=$pages|raw=$raw" +
                        "|total=${total ?: -1}|decoded=${rows.size}|unique=${unique.size}|exact=${exact.size}" +
                        "|identical_duplicate_groups=${deduplication.identicalDuplicateGroups}|duplicate_conflicts=${deduplication.conflictingDuplicateGroups}" +
                        "|eligible=${eligible.size}|selected=${ranked.size}|baseline_votes=${votes(baseline)}" +
                        "|ranked_votes=${votes(ranked)}|ranked_multi=${ranked.count { it.recordingTagEvidence!!.netVotes >= 2 }}" +
                        "|ranked_artists=${distinctArtists(ranked)}|baseline_artists=${distinctArtists(baseline)}" +
                        "|ranked_lead_artists=${distinctLeadArtists(ranked)}|ranked_max_lead_artist_count=${maxLeadAppearances(ranked)}" +
                        "|diverse_votes=${votes(diversified)}|diverse_multi=${diversified.count { it.recordingTagEvidence!!.netVotes >= 2 }}" +
                        "|diverse_artists=${distinctArtists(diversified)}|diverse_max_artist_count=${maxArtistAppearances(diversified)}" +
                        "|diverse_cutoff=${diversified.lastOrNull()?.recordingTagEvidence?.netVotes ?: 0}" +
                        "|diverse_invariant=$diverseInvariant" +
                        "|lead_diverse_votes=${votes(leadDiversified)}|lead_diverse_artists=${distinctLeadArtists(leadDiversified)}" +
                        "|lead_diverse_max_artist_count=${maxLeadAppearances(leadDiversified)}|lead_diverse_invariant=$leadDiverseInvariant" +
                        "|lead_tie_votes=${votes(leadTieDiversified)}|lead_tie_artists=${distinctLeadArtists(leadTieDiversified)}" +
                        "|lead_tie_max_artist_count=${maxLeadAppearances(leadTieDiversified)}|lead_tie_invariant=$leadTieInvariant" +
                        "|cutoff=${ranked.lastOrNull()?.recordingTagEvidence?.netVotes ?: 0}|invariant=$invariant")
                    if (status == "invalid_selection") invalidSelections++
                    else if (status == "partial") partialObservations++
                    else completeObservations++
                }
                val arm = if (filtered) "audio_filter" else "standard"
                rowsByArm[arm] = rows.toList()
                errorsByArm[arm] = error
                pagesByArm[arm] = pages
                rawByArm[arm] = raw
            }

            val standardRows = rowsByArm["standard"].orEmpty()
            val filteredRows = rowsByArm["audio_filter"].orEmpty()
            val combined = standardRows + filteredRows
            val unionDeduplication = deduplicateIdenticalMusicBrainzRecordingHits(combined)
            val merged = unionDeduplication.candidates
            val unionConflicts = unionDeduplication.conflictingDuplicateGroups
            val unionEligible = merged.mapNotNull {
                rankMusicBrainzRecordingTagSample(tag, listOf(it), 1).singleOrNull()
            }
            val unionBaseline = unionEligible.take(12)
            val unionRanked = rankMusicBrainzRecordingTagSample(tag, merged)
            val unionDiverse = rankMusicBrainzRecordingTagSampleWithDiversity(tag, merged)
            val unionLeadDiverse = rankMusicBrainzRecordingTagSampleWithLeadArtistDiversity(tag, merged)
            val unionLeadTieDiverse = rankMusicBrainzRecordingTagSampleWithLeadArtistDiversity(tag, merged, voteSlack = 0)
            val standardRanked = rankMusicBrainzRecordingTagSample(tag, standardRows)
            val filteredRanked = rankMusicBrainzRecordingTagSample(tag, filteredRows)
            val standardLeadDiverse = rankMusicBrainzRecordingTagSampleWithLeadArtistDiversity(tag, standardRows)
            fun votes(items: List<MusicBrainzRecordingHit>) =
                items.sumOf { it.recordingTagEvidence?.netVotes?.toLong() ?: 0L }
            fun distinctArtists(items: List<MusicBrainzRecordingHit>) =
                items.flatMap { it.artistCreditMbids.orEmpty() }.toSet().size
            fun maxArtistAppearances(items: List<MusicBrainzRecordingHit>) =
                items.flatMap { it.artistCreditMbids.orEmpty() }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0
            fun distinctLeadArtists(items: List<MusicBrainzRecordingHit>) =
                items.mapNotNull { it.artistCreditMbids?.firstOrNull() }.toSet().size
            fun maxLeadAppearances(items: List<MusicBrainzRecordingHit>) =
                items.mapNotNull { it.artistCreditMbids?.firstOrNull() }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0
            val unionLeadInvariant = unionLeadDiverse.size == unionRanked.size &&
                unionLeadDiverse.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == unionLeadDiverse.size &&
                unionLeadDiverse.all { r -> unionEligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                votes(unionLeadDiverse) <= votes(unionRanked) &&
                votes(unionLeadDiverse) >= votes(unionRanked) - 12
            val unionLeadTieInvariant = unionLeadTieDiverse.size == unionRanked.size &&
                unionLeadTieDiverse.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == unionLeadTieDiverse.size &&
                unionLeadTieDiverse.all { r -> unionEligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                votes(unionLeadTieDiverse) == votes(unionRanked) &&
                unionLeadTieDiverse.zipWithNext().all { (a,b) ->
                    a.recordingTagEvidence!!.netVotes >= b.recordingTagEvidence!!.netVotes
                }
            val unionInvariant = unionRanked.size == minOf(12, unionEligible.size) &&
                unionRanked.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == unionRanked.size &&
                unionRanked.all { r -> unionEligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                votes(unionRanked) >= votes(unionBaseline) &&
                unionDiverse.size == unionRanked.size &&
                unionDiverse.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == unionDiverse.size &&
                unionDiverse.all { r -> unionEligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                votes(unionDiverse) <= votes(unionRanked) && unionLeadInvariant && unionLeadTieInvariant &&
                (unionConflicts > 0 || votes(unionRanked) >= votes(standardRanked))
            val standardError = errorsByArm["standard"] ?: "missing_arm"
            val filteredError = errorsByArm["audio_filter"] ?: "missing_arm"
            val sourcePartial = standardError != "none" || filteredError != "none"
            val unionStatus = when {
                !unionInvariant -> "invalid_selection"
                sourcePartial || unionRanked.size < 12 || unionConflicts > 0 -> "partial"
                else -> "observed"
            }
            if (unionStatus == "invalid_selection") unionInvalid++
            else if (unionStatus == "partial") unionPartial++
            else unionComplete++
            val standardPages = pagesByArm["standard"] ?: 0
            val filteredPages = pagesByArm["audio_filter"] ?: 0
            val standardRaw = rawByArm["standard"] ?: 0
            val filteredRaw = rawByArm["audio_filter"] ?: 0
            val combinedRaw = standardRaw + filteredRaw
            val combinedDecoded = combined.size
            val mergedUnique = merged.size
            val eligibleCount = unionEligible.size
            val selectedCount = unionRanked.size
            val unionVotes = votes(unionRanked)
            val standardVotes = votes(standardRanked)
            val filteredVotes = votes(filteredRanked)
            val unionArtists = distinctArtists(unionRanked)
            val unionMaxArtistCount = maxArtistAppearances(unionRanked)
            val diverseVotes = votes(unionDiverse)
            val diverseArtists = distinctArtists(unionDiverse)
            val diverseMaxArtistCount = maxArtistAppearances(unionDiverse)
            val leadDiverseVotes = votes(unionLeadDiverse)
            val leadDiverseArtists = distinctLeadArtists(unionLeadDiverse)
            val leadDiverseMaxArtistCount = maxLeadAppearances(unionLeadDiverse)
            val leadTieVotes = votes(unionLeadTieDiverse)
            val leadTieArtists = distinctLeadArtists(unionLeadTieDiverse)
            val leadTieMaxArtistCount = maxLeadAppearances(unionLeadTieDiverse)
            val unionRankedLeadArtists = distinctLeadArtists(unionRanked)
            val unionRankedMaxLeadArtistCount = maxLeadAppearances(unionRanked)
            val standardLeadVotes = votes(standardLeadDiverse)
            val standardLeadArtists = distinctLeadArtists(standardLeadDiverse)
            val leadVoteGain = leadDiverseVotes - standardLeadVotes
            val leadArtistGain = leadDiverseArtists - standardLeadArtists
            val voteGain = unionVotes - standardVotes
            val artistGain = unionArtists - distinctArtists(standardRanked)
            println("MB_DEPTH_UNION|tag=$tag|status=$unionStatus" +
                "|standard_pages=$standardPages|filtered_pages=$filteredPages" +
                "|standard_raw=$standardRaw|filtered_raw=$filteredRaw" +
                "|combined_raw=$combinedRaw|combined_decoded=$combinedDecoded|merged_unique=$mergedUnique|conflicts=$unionConflicts" +
                "|identical_duplicate_groups=${unionDeduplication.identicalDuplicateGroups}" +
                "|standard_error=$standardError|filtered_error=$filteredError" +
                "|eligible=$eligibleCount|selected=$selectedCount" +
                "|standard_votes=$standardVotes|filtered_votes=$filteredVotes" +
                "|union_votes=$unionVotes|union_artists=$unionArtists" +
                "|union_ranked_lead_artists=$unionRankedLeadArtists|union_ranked_max_lead_artist_count=$unionRankedMaxLeadArtistCount" +
                "|union_max_artist_count=$unionMaxArtistCount" +
                "|diverse_votes=$diverseVotes|diverse_artists=$diverseArtists" +
                "|diverse_max_artist_count=$diverseMaxArtistCount" +
                "|lead_diverse_votes=$leadDiverseVotes|lead_diverse_artists=$leadDiverseArtists" +
                "|lead_diverse_max_artist_count=$leadDiverseMaxArtistCount|lead_diverse_invariant=$unionLeadInvariant" +
                "|lead_tie_votes=$leadTieVotes|lead_tie_artists=$leadTieArtists|lead_tie_max_artist_count=$leadTieMaxArtistCount" +
                "|lead_tie_invariant=$unionLeadTieInvariant|lead_vote_gain_vs_standard_lead=$leadVoteGain" +
                "|lead_artist_gain_vs_standard_lead=$leadArtistGain" +
                "|vote_gain_vs_standard=$voteGain|artist_gain_vs_standard=$artistGain" +
                "|invariant=$unionInvariant")

            // Probe distant pages directly: the API's maximum practical offset
            // is not documented as a fixed contract, so measure it rather than
            // assuming that a 300-result sample represents the whole index.
            for (probeOffset in listOf(300)) {
                val probeResult = withTimeoutOrNull(15_000L) {
                    source.searchRecordingsForTag(tag, limit = 50, offset = probeOffset)
                }
                delay(2_500L)
                val probePage = (probeResult as? MusicBrainzCatalogSearchResult.Success<MusicBrainzRecordingHit>)?.page
                var probeError = "none"
                if (probePage == null) {
                    probeError = when (probeResult) {
                        null -> "timeout"
                        is MusicBrainzCatalogSearchResult.Failure -> probeResult.reason.name.lowercase(Locale.ROOT)
                        else -> "unexpected_result"
                    }
                } else if (
                    probePage.offset != probeOffset ||
                    probePage.consumedCount > minOf(50, maxOf(0, probePage.total - probePage.offset)) ||
                    (probePage.consumedCount == 0 && probePage.offset < probePage.total) ||
                    (probePage.nextOffset != null && probePage.nextOffset != probePage.offset + probePage.consumedCount) ||
                    (probePage.nextOffset == null && probePage.offset + probePage.consumedCount < probePage.total)
                ) {
                    probeError = "inconsistent_page"
                }
                val probeRows = probePage?.items.orEmpty()
                val probeDeduplication = deduplicateIdenticalMusicBrainzRecordingHits(probeRows)
                val probeUnique = probeDeduplication.candidates
                val probeEligible = probeUnique.mapNotNull {
                    rankMusicBrainzRecordingTagSample(tag, listOf(it), 1).singleOrNull()
                }
                val probeRanked = rankMusicBrainzRecordingTagSample(tag, probeRows)
                val probeLeadTie = rankMusicBrainzRecordingTagSampleWithLeadArtistDiversity(tag, probeRows, voteSlack = 0)
                val probeBaseline = probeEligible.take(12)
                fun probeVotes(items: List<MusicBrainzRecordingHit>) =
                    items.sumOf { it.recordingTagEvidence?.netVotes?.toLong() ?: 0L }
                val probeInvariant = probeRanked.size == probeBaseline.size &&
                    probeRanked.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == probeRanked.size &&
                    probeRanked.all { r -> probeEligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                    probeVotes(probeRanked) >= probeVotes(probeBaseline) &&
                    probeRanked.zipWithNext().all { (a,b) ->
                        a.recordingTagEvidence!!.netVotes >= b.recordingTagEvidence!!.netVotes
                    } && probeLeadTie.size == probeRanked.size &&
                    probeLeadTie.map { it.musicBrainzId.lowercase(Locale.ROOT) }.distinct().size == probeLeadTie.size &&
                    probeLeadTie.all { r -> probeEligible.any { it.musicBrainzId == r.musicBrainzId } } &&
                    votes(probeLeadTie) == votes(probeRanked) &&
                    probeLeadTie.zipWithNext().all { (a,b) ->
                        a.recordingTagEvidence!!.netVotes >= b.recordingTagEvidence!!.netVotes
                    }
                val probeStatus = when {
                    !probeInvariant -> "invalid_selection"
                    probeError != "none" -> "partial"
                    probePage == null -> "partial"
                    probeDeduplication.conflictingDuplicateGroups > 0 -> "partial"
                    probePage.consumedCount == 0 -> "source_exhausted"
                    else -> "observed"
                }
                if (probeStatus == "invalid_selection") offsetInvalid++
                else if (probeStatus == "partial") offsetPartial++
                else if (probeStatus == "source_exhausted") offsetExhausted++
                else offsetObserved++
                val probeTotal = probePage?.total ?: -1
                val probeRaw = probePage?.consumedCount ?: 0
                val probeDecoded = probeRows.size
                val probeEligibleCount = probeEligible.size
                val probeSelected = probeRanked.size
                val probeVotesValue = probeVotes(probeRanked)
                val probeMulti = probeRanked.count { it.recordingTagEvidence!!.netVotes >= 2 }
                val probeLeadArtists = probeRanked.mapNotNull { it.artistCreditMbids?.firstOrNull() }.toSet().size
                val probeLeadTieArtists = probeLeadTie.mapNotNull { it.artistCreditMbids?.firstOrNull() }.toSet().size
                val probeMaxLeadCount = probeRanked.mapNotNull { it.artistCreditMbids?.firstOrNull() }
                    .groupingBy { it }.eachCount().values.maxOrNull() ?: 0
                println("MB_DEPTH_OFFSET|tag=$tag|offset=$probeOffset|status=$probeStatus|error=$probeError" +
                    "|total=$probeTotal|raw=$probeRaw|decoded=$probeDecoded|eligible=$probeEligibleCount" +
                    "|selected=$probeSelected|votes=$probeVotesValue|multi=$probeMulti" +
                    "|lead_artists=$probeLeadArtists|max_lead_artist_count=$probeMaxLeadCount" +
                    "|lead_tie_votes=${votes(probeLeadTie)}|lead_tie_artists=$probeLeadTieArtists|lead_tie_invariant=$probeInvariant" +
                    "|invariant=$probeInvariant")
            }
        }
        println("MB_DEPTH_SUMMARY|complete=$completeObservations|partial=$partialObservations|invalid=$invalidSelections" +
            "|union_complete=$unionComplete|union_partial=$unionPartial|union_invalid=$unionInvalid" +
            "|offset_observed=$offsetObserved|offset_partial=$offsetPartial|offset_exhausted=$offsetExhausted|offset_invalid=$offsetInvalid")
        assertTrue("Invalid selector outcomes: $invalidSelections; partial source observations: $partialObservations", invalidSelections == 0)
        assertTrue("Invalid union selector outcomes: $unionInvalid; partial union observations: $unionPartial", unionInvalid == 0)
        assertTrue("Invalid offset probe selector outcomes: $offsetInvalid; partial probes: $offsetPartial", offsetInvalid == 0)
    }
}
