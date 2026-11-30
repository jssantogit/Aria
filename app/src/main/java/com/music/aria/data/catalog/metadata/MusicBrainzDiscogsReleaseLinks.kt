package com.music.aria.data.catalog.metadata

import kotlinx.serialization.json.*
import java.net.URI

/** Only a direct, source-declared Discogs Release URL can identify an edition.
 * Master/artist/label links and unrelated URLs are not release evidence. */
internal fun musicBrainzDiscogsReleaseIds(relations: JsonElement?): List<Long> =
    (relations as? JsonArray).orEmpty().mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        fun field(key: String) = (row[key] as? JsonPrimitive)?.contentOrNull
        if (field("type") != "discogs" || field("target-type") != "url" ||
            field("direction") != "forward" || field("ended") == "true") return@mapNotNull null
        val url = ((row["url"] as? JsonObject)?.get("resource") as? JsonPrimitive)
            ?.contentOrNull ?: return@mapNotNull null
        val uri = runCatching { URI(url) }.getOrNull() ?: return@mapNotNull null
        if (uri.scheme != "https" && uri.scheme != "http") return@mapNotNull null
        if (uri.host?.lowercase(java.util.Locale.ROOT) !in setOf("discogs.com", "www.discogs.com") ||
            uri.userInfo != null || uri.port != -1 || uri.query != null || uri.fragment != null)
            return@mapNotNull null
        val match = Regex("^/release/([1-9][0-9]{0,11})(?:-[^/]+)?/?$").matchEntire(uri.path.orEmpty())
            ?: return@mapNotNull null
        match.groupValues[1].toLongOrNull()
    }.distinct()
