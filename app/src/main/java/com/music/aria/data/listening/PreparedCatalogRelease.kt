package com.music.aria.data.listening

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Hashes only: independent physical folder and ordered source paths, never AMS identities or scores. */
@Entity(tableName = "prepared_catalog_release", indices = [Index("lookupKey")])
internal data class PreparedCatalogRelease(
    @PrimaryKey val folderKey: String,
    val lookupKey: String,
    val orderedPathKeys: String,
)

@Dao
internal interface PreparedCatalogReleaseDao {
    @Upsert
    suspend fun upsert(rows: List<PreparedCatalogRelease>)

    // Two exact physical folders with the same vector are ambiguous.
    @Query("SELECT * FROM prepared_catalog_release WHERE lookupKey = :lookupKey LIMIT 2")
    fun observe(lookupKey: String): Flow<List<PreparedCatalogRelease>>

    @Query("SELECT * FROM prepared_catalog_release WHERE lookupKey IN (:keys) LIMIT :limit")
    suspend fun findBoundedByKeys(keys: List<String>, limit: Int): List<PreparedCatalogRelease>
}
