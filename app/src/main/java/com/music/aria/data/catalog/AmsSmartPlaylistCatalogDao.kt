package com.music.aria.data.catalog

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert

/** A source-scoped, public web album snapshot. This is not a catalog identity or an audio asset. */
@Entity(
    tableName = "catalog_ams_smart_album",
    primaryKeys = ["storefront", "albumId"],
    indices = [Index(value = ["storefront", "seenAtMs", "albumId"])],
)
internal data class AmsSmartPlaylistAlbumEntity(
    val storefront: String,
    val albumId: String,
    val seenAtMs: Long,
    val trackCount: Int,
    val payloadBytes: Int,
    val payload: String,
    val memberIds: String,
)

/** Positive genre facts for an album's own verified song rows, not album or curator genre. */
@Entity(
    tableName = "catalog_ams_smart_genre",
    primaryKeys = ["storefront", "genreKey", "albumId"],
    foreignKeys = [
        ForeignKey(
            entity = AmsSmartPlaylistAlbumEntity::class,
            parentColumns = ["storefront", "albumId"],
            childColumns = ["storefront", "albumId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["storefront", "albumId"])],
)
internal data class AmsSmartPlaylistGenreEntity(val storefront: String, val genreKey: String, val albumId: String)

internal data class AmsSmartPlaylistAlbumHeader(
    val albumId: String,
    val trackCount: Int,
    val payloadBytes: Int,
)

@Dao
internal interface AmsSmartPlaylistCatalogDao {
    @Upsert
    suspend fun rememberAlbum(value: AmsSmartPlaylistAlbumEntity)

    @Insert
    suspend fun rememberGenres(rows: List<AmsSmartPlaylistGenreEntity>)

    @Query("DELETE FROM catalog_ams_smart_genre WHERE storefront = :market AND albumId = :id")
    suspend fun clearGenres(market: String, id: String)

    @Query("DELETE FROM catalog_ams_smart_album WHERE seenAtMs < :notBefore OR seenAtMs > :now")
    suspend fun pruneExpired(notBefore: Long, now: Long)

    @Query("""
        SELECT albumId, trackCount, payloadBytes FROM catalog_ams_smart_album
        ORDER BY seenAtMs DESC, storefront, albumId LIMIT :limit
    """)
    suspend fun retentionHeaders(limit: Int): List<AmsSmartPlaylistAlbumHeader>

    @Query("""
        DELETE FROM catalog_ams_smart_album WHERE rowid IN (
            SELECT rowid FROM catalog_ams_smart_album
            ORDER BY seenAtMs DESC, storefront, albumId LIMIT -1 OFFSET :keep
        )
    """)
    suspend fun pruneOverflow(keep: Int)

    @Query("""
        SELECT albumId, trackCount, payloadBytes FROM catalog_ams_smart_album
        WHERE storefront = :market AND seenAtMs BETWEEN :notBefore AND :now
        ORDER BY seenAtMs DESC, albumId LIMIT :limit
    """)
    suspend fun headers(market: String, notBefore: Long, now: Long, limit: Int): List<AmsSmartPlaylistAlbumHeader>

    @Query("""
        SELECT a.albumId, a.trackCount, a.payloadBytes FROM catalog_ams_smart_genre AS g
        JOIN catalog_ams_smart_album AS a ON a.storefront = g.storefront AND a.albumId = g.albumId
        WHERE g.storefront = :market AND g.genreKey = :genre AND a.seenAtMs BETWEEN :notBefore AND :now
        ORDER BY a.seenAtMs DESC, a.albumId LIMIT :limit
    """)
    suspend fun headersForGenre(
        market: String, genre: String, notBefore: Long, now: Long, limit: Int,
    ): List<AmsSmartPlaylistAlbumHeader>

    // At most 192 recent rows, inspecting only framed native IDs; never
    // materialize all album/track payloads for one explicit rating edit.
    @Query("""
        SELECT albumId FROM catalog_ams_smart_album
        WHERE storefront = :market AND seenAtMs BETWEEN :notBefore AND :now
          AND INSTR(memberIds, :member) > 0
        LIMIT 2
    """)
    suspend fun albumIdsForKnownSong(market: String, member: String, notBefore: Long, now: Long): List<String>

    @Query("""
        SELECT * FROM catalog_ams_smart_album WHERE storefront = :market AND albumId IN (:ids)
          AND payloadBytes BETWEEN 1 AND :maximumBytes AND length(CAST(payload AS BLOB)) = payloadBytes
    """)
    suspend fun payloads(market: String, ids: List<String>, maximumBytes: Int): List<AmsSmartPlaylistAlbumEntity>
}
