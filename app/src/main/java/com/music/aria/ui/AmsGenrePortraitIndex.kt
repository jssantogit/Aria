package com.music.aria.ui

import com.music.aria.data.catalog.metadata.safeAppleArtwork

/** Generated offline from verified genre membership and AMS artist portraits.
 * This is decoration only: it never authorizes an artist or recording action. */
internal fun parseAmsGenrePortraitIndex(raw: String): Map<String, String> {
    if (raw.length > 2_000_000) return emptyMap()
    return raw.lineSequence().mapNotNull { line ->
        val fields = line.split('\t')
        if (fields.size != 2) return@mapNotNull null
        val tag = fields[0].takeIf { it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl) }
            ?: return@mapNotNull null
        val art = safeAppleArtwork(fields[1]) ?: return@mapNotNull null
        tag to art
    }.groupBy({ it.first }, { it.second }).mapNotNull { (tag, urls) ->
        urls.distinct().singleOrNull()?.let { tag to it }
    }.toMap()
}
