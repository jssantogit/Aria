package com.music.aria.data.catalog.metadata

import kotlinx.serialization.json.*
import java.text.Normalizer
import java.util.Locale

/** Last.fm tag rank measures tagging, NOT listening frequency. */
internal data class LastFmGenreTrackHint(
    val recordingMbid: String,
    val title: String,
    val artist: String,
    val rank: Int,
)

internal sealed interface LastFmGenreTrackRead {
    data class Success(val hints: List<LastFmGenreTrackHint>) : LastFmGenreTrackRead
    data object Denied : LastFmGenreTrackRead
    data object RateLimited : LastFmGenreTrackRead
    data object Unavailable : LastFmGenreTrackRead
}

private fun hintText(raw: String) = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
    .replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

/** Public tag.getTopTracks, first page only. No inferred MBIDs or
 * interpretation of streamable/image fields as playback/artwork permission. */
internal fun parseLastFmGenreTrackHints(
    tag: String, raw: String,
): List<LastFmGenreTrackHint>? {
    val key = nativeGenreLabelKey(tag) ?: return null
    if (raw.length > 1_000_000) return null
    return runCatching {
        val root = Json.parseToJsonElement(raw).jsonObject
        if ("error" in root) return null
        val envelope = root["tracks"]?.jsonObject ?: root["toptracks"]?.jsonObject ?: return null
        val attr = envelope["@attr"]?.jsonObject ?: return null
        if (nativeGenreLabelKey(attr["tag"]?.jsonPrimitive?.contentOrNull) != key ||
            attr["page"]?.jsonPrimitive?.intOrNull != 1) return null
        val rows = envelope["track"]?.jsonArray ?: return null
        if (rows.size > 50) return null
        val ranks = rows.map { row ->
            row.jsonObject["@attr"]?.jsonObject?.get("rank")?.jsonPrimitive?.intOrNull
        }
        if (ranks != (1..rows.size).toList()) return null
        val hints = rows.mapIndexedNotNull { index, node ->
            val row = node.jsonObject
            val id = row["mbid"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.matches(Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) }
                ?: return@mapIndexedNotNull null
            val title = row["name"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotBlank() && it.length <= 240 } ?: return@mapIndexedNotNull null
            val artist = row["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotBlank() && it.length <= 240 } ?: return@mapIndexedNotNull null
            LastFmGenreTrackHint(id, title, artist, index + 1)
        }
        hints.groupBy { it.recordingMbid }.values.mapNotNull { it.singleOrNull() }
            .sortedBy { it.rank }
    }.getOrNull()
}

/** Hints may order already verified candidates, never grant membership.
 * Match the recording MBID AND exact normalized source credits. */
internal fun lastFmGenreTrackHintRank(
    hints: List<LastFmGenreTrackHint>, mbid: String, title: String, artist: String,
): Int? = hints.filter { it.recordingMbid == mbid }.singleOrNull()?.takeIf {
    it.rank in 1..50 && hintText(it.title) == hintText(title) && hintText(it.artist) == hintText(artist)
}?.rank
