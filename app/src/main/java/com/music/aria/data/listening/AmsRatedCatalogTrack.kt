package com.music.aria.data.listening

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Upsert

/**
 * Bounded public metadata for a currently rated, verified AMS track.
 * The rating value, timestamps and clears have exactly one owner:
 * recording_rating_current / recording_rating_history. No URLs or local paths.
 */
@Entity(tableName = "ams_rated_catalog_track", primaryKeys = ["sourceId"],
    indices = [Index("storefront"), Index("ratingId")])
internal data class AmsRatedCatalogTrack(
    val sourceId: String,
    val ratingId: String,
    val storefront: String,
    val albumId: String,
    val title: String,
    val artist: String,
    val albumTitle: String,
    val albumArtist: String?,
    val date: String?,
    val durationMs: Long?,
    val trackNumber: Int,
    val discNumber: Int,
    val isrc: String?,
    val genres: String,
    val hasPreview: Boolean,
)

@Dao
internal interface AmsRatedCatalogTrackDao {
    @Query("""
        SELECT t.* FROM ams_rated_catalog_track AS t
        JOIN recording_rating_current AS r ON r.recordingId = t.ratingId
        WHERE t.storefront = :market AND (:genre IS NULL OR INSTR(t.genres, :genre) > 0)
        ORDER BY t.sourceId LIMIT :limit
    """)
    suspend fun live(market: String, genre: String?, limit: Int): List<AmsRatedCatalogTrack>

    @Query("SELECT * FROM ams_rated_catalog_track WHERE sourceId IN (:ids)")
    suspend fun existing(ids: List<String>): List<AmsRatedCatalogTrack>

    @Query("SELECT COUNT(*) FROM ams_rated_catalog_track")
    suspend fun count(): Int

    @Query("""
        DELETE FROM ams_rated_catalog_track
        WHERE NOT EXISTS (SELECT 1 FROM recording_rating_current AS r WHERE r.recordingId = ratingId)
    """)
    suspend fun removeOrphans(): Int

    @Upsert
    suspend fun upsert(rows: List<AmsRatedCatalogTrack>)
}
