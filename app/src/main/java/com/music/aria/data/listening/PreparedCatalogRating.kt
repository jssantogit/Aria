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

/** A consumed archive observation cannot be imported again into another edition.
 * This is only an idempotence receipt, not a second source of ratings. */
@Entity(tableName = "prepared_catalog_rating_receipt", primaryKeys = ["matchKey", "pathKey"])
internal data class PreparedCatalogRatingReceipt(val matchKey: String, val pathKey: String)

@Dao
internal interface PreparedCatalogRatingDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(rows: List<PreparedCatalogRating>): List<Long>

    @Query("SELECT * FROM prepared_catalog_rating WHERE matchKey IN (:keys)")
    fun observe(keys: List<String>): Flow<List<PreparedCatalogRating>>

    @Query("SELECT * FROM prepared_catalog_rating WHERE matchKey IN (:keys)")
    suspend fun findByKeys(keys: List<String>): List<PreparedCatalogRating>

    @Query("SELECT * FROM prepared_catalog_rating WHERE matchKey IN (:keys) LIMIT :limit")
    suspend fun findBoundedByKeys(keys: List<String>, limit: Int): List<PreparedCatalogRating>

    @Query("SELECT matchKey, pathKey FROM prepared_catalog_rating_receipt WHERE matchKey IN (:keys)")
    suspend fun receiptsByKeys(keys: List<String>): List<PreparedCatalogRatingReceipt>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun recordReceipt(receipt: PreparedCatalogRatingReceipt): Long

    @Query("DELETE FROM prepared_catalog_rating WHERE matchKey = :key AND pathKey = :path")
    suspend fun removePending(key: String, path: String): Int

    @Query("SELECT EXISTS (SELECT 1 FROM prepared_catalog_rating)")
    suspend fun hasAnyPending(): Boolean
}
