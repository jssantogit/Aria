package com.music.aria.data.listening

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Private Symfonium evidence, not a RecordingId or an external alias. */
@Entity(tableName = "prepared_catalog_rating", primaryKeys = ["matchKey", "pathKey"])
internal data class PreparedCatalogRating(
    val matchKey: String,
    val pathKey: String,
    val trackNumber: Int,
    val discNumber: Int?,
    val ratingValue: Double,
)

@Dao
internal interface PreparedCatalogRatingDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(rows: List<PreparedCatalogRating>): List<Long>

    @Query("SELECT * FROM prepared_catalog_rating WHERE matchKey IN (:keys)")
    fun observe(keys: List<String>): Flow<List<PreparedCatalogRating>>
}
