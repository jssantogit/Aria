package com.music.aria.ui

import com.music.aria.data.catalog.metadata.normalizedRecordingIsrc
import com.music.aria.data.catalog.metadata.safeAppleArtwork
import com.music.aria.data.model.ShelfItem
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

/** Visual-only mapping built from authenticated genre membership and exact AMS BR metadata.
 * No action ID, playback authority, or substitute for the signed-index live proof. */
internal data class AmsIndexedRecordingArtwork(
    val title: String, val credit: String, val duration: Long, val isrc: String?, val url: String,
)

internal fun amsIndexedArtworkName(value: String?) = Normalizer.normalize(value.orEmpty().trim(),Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).replace(Regex("\\s+")," ")

private fun canonicalArtworkMbid(value: String): String? = runCatching {
    UUID.fromString(value).toString().takeIf { it==value && it!="00000000-0000-0000-0000-000000000000" }
}.getOrNull()

internal fun parseAmsRecordingArtworkIndex(raw: String): Map<String,AmsIndexedRecordingArtwork> {
    if (raw.length>3_000_000) return emptyMap()
    return raw.lineSequence().mapNotNull { line ->
        val f=line.split('\t')
        if (f.size!=6) return@mapNotNull null
        val id=canonicalArtworkMbid(f[0]) ?: return@mapNotNull null
        val title=f[1].takeIf{it.isNotBlank() && it.length<=240 && it.none(Char::isISOControl)} ?: return@mapNotNull null
        val credit=f[2].takeIf{it.isNotBlank() && it.length<=512 && it.none(Char::isISOControl)} ?: return@mapNotNull null
        val duration=f[3].toLongOrNull()?.takeIf { it>0 && it<=24*60*60*1000 } ?: return@mapNotNull null
        val isrc=f[4].takeIf{it.isNotBlank()}?.let(::normalizedRecordingIsrc)
        if(f[4].isNotBlank() && isrc==null) return@mapNotNull null
        val art=safeAppleArtwork(f[5]) ?: return@mapNotNull null
        id to AmsIndexedRecordingArtwork(title,credit,duration,isrc,art)
    }.groupBy({it.first},{it.second}).mapNotNull { (id,rows)->rows.distinct().singleOrNull()?.let { id to it } }.toMap()
}

internal fun indexedAmsRecordingArtwork(card: ShelfItem,index:Map<String,AmsIndexedRecordingArtwork>): String? {
    if(card.videoId!=null || !card.browseId.orEmpty().startsWith("catalog:RECORDING:")) return null
    val id=canonicalArtworkMbid(card.browseId.orEmpty().removePrefix("catalog:RECORDING:")) ?: return null
    val row=index[id] ?: return null
    if (amsIndexedArtworkName(card.title)!=amsIndexedArtworkName(row.title) ||
        amsIndexedArtworkName(card.subtitle)!=amsIndexedArtworkName(row.credit)) return null
    if (card.recordingDurationMs?.let { kotlin.math.abs(it-row.duration)>2000 }==true) return null
    val known=card.recordingIsrc?.let(::normalizedRecordingIsrc)
    if (known!=null && (row.isrc==null || known!=row.isrc)) return null
    return row.url
}
