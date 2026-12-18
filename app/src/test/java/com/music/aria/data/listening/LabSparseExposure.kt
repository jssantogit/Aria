package com.music.aria.data.listening

/** Evaluation-only latent style counts over offered slots, not consumed playback. */
internal data class LabSparseExposure(
    val styleSlots: List<Int>,
    val distinctRecordings: Int,
    val distinctArtists: Int,
    val unknownMetadataSlots: Int,
) {
    init {
        require(styleSlots.size == 4 && styleSlots.all { it >= 0 })
        val slots = styleSlots.sum()
        require(distinctRecordings in 1..slots && distinctArtists in 1..distinctRecordings)
        require(unknownMetadataSlots in 0..slots)
    }
}

internal fun labSparseExposure(
    rankings: Map<Long, List<String>>,
    decisions: Set<Long>,
    tracks: List<LabTrack>,
    usableMetadata: Set<String>,
    k: Int = 10,
): LabSparseExposure {
    require(k > 0 && decisions.isNotEmpty() && rankings.keys == decisions)
    val catalog = tracks.associateBy { it.recordingId }
    require(catalog.size == tracks.size && k <= catalog.size)
    require(tracks.all { it.style in 0..3 && it.artistId.isNotBlank() })
    require(usableMetadata.all { it in catalog })
    val styles = IntArray(4)
    val recordings = mutableSetOf<String>()
    val artists = mutableSetOf<String>()
    var unknown = 0
    for (ranking in rankings.values) {
        require(ranking.size == catalog.size && ranking.toSet() == catalog.keys)
        for (id in ranking.take(k)) {
            val track = catalog.getValue(id)
            styles[track.style]++
            recordings.add(id)
            artists.add(track.artistId)
            if (id !in usableMetadata) unknown++
        }
    }
    return LabSparseExposure(styles.toList(), recordings.size, artists.size, unknown)
}
