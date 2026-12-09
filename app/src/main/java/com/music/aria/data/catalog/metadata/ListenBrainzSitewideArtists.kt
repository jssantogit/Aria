package com.music.aria.data.catalog.metadata

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import java.util.Locale

internal data class ListenBrainzSitewideArtist(val artistMbid: String, val listenCount: Long)
internal data class ListenBrainzWeeklyArtistChart(
    val artists: List<ListenBrainzSitewideArtist>,
    val fetchedAtMs: Long,
    val lastUpdatedSeconds: Long?,
) {
    fun isFresh(nowMs: Long): Boolean = nowMs >= fetchedAtMs &&
        nowMs - fetchedAtMs < LISTENBRAINZ_PUBLIC_TTL_MS &&
        listenBrainzSitewideSnapshotIsCurrent(ListenBrainzSitewideRange.WEEK,lastUpdatedSeconds,nowMs)

    fun expiresAtMs(): Long? {
        val ttl=LISTENBRAINZ_PUBLIC_TTL_MS
        val age=14L*24*60*60*1000
        if (fetchedAtMs !in 0L..(Long.MAX_VALUE-ttl)) return null
        val upstream=lastUpdatedSeconds?.takeIf { it in 1L..((Long.MAX_VALUE-age)/1000) } ?: return null
        return minOf(fetchedAtMs+ttl,upstream*1000+age)
    }
}

@Serializable private data class ArtistEnvelope(val payload: ArtistPayload? = null)
@Serializable private data class ArtistPayload(
    val range: String? = null,
    val offset: Int? = null,
    @SerialName("last_updated") val updated: Long? = null,
    val artists: List<ArtistRank>? = null,
)
@Serializable private data class ArtistRank(
    @SerialName("artist_mbid") val id: String? = null,
    @SerialName("listen_count") val count: Long? = null,
)
private val exactArtistMbid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

/** Internal storage representation is never exposed to recording consumers. */
internal fun parseListenBrainzSitewideArtistsForCache(raw: String, range: ListenBrainzSitewideRange): ListenBrainzSitewideParseResult {
    if (raw.length > 256_000) return ListenBrainzSitewideParseResult.Invalid
    val payload = try { Json { ignoreUnknownKeys = true }.decodeFromString<ArtistEnvelope>(raw).payload }
        catch (_: Exception) { null } ?: return ListenBrainzSitewideParseResult.Invalid
    if (payload.range != range.apiValue || (payload.offset ?: 0) != 0 ||
        (payload.updated != null && payload.updated <= 0L)) return ListenBrainzSitewideParseResult.Invalid
    val rows=payload.artists ?: return ListenBrainzSitewideParseResult.Invalid
    if (rows.size > 100) return ListenBrainzSitewideParseResult.Invalid
    val counts=linkedMapOf<String,Long>()
    for (row in rows) {
        val id=row.id?.lowercase(Locale.ROOT)?.takeIf(exactArtistMbid::matches) ?: continue
        val count=row.count ?: continue
        if (count < 0L) return ListenBrainzSitewideParseResult.Invalid
        if (count > 0L) counts[id]=maxOf(counts[id] ?: 0L,count)
    }
    return ListenBrainzSitewideParseResult.Success(
        counts.map { ListenBrainzSitewideRecording(it.key,it.value) }
            .sortedWith(compareByDescending<ListenBrainzSitewideRecording>{it.listenCount}.thenBy{it.recordingMbid}),
        range.apiValue,payload.updated)
}
