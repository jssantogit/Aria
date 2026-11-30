package com.music.aria.data.catalog.metadata

import com.music.aria.data.catalog.metadata.discogs.DiscogsKind
import com.music.aria.data.catalog.metadata.discogs.DiscogsLinkParser
import kotlinx.serialization.json.*

/** Reuse the native exact-host parser and the existing Release relation type.
 * A malformed active Discogs Release relation invalidates the proof instead
 * of silently hiding a contradictory edition. */
internal fun musicBrainzDiscogsReleaseIds(relations: JsonElement?): List<Long> {
    val rows = relations as? JsonArray ?: return emptyList()
    if (rows.size > 250) return emptyList()
    val ids = linkedSetOf<Long>()
    for (element in rows) {
        val row = element as? JsonObject ?: return emptyList()
        fun field(key: String) = (row[key] as? JsonPrimitive)?.contentOrNull
        if (!field("type").equals("discogs", true) ||
            field("type-id") != "4a78823c-1c53-4176-a5f3-58026c76f2bc" ||
            field("ended") == "true") continue
        if (field("target-type") != "url" || field("direction") != "forward") return emptyList()
        val url = ((row["url"] as? JsonObject)?.get("resource") as? JsonPrimitive)
            ?.contentOrNull ?: return emptyList()
        val link = DiscogsLinkParser.parse(url) ?: return emptyList()
        if (link.kind != DiscogsKind.RELEASE) return emptyList()
        ids += link.id
    }
    return ids.toList()
}
