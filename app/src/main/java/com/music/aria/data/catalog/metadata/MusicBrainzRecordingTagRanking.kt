package com.music.aria.data.catalog.metadata

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.util.Locale

/** Net community votes, not number of listeners or a probability of genre. */
internal data class MusicBrainzRecordingTagEvidence(val tag: String, val netVotes: Int)

internal fun exactRecordingTagEvidence(
    tags: JsonElement?,
    requestedTag: String,
): MusicBrainzRecordingTagEvidence? {
    val key = requestedTag.trim().lowercase(Locale.ROOT).takeIf(String::isNotEmpty) ?: return null
    val entries = tags as? JsonArray ?: return null
    val matches = entries.mapNotNull { entry ->
        val obj = entry as? JsonObject ?: return@mapNotNull null
        val name = obj["name"] as? JsonPrimitive ?: return@mapNotNull null
        if (name.isString && name.content.trim().lowercase(Locale.ROOT) == key) obj else null
    }
    val match = matches.singleOrNull() ?: return null
    val count = match["count"] as? JsonPrimitive ?: return null
    if (count.isString) return null
    val votes = count.intOrNull?.takeIf { it > 0 } ?: return null
    return MusicBrainzRecordingTagEvidence(key, votes)
}


internal data class MusicBrainzRecordingHitDeduplication(
    val candidates: List<MusicBrainzRecordingHit>,
    val identicalDuplicateGroups: Int,
    val conflictingDuplicateGroups: Int,
)

private val MUSICBRAINZ_RECORDING_MBID_PATTERN =
    Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

private fun sameMusicBrainzRecordingHit(
    first: MusicBrainzRecordingHit,
    other: MusicBrainzRecordingHit,
): Boolean =
    first.musicBrainzId.equals(other.musicBrainzId, ignoreCase = true) &&
        first.title == other.title &&
        first.artistDisplay == other.artistDisplay &&
        first.durationMs == other.durationMs &&
        first.coverReleaseMbid == other.coverReleaseMbid &&
        first.coverGroupMbid == other.coverGroupMbid &&
        first.hasOfficialAudioRelease == other.hasOfficialAudioRelease &&
        first.isVideo == other.isVideo &&
        first.artistCreditMbids == other.artistCreditMbids &&
        first.searchOfficialAudioReleaseMbids == other.searchOfficialAudioReleaseMbids &&
        first.recordingTagEvidence == other.recordingTagEvidence

/**
 * Collapse only identical evidence for a repeated canonical MBID.
 * Any metadata disagreement rejects the entire MBID group.
 */
internal fun deduplicateIdenticalMusicBrainzRecordingHits(
    rows: List<MusicBrainzRecordingHit>,
): MusicBrainzRecordingHitDeduplication {
    val candidates = mutableListOf<MusicBrainzRecordingHit>()
    var identicalDuplicateGroups = 0
    var conflictingDuplicateGroups = 0
    val groups = rows.groupBy { it.musicBrainzId.lowercase(Locale.ROOT) }
    for ((mbid, group) in groups) {
        if (!MUSICBRAINZ_RECORDING_MBID_PATTERN.matches(mbid)) continue
        val first = group.first()
        if (group.all { sameMusicBrainzRecordingHit(first, it) }) {
            candidates += first
            if (group.size > 1) identicalDuplicateGroups++
        } else {
            conflictingDuplicateGroups++
        }
    }
    return MusicBrainzRecordingHitDeduplication(
        candidates = candidates,
        identicalDuplicateGroups = identicalDuplicateGroups,
        conflictingDuplicateGroups = conflictingDuplicateGroups,
    )
}

/**
 * Shared hard gates for both experimental selectors. Search order and artist
 * diversity never override exact tag, canonical identity, or audio evidence.
 */
private fun eligibleMusicBrainzRecordingTagCandidates(
    requestedTag: String,
    rows: List<MusicBrainzRecordingHit>,
): List<MusicBrainzRecordingHit> {
    val key = requestedTag.trim().lowercase(Locale.ROOT)
    val unique = deduplicateIdenticalMusicBrainzRecordingHits(rows).candidates
    return unique.filter { row ->
        val evidence = row.recordingTagEvidence
        evidence != null && evidence.tag == key && evidence.netVotes > 0 &&
            row.title.isNotBlank() && !row.artistDisplay.isNullOrBlank() &&
            row.hasOfficialAudioRelease == true && row.isVideo != true &&
            row.searchOfficialAudioReleaseMbids.any(MUSICBRAINZ_RECORDING_MBID_PATTERN::matches) &&
            row.artistCreditMbids?.let { ids ->
                ids.isNotEmpty() && ids.all(MUSICBRAINZ_RECORDING_MBID_PATTERN::matches)
            } == true
    }
}

/**
 * Strict vote-first selector. Artist novelty breaks ties only; a lower vote
 * tier can never displace a higher one. This remains the reference baseline.
 */
internal fun rankMusicBrainzRecordingTagSample(
    requestedTag: String,
    rows: List<MusicBrainzRecordingHit>,
    limit: Int = 12,
): List<MusicBrainzRecordingHit> {
    require(limit in 1..24)
    val eligible = eligibleMusicBrainzRecordingTagCandidates(requestedTag, rows)
    val tiers = eligible.groupBy { it.recordingTagEvidence!!.netVotes }.toSortedMap(reverseOrder())
    val selected = mutableListOf<MusicBrainzRecordingHit>()
    val seenArtists = mutableSetOf<String>()
    for ((_, tier) in tiers) {
        val remaining = tier.sortedBy { it.musicBrainzId }.toMutableList()
        while (remaining.isNotEmpty() && selected.size < limit) {
            val index = remaining.indexOfFirst { row ->
                row.artistCreditMbids.orEmpty().none { it in seenArtists }
            }.takeIf { it >= 0 } ?: remaining.indexOfFirst { row ->
                row.artistCreditMbids.orEmpty().any { it !in seenArtists }
            }.takeIf { it >= 0 } ?: 0
            val chosen = remaining.removeAt(index)
            selected += chosen
            seenArtists.addAll(chosen.artistCreditMbids.orEmpty())
        }
        if (selected.size == limit) break
    }
    return selected
}

/**
 * Experimental soft diversification. It may trade at most [voteSlack] net
 * votes for artist breadth while preferring at most [maxTracksPerArtist]
 * appearances per credited artist. The cap is soft: if the candidate pool
 * cannot fill the section under it, the strongest remaining candidates fill
 * the remainder. This is an experiment, not a production policy.
 */
internal fun rankMusicBrainzRecordingTagSampleWithDiversity(
    requestedTag: String,
    rows: List<MusicBrainzRecordingHit>,
    limit: Int = 12,
    maxTracksPerArtist: Int = 2,
    voteSlack: Int = 1,
): List<MusicBrainzRecordingHit> {
    require(limit in 1..24)
    require(maxTracksPerArtist in 1..limit)
    require(voteSlack >= 0)
    val remaining = eligibleMusicBrainzRecordingTagCandidates(requestedTag, rows).toMutableList()
    val artistCounts = mutableMapOf<String, Int>()
    val selected = mutableListOf<MusicBrainzRecordingHit>()
    while (remaining.isNotEmpty() && selected.size < limit) {
        val highestVotes = remaining.maxOf { it.recordingTagEvidence!!.netVotes }
        val window = remaining.filter {
            highestVotes - it.recordingTagEvidence!!.netVotes <= voteSlack
        }
        val underCap = window.filter { row ->
            row.artistCreditMbids.orEmpty().all { (artistCounts[it] ?: 0) < maxTracksPerArtist }
        }
        val freshArtists = underCap.filter { row ->
            row.artistCreditMbids.orEmpty().all { (artistCounts[it] ?: 0) == 0 }
        }
        val pool = when {
            freshArtists.isNotEmpty() -> freshArtists
            underCap.isNotEmpty() -> underCap
            else -> remaining.filter { it.recordingTagEvidence!!.netVotes == highestVotes }
        }
        val chosen = pool.sortedWith(
            compareByDescending<MusicBrainzRecordingHit> { it.recordingTagEvidence!!.netVotes }
                .thenByDescending { row ->
                    row.artistCreditMbids.orEmpty().count { (artistCounts[it] ?: 0) == 0 }
                }
                .thenBy { it.musicBrainzId },
        ).first()
        remaining.remove(chosen)
        selected += chosen
        chosen.artistCreditMbids.orEmpty().forEach { artist ->
            artistCounts[artist] = (artistCounts[artist] ?: 0) + 1
        }
    }
    return selected.sortedWith(
        compareByDescending<MusicBrainzRecordingHit> { it.recordingTagEvidence!!.netVotes }
            .thenBy { it.musicBrainzId },
    )
}

/**
 * Alternative diversification measured by the primary artist in the ordered
 * artist credit. Featured artists still contribute to tie-breaking novelty,
 * but do not consume the primary-artist repetition budget.
 */
internal fun rankMusicBrainzRecordingTagSampleWithLeadArtistDiversity(
    requestedTag: String,
    rows: List<MusicBrainzRecordingHit>,
    limit: Int = 12,
    maxTracksPerLeadArtist: Int = 2,
    voteSlack: Int = 1,
): List<MusicBrainzRecordingHit> {
    require(limit in 1..24)
    require(maxTracksPerLeadArtist in 1..limit)
    require(voteSlack >= 0)
    val remaining = eligibleMusicBrainzRecordingTagCandidates(requestedTag, rows).toMutableList()
    val leadCounts = mutableMapOf<String, Int>()
    val seenArtists = mutableSetOf<String>()
    val selected = mutableListOf<MusicBrainzRecordingHit>()
    while (remaining.isNotEmpty() && selected.size < limit) {
        val highestVotes = remaining.maxOf { it.recordingTagEvidence!!.netVotes }
        val window = remaining.filter {
            highestVotes - it.recordingTagEvidence!!.netVotes <= voteSlack
        }
        val underCap = window.filter { row ->
            val lead = row.artistCreditMbids!!.first()
            (leadCounts[lead] ?: 0) < maxTracksPerLeadArtist
        }
        val freshLeads = underCap.filter { row ->
            (leadCounts[row.artistCreditMbids!!.first()] ?: 0) == 0
        }
        val pool = when {
            freshLeads.isNotEmpty() -> freshLeads
            underCap.isNotEmpty() -> underCap
            else -> remaining.filter { it.recordingTagEvidence!!.netVotes == highestVotes }
        }
        val chosen = pool.sortedWith(
            compareByDescending<MusicBrainzRecordingHit> { it.recordingTagEvidence!!.netVotes }
                .thenByDescending { row ->
                    row.artistCreditMbids.orEmpty().count { it !in seenArtists }
                }
                .thenBy { it.musicBrainzId },
        ).first()
        remaining.remove(chosen)
        selected += chosen
        val lead = chosen.artistCreditMbids!!.first()
        leadCounts[lead] = (leadCounts[lead] ?: 0) + 1
        seenArtists.addAll(chosen.artistCreditMbids.orEmpty())
    }
    return selected.sortedWith(
        compareByDescending<MusicBrainzRecordingHit> { it.recordingTagEvidence!!.netVotes }
            .thenBy { it.musicBrainzId },
    )
}
