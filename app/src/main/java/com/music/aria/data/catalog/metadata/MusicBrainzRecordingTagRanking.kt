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

private val recordingTagIdentityPattern =
    Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

/** Duplicate pages can repeat the exact same hit. Retain one only when every
 * value and all transient evidence agree; do not merge or sum votes. A missing
 * or conflicting observation quarantines the entire identity in this sample. */
internal fun reconcileMusicBrainzRecordingTagRows(
    rows: List<MusicBrainzRecordingHit>,
): List<MusicBrainzRecordingHit> =
    rows.groupBy { it.musicBrainzId.lowercase(Locale.ROOT) }
        .filterKeys(recordingTagIdentityPattern::matches)
        .values.mapNotNull { group ->
            val first = group.first()
            first.takeIf {
                first.recordingTagEvidence != null && group.all { other ->
                    other == first &&
                        other.recordingTagEvidence == first.recordingTagEvidence &&
                        other.artistCreditMbids == first.artistCreditMbids &&
                        other.searchOfficialAudioReleaseMbids == first.searchOfficialAudioReleaseMbids
                }
            }
        }

internal fun eligibleMusicBrainzRecordingTagSample(
    requestedTag: String,
    rows: List<MusicBrainzRecordingHit>,
): List<MusicBrainzRecordingHit> {
    val key = requestedTag.trim().lowercase(Locale.ROOT)
    return reconcileMusicBrainzRecordingTagRows(rows).filter { row ->
        val evidence = row.recordingTagEvidence
        evidence != null && evidence.tag == key && evidence.netVotes > 0 &&
            row.title.isNotBlank() && !row.artistDisplay.isNullOrBlank() &&
            row.hasOfficialAudioRelease == true && row.isVideo != true &&
            row.searchOfficialAudioReleaseMbids.any(recordingTagIdentityPattern::matches) &&
            row.artistCreditMbids?.let { ids ->
                ids.isNotEmpty() && ids.all(recordingTagIdentityPattern::matches)
            } == true
    }
}

/**
 * Experimental selection of already retrieved source candidates. A vote tier
 * is meaningful only within this exact tag and sample, never a global chart.
 * Distinct artist credits break ties before a deterministic MBID fallback;
 * neither increases the net-vote evidence. No playback grants are created.
 */
internal fun rankMusicBrainzRecordingTagSample(
    requestedTag: String,
    rows: List<MusicBrainzRecordingHit>,
    limit: Int = 12,
): List<MusicBrainzRecordingHit> {
    require(limit in 1..24)
    val eligible = eligibleMusicBrainzRecordingTagSample(requestedTag, rows)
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
