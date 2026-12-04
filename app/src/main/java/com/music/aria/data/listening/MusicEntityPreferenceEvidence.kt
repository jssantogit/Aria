package com.music.aria.data.listening

import androidx.room.withTransaction

/** Exact local entity feedback, not a recording rating or inferred average. */
internal data class MusicEntityPreference(
    val key: MusicIdentityKey,
    val stars: Double,
    val ratedAtEpochMs: Long,
) {
    init {
        require(stars.isFinite() && stars in 1.0..5.0 && stars * 2 == kotlin.math.floor(stars * 2))
    }
}

/**
 * The entity store uses ALBUM for Release, not RELEASE_GROUP. Do not rewrite
 * provider/market-scoped keys into canonical keys, even when numeric IDs agree.
 * Missing or cleared feedback is absent, never a neutral star.
 */
internal class RoomMusicEntityPreferenceReader(
    private val listening: ListeningEventDatabase,
    private val chunkSize: Int = 500,
) {
    init { require(chunkSize in 1..500) }

    suspend fun read(keys: Set<MusicIdentityKey>): Map<MusicIdentityKey, MusicEntityPreference> {
        if (keys.isEmpty()) return emptyMap()
        val dao = listening.canonicalEntityRatingDao()
        val result = linkedMapOf<MusicIdentityKey, MusicEntityPreference>()
        for ((kind, group) in keys.groupBy { it.kind }) {
            val type = when (kind) {
                MusicIdentityKind.ARTIST -> "ARTIST"
                MusicIdentityKind.RELEASE -> "ALBUM"
                MusicIdentityKind.RELEASE_GROUP -> "RELEASE_GROUP"
            }
            for (chunk in group.map { it.id }.sorted().chunked(chunkSize)) {
                val rows = listening.withTransaction { dao.currentForIds(type, chunk) }
                for (row in rows) {
                    val key = MusicIdentityKey(kind, row.entityId)
                    if (row.entityType != type || key !in keys || row.ratedAtEpochMs < 0 ||
                        !row.ratingValue.isFinite() || row.ratingValue !in 1.0..5.0 ||
                        row.ratingValue * 2 != kotlin.math.floor(row.ratingValue * 2)) continue
                    result[key] = MusicEntityPreference(key, row.ratingValue, row.ratedAtEpochMs)
                }
            }
        }
        return result
    }
}

/**
 * A candidate's own rating remains distinct. Related explicit feedback is a
 * potential prior, never a fabricated track rating. Keep disagreements visible;
 * a collaborator or release group cannot silently override a track dislike.
 */
internal data class MusicPreferenceEvidence(
    val recordingId: String,
    val direct: ExplicitRecordingRatingSignal?,
    val related: List<MusicEntityPreference>,
)

internal fun MusicIdentityEvidence.attachPreferences(
    direct: ExplicitRecordingRatingSignal?,
    entityRatings: Map<MusicIdentityKey, MusicEntityPreference>,
): MusicPreferenceEvidence {
    require(direct == null || direct.recordingId == recordingId)
    val related = keys().mapNotNull { key ->
        entityRatings[key]?.also { require(it.key == key) }
    }.sortedWith(compareBy<MusicEntityPreference> { it.key.kind.ordinal }.thenBy { it.key.id })
    return MusicPreferenceEvidence(recordingId, direct, related)
}
