package com.music.aria.data.catalog.metadata

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Last.fm tag usage is not a listen count, a taxonomy assertion or an MBID. */
internal data class LastFmCommunityGenreEvidence(
    val label: String,
    val usageCount: Long,
)

/** Public tag.getTopTags response. Keep only structurally valid, unambiguous
 * observations. Arbitrary community tags remain hints, not navigation routes.
 */
internal fun parseLastFmCommunityGenreEvidence(raw: String): List<LastFmCommunityGenreEvidence>? {
    if (raw.length > 1_000_000) return null
    val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        ?: return null
    if ("error" in root) return null
    val envelope = root["toptags"] as? JsonObject ?: return null
    val tags = envelope["tag"] as? JsonArray ?: return null
    val rows = tags.mapNotNull { node ->
        val row = node as? JsonObject ?: return@mapNotNull null
        val name = (row["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        val label = nativeGenreLabelKey(name) ?: return@mapNotNull null
        val count = (row["count"] as? JsonPrimitive)?.longOrNull
            ?.takeIf { it > 0 } ?: return@mapNotNull null
        LastFmCommunityGenreEvidence(label, count)
    }
    return rows.groupBy { it.label }.values.mapNotNull { group ->
        group.first().takeIf { first -> group.all { it == first } }
    }.sortedWith(compareByDescending<LastFmCommunityGenreEvidence> { it.usageCount }
        .thenBy { it.label })
}

/** Independent community evidence can prioritize further probes of admitted
 * native genre labels. It must never create a category or a parent edge.
 */
internal fun lastFmCommunityHintsForNativeGenres(
    observations: List<NativeGenreObservation>,
    evidence: List<LastFmCommunityGenreEvidence>,
): Map<NativeGenreKey, Long> {
    val counts = evidence.filter { it.usageCount > 0 }
        .groupBy { it.label }.mapNotNull { (label, rows) ->
            rows.first().takeIf { first -> rows.all { it == first } }
                ?.let { label to it.usageCount }
        }.toMap()
    return observations.groupBy { it.key }.mapNotNull { (key, rows) ->
        val labels = rows.map { nativeGenreLabelKey(it.title) }.distinct()
        val label = labels.singleOrNull() ?: return@mapNotNull null
        counts[label]?.let { key to it }
    }.toMap()
}
