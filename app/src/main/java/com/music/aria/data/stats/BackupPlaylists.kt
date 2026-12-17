package com.music.aria.data.stats

import androidx.room.withTransaction
import com.music.aria.data.listening.CanonicalStaticPlaylistRepository
import com.music.aria.data.listening.SavedCanonicalStaticPlaylist
import com.music.aria.data.listening.SavedSmartPlaylistV2Definition
import com.music.aria.data.listening.SmartPlaylistDefinitionDatabase
import com.music.aria.data.listening.SmartPlaylistRule
import com.music.aria.data.listening.SmartPlaylistRuleField
import com.music.aria.data.listening.SmartPlaylistV2DefinitionEntity
import com.music.aria.data.listening.SmartPlaylistV2DefinitionRepository
import com.music.aria.data.listening.SmartPlaylistV2Query
import com.music.aria.data.listening.resolveSmartPlaylistReferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val playlistId = Regex("[A-Za-z0-9_.:-]{1,100}")
private val recordingId = Regex("[A-Za-z0-9_.:-]{1,256}")
private val nonPortableFields = setOf(
    SmartPlaylistRuleField.FILE_PATH, SmartPlaylistRuleField.FOLDER_PATH, SmartPlaylistRuleField.LOCAL_FOLDER,
    SmartPlaylistRuleField.LOCAL_FILE_PATH, SmartPlaylistRuleField.RELEASE_ARTWORK_REFERENCE,
)

@Serializable
internal data class PortableNormalPlaylist(
    val id: String,
    val name: String,
    val recordingIds: List<String>,
    val source: String? = null,
    val description: String = "",
)

@Serializable
internal data class PortableSmartPlaylist(
    val id: String,
    val name: String,
    val query: SmartPlaylistV2Query,
    val description: String = "",
) {
    fun definition() = SavedSmartPlaylistV2Definition(id, name, query, description = description)
}

@Serializable
internal data class PortablePlaylists(
    val normal: List<PortableNormalPlaylist> = emptyList(),
    val smart: List<PortableSmartPlaylist> = emptyList(),
) {
    val size: Int get() = normal.size + smart.size

    fun validate() {
        require(size <= 10_000)
        require(normal.map { it.id }.distinct().size == normal.size && smart.map { it.id }.distinct().size == smart.size)
        require(normal.all { row ->
            validPlaylistHeader(row.id, row.name, row.description) &&
                (row.source == null || row.source == "local-mediastore") &&
                row.recordingIds.size <= 50_000 && row.recordingIds.distinct().size == row.recordingIds.size &&
                row.recordingIds.all(recordingId::matches)
        }) { "Invalid canonical playlist in backup" }
        require(smart.all { validPlaylistHeader(it.id, it.name, it.description) && it.query.rules.isPortable() }) {
            "Invalid smart playlist in backup"
        }
        val graph = smart.map(PortableSmartPlaylist::definition)
        graph.forEach { resolveSmartPlaylistReferences(it.query, graph, it.id) }
    }
}

private fun validPlaylistHeader(id: String, name: String, description: String): Boolean =
    playlistId.matches(id) && name == name.trim() && name.length in 1..80 &&
        name.none { it.isISOControl() } && description.length <= 5000 &&
        description.none { it.isISOControl() && it != '\n' && it != '\t' }

private fun SmartPlaylistRule.isPortable(): Boolean = when (this) {
    is SmartPlaylistRule.Comparison -> field !in nonPortableFields && textValue?.contains("://") != true
    is SmartPlaylistRule.Group -> children.all { it.isPortable() }
    is SmartPlaylistRule.Not -> child.isPortable()
    is SmartPlaylistRule.Reference -> playlistId.length <= 100
}

/** The saved, canonical library. Media files, cover grants and provider account playlists are not portable. */
internal object BackupPlaylists {
    private val storeJson = Json {
        encodeDefaults = true
        ignoreUnknownKeys = false
        classDiscriminator = "kind"  // Existing V2 store format, independent of the portable wrapper.
    }

    suspend fun snapshot(db: SmartPlaylistDefinitionDatabase): PortablePlaylists = db.withTransaction {
        val normal = CanonicalStaticPlaylistRepository(db.staticPlaylistDao()).list().mapNotNull {
            val source = it.sourceProviderKey
            if (source != null && source != "local-mediastore" || !it.recordingIds.all(recordingId::matches)) null
            else PortableNormalPlaylist(it.id, it.name, it.recordingIds, source, it.description)
        }
        val available = SmartPlaylistV2DefinitionRepository(db.v2DefinitionDao()).list().filter {
            validPlaylistHeader(it.id, it.name, it.description) && it.query.rules.isPortable()
        }
        // A rule containing a device path stays intact locally; omitting that
        // rule would change meaning (notably beneath NOT). Exclude its dependents too.
        val smart = available.filter { row ->
            runCatching { resolveSmartPlaylistReferences(row.query, available, row.id) }.isSuccess
        }.map { PortableSmartPlaylist(it.id, it.name, it.query, it.description) }
        PortablePlaylists(normal, smart).also(PortablePlaylists::validate)
    }

    suspend fun restore(db: SmartPlaylistDefinitionDatabase, input: PortablePlaylists) {
        input.validate()
        db.withTransaction {
            val normalRepo = CanonicalStaticPlaylistRepository(db.staticPlaylistDao())
            val currentNormal = normalRepo.list().associateBy { it.id }
            val currentSmart = SmartPlaylistV2DefinitionRepository(db.v2DefinitionDao()).list().associateBy { it.id }
            // Existing IDs are left intact. Never bind an imported rule to a
            // different local playlist merely because its ID happens to agree.
            for (item in input.normal) {
                val existing = currentNormal[item.id]
                if (existing == null) normalRepo.save(SavedCanonicalStaticPlaylist(
                    item.id, item.name, item.recordingIds, sourceProviderKey = item.source, description = item.description,
                )) else require(PortableNormalPlaylist(existing.id, existing.name, existing.recordingIds,
                    existing.sourceProviderKey, existing.description) == item) { "Existing playlist conflicts with backup" }
            }
            for (item in input.smart) {
                val existing = currentSmart[item.id]
                if (existing == null) {
                    val payload = storeJson.encodeToString(SmartPlaylistV2Query.serializer(), item.query)
                    require(payload.length <= 32_768)
                    db.v2DefinitionDao().upsert(SmartPlaylistV2DefinitionEntity(item.id, item.name, 2, payload, item.description))
                } else require(PortableSmartPlaylist(existing.id, existing.name, existing.query,
                    existing.description) == item) { "Existing playlist conflicts with backup" }
            }
        }
    }
}
